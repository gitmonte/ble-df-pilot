#!/usr/bin/env python3
"""Read-only retro check: run the sweep peak algorithm on rotation-in-place segments.

Does not modify session data. Does not print GPS coordinates.
"""
from __future__ import annotations

import json
import math
import subprocess
import sys
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]
DATA = PROJECT / "data"
SWEEP_JS = PROJECT / "www" / "sweep.js"
OUT = PROJECT / "training" / "exports" / "sweep_retro_check.json"

sys.path.insert(0, str(PROJECT / "training"))
try:
    from zerohero_lib.geo_math import quaternion_yaw_deg
except Exception:  # pragma: no cover
    def quaternion_yaw_deg(q):
        if not q or len(q) < 4:
            return None
        x, y, z, w = [float(v) for v in q[:4]]
        s = 2.0 * (w * z + x * y)
        c = 1.0 - 2.0 * (y * y + z * z)
        return math.degrees(math.atan2(s, c))


def wrap(d: float) -> float:
    return d % 360.0


def circ_diff(a: float, b: float) -> float:
    d = abs(wrap(a) - wrap(b))
    return min(d, 360.0 - d)


def coverage_deg(headings: list[float]) -> float:
    s = sorted(wrap(h) for h in headings if h is not None and math.isfinite(h))
    if len(s) < 2:
        return 0.0
    max_gap = s[0] + 360.0 - s[-1]
    for a, b in zip(s, s[1:]):
        max_gap = max(max_gap, b - a)
    return max(0.0, min(360.0, 360.0 - max_gap))


def haversine_m(lat1, lon1, lat2, lon2) -> float:
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def load_records(sid: str) -> list[dict]:
    path = DATA / sid / "records.jsonl"
    if not path.is_file():
        return []
    out = []
    with path.open() as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                out.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    return out


def heading_series(recs: list[dict]) -> list[tuple[int, float, str]]:
    """(ts, heading, source). Prefer quaternion compass (same as the live ring)."""
    rows: list[tuple[int, float, str]] = []
    for r in recs:
        ts = r.get("timestamp")
        typ = r.get("type")
        p = r.get("payload") or {}
        if typ == "sensor" and p.get("type") == "absolute_orientation":
            q = (p.get("values") or {}).get("quaternion")
            yaw = quaternion_yaw_deg(q) if q else None
            if yaw is not None and math.isfinite(float(yaw)):
                rows.append((int(ts), float(yaw) % 360.0, "quat"))
        elif typ == "geo":
            h = p.get("heading")
            if h is not None:
                try:
                    v = float(h)
                except (TypeError, ValueError):
                    continue
                if math.isfinite(v):
                    rows.append((int(ts), v % 360.0, "geo"))
    rows.sort(key=lambda x: x[0])
    return rows


def heading_at(series: list[tuple[int, float, str]], ts: int) -> float | None:
    if not series:
        return None
    best = None
    for t, h, _src in series:
        if t <= ts:
            best = h
        else:
            break
    return best


def movement_m(recs: list[dict], t0: int, t1: int) -> float | None:
    pts = []
    for r in recs:
        if r.get("type") != "geo":
            continue
        ts = r.get("timestamp")
        if ts is None or ts < t0 or ts > t1:
            continue
        p = r.get("payload") or {}
        try:
            lat, lon = float(p["lat"]), float(p["lon"])
        except (KeyError, TypeError, ValueError):
            continue
        pts.append((lat, lon))
    if len(pts) < 2:
        return None
    dist = 0.0
    for a, b in zip(pts, pts[1:]):
        dist += haversine_m(a[0], a[1], b[0], b[1])
    return dist


def scans_in(recs: list[dict], t0: int, t1: int, series) -> list[dict]:
    out = []
    for r in recs:
        if r.get("type") != "scan":
            continue
        ts = r.get("timestamp")
        if ts is None or ts < t0 or ts > t1:
            continue
        p = r.get("payload") or {}
        rssi = p.get("rssi")
        name = p.get("name")
        if rssi is None:
            continue
        try:
            rssi = float(rssi)
        except (TypeError, ValueError):
            continue
        if not math.isfinite(rssi) or rssi == 127:
            continue
        # Prefer the configured advertiser when named; otherwise keep all valid RSSI in the window
        # and we will optionally filter later.
        h = heading_at(series, int(ts))
        if h is None:
            continue
        out.append({"ts": int(ts), "rssi": rssi, "heading": h, "name": name})
    # If any configured-advertiser readings exist, use only those.
    matched = [x for x in out if x.get("name") and WATCH_NAME_SUBSTR and WATCH_NAME_SUBSTR in str(x["name"])]
    return matched or out


def compute_peak(readings: list[dict]) -> dict:
    slim = [{"ts": r["ts"], "rssi": r["rssi"], "heading": r["heading"]} for r in readings]
    proc = subprocess.run(
        [
            "node",
            "-e",
            "const s=require(process.argv[1]); const r=JSON.parse(process.argv[2]); process.stdout.write(JSON.stringify(s.computePeak(r)));",
            str(SWEEP_JS),
            json.dumps(slim),
        ],
        check=True,
        capture_output=True,
        text=True,
    )
    return json.loads(proc.stdout)


def session_ids() -> list[str]:
    if not DATA.is_dir():
        return []
    ids = []
    for p in sorted(DATA.iterdir()):
        if p.is_dir() and (p / "records.jsonl").is_file():
            ids.append(p.name)
    return ids


def find_windows(recs, series) -> list[dict]:
    """Heading-coverage windows of 20-45 s that look like a full turn, preferably in place."""
    if len(series) < 20:
        return []
    times = [t for t, _h, _s in series]
    t_min, t_max = times[0], times[-1]
    found = []
    # Slide 45 s, then 30 s windows every 2 s.
    for dur in (45000, 30000, 20000):
        t = t_min
        while t + dur <= t_max:
            t1 = t + dur
            heads = [h for ts, h, _s in series if t <= ts <= t1]
            cov = coverage_deg(heads)
            if cov >= 300 and len(heads) >= 10:
                found.append({"t0": t, "t1": t1, "dur_s": dur / 1000.0, "heading_n": len(heads), "coverage_deg": cov})
            t += 2000
    # Greedy non-overlapping, prefer higher coverage then longer window.
    found.sort(key=lambda w: (-w["coverage_deg"], -w["dur_s"], w["t0"]))
    picked = []
    used = []
    for w in found:
        if any(not (w["t1"] <= u["t0"] or w["t0"] >= u["t1"]) for u in used):
            continue
        used.append(w)
        picked.append(w)
        if len(picked) >= 6:
            break
    return picked


def calibration_spans(recs) -> list[dict]:
    ev_starts = [int(r["timestamp"]) for r in recs if r.get("type") == "event" and (r.get("payload") or {}).get("text") == "calibration_start"]
    labels = [
        r
        for r in recs
        if r.get("type") == "label"
        and str((r.get("payload") or {}).get("source") or "").startswith("calibration")
    ]
    spans = []
    if ev_starts:
        # until next start or 8 minutes
        ev_starts = sorted(ev_starts)
        for i, t0 in enumerate(ev_starts):
            t1 = ev_starts[i + 1] - 1 if i + 1 < len(ev_starts) else t0 + 8 * 60 * 1000
            lab = [r for r in labels if t0 <= int(r["timestamp"]) <= t1]
            if lab:
                t1 = max(int(r["timestamp"]) for r in lab) + 2000
            spans.append({"kind": "calibration", "t0": t0, "t1": t1, "n_labels": len(lab)})
    elif labels:
        t0 = min(int(r["timestamp"]) for r in labels)
        t1 = max(int(r["timestamp"]) for r in labels) + 2000
        spans.append({"kind": "calibration", "t0": t0, "t1": t1, "n_labels": len(labels)})
    return spans


def facing_heading_from_hour12(recs, series, t0, t1) -> float | None:
    """Mean compass heading while a stage-2 / chest label said watch at 12 (user facing watch)."""
    hs = []
    for r in recs:
        if r.get("type") != "label":
            continue
        ts = r.get("timestamp")
        if ts is None or ts < t0 or ts > t1:
            continue
        p = r.get("payload") or {}
        if p.get("clock_hour") != 12:
            continue
        src = str(p.get("source") or "")
        # Stage-1 touch labels are not "facing the watch".
        if src not in ("calibration_distance", "tap"):
            continue
        h = heading_at(series, int(ts))
        if h is not None:
            hs.append(h)
    if not hs:
        return None
    # circular mean
    x = sum(math.sin(math.radians(h)) for h in hs)
    y = sum(math.cos(math.radians(h)) for h in hs)
    if x == 0 and y == 0:
        return None
    return math.degrees(math.atan2(x, y)) % 360.0


def main() -> int:
    ids = session_ids()
    sessions_out = []
    n_windows = 0
    n_with_spin = 0
    for sid in ids:
        recs = load_records(sid)
        if not recs:
            continue
        series = heading_series(recs)
        windows = find_windows(recs, series)
        cal = calibration_spans(recs)
        # Also try calibration spans if they themselves have high heading coverage.
        extra = []
        for sp in cal:
            heads = [h for ts, h, _s in series if sp["t0"] <= ts <= sp["t1"]]
            cov = coverage_deg(heads)
            extra.append({**sp, "coverage_deg": cov, "heading_n": len(heads), "dur_s": (sp["t1"] - sp["t0"]) / 1000.0})
        used = []
        items = []
        for w in windows:
            scans = scans_in(recs, w["t0"], w["t1"], series)
            move = movement_m(recs, w["t0"], w["t1"])
            in_place = move is None or move <= 12.0
            kind = "rotation"
            if not in_place:
                kind = "turn_but_moved"
            # skip large walks even if heading covered a circle
            if move is not None and move > 25.0:
                continue
            if len(scans) < 8:
                continue
            peak = compute_peak(scans)
            face12 = facing_heading_from_hour12(recs, series, w["t0"] - 60000, w["t1"] + 60000)
            err = None if face12 is None or peak.get("peak_bearing_deg") is None else round(
                circ_diff(peak["peak_bearing_deg"], face12), 1
            )
            items.append(
                {
                    "kind": kind,
                    "dur_s": w["dur_s"],
                    "heading_coverage_deg": w["coverage_deg"],
                    "n_scans": len(scans),
                    "in_place": in_place,
                    "moved_m": None if move is None else round(move, 1),
                    "peak": peak,
                    "hour12_heading_deg": None if face12 is None else round(face12, 1),
                    "error_vs_hour12_deg": err,
                }
            )
        for sp in extra:
            if sp["coverage_deg"] < 250:
                continue
            scans = scans_in(recs, sp["t0"], sp["t1"], series)
            if len(scans) < 8:
                continue
            # skip if overlaps an already reported window heavily
            if any(not (sp["t1"] <= x["t0"] or sp["t0"] >= x["t1"]) for x in windows):
                # still ok to include as calibration-tagged if not already
                pass
            move = movement_m(recs, sp["t0"], sp["t1"])
            peak = compute_peak(scans)
            face12 = facing_heading_from_hour12(recs, series, sp["t0"], sp["t1"])
            err = None if face12 is None or peak.get("peak_bearing_deg") is None else round(
                circ_diff(peak["peak_bearing_deg"], face12), 1
            )
            items.append(
                {
                    "kind": "calibration_span",
                    "dur_s": round(sp["dur_s"], 1),
                    "heading_coverage_deg": sp["coverage_deg"],
                    "n_scans": len(scans),
                    "in_place": move is None or move <= 12.0,
                    "moved_m": None if move is None else round(move, 1),
                    "peak": peak,
                    "hour12_heading_deg": None if face12 is None else round(face12, 1),
                    "error_vs_hour12_deg": err,
                    "n_cal_labels": sp.get("n_labels"),
                }
            )
        # Dedup nearly identical windows (same t0 within 2s and kind)
        # Just cap per session
        if items:
            n_with_spin += 1
            n_windows += len(items)
        sessions_out.append(
            {
                "session_id": sid,
                "n_heading_samples": len(series),
                "n_windows_reported": len(items),
                "windows": items[:8],
                "had_calibration": bool(cal),
            }
        )

    report = {
        "sessions_scanned": len(ids),
        "sessions_with_spin_or_cal_coverage": n_with_spin,
        "windows_reported": n_windows,
        "note": "Read-only. Headings from quaternion compass when present (same as the live ring), else geo heading. Movement is a path length used only to flag in-place vs walked; no coordinates are stored.",
        "sessions": [s for s in sessions_out if s["n_windows_reported"] or s["had_calibration"]],
        "sessions_without_usable_spin": [
            s["session_id"] for s in sessions_out if not s["n_windows_reported"]
        ],
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({k: report[k] for k in report if k != "sessions"}, indent=2))
    print("wrote", OUT)
    # compact table
    for s in report["sessions"]:
        if not s["windows"]:
            continue
        print(s["session_id"], "windows", len(s["windows"]))
        for w in s["windows"]:
            pk = (w.get("peak") or {}).get("peak_bearing_deg")
            print(
                "  ",
                w["kind"],
                "dur",
                w["dur_s"],
                "cov",
                round(w["heading_coverage_deg"], 1),
                "scans",
                w["n_scans"],
                "in_place",
                w["in_place"],
                "peak",
                pk,
                "err_vs_12",
                w.get("error_vs_hour12_deg"),
            )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
