"""B 站字幕转换与歌词记录结构映射。"""

from __future__ import annotations

import re
from typing import Any, Iterable

from .lrc import parse_lrc_text
from .models import (
    LyricLine,
    MAX_LRC_LINES,
    MIN_AI_LINES,
    MUSIC_MARKS,
    PLACEHOLDER_RE,
    _as_float,
)


def _strip_music_marks(text: str) -> str:
    """去掉 AI 字幕里的 ♪ 标记，并把因此产生的多余空白压成一个空格。"""
    for mark in MUSIC_MARKS:
        text = text.replace(mark, " ")
    return re.sub(r"\s+", " ", text).strip()


def subtitle_lines(body: Iterable[Any], *, ai: bool = False) -> list[LyricLine]:
    """把字幕 JSON 的 body[{from,to,content}] 转成歌词行。

    AI 字幕是句子级碎片：相邻间隔 ≤ 0.3s、合并后 ≤ 24 字、总跨度 ≤ 8s 时
    合并成一行，时间取第一段的 from。合并后不足 4 行视为没有歌词。
    """
    segments: list[tuple[float, float, str, bool]] = []
    for item in body or []:
        if not isinstance(item, dict):
            continue
        raw = str(item.get("content") or "").strip()
        if not raw or PLACEHOLDER_RE.match(raw):
            continue
        if ai:
            # B 站 AI 字幕会把整句歌词包在 ♪ 里，这些标记只是分段提示，不该展示；
            # 带标记的段本身是一句完整的唱词，不再和相邻碎片合并。
            text = _strip_music_marks(raw)
            standalone = any(mark in raw for mark in MUSIC_MARKS)
            if not text:
                continue
        else:
            text = raw
            standalone = False
        try:
            start = max(0.0, float(item.get("from")))
        except (TypeError, ValueError):
            continue
        end = max(start, _as_float(item.get("to")))
        segments.append((round(start, 3), round(end, 3), text, standalone))
    if not segments:
        return []

    if not ai:
        seen: set[tuple[float, str]] = set()
        lines: list[LyricLine] = []
        for start, _end, text, _alone in segments:
            key = (start, text)
            if key in seen:
                continue
            seen.add(key)
            lines.append(LyricLine(start, text))
        lines.sort(key=lambda item: item.t)
        return lines[:MAX_LRC_LINES]

    merged: list[LyricLine] = []
    cur_start, cur_end, cur_text, cur_alone = segments[0]
    for start, end, text, alone in segments[1:]:
        if (
            not cur_alone
            and not alone
            and start - cur_end <= 0.3
            and len(cur_text) + len(text) <= 24
            and max(cur_end, end) - cur_start <= 8.0
        ):
            cur_text += text
            cur_end = max(cur_end, end)
            continue
        merged.append(LyricLine(cur_start, cur_text))
        cur_start, cur_end, cur_text, cur_alone = start, end, text, alone
    merged.append(LyricLine(cur_start, cur_text))
    merged.sort(key=lambda item: item.t)
    if len(merged) < MIN_AI_LINES:
        return []
    return merged[:MAX_LRC_LINES]


def _bili_kind(tracks: Iterable[Any] | None) -> str:
    """人工字幕优先；没有人工时看有没有 AI 中文轨道。"""
    manual = False
    ai = False
    for track in tracks or []:
        if not isinstance(track, dict):
            continue
        lan = str(track.get("lan") or "")
        if lan.startswith("ai-"):
            ai = True
        else:
            manual = True
    if manual:
        return "manual"
    return "ai" if ai else ""


def _pick_bili_tracks(
    tracks: Iterable[Any] | None,
) -> tuple[dict[str, Any] | None, dict[str, Any] | None]:
    """人工字幕优先，AI 里再优先 ai-zh（契约要求），其余 ai-* 兜底。"""
    manual = None
    ai_zh = None
    ai_other = None
    for track in tracks or []:
        if not isinstance(track, dict):
            continue
        lan = str(track.get("lan") or "")
        if not lan.startswith("ai-"):
            if manual is None:
                manual = track
            continue
        if lan == "ai-zh":
            if ai_zh is None:
                ai_zh = track
        elif ai_other is None:
            ai_other = track
    return manual, ai_zh or ai_other


def _record_lines(record: dict[str, Any]) -> tuple[list[LyricLine], bool]:
    synced_text = record.get("syncedLyrics")
    if isinstance(synced_text, str) and synced_text.strip():
        try:
            lines, synced = parse_lrc_text(synced_text)
        except ValueError:
            lines, synced = [], False
        if lines:
            return lines, synced
    plain = record.get("plainLyrics")
    if isinstance(plain, str) and plain.strip():
        lines = [
            LyricLine(float(index), part.strip())
            for index, part in enumerate(plain.splitlines())
            if part.strip()
        ]
        if lines:
            return lines[:MAX_LRC_LINES], False
    return [], False


def _matched(record: dict[str, Any]) -> dict[str, Any]:
    return {
        "source": str(record.get("source") or "lrclib"),
        "id": str(record.get("id") or ""),
        "track": str(record.get("trackName") or ""),
        "artist": str(record.get("artistName") or ""),
        "duration": int(_as_float(record.get("duration"))),
    }


def _search_items(
    records: Iterable[Any], source: str, limit: int
) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    # 先过滤再截断：非 dict 的脏数据不能占掉每个来源的名额
    for record in [item for item in records or [] if isinstance(item, dict)][:limit]:
        items.append(
            {
                "source": source,
                "id": str(record.get("id") or ""),
                "track": str(record.get("trackName") or ""),
                "artist": str(record.get("artistName") or ""),
                "album": str(record.get("albumName") or ""),
                "duration": int(_as_float(record.get("duration"))),
                "instrumental": bool(record.get("instrumental")),
                "synced": bool(str(record.get("syncedLyrics") or "").strip()),
            }
        )
    return items
