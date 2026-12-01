"""BLE DF ZeroHero tiny 1D CNN — marimo notebook (headless-exportable)."""

import marimo

__generated_with__ = "0.26.0"
app = marimo.App(width="medium")


@app.cell
def _():
    import sys
    from pathlib import Path

    training_dir = Path(__file__).resolve().parent
    if str(training_dir) not in sys.path:
        sys.path.insert(0, str(training_dir))
    from zerohero_lib.config import WAV_ALIGN_NOTE, SESSIONS, PROJECT_ROOT
    from zerohero_lib.sessions import load_all_sessions
    from zerohero_lib.cues import cues_for_all_sessions
    from zerohero_lib.watch_loc import compute_watch_location
    from zerohero_lib.train_core import prepare_all, validate_sessions

    return (
        PROJECT_ROOT,
        SESSIONS,
        WAV_ALIGN_NOTE,
        cues_for_all_sessions,
        compute_watch_location,
        load_all_sessions,
        prepare_all,
        validate_sessions,
    )


@app.cell
def _(WAV_ALIGN_NOTE, load_all_sessions, validate_sessions):
    ok, issues = validate_sessions()
    sessions = load_all_sessions()
    drops = {s.session_id: s.dropped_rssi for s in sessions}
    summary = {
        "alignment": WAV_ALIGN_NOTE,
        "sessions_ok": ok,
        "validation": issues,
        "dropped_rssi": drops,
        "scan_counts": {s.session_id: len(s.scans) for s in sessions},
    }
    summary


@app.cell
def _(cues_for_all_sessions):
    cues = cues_for_all_sessions()
    cue_table = {
        sid: [
            {
                "phrase": c.phrase,
                "start_ms": c.start_ms,
                "end_ms": c.end_ms,
                "source": c.source,
                "confidence": c.confidence,
            }
            for c in clist
        ]
        for sid, clist in cues.items()
    }
    cue_table


@app.cell
def _(compute_watch_location, load_all_sessions, cues_for_all_sessions):
    watch_report = []
    for s in load_all_sessions():
        cues = cues_for_all_sessions().get(s.session_id, [])
        wl = compute_watch_location(s, cues)
        watch_report.append(
            {
                "session_id": s.session_id,
                "method": wl.method,
                "n_geo_points": wl.n_geo_points,
                "cue_phrases": wl.cue_phrases,
            }
        )
    watch_report


@app.cell
def _():
    from zerohero_lib.config import EXPORT_PATH
    from zerohero_lib.train_core import export_onnx, smoke_train_one_fold

    smoke, model = smoke_train_one_fold(epochs=2)
    onnx_meta = None
    if model is not None:
        onnx_meta = export_onnx(model, EXPORT_PATH)
    {"smoke": smoke, "onnx": onnx_meta}


if __name__ == "__main__":
    app.run()