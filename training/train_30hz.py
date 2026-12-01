#!/usr/bin/env python3
"""Short CPU retrain at the 30 Hz sensor/gyro rate. Deploy only if not clearly worse than the live model.

Does not write GPS coordinates. Does not modify raw data/. Does not edit the progress write-up.
"""
from __future__ import annotations

import json
import re
import shutil
import sys
import time
import urllib.request
from datetime import datetime
import os
from pathlib import Path
from zoneinfo import ZoneInfo

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torch.nn as nn
from torch.utils.data import DataLoader

TRAINING_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TRAINING_DIR))

from zerohero_lib.config import (
    DIRECTION_CLASSES,
    DISTANCE_CLASSES,
    GRID_HZ_FULL,
    PROJECT_ROOT,
    STRIDE_SEC_FULL,
    TIME_STEPS_FULL,
    WINDOW_SEC,
)
from zerohero_lib.labels import collect_label_timestamps, label_times_for_session
from zerohero_lib.model import TinyZeroHeroCNN, count_parameters
from zerohero_lib.train_core import (
    WindowDataset,
    _accuracy,
    _confusion,
    fold_feature_and_label_stats,
    prepare_all,
    validate_sessions,
)
from zerohero_lib.windows import build_windows_for_session

CT = ZoneInfo("UTC")
NOW = datetime.now(CT).strftime("%Y%m%d-%H%M")
WWW = PROJECT_ROOT / "www"
OLD_ONNX = WWW / "model.onnx"
OLD_META = WWW / "model_meta.json"
OUT_DIR = TRAINING_DIR / "exports"
EPOCHS = 15
DROP_HARD = 0.08
DROP_SOFT = 0.03
PUBLIC_BASE = os.environ.get("BLE_DF_SERVER_URL", "http://127.0.0.1:8080/ble-df-collector").rstrip("/")


def build_samples(sessions, watch_by, rssi_stats, dist_thr, grid_hz, stride_sec, use_yaw_heading):
    r_mean, r_std = rssi_stats
    t1, t2 = dist_thr
    all_samples = []
    for s in sessions:
        wl = watch_by[s.session_id]
        labels = label_times_for_session(s, wl, collect_label_timestamps(s), t1, t2)
        by_ts = {lab.timestamp_ms: lab for lab in labels}
        all_samples.extend(
            build_windows_for_session(
                s,
                by_ts,
                r_mean,
                r_std,
                grid_hz=grid_hz,
                stride_sec=stride_sec,
                use_yaw_heading=use_yaw_heading,
            )
        )
    return all_samples


def eval_onnx(model_path: Path, samples) -> dict:
    if not samples:
        return {"accuracy_dist": 0.0, "accuracy_dir": 0.0, "n": 0}
    sess = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
    xs = np.stack([s.x for s in samples]).astype(np.float32)
    out = sess.run(None, {"sensor_window": xs})
    names = [o.name for o in sess.get_outputs()]
    by = {n: out[i] for i, n in enumerate(names)}
    ld = by.get("logits_distance", out[0])
    lr = by.get("logits_direction", out[1])
    yp_d = ld.argmax(1).tolist()
    yp_r = lr.argmax(1).tolist()
    dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
    dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}
    yt_d = [dist_map[s.distance_band] for s in samples]
    yt_r = [dir_map[s.direction] for s in samples]
    return {
        "n": len(samples),
        "accuracy_dist": _accuracy(yt_d, yp_d),
        "accuracy_dir": _accuracy(yt_r, yp_r),
        "confusion_dist": _confusion(DISTANCE_CLASSES, yt_d, yp_d),
        "confusion_dir": _confusion(DIRECTION_CLASSES, yt_r, yp_r),
    }


def eval_torch(model, samples) -> dict:
    if not samples:
        return {"accuracy_dist": 0.0, "accuracy_dir": 0.0, "n": 0, "param_count": count_parameters(model)}
    model.eval()
    dl = DataLoader(WindowDataset(samples), batch_size=32)
    dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
    dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}
    yt_d, yp_d, yt_r, yp_r = [], [], [], []
    with torch.no_grad():
        for xb, yd, yr in dl:
            ld, lr = model(xb)
            yp_d.extend(ld.argmax(1).tolist())
            yp_r.extend(lr.argmax(1).tolist())
            yt_d.extend(yd.tolist())
            yt_r.extend(yr.tolist())
    return {
        "n": len(samples),
        "accuracy_dist": _accuracy(yt_d, yp_d),
        "accuracy_dir": _accuracy(yt_r, yp_r),
        "confusion_dist": _confusion(DISTANCE_CLASSES, yt_d, yp_d),
        "confusion_dir": _confusion(DIRECTION_CLASSES, yt_r, yp_r),
        "param_count": count_parameters(model),
    }


def train_full(samples, epochs: int, time_steps: int) -> TinyZeroHeroCNN:
    ds = WindowDataset(samples)
    dl = DataLoader(ds, batch_size=min(32, len(ds)), shuffle=True)
    model = TinyZeroHeroCNN(time_steps=time_steps, temporal_pool=True)
    opt = torch.optim.Adam(model.parameters(), lr=1e-3)
    crit = nn.CrossEntropyLoss()
    model.train()
    for epoch in range(1, epochs + 1):
        t0 = time.time()
        total = 0.0
        nbat = 0
        for xb, yd, yr in dl:
            opt.zero_grad()
            ld, lr_out = model(xb)
            loss = crit(ld, yd) + crit(lr_out, yr)
            loss.backward()
            opt.step()
            total += float(loss.item())
            nbat += 1
        dt = time.time() - t0
        print(f"epoch {epoch}/{epochs} loss={total / max(nbat, 1):.4f} sec={dt:.1f}", flush=True)
    return model


def export_onnx_full(model: TinyZeroHeroCNN, path: Path, time_steps: int, grid_hz: float) -> dict:
    path.parent.mkdir(parents=True, exist_ok=True)
    model.eval()
    dummy = torch.randn(1, 9, time_steps)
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
        "input_shape": [1, 9, int(time_steps)],
        "outputs": ["logits_distance", "logits_direction"],
        "max_abs_diff_pt_vs_ort": round(max_diff, 8),
        "channels": "rssi_norm, mask, heading_rel, accel_xyz, gyro_xyz",
        "time_steps": int(time_steps),
        "window_sec": float(WINDOW_SEC),
        "grid_hz": float(grid_hz),
    }


def slim(res: dict) -> dict:
    out = {
        "n": res.get("n"),
        "accuracy_dist": None if res.get("accuracy_dist") is None else round(float(res["accuracy_dist"]), 3),
        "accuracy_dir": None if res.get("accuracy_dir") is None else round(float(res["accuracy_dir"]), 3),
        "confusion_dist": res.get("confusion_dist"),
        "confusion_dir": res.get("confusion_dir"),
    }
    if res.get("param_count") is not None:
        out["param_count"] = int(res["param_count"])
    return out


def clearly_worse(old: dict, new: dict) -> tuple[bool, str]:
    od, nd = old["accuracy_dist"], new["accuracy_dist"]
    or_, nr = old["accuracy_dir"], new["accuracy_dir"]
    if nd < od - DROP_HARD:
        return True, f"distance {nd:.3f} vs old {od:.3f} (drop > {DROP_HARD})"
    if nr < or_ - DROP_HARD:
        return True, f"direction {nr:.3f} vs old {or_:.3f} (drop > {DROP_HARD})"
    if nd < od - DROP_SOFT and nr < or_ - DROP_SOFT:
        return True, f"both dropped by more than {DROP_SOFT} (dist {nd:.3f}/{od:.3f}, dir {nr:.3f}/{or_:.3f})"
    return False, f"not clearly worse (dist {nd:.3f} vs {od:.3f}, dir {nr:.3f} vs {or_:.3f})"


def write_live_meta(rssi_mean: float, rssi_std: float, param_count: int, note: str, dest: Path) -> None:
    meta = {
        "window_sec": float(WINDOW_SEC),
        "grid_hz": float(GRID_HZ_FULL),
        "time_steps": int(TIME_STEPS_FULL),
        "input_name": "sensor_window",
        "input_shape": [1, 9, int(TIME_STEPS_FULL)],
        "outputs": ["logits_distance", "logits_direction"],
        "channels": [
            "rssi_norm",
            "mask",
            "heading_rel",
            "accel_x",
            "accel_y",
            "accel_z",
            "gyro_x",
            "gyro_y",
            "gyro_z",
        ],
        "distance_classes": list(DISTANCE_CLASSES),
        "direction_classes": list(DIRECTION_CLASSES),
        "direction_deg": [0, 90, 180, -90],
        "rssi_mean": round(float(rssi_mean), 6),
        "rssi_std": round(float(rssi_std), 6),
        "param_count": int(param_count),
        "train": note,
        "notes": "Live predictor. 30 Hz sensor grid. No GPS in this file.",
    }
    dest.write_text(json.dumps(meta, indent=2) + "\n")


def patch_predictor_30hz(text: str, ver: str) -> str:
    text = re.sub(
        r"const WINDOW_SEC = 4;\n  const STEP_MS = 1000;",
        "const WINDOW_SEC = 4;\n  const STEP_MS = 1000 / 30;\n  const TIME_STEPS = 120;",
        text,
        count=1,
    )
    text = text.replace("for (let i = 0; i < 4; i++)", "for (let i = 0; i < TIME_STEPS; i++)")
    text = text.replace("let headingRel = [0, 0, 0, 0];", "let headingRel = Array(TIME_STEPS).fill(0);")
    text = text.replace("const x = new Float32Array(9 * 4);", "const x = new Float32Array(9 * TIME_STEPS);")
    text = text.replace("for (let t = 0; t < 4; t++)", "for (let t = 0; t < TIME_STEPS; t++)")
    text = text.replace("x[0 * 4 + t]", "x[0 * TIME_STEPS + t]")
    text = text.replace("x[1 * 4 + t]", "x[1 * TIME_STEPS + t]")
    text = text.replace("x[2 * 4 + t]", "x[2 * TIME_STEPS + t]")
    text = text.replace("x[3 * 4 + t]", "x[3 * TIME_STEPS + t]")
    text = text.replace("x[4 * 4 + t]", "x[4 * TIME_STEPS + t]")
    text = text.replace("x[5 * 4 + t]", "x[5 * TIME_STEPS + t]")
    text = text.replace("x[6 * 4 + t]", "x[6 * TIME_STEPS + t]")
    text = text.replace("x[7 * 4 + t]", "x[7 * TIME_STEPS + t]")
    text = text.replace("x[8 * 4 + t]", "x[8 * TIME_STEPS + t]")
    text = text.replace('new ort.Tensor("float32", x, [1, 9, 4])', "new ort.Tensor(\"float32\", x, [1, 9, TIME_STEPS])")
    text = re.sub(r'const META_URL = "model_meta\.json[^"]*";', f'const META_URL = "model_meta.json?v={ver}";', text)
    text = re.sub(r'const MODEL_URL = "model\.onnx[^"]*";', f'const MODEL_URL = "model.onnx?v={ver}";', text)
    return text


def http_check(ver: str) -> dict:
    results = {}
    for path in (
        "/",
        "/index.html",
        f"/predictor.js?v={ver}",
        f"/model.onnx?v={ver}",
        f"/model_meta.json?v={ver}",
    ):
        url = PUBLIC_BASE + path
        try:
            req = urllib.request.Request(url, method="GET")
            with urllib.request.urlopen(req, timeout=15) as resp:
                results[path] = {"status": int(resp.status), "bytes": len(resp.read())}
        except Exception as e:
            results[path] = {"status": 0, "error": type(e).__name__}
    return results


def hide_home(path: Path | str) -> str:
    return str(path).replace(str(Path.home()), "~")


def main() -> int:
    ok, issues = validate_sessions()
    print("validation_ok", ok, "issues", issues, flush=True)
    sessions, cue_map, watch_locs, watch_meta = prepare_all()
    safe_watch = {
        sid: {k: v for k, v in meta.items() if k not in ("lat", "lon")}
        for sid, meta in watch_meta.items()
    }
    print("sessions", [s.session_id for s in sessions], flush=True)
    print("scans", {s.session_id: len(s.scans) for s in sessions}, flush=True)

    watch_by = {w.session_id: w for w in watch_locs}
    site1 = [s for s in sessions if s.site == 1]
    site2 = [s for s in sessions if s.site == 2]
    site3 = [s for s in sessions if s.site == 3]
    if len(site1) < 2 or len(site2) != 1 or len(site3) < 2:
        print("unexpected session counts", {"site1": len(site1), "site2": len(site2), "site3": len(site3)})
        return 1

    rssi_old, dist_thr_old = fold_feature_and_label_stats(site1, watch_by)
    site2_for_old = build_samples(site2, watch_by, rssi_old, dist_thr_old, 1.0, 1.0, False)
    old_on_site2 = eval_onnx(OLD_ONNX, site2_for_old)
    print("OLD 1Hz on site-2", slim(old_on_site2), flush=True)

    train_s = site1 + site3
    rssi_new, dist_thr_new = fold_feature_and_label_stats(train_s, watch_by)
    train_samp = build_samples(train_s, watch_by, rssi_new, dist_thr_new, GRID_HZ_FULL, STRIDE_SEC_FULL, True)
    site2_for_new = build_samples(site2, watch_by, rssi_new, dist_thr_old, GRID_HZ_FULL, STRIDE_SEC_FULL, True)
    shapes = {tuple(s.x.shape) for s in train_samp + site2_for_new}
    print(
        "train_windows",
        len(train_samp),
        "site2_windows",
        len(site2_for_new),
        "shapes",
        sorted(shapes),
        "time_steps",
        TIME_STEPS_FULL,
        "grid_hz",
        GRID_HZ_FULL,
        "rssi_new",
        [round(rssi_new[0], 3), round(rssi_new[1], 3)],
        "epochs",
        EPOCHS,
        flush=True,
    )
    if shapes != {(9, int(TIME_STEPS_FULL))}:
        print("ERROR unexpected window shapes", shapes)
        return 1

    model = train_full(train_samp, epochs=EPOCHS, time_steps=int(TIME_STEPS_FULL))
    train_eval = eval_torch(model, train_samp)
    new_on_site2 = eval_torch(model, site2_for_new)
    print("NEW 30Hz train", slim(train_eval), flush=True)
    print("NEW 30Hz on site-2", slim(new_on_site2), flush=True)

    worse, reason = clearly_worse(old_on_site2, new_on_site2)
    print("decision_worse", worse, reason, flush=True)

    bak_dir = TRAINING_DIR / "backups" / f"retrain-30hz-{NOW}"
    bak_dir.mkdir(parents=True, exist_ok=True)
    export_dir = TRAINING_DIR / "exports"
    new_onnx = export_dir / f"model-30hz-{NOW}.onnx"
    meta_tmp = export_dir / f"model_meta-30hz-{NOW}.json"
    export_info = export_onnx_full(model, new_onnx, int(TIME_STEPS_FULL), GRID_HZ_FULL)
    write_live_meta(
        rssi_new[0],
        rssi_new[1],
        count_parameters(model),
        f"site-1 + evening walks (5:37, 5:41, 6:26, 6:40); 30 Hz sensor grid, 1 s stride; CPU {EPOCHS} epochs; {NOW} CT",
        meta_tmp,
    )

    report = {
        "when_ct": datetime.now(CT).strftime("%Y-%m-%d %I:%M:%S %p CT"),
        "epochs": EPOCHS,
        "grid_hz": float(GRID_HZ_FULL),
        "stride_sec": float(STRIDE_SEC_FULL),
        "time_steps": int(TIME_STEPS_FULL),
        "temporal_pool": True,
        "train_sessions": [s.session_id for s in train_s],
        "holdout_sessions": [s.session_id for s in site2],
        "train_windows": len(train_samp),
        "watch_meta": safe_watch,
        "old_on_site2_1hz": slim(old_on_site2),
        "new_on_site2_30hz": slim(new_on_site2),
        "new_train_30hz": slim(train_eval),
        "rssi_old": [round(float(rssi_old[0]), 6), round(float(rssi_old[1]), 6)],
        "rssi_new": [round(float(rssi_new[0]), 6), round(float(rssi_new[1]), 6)],
        "dist_thresholds_site1_m_rounded": [round(float(dist_thr_old[0]), 2), round(float(dist_thr_old[1]), 2)],
        "worse": worse,
        "reason": reason,
        "export": {k: v for k, v in export_info.items() if k != "path"} | {"path": hide_home(export_info["path"])},
        "deployed": False,
        "stride_note": "Every gyro sample is used inside each 4 s window at 30 Hz. Window ends stay at 1 s so a short CPU train stays tractable.",
    }

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    report_path = OUT_DIR / "train_30hz_report.json"

    if worse:
        report_path.write_text(json.dumps(report, indent=2, default=str) + "\n")
        print("DEPLOY=NO", flush=True)
        print(json.dumps(report, indent=2, default=str), flush=True)
        return 0

    for src in (OLD_ONNX, OLD_META, WWW / "predictor.js", WWW / "index.html"):
        shutil.copy2(src, bak_dir / src.name)
    shutil.copy2(new_onnx, OLD_ONNX)
    shutil.copy2(meta_tmp, OLD_META)
    shutil.copy2(new_onnx, export_dir / "model.onnx")
    shutil.copy2(meta_tmp, export_dir / "model_meta.json")

    ver = datetime.now(CT).strftime("%Y%m%d-%H%M")
    pred = (WWW / "predictor.js").read_text()
    pred2 = patch_predictor_30hz(pred, ver)
    if "TIME_STEPS = 120" not in pred2 or f"model.onnx?v={ver}" not in pred2:
        print("ERROR: predictor.js 30 Hz patch did not apply as expected; leaving backups and not overwriting predictor", flush=True)
        report["deployed"] = False
        report["reason"] = report["reason"] + " (predictor patch failed; model files not left live without a matching predictor)"
        # restore model/meta if predictor cannot be updated
        shutil.copy2(bak_dir / "model.onnx", OLD_ONNX)
        shutil.copy2(bak_dir / "model_meta.json", OLD_META)
        report_path.write_text(json.dumps(report, indent=2, default=str) + "\n")
        print("DEPLOY=NO", flush=True)
        print(json.dumps(report, indent=2, default=str), flush=True)
        return 1
    (WWW / "predictor.js").write_text(pred2)

    idx = (WWW / "index.html").read_text()
    idx2, nsub = re.subn(r"predictor\.js\?v=[0-9\-]+", f"predictor.js?v={ver}", idx, count=1)
    if nsub:
        (WWW / "index.html").write_text(idx2)
    else:
        print("WARNING: index.html predictor.js version tag not updated", flush=True)

    report["deployed"] = True
    report["deploy_version"] = ver
    report["backup_dir"] = hide_home(bak_dir)
    report["http"] = http_check(ver)
    report_path.write_text(json.dumps(report, indent=2, default=str) + "\n")
    print("DEPLOY=YES", flush=True)
    print("deploy_version", ver, flush=True)
    print("http", report["http"], flush=True)
    print(json.dumps(report, indent=2, default=str), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
