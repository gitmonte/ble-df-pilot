"""Per-time-step labels (distance band + direction)."""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from zerohero_lib.config import DIRECTION_CLASSES, DISTANCE_CLASSES
from zerohero_lib.geo_math import (
    direction_class,
    haversine_m,
    initial_bearing_deg,
    quaternion_yaw_deg,
    wrap_angle_deg,
)
from zerohero_lib.sessions import SessionData
from zerohero_lib.watch_loc import WatchLocation


@dataclass
class TimeLabel:
    timestamp_ms: int
    distance_m: float
    distance_band: str
    direction: str
    gps_accuracy_m: float | None


def _interp_geo(geo: list[dict], ts: int) -> tuple[float, float, float | None, float | None] | None:
    if not geo:
        return None
    times = np.array([g["timestamp"] for g in geo], dtype=np.float64)
    idx = int(np.searchsorted(times, ts))
    if idx <= 0:
        g = geo[0]
    elif idx >= len(geo):
        g = geo[-1]
    else:
        g0, g1 = geo[idx - 1], geo[idx]
        if g1["timestamp"] == g0["timestamp"]:
            g = g0
        else:
            w = (ts - g0["timestamp"]) / (g1["timestamp"] - g0["timestamp"])
            lat = g0["lat"] * (1 - w) + g1["lat"] * w
            lon = g0["lon"] * (1 - w) + g1["lon"] * w
            acc = None
            if g0.get("accuracy") is not None and g1.get("accuracy") is not None:
                acc = float(g0["accuracy"] * (1 - w) + g1["accuracy"] * w)
            hdg = None
            if g0.get("heading") is not None and g1.get("heading") is not None:
                h0 = float(g0["heading"])
                delta = wrap_angle_deg(float(g1["heading"]) - h0)
                hdg = wrap_angle_deg(h0 + w * delta)
            if lat is None or lon is None:
                return None
            return float(lat), float(lon), hdg, acc
    if g.get("lat") is None or g.get("lon") is None:
        return None
    acc = float(g["accuracy"]) if g.get("accuracy") is not None else None
    hdg = float(g["heading"]) if g.get("heading") is not None else None
    return float(g["lat"]), float(g["lon"]), hdg, acc


def _heading_at(session: SessionData, ts: int, geo_heading: float | None) -> float | None:
    if geo_heading is not None:
        return float(geo_heading)
    quats = [
        s
        for s in session.sensors
        if s.get("sensor_type") == "absolute_orientation" and s["timestamp"] <= ts
    ]
    if not quats:
        quats = [s for s in session.sensors if s.get("sensor_type") == "absolute_orientation"]
    if not quats:
        return None
    qv = quats[-1]["values"].get("quaternion")
    if not qv or len(qv) < 4:
        return None
    return quaternion_yaw_deg(qv)


def distance_thresholds_from_train_meters(distances: list[float]) -> tuple[float, float]:
    """Tertiles on training fold only; min spread 8 m given GPS noise."""
    if len(distances) < 3:
        d = sorted(distances)
        if len(d) == 2:
            mid = (d[0] + d[1]) / 2
            return mid, mid + 8.0
        if len(d) == 1:
            return d[0] + 5.0, d[0] + 15.0
        return 10.0, 20.0
    t1, t2 = np.percentile(distances, [33.33, 66.67])
    t1, t2 = float(t1), float(t2)
    if t2 - t1 < 8.0:
        t2 = t1 + 8.0
    return t1, t2


def band_from_distance(d_m: float, t1: float, t2: float) -> str:
    if d_m <= t1:
        return "near"
    if d_m <= t2:
        return "medium"
    return "far"


def label_times_for_session(
    session: SessionData,
    watch: WatchLocation,
    label_timestamps_ms: list[int],
    t1: float,
    t2: float,
) -> list[TimeLabel]:
    wlat, wlon = watch.lat, watch.lon
    out: list[TimeLabel] = []
    for ts in label_timestamps_ms:
        g = _interp_geo(session.geo, ts)
        if g is None:
            continue
        lat, lon, hdg, acc = g
        dist = haversine_m(lat, lon, wlat, wlon)
        brg = initial_bearing_deg(lat, lon, wlat, wlon)
        phone_h = _heading_at(session, ts, hdg)
        if phone_h is None:
            # Do not invent an "ahead" label when heading is missing.
            continue
        rel = wrap_angle_deg(brg - phone_h)
        direc = direction_class(rel)
        out.append(
            TimeLabel(
                timestamp_ms=ts,
                distance_m=dist,
                distance_band=band_from_distance(dist, t1, t2),
                direction=direc,
                gps_accuracy_m=acc,
            )
        )
    return out


def collect_label_timestamps(session: SessionData, grid_ms: int = 1000) -> list[int]:
    """1 Hz grid from first to last scan time, inclusive of scan timestamps."""
    if not session.scans:
        return []
    t0 = session.scans[0]["timestamp"]
    t1 = session.scans[-1]["timestamp"]
    grid = list(range(int(t0), int(t1) + 1, grid_ms))
    scan_ts = sorted({int(s["timestamp"]) for s in session.scans})
    merged = sorted(set(grid) | set(scan_ts))
    return merged