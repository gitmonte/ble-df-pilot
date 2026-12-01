"""Load tapped/calibration clock-hour labels from a session records.jsonl.

Future training should treat these `label` records as direction ground truth
when they are present, in preference to GPS-bearing labels or voice-clock
heuristics. Clock hours map as:

    11, 12, 1 → ahead
    2, 3, 4  → right
    5, 6, 7  → behind
    8, 9, 10 → left

Also see `load_feedback_points` for confirm/correct `feedback` records
(Right / Wrong-it's-at taps tied to a prediction timestamp).

Sources: `tap`, `calibration` (legacy 60 s flow), `calibration_touch`
(stage 1, phone touching the watch on the ground), and `calibration_distance`
(stage 2, phone at the chest at a distance from the watch anchor).

Each label covers the time from its timestamp until the next label, a
`label_clear` event, a `calibration_stop` event, or the end of the session.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

from zerohero_lib.config import DIRECTION_CLASSES

CLOCK_TO_DIR = {
    11: "ahead",
    12: "ahead",
    1: "ahead",
    2: "right",
    3: "right",
    4: "right",
    5: "behind",
    6: "behind",
    7: "behind",
    8: "left",
    9: "left",
    10: "left",
}

LABEL_SOURCES = ("tap", "calibration", "calibration_touch", "calibration_distance")


def clock_hour_to_direction(hour: int | None) -> str | None:
    if hour is None:
        return None
    return CLOCK_TO_DIR.get(int(hour))


@dataclass
class LabelInterval:
    start_ms: int
    end_ms: int | None
    clock_hour: int
    direction: str
    source: str
    distance: str | float | None = None


def load_label_intervals(records_path: Path, session_end_ms: int | None = None) -> list[LabelInterval]:
    marks: list[tuple[int, str, dict]] = []
    with records_path.open() as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            typ = rec.get("type")
            ts = int(rec.get("timestamp") or 0)
            payload = rec.get("payload") or {}
            if typ == "label":
                marks.append((ts, "label", payload))
            elif typ == "event" and payload.get("text") in ("label_clear", "calibration_stop"):
                marks.append((ts, "clear", payload))
    marks.sort(key=lambda m: m[0])
    intervals: list[LabelInterval] = []
    open_iv: LabelInterval | None = None
    for ts, kind, payload in marks:
        if open_iv is not None:
            open_iv.end_ms = ts
            if open_iv.end_ms > open_iv.start_ms:
                intervals.append(open_iv)
            open_iv = None
        if kind == "label":
            hour = payload.get("clock_hour")
            if hour is None:
                continue
            direction = payload.get("direction") or clock_hour_to_direction(int(hour))
            if direction not in DIRECTION_CLASSES:
                continue
            source = str(payload.get("source") or "tap")
            if source not in LABEL_SOURCES:
                # still accept unknown sources rather than drop a label
                pass
            dist = payload.get("distance", payload.get("distance_m_approx"))
            open_iv = LabelInterval(
                start_ms=ts,
                end_ms=None,
                clock_hour=int(hour),
                direction=direction,
                source=source,
                distance=dist,
            )
    if open_iv is not None:
        open_iv.end_ms = session_end_ms
        intervals.append(open_iv)
    return intervals


def direction_at(intervals: list[LabelInterval], ts_ms: int) -> str | None:
    for iv in intervals:
        end = iv.end_ms
        if iv.start_ms <= ts_ms and (end is None or ts_ms < end):
            return iv.direction
    return None


@dataclass
class FeedbackPoint:
    timestamp_ms: int
    prediction_ts: int
    verdict: str
    clock_hour: int
    direction: str
    predicted_direction: str | None = None
    weight: float = 1.0


def load_feedback_points(records_path: Path, wrong_weight: float = 2.0) -> list[FeedbackPoint]:
    """Load confirm/correct `feedback` records as point direction labels.

    Each record is tied to `prediction_ts` (the most recent prediction when
    the user tapped). Wrong verdicts are given `wrong_weight` (default 2).
    """
    points: list[FeedbackPoint] = []
    with records_path.open() as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            if rec.get("type") != "feedback":
                continue
            payload = rec.get("payload") or {}
            hour = payload.get("clock_hour")
            if hour is None:
                continue
            direction = payload.get("direction") or clock_hour_to_direction(int(hour))
            if direction not in DIRECTION_CLASSES:
                continue
            verdict = str(payload.get("verdict") or "")
            if verdict not in ("right", "wrong"):
                continue
            pred_ts = payload.get("prediction_ts")
            ts = int(rec.get("timestamp") or 0)
            points.append(
                FeedbackPoint(
                    timestamp_ms=ts,
                    prediction_ts=int(pred_ts) if pred_ts is not None else ts,
                    verdict=verdict,
                    clock_hour=int(hour),
                    direction=direction,
                    predicted_direction=payload.get("predicted_direction"),
                    weight=float(wrong_weight) if verdict == "wrong" else 1.0,
                )
            )
    points.sort(key=lambda p: p.prediction_ts)
    return points
