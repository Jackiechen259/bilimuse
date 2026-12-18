"""歌词数据模型、常量与基础辅助函数。"""

from __future__ import annotations

import re
import threading
from dataclasses import dataclass
from typing import Any, Iterable

from .. import config

LRCLIB_API = "https://lrclib.net/api"
LRCLIB_UA = f"BiliMuse/{config.VERSION} (https://github.com/Jackiechen259/bilimuse)"

BVID_RE = re.compile(r"^[A-Za-z0-9]{1,24}$")
DEMO_BVIDS = ("DEMO0001", "DEMO0002", "DEMO0003")

MAX_LRC_BYTES = 256 * 1024
MAX_LRC_LINES = 2000
MAX_CANDIDATES = 3
MAX_QUERIES = 4
MIN_AI_LINES = 4
# 远端响应体积上限（LRCLIB / B 站字幕）：4 MB，防止异常响应占满内存
MAX_REMOTE_BYTES = 4 * 1024 * 1024

CACHE_VERSION = 3
CACHE_TTL = 30 * 24 * 3600  # 命中缓存 30 天
MISS_TTL = 6 * 3600  # 未命中缓存 6 小时

MATCH_THRESHOLD = 0.62
TRACK_THRESHOLD = 0.7
# LRCLIB 查询：每次解析最多 4 条并行，整轮总预算 7 秒
LRCLIB_CONCURRENCY = 4
LRCLIB_BUDGET = 7.0
# 查询结果内存缓存：正结果 1 小时、空结果 10 分钟，最多 128 条
SEARCH_TTL = 3600.0
SEARCH_MISS_TTL = 600.0
SEARCH_CACHE_MAX = 128
# B 站轨道探测短缓存：换源面板紧跟着解析打开时不再重复请求
BILI_TRACKS_TTL = 60.0
# 换源面板复用最近一次解析结果，避免重复探测 B 站与 LRCLIB
PROBE_SNAPSHOT_TTL = 300.0
# 视频与曲目时长差超过这个值通常不是同一版本（前奏/口白仍允许 45s 以内）
MAX_DURATION_DIFF = 45.0
# 标题里出现这些词说明是伴奏/器乐版本，即使 LRCLIB 没标 instrumental 也不用
_INSTRUMENTAL_TITLE_RE = re.compile(
    r"伴奏|纯音乐|off\s*vocal|instrumental|karaoke|(?<![a-z])inst(?![a-z])"
)

OFFSET_MIN = -30.0
OFFSET_MAX = 30.0

PIN_SOURCES = ("local", "bili", "lrclib", "netease", "qq", "demo")

PROVIDER_SOURCE_LABELS = {"netease": "网易云音乐", "qq": "QQ 音乐"}
SOURCE_PRIORITY = {"lrclib": 0, "netease": 1, "qq": 2}
ONLINE_SEARCH_BUDGET = 7.0
SEARCH_PANEL_BUDGET = 6.0
LYRIC_FETCH_BUDGET = 3.0
LYRIC_FETCH_TOP = 5
# 每个在线来源（网易云 / QQ）同时最多 2 个请求，搜索与歌词拉取共用这一上限
PROVIDER_CONCURRENCY = 2
MAX_SEARCH_RESULTS_PER_SOURCE = 5
MAX_SEARCH_RESULTS_TOTAL = 15

LRCLIB_SOURCE_LABELS = {
    "local": "本地歌词",
    "lrclib": "LRCLIB",
    "demo": "演示歌词",
}

# 时间标签：[mm:ss]、[mm:ss.x]、[mm:ss.xx]、[mm:ss.xxx]、[m:ss]
TIME_TAG_RE = re.compile(r"\[(\d{1,3}):(\d{1,2})(?:\.(\d{1,3}))?\]")
OFFSET_RE = re.compile(r"\[offset:\s*([+-]?\d+)\s*\]", re.IGNORECASE)
META_LINE_RE = re.compile(r"^\[[A-Za-z#]+:[^\]]*\]$")
# 占位内容：「♪ 音乐 ♪」「音乐」「音」
PLACEHOLDER_RE = re.compile(r"^[♪♫\s]*音乐?[♪♫\s]*$")
# B 站 AI 字幕用这些符号标出一句完整唱词的边界
MUSIC_MARKS = ("♪", "♫", "♬", "♩")

NOISE_WORDS = (
    "4K",
    "1080P",
    "60帧",
    "高音质",
    "无损",
    "官方",
    "MV",
    "PV",
    "纯享",
    "完整版",
    "现场",
    "Live",
    "中文字幕",
    "动态歌词",
    "HD",
    "HQ",
    "首播",
    "臻享",
    "花絮",
    "翻唱",
    "伴奏",
    "纯音乐",
    "合集",
    "无损音质",
)
# 标题里只去符号、保留内容的引号：《》「」『』
_TITLE_QUOTE_RE = re.compile(r"《([^》]*)》|「([^」]*)」|『([^』]*)』")
# 版本/画质标签：整段（含内容）去掉
_BRACKET_RE = re.compile(r"【[^】]*】|\[[^\]]*\]|（[^）]*）|\([^)]*\)")
# feat. 子句不属于曲名（遇到分隔符/括号即止）；前后加词边界，避免误伤 "Soft Rain"
_FEAT_RE = re.compile(
    r"(?i)(?<![a-z])(?:feat\.?|ft\.?|featuring)(?![a-z])\s+"
    r"[^)\]）】,，/、;；|\-–—]+"
)
# 歌手串里的多歌手分隔符；feat./ft. 同样要有词边界，避免拆开 "Daft Punk"
_ARTIST_SPLIT_RE = re.compile(
    r"(?i)\s*(?:(?<![a-z])(?:feat\.?|ft\.?|featuring)(?![a-z])|,|&|/|、|;|；)\s*"
)
_SEPARATOR_RE = re.compile(r"\s*[-—–－]\s*")

DEMO_LINES: tuple[tuple[int, str], ...] = (
    (2_000, "这是 45 秒的合成器演示音轨"),
    (7_000, "由本地 BTR 引擎分块并发加载"),
    (12_000, "右下角可以看到节点与实时速度"),
    (17_000, "关闭多线程，缓冲会明显变慢"),
    (22_000, "歌词来自本机演示数据"),
    (27_000, "不访问网络，也不属于任何歌曲"),
    (32_000, "打开设置可以切换四套界面风格"),
    (37_000, "按 L 可以随时收起歌词"),
)

_UNSET = object()

# 偏好文件的读改写跨线程事务：解析在 await 处挂起时，用户可能同时 POST 手动偏移
_PREFS_LOCK = threading.RLock()


class LyricsError(RuntimeError):
    """歌词内容/来源不可用（内部用，最终都降级成 status=none）。"""


@dataclass
class LyricLine:
    t: float
    text: str

    def to_dict(self) -> dict[str, Any]:
        return {"t": round(float(self.t), 3), "text": self.text}


def is_valid_bvid(bvid: Any) -> bool:
    return isinstance(bvid, str) and bool(BVID_RE.match(bvid))


def is_demo_bvid(bvid: Any) -> bool:
    return isinstance(bvid, str) and bvid in DEMO_BVIDS


def demo_lines() -> list[LyricLine]:
    return [LyricLine(millis / 1000.0, text) for millis, text in DEMO_LINES]


def clamp_offset(value: Any) -> float:
    import math

    try:
        offset = float(value)
    except (TypeError, ValueError):
        return 0.0
    if not math.isfinite(offset):
        return 0.0
    return max(OFFSET_MIN, min(OFFSET_MAX, offset))


def source_label(source: str, kind: str = "") -> str:
    if source == "bili":
        return "B 站字幕（人工）" if kind == "manual" else "B 站字幕（AI 转写）"
    if source in PROVIDER_SOURCE_LABELS:
        return PROVIDER_SOURCE_LABELS[source]
    return LRCLIB_SOURCE_LABELS.get(source, "")


def _as_float(value: Any) -> float:
    import math

    try:
        val = float(value)
    except (TypeError, ValueError):
        return 0.0
    return val if math.isfinite(val) else 0.0


def _clean_pin_text(value: Any) -> str | None:
    """pin 元数据写入前统一成去空白字符串；空串视为没有值。"""
    text = str(value).strip()
    return text or None


def _clean_pin_duration(value: Any) -> int | None:
    """pin 时长统一成非负整数；0 视为没有值（与偏好读取保持一致）。"""
    try:
        duration = int(_as_float(value))
    except (ValueError, OverflowError):
        return None
    return max(0, duration) or None


def _id_sort_key(value: Any) -> tuple[int, Any]:
    text = str(value or "")
    return (0, int(text)) if text.isdigit() else (1, text)


def _empty_available() -> dict[str, Any]:
    return {
        "local": False,
        "bili": False,
        "lrclib": False,
        "netease": False,
        "qq": False,
    }


def none_result(
    reason: str = "not_found",
    *,
    offset: float = 0.0,
    available: dict[str, Any] | None = None,
    cached: bool = False,
) -> dict[str, Any]:
    return {
        "status": "none",
        "source": "",
        "source_label": "",
        "synced": False,
        "offset": clamp_offset(offset),
        "lines": [],
        "meta": {
            "matched": None,
            "available": dict(available or _empty_available()),
            "cached": cached,
            "offset_source": "",
            "auto_offset": None,
            "auto_offset_confidence": None,
        },
        "reason": reason,
    }


def _ok_result(
    source: str,
    kind: str,
    lines: Iterable[LyricLine],
    synced: bool,
    *,
    offset: float = 0.0,
    matched: dict[str, Any] | None = None,
    available: dict[str, Any] | None = None,
    cached: bool = False,
) -> dict[str, Any]:
    return {
        "status": "ok",
        "source": source,
        "source_label": source_label(source, kind),
        "synced": bool(synced),
        "offset": clamp_offset(offset),
        "lines": [line.to_dict() for line in lines],
        "meta": {
            "matched": matched,
            "available": dict(available or _empty_available()),
            "cached": cached,
            "offset_source": "",
            "auto_offset": None,
            "auto_offset_confidence": None,
        },
        "reason": "",
    }


def _with_pin(result: dict[str, Any], prefs: dict[str, Any]) -> dict[str, Any]:
    """把当前的 pin 写进 meta；ok / none / 缓存命中都要带，前端据此展示锁定来源。"""
    pin = prefs.get("pin")
    meta = dict(result.get("meta") or {})
    meta["pin"] = dict(pin) if isinstance(pin, dict) else None
    result["meta"] = meta
    return result


def _apply_offset_source(
    result: dict[str, Any], prefs: dict[str, Any]
) -> dict[str, Any]:
    """按当前偏好写 meta.offset_source；auto_offset 等字段缺省补 null。"""
    meta = dict(result.get("meta") or {})
    mode = str(prefs.get("offset_mode") or "auto")
    if mode == "manual":
        meta["offset_source"] = "manual"
    else:
        meta["offset_source"] = "auto" if _as_float(prefs.get("offset")) else ""
    meta.setdefault("auto_offset", None)
    meta.setdefault("auto_offset_confidence", None)
    result["meta"] = meta
    return result
