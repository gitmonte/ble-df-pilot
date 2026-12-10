from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
DATA_ROOT = PROJECT_ROOT / "data"
TRANSCRIPT_ROOT = PROJECT_ROOT / "training" / "transcripts"
EXPORT_PATH = PROJECT_ROOT / "training" / "exports" / "model.onnx"

WATCH_NAME_SUBSTR = "COROS VERTIX"
WATCH_ID = "coTgzMOrjQCO5zO0VWs6Gw=="

# site_id is 1 or 2 (leave-one-session-out + site-2 holdout)
SESSIONS = [
    {
        "session_id": "s-20261130-042653-56qpdax7",
        "site": 1,
        "data_dir": DATA_ROOT / "s-20261130-042653-56qpdax7",
        "transcript_glob": "3661a682*",
    },
    {
        "session_id": "s-20261130-043839-phc6bonb",
        "site": 1,
        "data_dir": DATA_ROOT / "s-20261130-043839-phc6bonb",
        "transcript_glob": "0e97b08a*",
    },
    {
        "session_id": "s-20261130-050840-lancuafs",
        "site": 2,
        "data_dir": DATA_ROOT / "s-20261130-050840-lancuafs",
        "transcript_glob": "5f8681e493*",
    },
    {
        "session_id": "s-20261130-233710-uy1i18hd",
        "site": 3,
        "data_dir": DATA_ROOT / "s-20261130-233710-uy1i18hd",
        "transcript_glob": "parakeet-s-20261130-233710-uy1i18hd*",
    },
    {
        "session_id": "s-20261130-234135-qfha17vs",
        "site": 3,
        "data_dir": DATA_ROOT / "s-20261130-234135-qfha17vs",
        "transcript_glob": "parakeet-s-20261130-234135-qfha17vs*",
    },
    {
        "session_id": "s-20261201-002632-c783x4gv",
        "site": 3,
        "data_dir": DATA_ROOT / "s-20261201-002632-c783x4gv",
        "transcript_glob": "parakeet-s-20261201-002632-c783x4gv*",
    },
    {
        "session_id": "s-20261201-004003-1xb79y5q",
        "site": 3,
        "data_dir": DATA_ROOT / "s-20261201-004003-1xb79y5q",
        "transcript_glob": "parakeet-s-20261201-004003-1xb79y5q*",
    },
]

WINDOW_SEC = 4.0
STRIDE_SEC = 1.0
GRID_HZ = 1.0  # bins per second inside the window
# Full-rate sensor grid: use every gyro/accel/orientation sample (measured 30/s).
# Window ends stay at STRIDE_SEC (1 s) so a short CPU train stays tractable;
# a 30 Hz stride would be about 30 times more windows and 30 times more work per window.
GRID_HZ_FULL = 30.0
STRIDE_SEC_FULL = 1.0
TIME_STEPS_FULL = int(WINDOW_SEC * GRID_HZ_FULL)
CUE_GPS_WINDOW_MS = 3000  # geo points within ±this of cue center
RSSI_STRONG_WINDOW_MS = 5000  # fallback: strongest RSSI in this window

DISTANCE_CLASSES = ("near", "medium", "far")
DIRECTION_CLASSES = ("ahead", "right", "behind", "left")

# Alignment: WAV t=0 corresponds to records.jsonl timestamp 0 (session Start).
WAV_ALIGN_NOTE = (
    "WAV seconds map to record timestamp ms via t_ms = round(t_sec * 1000). "
    "No offset from metadata was applied (performance_time_origin is device-internal)."
)