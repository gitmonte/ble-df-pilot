"""Sliding windows with resampled features (1 Hz or full-rate 30 Hz)."""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from zerohero_lib.config import GRID_HZ, STRIDE_SEC, WINDOW_SEC
from zerohero_lib.geo_math import quaternion_yaw_deg
from zerohero_lib.labels import TimeLabel
from zerohero_lib.sessions import SessionData


@dataclass
class WindowSample:
    session_id: str
    site: int
    end_timestamp_ms: int
    x: np.ndarray  # (C, T)
    distance_band: str
    direction: str
    mean_rssi: float


def _series_at_times(times_ms: np.ndarray, values: np.ndarray, query: np.ndarray) -> np.ndarray:
    if times_ms.size == 0:
        if values.ndim == 1:
            return np.zeros(len(query), dtype=np.float64)
        return np.zeros((len(query),) + values.shape[1:], dtype=np.float64)
    idx = np.searchsorted(times_ms, query, side="right") - 1
    idx = np.clip(idx, 0, len(times_ms) - 1)
    return values[idx]


def _unwrap_heading(h: np.ndarray) -> np.ndarray:
    if len(h) == 0:
        return h
    rad = np.radians(h)
    unwrapped = np.unwrap(rad)
    return np.degrees(unwrapped)


def _xyz_arrays(sensor_list: list[dict]) -> tuple[np.ndarray, np.ndarray]:
    if not sensor_list:
        return np.zeros(0, dtype=np.float64), np.zeros((0, 3), dtype=np.float64)
    st = np.array([s["timestamp"] for s in sensor_list], dtype=np.float64)
    arr = np.array(
        [
            [s["values"].get("x", 0), s["values"].get("y", 0), s["values"].get("z", 0)]
            for s in sensor_list
        ],
        dtype=np.float64,
    )
    return st, arr


def _heading_at_times(
    geo: list[dict],
    ori: list[dict],
    grid: np.ndarray,
    use_yaw_heading: bool,
) -> np.ndarray:
    """Last-sample hold. Live-page rule when use_yaw_heading: geo heading if the
    latest geo record has one, otherwise quaternion yaw."""
    if use_yaw_heading:
        geo_t = np.array([g["timestamp"] for g in geo], dtype=np.float64) if geo else np.zeros(0)
        geo_h = (
            np.array(
                [g["heading"] if g.get("heading") is not None else np.nan for g in geo],
                dtype=np.float64,
            )
            if geo
            else np.zeros(0)
        )
        ori_t = np.array([s["timestamp"] for s in ori], dtype=np.float64) if ori else np.zeros(0)
        yaws = []
        for s in ori:
            qv = (s.get("values") or {}).get("quaternion")
            yaws.append(quaternion_yaw_deg(qv) if qv and len(qv) >= 4 else np.nan)
        ori_yaw = np.array(yaws, dtype=np.float64) if yaws else np.zeros(0)

        out = np.zeros(len(grid), dtype=np.float64)
        for i, q in enumerate(grid):
            gi = int(np.searchsorted(geo_t, q, side="right") - 1) if geo_t.size else -1
            oi = int(np.searchsorted(ori_t, q, side="right") - 1) if ori_t.size else -1
            if gi >= 0 and not np.isnan(geo_h[gi]):
                out[i] = geo_h[gi]
            elif oi >= 0 and not np.isnan(ori_yaw[oi]):
                out[i] = ori_yaw[oi]
            else:
                out[i] = 0.0
        return out

    headed = [g for g in geo if g.get("heading") is not None]
    if not headed:
        return np.zeros(len(grid), dtype=np.float64)
    geo_t = np.array([g["timestamp"] for g in headed], dtype=np.float64)
    geo_h = np.array([g["heading"] for g in headed], dtype=np.float64)
    return _series_at_times(geo_t, geo_h, grid)


def build_windows_for_session(
    session: SessionData,
    labels_by_ts: dict[int, TimeLabel],
    rssi_mean: float,
    rssi_std: float,
    grid_hz: float | None = None,
    stride_sec: float | None = None,
    use_yaw_heading: bool = False,
) -> list[WindowSample]:
    grid_hz = float(GRID_HZ if grid_hz is None else grid_hz)
    stride_sec = float(STRIDE_SEC if stride_sec is None else stride_sec)
    window_ms = int(WINDOW_SEC * 1000)
    stride_ms = int(round(stride_sec * 1000))
    step_ms = 1000.0 / grid_hz

    scans = session.scans
    if len(scans) < 2:
        return []
    scan_t = np.array([s["timestamp"] for s in scans], dtype=np.float64)
    scan_r = np.array([s["rssi"] for s in scans], dtype=np.float64)

    ac = [s for s in session.sensors if s.get("sensor_type") == "accelerometer"]
    gy = [s for s in session.sensors if s.get("sensor_type") == "gyroscope"]
    ori = [s for s in session.sensors if s.get("sensor_type") == "absolute_orientation"]
    acc_t, acc_v = _xyz_arrays(ac)
    gyro_t, gyro_v = _xyz_arrays(gy)

    t_min = int(scan_t[0])
    t_max = int(scan_t[-1])
    samples: list[WindowSample] = []

    for end_ms in range(t_min + window_ms, t_max + 1, stride_ms):
        if end_ms not in labels_by_ts:
            continue
        start_ms = end_ms - window_ms
        n_steps = int(round(WINDOW_SEC * grid_hz))
        if n_steps < 1:
            continue
        grid = start_ms + np.arange(n_steps, dtype=np.float64) * step_ms

        rssi = _series_at_times(scan_t, scan_r, grid)
        obs = np.zeros(len(grid), dtype=np.float64)
        # A bin is observed if any scan falls in [g, g+step)
        bin_idx = np.floor((scan_t - start_ms) / step_ms).astype(int)
        for b in bin_idx:
            if 0 <= b < len(grid):
                obs[b] = 1.0

        hd = _heading_at_times(session.geo, ori, grid, use_yaw_heading)
        if np.any(hd):
            hd = _unwrap_heading(hd)
            hd = hd - hd[0]
        else:
            hd = np.zeros(len(grid), dtype=np.float64)

        acc = _series_at_times(acc_t, acc_v, grid) if acc_t.size else np.zeros((len(grid), 3))
        gyro = _series_at_times(gyro_t, gyro_v, grid) if gyro_t.size else np.zeros((len(grid), 3))

        r_norm = (rssi - rssi_mean) / (rssi_std if rssi_std > 1e-6 else 1.0)
        x = np.stack(
            [
                r_norm,
                obs,
                hd / 180.0,
                acc[:, 0] / 10.0,
                acc[:, 1] / 10.0,
                acc[:, 2] / 10.0,
                gyro[:, 0],
                gyro[:, 1],
                gyro[:, 2],
            ],
            axis=0,
        ).astype(np.float32)

        lab = labels_by_ts[end_ms]
        samples.append(
            WindowSample(
                session_id=session.session_id,
                site=session.site,
                end_timestamp_ms=end_ms,
                x=x,
                distance_band=lab.distance_band,
                direction=lab.direction,
                mean_rssi=float(np.mean(rssi)),
            )
        )
    return samples
