from __future__ import annotations

import json
import os
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
DATA_ROOT = Path(os.environ.get("BLE_DF_DATA_DIR", PROJECT_ROOT / "data"))
TRANSCRIPT_ROOT = PROJECT_ROOT / "training" / "transcripts"
EXPORT_PATH = PROJECT_ROOT / "training" / "exports" / "model.onnx"
WWW_DIR = Path(os.environ.get("BLE_DF_WWW_DIR", PROJECT_ROOT / "www"))
SERVER_URL = os.environ.get("BLE_DF_SERVER_URL", "http://127.0.0.1:8080/ble-df-collector").rstrip("/")

# Filter scan rows to one advertiser. Empty keeps every scan that has RSSI.
WATCH_NAME_SUBSTR = os.environ.get("BLE_DF_WATCH_NAME", "")
WATCH_ID = os.environ.get("BLE_DF_WATCH_ID", "")

WINDOW_SEC = 4.0
STRIDE_SEC = 1.0
GRID_HZ = 1.0
GRID_HZ_FULL = 30.0
STRIDE_SEC_FULL = 1.0
TIME_STEPS_FULL = int(WINDOW_SEC * GRID_HZ_FULL)
CUE_GPS_WINDOW_MS = 3000
RSSI_STRONG_WINDOW_MS = 5000

DISTANCE_CLASSES = ("near", "medium", "far")
DIRECTION_CLASSES = ("ahead", "right", "behind", "left")

WAV_ALIGN_NOTE = (
    "WAV seconds map to record timestamp ms via t_ms = round(t_sec * 1000). "
    "No offset from metadata was applied (performance_time_origin is device-internal)."
)


def _load_sessions() -> list[dict]:
    cfg = PROJECT_ROOT / "training" / "sessions.json"
    if cfg.is_file():
        raw = json.loads(cfg.read_text(encoding="utf-8"))
        out = []
        for entry in raw:
            item = dict(entry)
            sid = item["session_id"]
            item["data_dir"] = DATA_ROOT / sid
            out.append(item)
        return out
    sessions: list[dict] = []
    if DATA_ROOT.is_dir():
        for path in sorted(DATA_ROOT.iterdir()):
            if path.is_dir() and (path / "records.jsonl").is_file():
                sessions.append(
                    {
                        "session_id": path.name,
                        "site": 1,
                        "data_dir": path,
                        "transcript_glob": "",
                    }
                )
    return sessions


SESSIONS = _load_sessions()
