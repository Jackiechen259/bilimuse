"""LRC 歌词解码与解析。"""

from __future__ import annotations

import re
from pathlib import Path

from .models import (
    LyricLine,
    MAX_LRC_BYTES,
    MAX_LRC_LINES,
    META_LINE_RE,
    OFFSET_RE,
    TIME_TAG_RE,
)


def decode_lrc(raw: bytes) -> str:
    """编码回退：utf-8-sig → gbk → utf-8(replace)。"""
    for encoding in ("utf-8-sig", "gbk"):
        try:
            return raw.decode(encoding)
        except (UnicodeDecodeError, LookupError):
            continue
    return raw.decode("utf-8", errors="replace")


def _tag_seconds(match: re.Match[str]) -> float:
    minutes = int(match.group(1))
    seconds = int(match.group(2))
    fraction = match.group(3) or ""
    millis = int(fraction) / (10 ** len(fraction)) if fraction else 0.0
    return minutes * 60 + seconds + millis


def _blank_kept_indexes(texts: list[str]) -> list[int]:
    """保留文本索引：中间连续空行最多 2 个，首尾空行全部裁掉。"""
    kept: list[int] = []
    blank_run = 0
    for index, text in enumerate(texts):
        if text:
            blank_run = 0
            kept.append(index)
        else:
            blank_run += 1
            if blank_run <= 2:
                kept.append(index)
    while kept and not texts[kept[0]]:
        kept.pop(0)
    while kept and not texts[kept[-1]]:
        kept.pop()
    return kept


def _trim_blank_lines(lines: list[LyricLine]) -> list[LyricLine]:
    """裁掉首尾空行，中间连续空行最多保留 2 个（参与滚动）。"""
    return [
        lines[index] for index in _blank_kept_indexes([line.text for line in lines])
    ]


def parse_lrc_text(text: str) -> tuple[list[LyricLine], bool]:
    """解析 LRC，返回 (按时间升序去重的行, 是否带时间轴)。"""
    if not isinstance(text, str):
        return [], False
    text = text.lstrip("\ufeff")

    offset_seconds = 0.0
    offsets = OFFSET_RE.findall(text)
    if offsets:
        try:
            offset_seconds = int(offsets[-1]) / 1000.0
        except (TypeError, ValueError):
            offset_seconds = 0.0

    timed: list[tuple[float, str]] = []
    plain: list[str] = []
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            # 保留空行（同步歌词里空行参与滚动；纯文本歌词同样按行展示）
            plain.append("")
            continue
        if line.startswith("#"):
            continue
        matches = list(TIME_TAG_RE.finditer(line))
        if matches:
            lyric = line[matches[-1].end():].strip()
            for match in matches:
                timed.append((_tag_seconds(match) + offset_seconds, lyric))
            continue
        if META_LINE_RE.match(line):
            continue
        plain.append(line)

    if not timed:
        # 没有任何时间标签：静态歌词，按行原样展示（t 只是序号占位）
        kept = [plain[index] for index in _blank_kept_indexes(plain)]
        return [LyricLine(float(index), lyric) for index, lyric in enumerate(kept)], False

    seen: set[tuple[float, str]] = set()
    lines: list[LyricLine] = []
    for raw_time, lyric in timed:
        t = max(0.0, round(raw_time, 3))
        key = (t, lyric)
        if key in seen:
            continue
        seen.add(key)
        lines.append(LyricLine(t, lyric))
    lines.sort(key=lambda item: item.t)
    return _trim_blank_lines(lines)[:MAX_LRC_LINES], True


def parse_lrc_bytes(raw: bytes) -> tuple[list[LyricLine], bool]:
    if len(raw) > MAX_LRC_BYTES:
        raise ValueError("歌词文件超过 256 KB")
    return parse_lrc_text(decode_lrc(raw))


def parse_lrc_file(path: Path) -> tuple[list[LyricLine], bool]:
    return parse_lrc_bytes(Path(path).read_bytes())
