#!/usr/bin/env python3
"""Fine-tune the live direction head on label + feedback records.

This is the flywheel path that produced the live on-page model. It holds
out the newest labeled/feedback session as a gate. It deploys only if
that holdout direction beats both the current live model and the majority
baseline. Epochs are chosen on that same holdout, so the holdout score is
selection-biased. --dry-run never deploys.

Does not write GPS coordinates. Does not modify data/.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, WeightedRandomSampler

TRAINING_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TRAINING_DIR))

from flywheel_io import (  # noqa: E402
    LIVE_META,
    LIVE_ONNX,
    WWW,
    WindowSample,
    eval_torch,
    export_onnx_full,
    hide_home,
    load_live_cnn,
    majority_dir,
    mirror_sample,
    slim,
)
from zerohero_lib.config import DATA_ROOT, GRID_HZ_FULL, PROJECT_ROOT, STRIDE_SEC_FULL  # noqa: E402
from zerohero_lib.labels import TimeLabel  # noqa: E402
from zerohero_lib.session_labels import (  # noqa: E402
    LABEL_SOURCES,
    load_feedback_points,
    load_label_intervals,
)
from zerohero_lib.sessions import load_session  # noqa: E402
from zerohero_lib.train_core import WindowDataset  # noqa: E402
from zerohero_lib.windows import build_windows_for_session  # noqa: E402

WRONG_WEIGHT = 2.0
EPOCHS = 15
LR = 5e-4
MAX_FEEDBACK_GAP_MS = 1500
OUT_DIR = TRAINING_DIR / "exports"


def now_utc() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")


def stamp() -> str:
    return datetime.now(timezone.utc).strftime("%Y%m%d-%H%M")


def list_usable_sessions() -> list[str]:
    """Session folders under data/ that have label or feedback records, oldest first."""
    data = DATA_ROOT
    found = []
    if not data.is_dir():
        return found
    for d in sorted(data.iterdir(), key=lambda p: p.stat().st_mtime):
        rec = d / "records.jsonl"
        if not d.is_dir() or not rec.exists():
            continue
        has = False
        with rec.open() as f:
            for line in f:
                typ = None
                try:
                    typ = json.loads(line).get("type")
                except json.JSONDecodeError:
                    continue
                if typ in ("label", "feedback"):
                    has = True
                    break
        if has:
            found.append(d.name)
    return found


def build_raw_windows(sid: str, rssi_mean: float, rssi_std: float) -> list[WindowSample]:
    data_dir = DATA_ROOT / sid
    session = load_session({"session_id": sid, "site": 4, "data_dir": data_dir, "transcript_glob": ""})
    if not session.scans:
        return []
    t0 = int(session.scans[0]["timestamp"])
    t1 = int(session.scans[-1]["timestamp"])
    dummy = {ts: TimeLabel(ts, 0.0, "medium", "ahead", None) for ts in range(t0, t1 + 1, 1000)}
    return build_windows_for_session(
        session,
        dummy,
        rssi_mean,
        rssi_std,
        grid_hz=GRID_HZ_FULL,
        stride_sec=STRIDE_SEC_FULL,
        use_yaw_heading=True,
    )


def attach_labels_and_feedback(
    sid: str, raw: list[WindowSample], wrong_weight: float
) -> tuple[list[WindowSample], list[float], dict]:
    rec_path = DATA_ROOT / sid / "records.jsonl"
    t1 = raw[-1].end_timestamp_ms if raw else None
    intervals = load_label_intervals(rec_path, session_end_ms=t1)
    points = load_feedback_points(rec_path, wrong_weight=wrong_weight)

    def label_at(ts: int) -> tuple[str | None, str | None]:
        for iv in intervals:
            end = iv.end_ms
            if iv.start_ms <= ts and (end is None or ts < end):
                src = iv.source if iv.source in LABEL_SOURCES or iv.source else "tap"
                return iv.direction, src
        return None, None

    samples: list[WindowSample] = []
    weights: list[float] = []
    from_label = 0
    from_fb = 0
    overwritten = 0
    fb_wrong = 0
    by_src: Counter = Counter()

    indexed = {s.end_timestamp_ms: s for s in raw}
    ends = sorted(indexed)

    def nearest_window(ts: int) -> WindowSample | None:
        if not ends:
            return None
        best = min(ends, key=lambda t: abs(t - ts))
        if abs(best - ts) > MAX_FEEDBACK_GAP_MS:
            return None
        return indexed[best]

    used_ends: dict[int, int] = {}
    for s in raw:
        d, src = label_at(s.end_timestamp_ms)
        if not d:
            continue
        samples.append(
            WindowSample(s.session_id, s.site, s.end_timestamp_ms, s.x, s.distance_band, d, s.mean_rssi)
        )
        weights.append(1.0)
        used_ends[s.end_timestamp_ms] = len(samples) - 1
        from_label += 1
        by_src[src or "label"] += 1

    for pt in points:
        win = nearest_window(pt.prediction_ts)
        if win is None:
            continue
        new_s = WindowSample(
            win.session_id, win.site, win.end_timestamp_ms, win.x, win.distance_band, pt.direction, win.mean_rssi
        )
        w = float(pt.weight)
        if pt.verdict == "wrong":
            fb_wrong += 1
        idx = used_ends.get(win.end_timestamp_ms)
        if idx is not None:
            samples[idx] = new_s
            weights[idx] = max(weights[idx], w)
            overwritten += 1
        else:
            samples.append(new_s)
            weights.append(w)
            used_ends[win.end_timestamp_ms] = len(samples) - 1
        from_fb += 1
        by_src["feedback_" + pt.verdict] += 1

    info = {
        "session_id": sid,
        "raw_windows": len(raw),
        "labeled_windows": from_label,
        "feedback_windows": from_fb,
        "feedback_wrong_windows": fb_wrong,
        "overwritten_by_feedback": overwritten,
        "final_windows": len(samples),
        "counts": dict(Counter(s.direction for s in samples)),
        "by_source": {str(k): int(v) for k, v in by_src.items()},
        "mean_weight": None if not weights else round(sum(weights) / len(weights), 3),
    }
    return samples, weights, info


def finetune_dir(train, train_weights, test, epochs: int, pick_on_test: bool, init_path: Path):
    model = load_live_cnn(init_path)
    for p in model.parameters():
        p.requires_grad = False
    for p in model.dir_head.parameters():
        p.requires_grad = True
    ft = []
    ft_w = []
    for s, w in zip(train, train_weights):
        ft.append(s)
        ft_w.append(w)
        mir = mirror_sample(s)
        ft.append(mir)
        ft_w.append(w)
    class_counts = Counter(s.direction for s in ft)
    sample_w = [ft_w[i] / max(class_counts[s.direction], 1) for i, s in enumerate(ft)]
    dl = DataLoader(
        WindowDataset(ft),
        batch_size=min(16, len(ft)),
        sampler=WeightedRandomSampler(sample_w, num_samples=max(len(ft) * 2, 64), replacement=True),
    )
    opt = torch.optim.Adam(model.dir_head.parameters(), lr=LR)
    crit = nn.CrossEntropyLoss()
    history = []
    best_key = None
    best_state = None
    best_ev = None
    best_epoch = 0
    last_state = None
    for epoch in range(1, epochs + 1):
        model.train()
        model.backbone.eval()
        t0e = time.time()
        total = nbat = 0
        for xb, yd, yr in dl:
            opt.zero_grad()
            _, lr_out = model(xb)
            loss = crit(lr_out, yr)
            loss.backward()
            opt.step()
            total += float(loss.item())
            nbat += 1
        ev = eval_torch(model, test) if test else eval_torch(model, train)
        rec = {
            "epoch": epoch,
            "loss": round(total / max(nbat, 1), 4),
            "test_dir": round(float(ev["accuracy_dir"]), 3),
            "n_classes": ev["n_classes_predicted"],
            "sec": round(time.time() - t0e, 2),
        }
        history.append(rec)
        print(rec, flush=True)
        last_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}
        if pick_on_test:
            key = (ev["n_classes_predicted"] >= 2, float(ev["accuracy_dir"]))
            if best_key is None or key > best_key:
                best_key = key
                best_state = last_state
                best_ev = ev
                best_epoch = epoch
    if pick_on_test and best_state is not None:
        model.load_state_dict(best_state)
        ev = best_ev
        epoch_used = best_epoch
    else:
        model.load_state_dict(last_state)
        ev = eval_torch(model, test) if test else eval_torch(model, train)
        epoch_used = epochs
    return model, ev, history, epoch_used, len(ft), dict(class_counts)


def server_base() -> str:
    return os.environ.get("BLE_DF_SERVER_URL", "http://127.0.0.1:8080/ble-df-collector").rstrip("/")


def deploy_model(model, meta: dict, ver: str, note: str, verify_http: bool) -> dict:
    import re
    import shutil
    import urllib.request

    export_dir = TRAINING_DIR / "exports"
    onnx_path = export_dir / f"model-flywheel-{ver}.onnx"
    export_info = export_onnx_full(model, onnx_path)
    meta_out = dict(meta)
    meta_out["train"] = note
    meta_out["notes"] = "Live predictor. 30 Hz sensor grid. Label + feedback direction GT. No GPS in this file."
    meta_path = export_dir / f"model_meta-flywheel-{ver}.json"
    meta_path.write_text(json.dumps(meta_out, indent=2) + "\n")
    bak = {}
    for name in ("model.onnx", "model_meta.json", "predictor.js", "index.html"):
        src = WWW / name
        if not src.exists():
            continue
        dest = WWW / f"{name}.bak-{ver}"
        shutil.copy2(src, dest)
        bak[name] = hide_home(dest)
    shutil.copy2(onnx_path, WWW / "model.onnx")
    shutil.copy2(meta_path, WWW / "model_meta.json")
    pred_path = WWW / "predictor.js"
    if pred_path.exists():
        pred = pred_path.read_text()
        pred2, n = re.subn(r"(model_meta\.json|model\.onnx)\?v=[0-9-]+", lambda m: m.group(1) + f"?v={ver}", pred)
        if n >= 2:
            pred_path.write_text(pred2)
    html_path = WWW / "index.html"
    if html_path.exists():
        html = html_path.read_text()
        html2, n2 = re.subn(r"predictor\.js\?v=[0-9-]+", f"predictor.js?v={ver}", html)
        if n2:
            html_path.write_text(html2)
    http = []
    if verify_http:
        base = server_base()
        urls = [
            base + "/",
            f"{base}/predictor.js?v={ver}",
            f"{base}/model_meta.json?v={ver}",
            f"{base}/model.onnx?v={ver}",
        ]
        for url in urls:
            try:
                with urllib.request.urlopen(url, timeout=8) as r:
                    http.append({"url": url, "status": r.status, "bytes": len(r.read())})
            except Exception as e:
                http.append({"url": url, "status": None, "error": str(e)})
        if not all(row.get("status") == 200 for row in http):
            for name in bak:
                shutil.copy2(WWW / f"{name}.bak-{ver}", WWW / name)
            raise RuntimeError("HTTP check failed; rolled back www/ copies")
    return {"export": export_info, "backups": bak, "http": http, "version": ver}


def main() -> int:
    parser = argparse.ArgumentParser(description="Label + feedback flywheel retrain")
    parser.add_argument("--dry-run", action="store_true", help="Run the holdout gate and write a report; never deploy")
    parser.add_argument("--wrong-weight", type=float, default=WRONG_WEIGHT, help="Weight for wrong-verdict feedback windows")
    parser.add_argument("--epochs", type=int, default=EPOCHS)
    parser.add_argument(
        "--verify-http",
        action="store_true",
        help="After copying into www/, fetch BLE_DF_SERVER_URL and roll back on failure",
    )
    args = parser.parse_args()
    wrong_weight = float(args.wrong_weight)

    if not LIVE_META.is_file() or not LIVE_ONNX.is_file():
        raise SystemExit(
            "flywheel_retrain.py fine-tunes an existing live model in www/model.onnx "
            "and www/model_meta.json. Export or copy a starting model there first."
        )
    meta = json.loads(LIVE_META.read_text())
    rssi_mean, rssi_std = float(meta["rssi_mean"]), float(meta["rssi_std"])
    sessions = list_usable_sessions()
    if len(sessions) < 2:
        raise SystemExit(f"need at least 2 label/feedback sessions, found {sessions}")
    hold_sid = sessions[-1]
    train_sids = sessions[:-1]
    print("SESSIONS", sessions, "HOLDOUT", hold_sid, "DRY" if args.dry_run else "LIVE", flush=True)

    by_sid: dict[str, tuple[list, list, dict]] = {}
    per = []
    for sid in sessions:
        raw = build_raw_windows(sid, rssi_mean, rssi_std)
        samples, weights, info = attach_labels_and_feedback(sid, raw, wrong_weight)
        by_sid[sid] = (samples, weights, info)
        per.append(info)
        print("SESSION", info, flush=True)

    train, train_w = [], []
    for sid in train_sids:
        s, w, _ = by_sid[sid]
        train.extend(s)
        train_w.extend(w)
    test, _, _ = by_sid[hold_sid]
    if not train or not test:
        raise SystemExit(f"empty train ({len(train)}) or holdout ({len(test)})")

    live = load_live_cnn(LIVE_ONNX)
    live_ev = eval_torch(live, test)
    maj = majority_dir(test)
    print("LIVE holdout", slim(live_ev), "majority", round(maj, 3), flush=True)

    model, ev, history, best_epoch, n_ft, ft_counts = finetune_dir(
        train, train_w, test, args.epochs, pick_on_test=True, init_path=LIVE_ONNX
    )
    hold_dir = float(ev["accuracy_dir"])
    live_dir = float(live_ev["accuracy_dir"])
    ncls = int(ev["n_classes_predicted"])
    collapsed = ncls < 2
    beats_live = hold_dir > live_dir
    beats_maj = hold_dir > maj
    gate_pass = bool(beats_live and beats_maj and not collapsed)
    reason = (
        f"holdout dir {hold_dir:.3f} vs live {live_dir:.3f}, majority {maj:.3f}, "
        f"classes {ncls}, wrong_weight {wrong_weight:g}"
    )
    print("GATE", "PASS" if gate_pass else "FAIL", reason, flush=True)
    print("HELDOUT_DIR", hold_dir, flush=True)

    deployed = False
    deploy_info = None
    ver = stamp()
    if gate_pass and not args.dry_run:
        # Deploy the model trained WITHOUT the held-out session. Do not refit
        # on all data, so the holdout score is not an in-sample fit. Epochs
        # were still chosen on this holdout, so the number is selection-biased.
        note = (
            f"dir-head on labels + feedback from {len(train_sids)} sessions, "
            f"held out the newest session entirely; wrong-verdict weight {wrong_weight:g}; "
            f"L/R mirror + class balance; {best_epoch} epochs picked on that holdout; "
            f"deployed the holdout-trained model (not refit on all data); "
            f"holdout dir {hold_dir:.3f} vs live {live_dir:.3f}; {ver} UTC"
        )
        deploy_info = deploy_model(model, meta, ver, note, verify_http=args.verify_http)
        deployed = True
        print("DEPLOYED holdout-trained model", ver, flush=True)
    elif args.dry_run:
        print("DRY_RUN no deploy", "gate would be", "PASS" if gate_pass else "FAIL", flush=True)
    else:
        print("NO_DEPLOY gate failed", flush=True)

    report = {
        "when_utc": now_utc(),
        "dry_run": bool(args.dry_run),
        "wrong_weight": wrong_weight,
        "sessions_oldest_to_newest": sessions,
        "holdout_session": hold_sid,
        "holdout_epochs_picked_on_holdout": True,
        "train_sessions": train_sids,
        "per_session": per,
        "train_n": len(train),
        "train_counts": dict(Counter(s.direction for s in train)),
        "train_n_with_mirrors": n_ft,
        "train_counts_with_mirrors": ft_counts,
        "holdout_n": len(test),
        "holdout_counts": dict(Counter(s.direction for s in test)),
        "majority": round(maj, 3),
        "live_on_holdout": slim(live_ev),
        "new_on_holdout": slim(ev),
        "held_out_direction": round(hold_dir, 3),
        "best_epoch": best_epoch,
        "history": history,
        "gate_pass": gate_pass,
        "reason": reason,
        "deployed": deployed,
        "version": ver if deployed else None,
        "final_refit_on_all_data": False,
        "deployed_is_holdout_trained_model": bool(deployed),
        "held_out_note": (
            "The deployed model, if any, was trained without the holdout session. "
            "held_out_direction is that model's score on the held-out session, "
            "but the epoch was chosen on the same holdout."
        ),
        "deploy": deploy_info,
        "distance_training": "frozen dist head and backbone",
    }
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    name = "flywheel_retrain_dry_run_report.json" if args.dry_run else "flywheel_retrain_report.json"
    dest = OUT_DIR / name
    dest.write_text(json.dumps(report, indent=2) + "\n")
    print("REPORT", hide_home(dest), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
