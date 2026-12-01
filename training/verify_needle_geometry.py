#!/usr/bin/env python3
"""Check that the needle stays inside the clock-face circle at all angles."""
from __future__ import annotations

import json
import math
from pathlib import Path

# New geometry: needle in root viewBox coords, pivot (60, 60).
PIVOT = (60.0, 60.0)
FACE_R = 47.5
POINTS = [(60.0, 26.0), (64.2, 61.0), (60.0, 57.5), (55.8, 61.0)]
HUB_R = 3.4
ANGLES = list(range(0, 360, 15))


def rotate(x, y, deg, cx, cy):
    r = math.radians(deg)
    c, s = math.cos(r), math.sin(r)
    dx, dy = x - cx, y - cy
    return cx + c * dx - s * dy, cy + s * dx + c * dy


def dist(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])


def max_radius(deg, pivot=PIVOT):
    pts = [rotate(x, y, deg, *pivot) for x, y in POINTS]
    tip = max(dist(p, PIVOT) for p in pts)  # distance from face center
    return tip, pts


def old_bug_max_radius(deg, css_px=50.0, svg_px=228.0, view=120.0):
    """Reconstruct the old CSS origin of 50px on a 228px SVG, viewBox 0 0 120 120.

    Needle used to live in a translate(10,10) group with SVG rotate around (50,50)
    plus CSS transform-origin: 50px 50px. On a 228px clock, 50px is 26.3 user
    units from the SVG origin, not the face center at (60, 60).
    """
    scale = svg_px / view
    origin = (css_px / scale, css_px / scale)
    # Points in ROOT coords of the old needle (local + 10).
    old_pts = [(x, y) for x, y in POINTS]
    pts = [rotate(x, y, deg, *origin) for x, y in old_pts]
    return max(dist(p, PIVOT) for p in pts), origin, pts


def main() -> int:
    rows = []
    worst = 0.0
    for deg in ANGLES:
        r, pts = max_radius(deg)
        worst = max(worst, r)
        rows.append({"deg": deg, "max_r": round(r, 3), "inside": r <= FACE_R + 1e-9})
    old_worst = 0.0
    old_escape = []
    for deg in ANGLES:
        r, origin, _ = old_bug_max_radius(deg)
        old_worst = max(old_worst, r)
        if r > FACE_R:
            old_escape.append({"deg": deg, "max_r": round(r, 3)})
    report = {
        "pivot": PIVOT,
        "face_radius": FACE_R,
        "hub_radius": HUB_R,
        "tip_radius_at_0": round(dist(POINTS[0], PIVOT), 3),
        "new_max_radius_all_angles": round(worst, 3),
        "new_contained": worst <= FACE_R + 1e-9,
        "clip_path": "circle cx=60 cy=60 r=47.5",
        "css": "transform-box: view-box; transform-origin: 50% 50%; overflow: hidden on svg",
        "old_50px_origin_user_units": [round(50 * 120 / 228, 3), round(50 * 120 / 228, 3)],
        "old_max_radius_all_angles": round(old_worst, 3),
        "old_escaped_face": old_escape,
        "angles_checked": ANGLES,
        "new_per_angle_inside": all(r["inside"] for r in rows),
    }
    print(json.dumps(report, indent=2))
    if not report["new_contained"]:
        raise SystemExit("needle escapes the face")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
