"""B 站标题清洗、查询计划与在线歌词候选打分匹配。"""

from __future__ import annotations

import re
import sys
from typing import Any, Iterable

from .models import (
    MATCH_THRESHOLD,
    MAX_CANDIDATES,
    MAX_DURATION_DIFF,
    MAX_QUERIES,
    NOISE_WORDS,
    TRACK_THRESHOLD,
    _ARTIST_SPLIT_RE,
    _BRACKET_RE,
    _FEAT_RE,
    _INSTRUMENTAL_TITLE_RE,
    _SEPARATOR_RE,
    _TITLE_QUOTE_RE,
    _as_float,
    _id_sort_key,
)
from .subtitles import _record_lines


def normalize_text(text: Any) -> str:
    """全角转半角 + 统一小写 + 压缩空白。"""
    if text is None:
        return ""
    chars: list[str] = []
    for char in str(text):
        code = ord(char)
        if code == 0x3000:
            chars.append(" ")
        elif 0xFF01 <= code <= 0xFF5E:
            chars.append(chr(code - 0xFEE0))
        else:
            chars.append(char)
    return re.sub(r"\s+", " ", "".join(chars)).strip().casefold()


def _strip_noise(text: str) -> str:
    for word in sorted(NOISE_WORDS, key=len, reverse=True):
        token = word.casefold()
        if re.fullmatch(r"[a-z0-9]+", token):
            text = re.sub(
                rf"(?<![a-z0-9]){re.escape(token)}(?![a-z0-9])", " ", text
            )
        else:
            text = text.replace(token, " ")
    return text


def clean_title(title: Any) -> str:
    """把 B 站标题洗成适合搜曲库的文本；《》「」『』 里的歌名要保留。"""
    text = normalize_text(title)
    text = _FEAT_RE.sub(" ", text)
    # 《起风了》→ 起风了（保留内容）；「」『』 同理，其余括号里的通常是噪声标签，整段去掉
    text = _TITLE_QUOTE_RE.sub(
        lambda match: f" {match.group(1) or match.group(2) or match.group(3)} ", text
    )
    text = _BRACKET_RE.sub(" ", text)
    text = _strip_noise(text)
    text = re.sub(r"[ \t]+", " ", text)
    text = _SEPARATOR_RE.sub(" - ", text)
    return text.strip(" -")


def title_candidates(title: Any, upper: Any = "") -> list[tuple[str, str]]:
    """生成最多三个 (歌名, 歌手) 候选；歌手为空时由调用方用 UP 主名提示。"""
    raw = str(title or "").strip()
    if not raw:
        return []

    candidates: list[tuple[str, str]] = []
    seen: set[tuple[str, str]] = set()

    def add(track: str, artist: str) -> None:
        track = track.strip()
        artist = artist.strip()
        if not track:
            return
        key = (normalize_text(track), normalize_text(artist))
        if key in seen:
            return
        seen.add(key)
        candidates.append((track, artist))

    cleaned = clean_title(raw)
    parts = [part.strip() for part in _SEPARATOR_RE.split(cleaned) if part.strip()]
    if len(parts) >= 2:
        # 常见有「歌名 - 歌手」和「歌手 - 歌名」两种写法，两种顺序都作为候选；
        # 最终由 LRCLIB 打分决定哪条可信。
        add(parts[0], parts[1])
        if normalize_text(parts[0]) != normalize_text(parts[1]):
            add(parts[1], parts[0])

    normalized = normalize_text(raw)
    quote = _TITLE_QUOTE_RE.search(normalized)
    if quote and _quote_content(quote).strip():
        outside = clean_title(_TITLE_QUOTE_RE.sub(" ", normalized))
        add(_quote_content(quote), outside)

    if not candidates and cleaned:
        add(cleaned, "")

    return candidates[:MAX_CANDIDATES]


def query_plan(
    candidates: list[tuple[str, str]], cleaned_title: str
) -> list[dict[str, str]]:
    """LRCLIB 查询计划：前两个候选带歌手、完整标题、第一个候选单独曲名。"""
    plan: list[dict[str, str]] = []

    def add(params: dict[str, str]) -> None:
        if params and params not in plan:
            plan.append(params)

    for track, artist in candidates[:2]:
        params = {"track_name": track}
        if artist:
            params["artist_name"] = artist
        add(params)
    if cleaned_title:
        add({"q": cleaned_title})
    if candidates:
        add({"track_name": candidates[0][0]})
    return plan[:MAX_QUERIES]


def similarity(left: Any, right: Any) -> float:
    """0–1：完全相等 1.0，包含 0.8，否则字符二元组 Jaccard 重合率。"""
    left_text = normalize_text(left)
    right_text = normalize_text(right)
    if not left_text or not right_text:
        return 0.0
    if left_text == right_text:
        return 1.0
    if left_text in right_text or right_text in left_text:
        return 0.8
    left_grams = {left_text[i: i + 2] for i in range(len(left_text) - 1)} or {left_text}
    right_grams = {right_text[i: i + 2] for i in range(len(right_text) - 1)} or {right_text}
    return len(left_grams & right_grams) / len(left_grams | right_grams)


def _quote_content(match: re.Match[str]) -> str:
    return match.group(1) or match.group(2) or match.group(3) or ""


def artist_score(candidate: Any, actual: Any) -> float:
    """歌手：与候选或 UP 主归一化后相等 0.9、包含 0.5，否则 0。

    歌手串可能写成 `A feat. B` / `A & B` / `A、B`：按分隔符拆成多个名字后交叉比较。
    """
    candidate_text = normalize_text(candidate)
    actual_text = normalize_text(actual)
    if not candidate_text or not actual_text:
        return 0.0
    if candidate_text == actual_text:
        return 0.9

    def components(text: str) -> list[str]:
        return [part.strip() for part in _ARTIST_SPLIT_RE.split(text) if part.strip()]

    left = components(candidate_text)
    right = components(actual_text)
    if any(a == b for a in left for b in right):
        return 0.9
    if candidate_text in actual_text or actual_text in candidate_text:
        return 0.5
    if any(a in b or b in a for a in left for b in right):
        return 0.5
    return 0.0


def duration_score(candidate_duration: Any, video_duration: Any) -> float:
    """时长差 ≤ 2s 满分，之后每多 60s 扣 1，最多扣到 0。"""
    video = _as_float(video_duration)
    candidate = _as_float(candidate_duration)
    if video <= 0 or candidate <= 0:
        return 1.0
    diff = abs(candidate - video)
    if diff <= 2:
        return 1.0
    return max(0.0, 1.0 - (diff - 2) / 60.0)


def score_record(
    record: Any,
    track: Any,
    artist: Any = "",
    upper: Any = "",
    video_duration: Any = 0,
) -> float:
    """单条 LRCLIB 记录对某个候选的得分：track*0.6 + artist*0.2 + duration*0.2。"""
    if not isinstance(record, dict):
        return 0.0
    track_part = similarity(record.get("trackName"), track)
    artist_part = 0.0
    for name in (artist, upper):
        if str(name or "").strip():
            artist_part = max(artist_part, artist_score(name, record.get("artistName")))
    return (
        track_part * 0.6
        + artist_part * 0.2
        + duration_score(record.get("duration"), video_duration) * 0.2
    )


def _duration_diff(candidate_duration: Any, video_duration: Any) -> float:
    video = _as_float(video_duration)
    candidate = _as_float(candidate_duration)
    if video <= 0 or candidate <= 0:
        return float("inf")
    return abs(candidate - video)


def _merge_record(
    existing: dict[str, Any], incoming: dict[str, Any]
) -> dict[str, Any]:
    """同一 id 被多个查询返回时，优先保留真正带歌词的那一份。"""
    for field in ("syncedLyrics", "plainLyrics"):
        if not str(existing.get(field) or "").strip() and str(
            incoming.get(field) or ""
        ).strip():
            return incoming
    return existing


def _is_instrumental(record: dict[str, Any]) -> bool:
    if record.get("instrumental"):
        return True
    return bool(_INSTRUMENTAL_TITLE_RE.search(normalize_text(record.get("trackName"))))


def _artist_conflicts(
    artist: Any, record_artist: Any, upper: Any
) -> bool:
    """标题解析出的歌手与记录歌手明确冲突时拒绝；UP 主名能对上就不算冲突。"""
    candidate_artist = normalize_text(artist)
    actual_artist = normalize_text(record_artist)
    if not candidate_artist or not actual_artist:
        return False
    if artist_score(candidate_artist, actual_artist) > 0:
        return False
    return artist_score(upper, actual_artist) <= 0


def rank_matches(
    records: Iterable[Any],
    candidates: list[tuple[str, str]],
    upper: Any = "",
    video_duration: Any = 0,
    *,
    require_lyrics: bool = True,
) -> list[tuple[dict[str, Any], float]]:
    """过滤并排序在线来源记录；第一条就是 pick_match 以前返回的最佳记录。

    ``require_lyrics=False`` 时允许没有歌词的元数据候选（在线来源先择优再取词）。
    过滤：器乐/伴奏、没有可用歌词（仅在 require_lyrics 时）、标题歌手冲突、
    时长差 > 45s。排序：总分降序 → 有同步歌词优先 → 时长更近 → id（数字按数值）小。
    """
    video = _as_float(video_duration)
    score_fn = getattr(sys.modules.get("bilimuse.lyrics"), "score_record", score_record)
    ranked: list[tuple[dict[str, Any], float, bool, float, Any]] = []
    for record in records or []:
        if not isinstance(record, dict) or _is_instrumental(record):
            continue
        lines, synced = _record_lines(record)
        if require_lyrics and not lines:
            continue
        record_duration = _as_float(record.get("duration"))
        if video > 0 and record_duration > 0 and abs(record_duration - video) > MAX_DURATION_DIFF:
            continue
        best: float | None = None
        for track, artist in candidates:
            if similarity(record.get("trackName"), track) < TRACK_THRESHOLD:
                continue
            if _artist_conflicts(artist, record.get("artistName"), upper):
                continue
            score = score_fn(record, track, artist, upper, video)
            if score < MATCH_THRESHOLD:
                continue
            if best is None or score > best:
                best = score
        if best is None:
            continue
        ranked.append(
            (
                record,
                best,
                bool(synced),
                _duration_diff(record.get("duration"), video),
                _id_sort_key(record.get("id")),
            )
        )
    ranked.sort(key=lambda item: (-item[1], not item[2], item[3], item[4]))
    return [(record, score) for record, score, _synced, _diff, _id in ranked]


def pick_match(
    records: Iterable[Any],
    candidates: list[tuple[str, str]],
    upper: Any = "",
    video_duration: Any = 0,
) -> tuple[dict[str, Any], float] | None:
    """从一批 LRCLIB 结果里挑最可信的一条；保留原签名供旧调用方使用。"""
    ranked = rank_matches(records, candidates, upper, video_duration)
    return ranked[0] if ranked else None
