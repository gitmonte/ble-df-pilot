#!/usr/bin/env python3
"""Headless ZeroHero CNN training runner."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

TRAINING_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TRAINING_DIR))

from zerohero_lib.config import EXPORT_PATH
from zerohero_lib.model import count_parameters
from zerohero_lib.train_core import (
    export_onnx,
    run_full_evaluation,
    smoke_train_one_fold,
    train_cnn,
    validate_sessions,
    prepare_all,
    _build_samples_for_sessions,
)
from zerohero_lib.sessions import load_all_sessions


def usable_sessions():
    return [
        s
        for s in load_all_sessions()
        if len(s.records) >= max(100, int(s.metadata.get("record_count", 0) * 0.9))
    ]


def main() -> int:
    ap = argparse.ArgumentParser(description="Train BLE DF ZeroHero 1D CNN on CPU")
    ap.add_argument("--smoke", action="store_true", help="1–2 epoch smoke on site-2 holdout fold")
    ap.add_argument("--full", action="store_true", help="Full LOSO + site-2 holdout")
    ap.add_argument("--epochs", type=int, default=30)
    args = ap.parse_args()

    if not args.smoke and not args.full:
        ap.error("specify --smoke or --full")

    ok, issues = validate_sessions()
    if issues:
        print("Validation:", json.dumps(issues, indent=2))

    if args.smoke:
        result, model = smoke_train_one_fold(epochs=2)
        if model is None:
            print(json.dumps({"smoke_passed": False, "result": result}, indent=2))
            return 1
        meta = export_onnx(model, EXPORT_PATH)
        meta["smoke"] = True
        meta["param_count"] = count_parameters(model)
        out = {"smoke_passed": result.get("passed", False), "fold": result, "export": meta}
        print(json.dumps(out, indent=2))
        (TRAINING_DIR / "smoke_result.json").write_text(json.dumps(out, indent=2))
        return 0 if result.get("passed") else 1

    if not ok:
        print("Full training blocked until all sessions validate (see RESULTS.md).", file=sys.stderr)
        return 1

    results = run_full_evaluation(epochs=args.epochs)
    _, _, watch_locs, _ = prepare_all()
    watch_by = {w.session_id: w for w in watch_locs}
    from zerohero_lib.train_core import fold_feature_and_label_stats

    train_s = [s for s in usable_sessions() if s.site == 1]
    rssi_stats, dist_thr = fold_feature_and_label_stats(train_s, watch_by)
    tr_samp = _build_samples_for_sessions(train_s, watch_by, rssi_stats, dist_thr)
    model = train_cnn(tr_samp, epochs=args.epochs)
    meta = export_onnx(model, EXPORT_PATH)
    meta["smoke"] = False
    meta["param_count"] = count_parameters(model)
    out = {"folds": results, "export": meta}
    (TRAINING_DIR / "full_train_report.json").write_text(json.dumps(out, indent=2))
    print(json.dumps(out, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())