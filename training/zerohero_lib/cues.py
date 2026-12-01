"""Transcript cue extraction (WhisperX wx JSON)."""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path

from zerohero_lib.config import SESSIONS, TRANSCRIPT_ROOT


@dataclass
class Cue:
    session_id: str
    phrase: str
    start_ms: int
    end_ms: int
    source: str
    confidence: float | None


WATCH_CUE_PATTERNS = [
    re.compile(r"\bon\s+top\b", re.I),
    re.compile(r"\btouching\b", re.I),
    re.compile(r"\btouch(?:ing)?\s+(?:the\s+)?watch", re.I),
    re.compile(r"\bover\s+top\b", re.I),
]
RANGE_CUE_PATTERNS = [
    re.compile(r"twenty\s+steps", re.I),
    re.compile(r"\d+\s+yards?\s+away", re.I),
    re.compile(r"ten\s+yards", re.I),
    re.compile(r"five\s+yards", re.I),
]


def _find_transcript_json(session_id: str, glob_pat: str) -> Path | None:
    for d in TRANSCRIPT_ROOT.iterdir():
        if not d.is_dir():
            continue
        if not d.name.startswith(glob_pat.rstrip("*")):
            continue
        p = d / f"{session_id}.json"
        if p.exists():
            return p
    return None


def wav_sec_to_ms(t_sec: float) -> int:
    return int(round(t_sec * 1000))


def _phrase_label(text: str, watch: bool, range_cue: bool) -> str:
    t = text.strip().lower()
    if watch:
        if "on top" in t or "over top" in t:
            return "watch_location:on_top"
        if "touch" in t:
            return "watch_location:touching"
        return "watch_location"
    if range_cue:
        return "range_cue"
    return "other"


def extract_cues(session_id: str, glob_pat: str) -> list[Cue]:
    path = _find_transcript_json(session_id, glob_pat)
    if path is None:
        return []
    data = json.loads(path.read_text())
    cues: list[Cue] = []
    seen: set[tuple[int, str]] = set()

    def add(phrase: str, start_s: float, end_s: float, conf: float | None, src: str) -> None:
        key = (wav_sec_to_ms(start_s), phrase)
        if key in seen:
            return
        seen.add(key)
        cues.append(
            Cue(
                session_id=session_id,
                phrase=phrase,
                start_ms=wav_sec_to_ms(start_s),
                end_ms=wav_sec_to_ms(end_s),
                source=src,
                confidence=conf,
            )
        )

    for seg in data.get("segments") or []:
        text = (seg.get("text") or "").strip()
        watch = any(p.search(text) for p in WATCH_CUE_PATTERNS)
        range_cue = any(p.search(text) for p in RANGE_CUE_PATTERNS)
        if watch or range_cue:
            add(
                _phrase_label(text, watch, range_cue),
                float(seg["start"]),
                float(seg["end"]),
                seg.get("avg_logprob"),
                "segment",
            )
        for w in seg.get("words") or []:
            word = (w.get("word") or "").strip()
            if not word:
                continue
            # multi-word cues are matched at segment level; word hits for touch/on
            watch_w = word.lower() in ("touching", "touch", "top") or "watch" in word.lower()
            if not watch_w:
                continue
            add(
                f"word:{word.lower()}",
                float(w["start"]),
                float(w["end"]),
                w.get("score"),
                "word",
            )

    cues.sort(key=lambda c: c.start_ms)
    return cues


def cues_for_all_sessions() -> dict[str, list[Cue]]:
    out: dict[str, list[Cue]] = {}
    for entry in SESSIONS:
        sid = entry["session_id"]
        out[sid] = extract_cues(sid, entry["transcript_glob"])
    return out