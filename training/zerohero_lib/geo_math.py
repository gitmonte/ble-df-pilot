"""Haversine, bearing, quaternion yaw."""

from __future__ import annotations

import math


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dphi = math.radians(lat2 - lat1)
    dlmb = math.radians(lon2 - lon1)
    a = math.sin(dphi / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dlmb / 2) ** 2
    return 2 * r * math.asin(min(1.0, math.sqrt(a)))


def initial_bearing_deg(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Forward azimuth from point 1 to 2, degrees true north."""
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dlmb = math.radians(lon2 - lon1)
    y = math.sin(dlmb) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dlmb)
    brg = math.degrees(math.atan2(y, x))
    return (brg + 360.0) % 360.0


def wrap_angle_deg(a: float) -> float:
    """Wrap to (-180, 180]."""
    a = ((a + 180.0) % 360.0) - 180.0
    return a


def quaternion_yaw_deg(q: list[float]) -> float:
    """x,y,z,w → yaw in degrees (rotation about vertical axis). Magnetic frame from device."""
    x, y, z, w = q
    siny_cosp = 2.0 * (w * z + x * y)
    cosy_cosp = 1.0 - 2.0 * (y * y + z * z)
    return math.degrees(math.atan2(siny_cosp, cosy_cosp))


def direction_class(relative_deg: float) -> str:
    """ahead = [-45,45], right (45,135], behind (135,225] or [-135,-45), left else."""
    a = wrap_angle_deg(relative_deg)
    if -45 < a <= 45:
        return "ahead"
    if 45 < a <= 135:
        return "right"
    if a > 135 or a <= -135:
        return "behind"
    return "left"