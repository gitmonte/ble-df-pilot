"""Spoken watch clock-position cues → direction labels.

12 / facing the watch = ahead, 3 / right = right, 6 = behind, 9 / left = left.
These phrases were NOT used by train_30hz.py; labels there came from GPS bearing
minus phone heading. Arrow-position reports are observations, not labels.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path

from zerohero_lib.config import SESSIONS, TRANSCRIPT_ROOT


# 12 = ahead, 3 = right, 6 = behind, 9 = left, relative to phone heading.
CLOCK_TO_DIR = {
    "12": "ahead",
    "twelve": "ahead",
    "3": "right",
    "three": "right",
    "6": "behind",
    "six": "behind",
    "9": "left",
    "nine": "left",
}

# Close a state when the walker changes geometry without a new clock call.
TURN_RE = re.compile(
    r"\b(walking past|walk past|turning around|turning to the right|turning to the left|"
    r"completed the 180|do(?:ing)? a 180|i'?m going to do\s+180)\b",
    re.I,
)

WATCH_CLOCK_RE = re.compile(
    r"\bwatch(?:es)?\s+(?:is |will be |is still |still )?(?:at |to )?(?:my |the |to the )?"
    r"(12|twelve|3|three|6|six|9|nine)(?:\s*o'?clock)?\b",
    re.I,
)
WATCH_AT_CLOCK_SHORT_RE = re.compile(
    r"\bwatch\s+at\s+(?:my |the )?(12|twelve|3|three|6|six|9|nine)(?:\s*o'?clock)?\b",
    re.I,
)
WATCH_RIGHT_RE = re.compile(
    r"\bwatch\s+(?:is\s+)?(?:kind of\s+)?off to my right\b",
    re.I,
)
WATCH_LEFT_RE = re.compile(
    r"\bwatch\s+(?:is\s+)?(?:kind of\s+)?off to my left\b",
    re.I,
)
# "Watch is at the direction of the arrow, but the arrow maintained nine o'clock"
WATCH_ALONG_ARROW_CLOCK_RE = re.compile(
    r"\bwatch is at the direction of the arrow\b.*\b(12|twelve|3|three|6|six|9|nine)\s*o'?clock",
    re.I,
)
FACING_WATCH_RE = re.compile(
    r"\b(?:i'?m |i am )?(?:still |just |keep |keep on |gonna |going to )?(?:facing|face) the watch\b",
    re.I,
)
FACING_TWELVE_RE = re.compile(
    r"\b(?:i'?m |i am )?facing the (12|twelve)\b",
    re.I,
)
PHONE_AT_TWELVE_WITH_WATCH_RE = re.compile(
    r"\b(?:phone (?:will be |at )(?:the |my )?(12|twelve)|"
    r"watch will be at my (12|twelve)|"
    r"keep the phone with the watch at the (12|twelve)|"
    r"touching the watch with the phone at the (12|twelve)|"
    r"top of the phone is facing the (12|twelve))\b",
    re.I,
)
ARROW_SUBJECT_RE = re.compile(
    r"\b(arrow|direction finding|it'?s still at the|it went back to|updated to)\b",
    re.I,
)


@dataclass
class VoiceDirCue:
    session_id: str
    start_ms: int
    end_ms: int
    direction: str | None  # None = state-clearing turn
    phrase: str
    kind: str  # watch_clock, facing_watch, watch_right, persist_twelve, turn, skipped_arrow


def _transcript_path(session_id: str, glob_pat: str) -> Path | None:
    for d in TRANSCRIPT_ROOT.iterdir():
        if not d.is_dir():
            continue
        if not d.name.startswith(glob_pat.rstrip("*")):
            continue
        p = d / f"{session_id}.json"
        if p.exists():
            return p
    return None


def load_segments(session_id: str, glob_pat: str) -> list[dict]:
    path = _transcript_path(session_id, glob_pat)
    if path is None:
        return []
    data = json.loads(path.read_text())
    return data.get("segments") or []


def _dir_from_clock_token(tok: str) -> str | None:
    return CLOCK_TO_DIR.get(tok.lower())


def classify_segment(text: str) -> list[tuple[str, str | None]]:
    """Return list of (kind, direction_or_none) for a transcript segment."""
    t = " ".join((text or "").strip().split())
    if not t:
        return []
    low = t.lower()
    out: list[tuple[str, str | None]] = []

    # Arrow-only reports should not become labels, unless a watch-position
    # pattern also clearly appears (e.g. "watch is at 12. Arrow still at 6").
    arrowish = bool(
        re.search(r"\b(arrow|direction finding)\b", low)
        and not re.search(r"\bwatch is at\b|\bwatch at my\b|\bwatch at the\b|\bfacing the watch\b", low)
    )

    m_along = WATCH_ALONG_ARROW_CLOCK_RE.search(t)
    if m_along:
        d = _dir_from_clock_token(m_along.group(1))
        if d:
            out.append(("watch_along_arrow_clock", d))

    for rex in (WATCH_CLOCK_RE, WATCH_AT_CLOCK_SHORT_RE):
        for m in rex.finditer(t):
            # skip if this match is clearly about the arrow's clock, not the watch
            window = low[max(0, m.start() - 40) : m.end() + 10]
            if re.search(r"\barrow\b", window) and "watch" not in window:
                continue
            d = _dir_from_clock_token(m.group(1))
            if d:
                key = ("watch_clock", d)
                if key not in out:
                    out.append(key)

    if WATCH_RIGHT_RE.search(t):
        out.append(("watch_right", "right"))
    if WATCH_LEFT_RE.search(t):
        out.append(("watch_left", "left"))

    if FACING_TWELVE_RE.search(t):
        out.append(("facing_twelve", "ahead"))
    # "facing the watch is kind of off to my right" is right, already captured
    elif FACING_WATCH_RE.search(t) and not WATCH_RIGHT_RE.search(t) and not WATCH_LEFT_RE.search(t):
        out.append(("facing_watch", "ahead"))

    if PHONE_AT_TWELVE_WITH_WATCH_RE.search(t):
        out.append(("persist_twelve", "ahead"))

    if TURN_RE.search(t) and not out:
        out.append(("turn", None))

    if arrowish and not out:
        out.append(("skipped_arrow", None))

    return out


def cues_for_session(session_id: str, glob_pat: str) -> list[VoiceDirCue]:
    cues: list[VoiceDirCue] = []
    for seg in load_segments(session_id, glob_pat):
        text = (seg.get("text") or "").strip()
        start_ms = int(round(float(seg.get("start") or 0) * 1000))
        end_ms = int(round(float(seg.get("end") or 0) * 1000))
        for kind, direction in classify_segment(text):
            cues.append(
                VoiceDirCue(
                    session_id=session_id,
                    start_ms=start_ms,
                    end_ms=end_ms,
                    direction=direction,
                    phrase=text,
                    kind=kind,
                )
            )
    cues.sort(key=lambda c: (c.start_ms, c.end_ms, c.kind))
    return cues


@dataclass
class VoiceInterval:
    session_id: str
    start_ms: int
    end_ms: int
    direction: str
    phrases: list[str]


def intervals_for_session(session_id: str, glob_pat: str, session_end_ms: int | None = None) -> list[VoiceInterval]:
    """State machine: a watch-position call holds until the next call or a turn."""
    cues = cues_for_session(session_id, glob_pat)
    intervals: list[VoiceInterval] = []
    cur_dir: str | None = None
    cur_start = 0
    phrases: list[str] = []

    def close(at_ms: int) -> None:
        nonlocal cur_dir, phrases
        if cur_dir is None:
            phrases = []
            return
        end = max(at_ms, cur_start)
        if end > cur_start:
            intervals.append(
                VoiceInterval(
                    session_id=session_id,
                    start_ms=cur_start,
                    end_ms=end,
                    direction=cur_dir,
                    phrases=list(phrases),
                )
            )
        cur_dir = None
        phrases = []

    for c in cues:
        if c.kind == "skipped_arrow":
            continue
        if c.direction is None:
            close(c.start_ms)
            continue
        if cur_dir == c.direction:
            phrases.append(c.phrase)
            continue
        close(c.start_ms)
        cur_dir = c.direction
        cur_start = c.start_ms
        phrases = [c.phrase]

    if cur_dir is not None:
        # Hold a little past the last phrase so late windows are included,
        # but do not run past session_end if known.
        hold = cues[-1].end_ms + 8000 if cues else cur_start
        if session_end_ms is not None:
            hold = min(hold, session_end_ms)
        close(hold)

    # Merge adjacent same-direction intervals (e.g. turn that didn't actually change)
    merged: list[VoiceInterval] = []
    for iv in intervals:
        if merged and merged[-1].direction == iv.direction and iv.start_ms <= merged[-1].end_ms + 1:
            merged[-1] = VoiceInterval(
                session_id=session_id,
                start_ms=merged[-1].start_ms,
                end_ms=max(merged[-1].end_ms, iv.end_ms),
                direction=iv.direction,
                phrases=merged[-1].phrases + [p for p in iv.phrases if p not in merged[-1].phrases],
            )
        else:
            merged.append(iv)
    return merged


def direction_at(intervals: list[VoiceInterval], ts_ms: int) -> str | None:
    for iv in intervals:
        if iv.start_ms <= ts_ms < iv.end_ms:
            return iv.direction
    return None


def all_session_entries() -> list[dict]:
    return list(SESSIONS)
