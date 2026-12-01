"""Training loops, baselines, ONNX export."""

from __future__ import annotations

import json
from dataclasses import asdict
from pathlib import Path
from typing import Any

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, Dataset

from zerohero_lib.config import DIRECTION_CLASSES, DISTANCE_CLASSES, EXPORT_PATH, SESSIONS
from zerohero_lib.cues import cues_for_all_sessions
from zerohero_lib.labels import (
    collect_label_timestamps,
    distance_thresholds_from_train_meters,
    label_times_for_session,
)
from zerohero_lib.model import TinyZeroHeroCNN, count_parameters
from zerohero_lib.sessions import SessionData, load_all_sessions
from zerohero_lib.watch_loc import compute_watch_location, WatchLocation
from zerohero_lib.windows import WindowSample, build_windows_for_session


class WindowDataset(Dataset):
    def __init__(self, samples: list[WindowSample]) -> None:
        self.samples = samples
        self.dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
        self.dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}

    def __len__(self) -> int:
        return len(self.samples)

    def __getitem__(self, idx: int):
        s = self.samples[idx]
        xd = self.dist_map[s.distance_band]
        xr = self.dir_map[s.direction]
        return torch.from_numpy(s.x), torch.tensor(xd), torch.tensor(xr)


def validate_sessions() -> tuple[bool, list[str]]:
    issues: list[str] = []
    all_ok = True
    for s in load_all_sessions():
        meta = s.metadata.get("record_count")
        if meta and len(s.records) < max(100, int(meta * 0.9)):
            issues.append(
                f"{s.session_id}: records.jsonl has {len(s.records)} lines, metadata expects {meta}"
            )
            all_ok = False
        if len(s.scans) < 10:
            issues.append(f"{s.session_id}: too few target advertiser scans ({len(s.scans)})")
            all_ok = False
    return all_ok, issues


def _session_usable(s: SessionData) -> bool:
    meta = s.metadata.get("record_count")
    if meta and len(s.records) < max(100, int(meta * 0.9)):
        return False
    return len(s.scans) >= 10


def prepare_all() -> tuple[list[SessionData], dict[str, list], list[WatchLocation], dict[str, Any]]:
    sessions = [s for s in load_all_sessions() if _session_usable(s)]
    cue_map = cues_for_all_sessions()
    watch_locs: list[WatchLocation] = []
    watch_meta: dict[str, Any] = {}
    for s in sessions:
        cues = cue_map.get(s.session_id, [])
        wl = compute_watch_location(s, cues)
        watch_locs.append(wl)
        watch_meta[s.session_id] = {
            "method": wl.method,
            "n_geo_points": wl.n_geo_points,
            "cue_phrases": wl.cue_phrases,
            "watch_location_cue_count": len([c for c in cues if c.phrase.startswith("watch_location")]),
            "total_cues": len(cues),
        }
    return sessions, cue_map, watch_locs, watch_meta


def fold_feature_and_label_stats(
    train_sessions: list[SessionData],
    watch_by_id: dict[str, WatchLocation],
) -> tuple[tuple[float, float], tuple[float, float]]:
    """RSSI z-score and distance-band cuts from the train fold only."""
    all_r = [s["rssi"] for ss in train_sessions for s in ss.scans]
    r_mean, r_std = float(np.mean(all_r)), float(np.std(all_r))
    dists: list[float] = []
    from zerohero_lib.labels import _interp_geo
    from zerohero_lib.geo_math import haversine_m

    for s in train_sessions:
        wl = watch_by_id[s.session_id]
        for ts in collect_label_timestamps(s):
            g = _interp_geo(s.geo, ts)
            if g:
                dists.append(haversine_m(g[0], g[1], wl.lat, wl.lon))
    t1, t2 = distance_thresholds_from_train_meters(dists)
    return (r_mean, r_std), (t1, t2)


def _build_samples_for_sessions(
    sessions: list[SessionData],
    watch_by_id: dict[str, WatchLocation],
    rssi_stats: tuple[float, float],
    dist_thresholds: tuple[float, float],
) -> list[WindowSample]:
    r_mean, r_std = rssi_stats
    t1, t2 = dist_thresholds
    all_samples: list[WindowSample] = []
    for s in sessions:
        wl = watch_by_id[s.session_id]
        labels = label_times_for_session(s, wl, collect_label_timestamps(s), t1, t2)
        by_ts = {lab.timestamp_ms: lab for lab in labels}
        all_samples.extend(build_windows_for_session(s, by_ts, r_mean, r_std))
    return all_samples


def _accuracy(y_true: list[int], y_pred: list[int]) -> float:
    if not y_true:
        return 0.0
    return float(np.mean(np.array(y_true) == np.array(y_pred)))


def _confusion(names: tuple[str, ...], y_true: list[int], y_pred: list[int]) -> list[list[int]]:
    n = len(names)
    m = [[0] * n for _ in range(n)]
    for a, b in zip(y_true, y_pred):
        m[a][b] += 1
    return m


def rssi_threshold_baseline(
    test_samples: list[WindowSample],
    train_samples: list[WindowSample],
) -> dict[str, Any]:
    train_r = [s.mean_rssi for s in train_samples]
    if len(train_r) < 2:
        t1, t2 = -85.0, -70.0  # t1 weaker, t2 stronger
    else:
        t_low, t_high = np.percentile(train_r, [33.33, 66.67])  # t_low is weaker (more negative)
        t1, t2 = float(t_low), float(t_high)
    band_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}

    def pred_band(r: float) -> int:
        # Stronger RSSI (higher dBm) = nearer. t2 is the upper tertile.
        if r >= t2:
            return band_map["near"]
        if r >= t1:
            return band_map["medium"]
        return band_map["far"]

    yt = [band_map[s.distance_band] for s in test_samples]
    yp = [pred_band(s.mean_rssi) for s in test_samples]
    return {
        "rssi_thresholds_dbm": [float(t1), float(t2)],
        "accuracy": _accuracy(yt, yp),
        "confusion": _confusion(DISTANCE_CLASSES, yt, yp),
    }


def majority_direction_baseline(test_samples: list[WindowSample], train_samples: list[WindowSample]) -> dict[str, Any]:
    dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}
    if not train_samples:
        maj = 0
    else:
        counts = [0] * len(DIRECTION_CLASSES)
        for s in train_samples:
            counts[dir_map[s.direction]] += 1
        maj = int(np.argmax(counts))
    yt = [dir_map[s.direction] for s in test_samples]
    yp = [maj] * len(yt)
    return {"majority_class": DIRECTION_CLASSES[maj], "accuracy": _accuracy(yt, yp), "confusion": _confusion(DIRECTION_CLASSES, yt, yp)}


def train_cnn(
    train_samples: list[WindowSample],
    epochs: int,
    lr: float = 1e-3,
) -> TinyZeroHeroCNN:
    ds = WindowDataset(train_samples)
    if len(ds) == 0:
        raise ValueError("no training windows")
    dl = DataLoader(ds, batch_size=min(16, len(ds)), shuffle=True)
    model = TinyZeroHeroCNN()
    opt = torch.optim.Adam(model.parameters(), lr=lr)
    crit = nn.CrossEntropyLoss()
    model.train()
    for _ in range(epochs):
        for xb, yd, yr in dl:
            opt.zero_grad()
            ld, lr_out = model(xb)
            loss = crit(ld, yd) + crit(lr_out, yr)
            loss.backward()
            opt.step()
    return model


@torch.no_grad()
def eval_cnn(model: TinyZeroHeroCNN, samples: list[WindowSample]) -> dict[str, Any]:
    model.eval()
    ds = WindowDataset(samples)
    if len(ds) == 0:
        return {"accuracy_dist": 0.0, "accuracy_dir": 0.0}
    dl = DataLoader(ds, batch_size=32)
    dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
    dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}
    yt_d, yp_d, yt_r, yp_r = [], [], [], []
    for xb, yd, yr in dl:
        ld, lr = model(xb)
        yp_d.extend(ld.argmax(1).tolist())
        yp_r.extend(lr.argmax(1).tolist())
        yt_d.extend(yd.tolist())
        yt_r.extend(yr.tolist())
    return {
        "accuracy_dist": _accuracy(yt_d, yp_d),
        "accuracy_dir": _accuracy(yt_r, yp_r),
        "confusion_dist": _confusion(DISTANCE_CLASSES, yt_d, yp_d),
        "confusion_dir": _confusion(DIRECTION_CLASSES, yt_r, yp_r),
        "param_count": count_parameters(model),
    }


def maybe_lightgbm(
    train_samples: list[WindowSample],
    test_samples: list[WindowSample],
) -> dict[str, Any] | None:
    try:
        import lightgbm as lgb
    except Exception as e:
        return {"skipped": str(e)}
    try:
        import sklearn  # noqa: F401
    except Exception as e:
        return {"skipped": f"scikit-learn required: {e}"}
    if len(train_samples) < 5 or len(test_samples) < 2:
        return {"skipped": "too few samples"}

    def featurize(sl: list[WindowSample]) -> np.ndarray:
        rows = []
        for s in sl:
            flat = s.x.reshape(-1)
            rows.append(np.concatenate([flat, [s.mean_rssi]]))
        return np.stack(rows)

    Xtr, Xte = featurize(train_samples), featurize(test_samples)
    dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
    ytr = np.array([dist_map[s.distance_band] for s in train_samples])
    yte = np.array([dist_map[s.distance_band] for s in test_samples])
    clf = lgb.LGBMClassifier(n_estimators=50, max_depth=3, verbosity=-1)
    clf.fit(Xtr, ytr)
    pred = clf.predict(Xte)
    return {"accuracy_dist": _accuracy(yte.tolist(), pred.tolist())}


def export_onnx(model: TinyZeroHeroCNN, path: Path | None = None) -> dict[str, Any]:
    path = path or EXPORT_PATH
    path.parent.mkdir(parents=True, exist_ok=True)
    model.eval()
    dummy = torch.randn(1, 9, 4)
    with torch.no_grad():
        torch.onnx.export(
            model,
            dummy,
            str(path),
            input_names=["sensor_window"],
            output_names=["logits_distance", "logits_direction"],
            dynamic_axes={"sensor_window": {0: "batch"}},
            opset_version=18,
            dynamo=False,
        )
        pt_d, pt_r = model(dummy)
    onnx.checker.check_model(onnx.load(str(path)))
    sess = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    ort_out = sess.run(None, {"sensor_window": dummy.numpy()})
    max_diff = max(
        float(np.max(np.abs(pt_d.detach().numpy() - ort_out[0]))),
        float(np.max(np.abs(pt_r.detach().numpy() - ort_out[1]))),
    )
    return {
        "path": str(path),
        "input_name": "sensor_window",
        "input_shape": [1, 9, 4],
        "outputs": ["logits_distance", "logits_direction"],
        "max_abs_diff_pt_vs_ort": max_diff,
        "channels": "rssi_norm, mask, heading_rel, accel_xyz, gyro_xyz",
        "time_steps": 4,
        "window_sec": 4.0,
        "grid_hz": 1.0,
    }


def smoke_train_one_fold(epochs: int = 2) -> tuple[dict[str, Any], TinyZeroHeroCNN | None]:
    """LOSO fold holding out site-2 session (train on site-1 sessions that pass validation)."""
    sessions, _, watch_locs, _ = prepare_all()
    watch_by = {w.session_id: w for w in watch_locs}
    good = [s for s in sessions if len(s.records) >= max(100, int(s.metadata.get("record_count", 0) * 0.9))]
    train = [s for s in good if s.site == 1]
    test = [s for s in good if s.site == 2]
    if not train or not test:
        train = good[:1]
        test = good[1:2] if len(good) > 1 else []
    if not train or not test:
        return {"passed": False, "error": "insufficient valid sessions (need at least two session folders with records.jsonl)"}, None

    rssi_stats, dist_thr = fold_feature_and_label_stats(train, watch_by)
    tr_samp = _build_samples_for_sessions(train, watch_by, rssi_stats, dist_thr)
    te_samp = _build_samples_for_sessions(test, watch_by, rssi_stats, dist_thr)
    if len(tr_samp) < 3:
        return {"passed": False, "error": "too few train windows"}, None

    model = train_cnn(tr_samp, epochs=epochs)
    cnn_m = eval_cnn(model, te_samp)
    rssi_m = rssi_threshold_baseline(te_samp, tr_samp)
    maj_m = majority_direction_baseline(te_samp, tr_samp)
    lgb_m = maybe_lightgbm(tr_samp, te_samp)

    passed = cnn_m["accuracy_dist"] >= 0 and export_sanity(model)
    return {
        "passed": passed,
        "train_sessions": [s.session_id for s in train],
        "test_sessions": [s.session_id for s in test],
        "train_windows": len(tr_samp),
        "test_windows": len(te_samp),
        "cnn": cnn_m,
        "rssi_baseline": rssi_m,
        "majority_dir_baseline": maj_m,
        "lightgbm": lgb_m,
        "smoke_epochs": epochs,
        "beats_rssi_baseline_dist": cnn_m["accuracy_dist"] >= rssi_m["accuracy"],
        "distance_thresholds_m": [float(dist_thr[0]), float(dist_thr[1])],
        "rssi_zscore_mean_std": [float(rssi_stats[0]), float(rssi_stats[1])],
    }, model


def export_sanity(model: TinyZeroHeroCNN) -> bool:
    try:
        export_onnx(model, EXPORT_PATH)
        return True
    except Exception:
        return False


def run_full_evaluation(epochs: int = 30) -> list[dict[str, Any]]:
    sessions, _, watch_locs, _ = prepare_all()
    watch_by = {w.session_id: w for w in watch_locs}
    good = [s for s in sessions if len(s.records) >= max(100, int(s.metadata.get("record_count", 0) * 0.9))]
    results: list[dict[str, Any]] = []

    def run_fold(name: str, train_ids: set[str], test_ids: set[str]) -> None:
        tr = [s for s in good if s.session_id in train_ids]
        te = [s for s in good if s.session_id in test_ids]
        if not tr or not te:
            results.append({"fold": name, "skipped": True, "reason": "missing sessions"})
            return
        rssi_stats, dist_thr = fold_feature_and_label_stats(tr, watch_by)
        tr_samp = _build_samples_for_sessions(tr, watch_by, rssi_stats, dist_thr)
        te_samp = _build_samples_for_sessions(te, watch_by, rssi_stats, dist_thr)
        model = train_cnn(tr_samp, epochs=epochs)
        cnn_m = eval_cnn(model, te_samp)
        rssi_m = rssi_threshold_baseline(te_samp, tr_samp)
        maj_m = majority_direction_baseline(te_samp, tr_samp)
        results.append(
            {
                "fold": name,
                "train": [s.session_id for s in tr],
                "test": [s.session_id for s in te],
                "train_windows": len(tr_samp),
                "test_windows": len(te_samp),
                "distance_thresholds_m": [float(dist_thr[0]), float(dist_thr[1])],
                "cnn": cnn_m,
                "rssi_baseline": rssi_m,
                "majority_dir_baseline": maj_m,
                "lightgbm": maybe_lightgbm(tr_samp, te_samp),
            }
        )

    for held in good:
        run_fold(
            f"loso_{held.session_id}",
            {s.session_id for s in good if s.session_id != held.session_id},
            {held.session_id},
        )
    run_fold(
        "site2_holdout",
        {s.session_id for s in good if s.site == 1},
        {s.session_id for s in good if s.site == 2},
    )
    return results