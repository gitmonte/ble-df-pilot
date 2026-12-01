"""Watch location per session from cues or RSSI fallback."""

from __future__ import annotations

from dataclasses import dataclass

from zerohero_lib.config import CUE_GPS_WINDOW_MS, RSSI_STRONG_WINDOW_MS
from zerohero_lib.cues import Cue
from zerohero_lib.sessions import SessionData


@dataclass
class WatchLocation:
    session_id: str
    lat: float
    lon: float
    method: str
    n_geo_points: int
    cue_phrases: list[str]


def _mean_geo_in_window(geo: list[dict], center_ms: int, half_window_ms: int) -> tuple[float, float] | None:
    lo, hi = center_ms - half_window_ms, center_ms + half_window_ms
    lats, lons = [], []
    for g in geo:
        ts = g["timestamp"]
        if lo <= ts <= hi and g.get("lat") is not None and g.get("lon") is not None:
            lats.append(float(g["lat"]))
            lons.append(float(g["lon"]))
    if not lats:
        return None
    return sum(lats) / len(lats), sum(lons) / len(lons)


def _strongest_rssi_center(session: SessionData) -> int | None:
    if not session.scans:
        return None
    best = max(session.scans, key=lambda s: s["rssi"])
    return int(best["timestamp"])


def compute_watch_location(session: SessionData, cues: list[Cue]) -> WatchLocation:
    watch_cues = [c for c in cues if c.phrase.startswith("watch_location")]
    word_anchors = [
        c
        for c in cues
        if c.source == "word"
        and any(tok in c.phrase.lower() for tok in ("touching", "touch", ":top", "on_top"))
    ]

    def _cue_center_ms(c: Cue) -> int:
        # Prefer the mid time of "touching" / "on top" words inside this segment
        # so a long WhisperX segment does not use GPS at the segment start.
        inside = [
            w
            for w in word_anchors
            if (c.start_ms - 50) <= w.start_ms <= (c.end_ms + 50)
        ]
        if inside:
            return int(sum((w.start_ms + w.end_ms) / 2 for w in inside) / len(inside))
        return int((c.start_ms + c.end_ms) / 2)

    centers = [_cue_center_ms(c) for c in watch_cues] if watch_cues else []

    if centers:
        pts = []
        used: list[str] = []
        for c, center in zip(watch_cues, centers):
            m = _mean_geo_in_window(session.geo, center, CUE_GPS_WINDOW_MS)
            if m:
                pts.append(m)
                used.append(c.phrase)
        if pts:
            lat = sum(p[0] for p in pts) / len(pts)
            lon = sum(p[1] for p in pts) / len(pts)
            return WatchLocation(
                session.session_id,
                lat,
                lon,
                "mean_geo_at_watch_cues",
                len(pts),
                used,
            )

    center = _strongest_rssi_center(session)
    if center is None:
        raise ValueError(f"No watch location for {session.session_id}")
    m = _mean_geo_in_window(session.geo, center, RSSI_STRONG_WINDOW_MS // 2)
    if m is None:
        # last resort: mean of all geo
        lats = [float(g["lat"]) for g in session.geo if g.get("lat") is not None]
        lons = [float(g["lon"]) for g in session.geo if g.get("lon") is not None]
        if not lats:
            raise ValueError(f"No geo for {session.session_id}")
        return WatchLocation(
            session.session_id,
            sum(lats) / len(lats),
            sum(lons) / len(lons),
            "mean_all_geo_fallback",
            len(lats),
            [],
        )
    return WatchLocation(
        session.session_id,
        m[0],
        m[1],
        "mean_geo_at_strongest_rssi",
        1,
        [],
    )