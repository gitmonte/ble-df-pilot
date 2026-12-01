"""Load sessions and filter target advertiser scan rows."""

from __future__ import annotations

import json
import math
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from zerohero_lib.config import SESSIONS, WATCH_ID, WATCH_NAME_SUBSTR


@dataclass
class SessionData:
    session_id: str
    site: int
    data_dir: Path
    metadata: dict[str, Any]
    records: list[dict[str, Any]] = field(default_factory=list)
    scans: list[dict[str, Any]] = field(default_factory=list)
    geo: list[dict[str, Any]] = field(default_factory=list)
    sensors: list[dict[str, Any]] = field(default_factory=list)
    dropped_rssi: int = 0


def _is_target_scan(payload: dict[str, Any]) -> bool:
    name = payload.get("name") or ""
    pid = payload.get("id") or payload.get("address") or ""
    if WATCH_NAME_SUBSTR and WATCH_NAME_SUBSTR in name:
        return True
    if WATCH_ID and pid == WATCH_ID:
        return True
    if not WATCH_NAME_SUBSTR and not WATCH_ID:
        return True
    return False


def _rssi_bad(rssi: Any) -> bool:
    if rssi is None:
        return True
    try:
        v = float(rssi)
    except (TypeError, ValueError):
        return True
    if not math.isfinite(v):
        return True
    return v == 127


def load_session(entry: dict[str, Any]) -> SessionData:
    data_dir = Path(entry["data_dir"])
    session_id = entry["session_id"]
    records: list[dict[str, Any]] = []
    with (data_dir / "records.jsonl").open() as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                records.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    meta_path = data_dir / "metadata.json"
    metadata = json.loads(meta_path.read_text()) if meta_path.exists() else {}

    scans: list[dict[str, Any]] = []
    geo: list[dict[str, Any]] = []
    sensors: list[dict[str, Any]] = []
    dropped = 0

    for rec in records:
        ts = rec["timestamp"]
        typ = rec["type"]
        payload = rec.get("payload") or {}
        if typ == "scan":
            if not _is_target_scan(payload):
                continue
            rssi = payload.get("rssi")
            if _rssi_bad(rssi):
                dropped += 1
                continue
            scans.append({"timestamp": ts, "rssi": float(rssi), **payload})
        elif typ == "geo":
            geo.append({"timestamp": ts, **payload})
        elif typ == "sensor":
            inner = payload.get("type")
            sensors.append({"timestamp": ts, "sensor_type": inner, "values": payload.get("values") or {}})

    return SessionData(
        session_id=session_id,
        site=int(entry["site"]),
        data_dir=data_dir,
        metadata=metadata,
        records=records,
        scans=scans,
        geo=geo,
        sensors=sensors,
        dropped_rssi=dropped,
    )


def load_all_sessions() -> list[SessionData]:
    return [load_session(e) for e in SESSIONS]