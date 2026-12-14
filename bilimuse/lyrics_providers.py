"""网易云音乐与 QQ 音乐歌词来源。

两者都是非官方网页接口，只作为 best-effort 来源：结构或接口变化、响应无法
解析等本地可判定的失败抛 ProviderError；网络传输错误与非 404 的 HTTP 状态
错误保持 httpx 异常原样向上传递。LyricsService 会分别归类，最终都降级成该
来源不可用。
"""

from __future__ import annotations

import base64
import binascii
import re
from dataclasses import dataclass
from typing import Any, Protocol

import httpx

from . import config

NETEASE_SEARCH_URL = "https://music.163.com/api/search/get"
NETEASE_LYRIC_URL = "https://music.163.com/api/song/lyric"
NETEASE_HEADERS = {"Referer": "https://music.163.com/", "Cookie": "os=pc"}
QQ_MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
QQ_HEADERS = {"Referer": "https://y.qq.com/"}
MAX_PROVIDER_BYTES = 4 * 1024 * 1024
NETEASE_ID_RE = re.compile(r"^\d{1,20}$")
QQ_MID_RE = re.compile(r"^[A-Za-z0-9]{5,32}$")
PROVIDER_SOURCES = ("netease", "qq")


class ProviderError(RuntimeError):
    """歌词来源本轮不可用。"""


@dataclass
class ProviderTrack:
    source: str
    id: str
    track: str
    artist: str = ""
    album: str = ""
    duration: float = 0.0
    instrumental: bool = False
    synced_lyrics: str = ""
    plain_lyrics: str = ""

    def record(self) -> dict[str, Any]:
        return {
            "source": self.source,
            "id": self.id,
            "trackName": self.track,
            "artistName": self.artist,
            "albumName": self.album,
            "duration": max(0.0, float(self.duration)),
            "instrumental": bool(self.instrumental),
            "syncedLyrics": self.synced_lyrics,
            "plainLyrics": self.plain_lyrics,
        }


class LyricsProvider(Protocol):
    source: str

    async def search(self, keyword: str) -> list[ProviderTrack]: ...

    async def lyric(self, track: ProviderTrack) -> str | None: ...


def valid_source_id(source: str, value: Any) -> bool:
    text = str(value or "")
    if source in {"lrclib", "netease"}:
        return bool(NETEASE_ID_RE.match(text))
    if source == "bili":
        # B 站字幕轨道 id 是整数，非数字会在解析时 int() 失败、污染整轮解析。
        return bool(NETEASE_ID_RE.match(text))
    if source == "qq":
        return bool(QQ_MID_RE.match(text))
    if source in {"local", "demo"}:
        return True
    return False


def search_keywords(
    candidates: list[tuple[str, str]], cleaned_title: str = "", *, limit: int = 3
) -> list[str]:
    """候选 1、候选 1 曲名、清洗后完整标题；去重后最多 3 条。"""
    keywords: list[str] = []
    seen: set[str] = set()

    def add(value: Any) -> None:
        text = " ".join(str(value or "").split())
        if not text:
            return
        key = text.casefold()
        if key in seen:
            return
        seen.add(key)
        keywords.append(text)

    for track, artist in candidates[:1]:
        add(f"{track} {artist}" if artist else track)
        add(track)
    add(cleaned_title)
    return keywords[:limit]


def _json(response: httpx.Response, label: str) -> Any:
    if len(response.content) > MAX_PROVIDER_BYTES:
        raise ProviderError(f"{label} 返回内容过大")
    if response.status_code == 404:
        return None
    response.raise_for_status()
    try:
        return response.json()
    except ValueError as exc:
        raise ProviderError(f"{label} 返回了无法解析的内容") from exc


def _headers(extra: dict[str, str]) -> dict[str, str]:
    return {"User-Agent": config.UA, "Accept": "application/json", **extra}


class NeteaseProvider:
    source = "netease"

    def __init__(self, http: httpx.AsyncClient | None) -> None:
        self.http = http

    async def search(self, keyword: str) -> list[ProviderTrack]:
        if self.http is None:
            raise ProviderError("网易云不可用")
        response = await self.http.get(
            NETEASE_SEARCH_URL,
            params={"s": keyword, "type": "1", "limit": "10", "offset": "0"},
            headers=_headers(NETEASE_HEADERS),
        )
        data = _json(response, "网易云")
        result = data.get("result") if isinstance(data, dict) else None
        if not isinstance(result, dict):
            # 缺少 os=pc 等情况下会返回 {"result": "<密文>"}，按未命中处理。
            return []
        songs = result.get("songs")
        if not isinstance(songs, list):
            return []
        tracks: list[ProviderTrack] = []
        for song in songs:
            if not isinstance(song, dict):
                continue
            song_id = str(song.get("id") or "")
            name = str(song.get("name") or "").strip()
            if not NETEASE_ID_RE.match(song_id) or not name:
                continue
            artists = song.get("artists")
            artist = "/".join(
                str(item.get("name") or "").strip()
                for item in artists
                if isinstance(item, dict) and str(item.get("name") or "").strip()
            ) if isinstance(artists, list) else ""
            album = song.get("album")
            album_name = str(album.get("name") or "") if isinstance(album, dict) else ""
            try:
                duration = max(0.0, float(song.get("duration") or 0) / 1000.0)
            except (TypeError, ValueError):
                duration = 0.0
            tracks.append(
                ProviderTrack(
                    source=self.source,
                    id=song_id,
                    track=name,
                    artist=artist,
                    album=album_name,
                    duration=duration,
                )
            )
        return tracks

    async def lyric(self, track: ProviderTrack) -> str | None:
        if self.http is None:
            raise ProviderError("网易云不可用")
        if not NETEASE_ID_RE.match(track.id):
            raise ProviderError("网易云 id 不合法")
        response = await self.http.get(
            NETEASE_LYRIC_URL,
            params={"id": track.id, "lv": "-1", "kv": "-1", "tv": "-1"},
            headers=_headers(NETEASE_HEADERS),
        )
        data = _json(response, "网易云")
        if not isinstance(data, dict):
            return None
        if data.get("nolyric") or data.get("uncollected"):
            return None
        lrc = data.get("lrc")
        text = lrc.get("lyric") if isinstance(lrc, dict) else ""
        text = str(text or "").strip()
        return text or None


class QQMusicProvider:
    source = "qq"

    def __init__(self, http: httpx.AsyncClient | None) -> None:
        self.http = http

    @staticmethod
    def _payload(method: str, module: str, param: dict[str, Any]) -> dict[str, Any]:
        return {
            "comm": {"ct": "19", "cv": "1859", "uin": "0"},
            "req": {"method": method, "module": module, "param": param},
        }

    async def search(self, keyword: str) -> list[ProviderTrack]:
        if self.http is None:
            raise ProviderError("QQ 音乐不可用")
        response = await self.http.post(
            QQ_MUSICU_URL,
            json=self._payload(
                "DoSearchForQQMusicDesktop",
                "music.search.SearchCgiService",
                {
                    "grp": 1,
                    "num_per_page": 10,
                    "page_num": 1,
                    "query": keyword,
                    "search_type": 0,
                },
            ),
            headers=_headers(QQ_HEADERS),
        )
        data = _json(response, "QQ 音乐")
        try:
            songs = data["req"]["data"]["body"]["song"]["list"]
        except (KeyError, TypeError):
            return []
        if not isinstance(songs, list):
            return []
        tracks: list[ProviderTrack] = []
        for song in songs:
            if not isinstance(song, dict):
                continue
            mid = str(song.get("mid") or "")
            title = str(song.get("title") or "").strip()
            if not QQ_MID_RE.match(mid) or not title:
                continue
            singers = song.get("singer")
            artist = "/".join(
                str(item.get("name") or "").strip()
                for item in singers
                if isinstance(item, dict) and str(item.get("name") or "").strip()
            ) if isinstance(singers, list) else ""
            album = song.get("album")
            album_name = str(album.get("name") or "") if isinstance(album, dict) else ""
            try:
                duration = max(0.0, float(song.get("interval") or 0))
            except (TypeError, ValueError):
                duration = 0.0
            tracks.append(
                ProviderTrack(
                    source=self.source,
                    id=mid,
                    track=title,
                    artist=artist,
                    album=album_name,
                    duration=duration,
                )
            )
        return tracks

    async def lyric(self, track: ProviderTrack) -> str | None:
        if self.http is None:
            raise ProviderError("QQ 音乐不可用")
        if not QQ_MID_RE.match(track.id):
            raise ProviderError("QQ 音乐 id 不合法")
        response = await self.http.post(
            QQ_MUSICU_URL,
            json=self._payload(
                "GetPlayLyricInfo",
                "music.musichallSong.PlayLyricInfo",
                {"songMid": track.id, "format": 1},
            ),
            headers=_headers(QQ_HEADERS),
        )
        data = _json(response, "QQ 音乐")
        try:
            encoded = data["req"]["data"]["lyric"]
        except (KeyError, TypeError):
            return None
        if not isinstance(encoded, str) or not encoded.strip():
            return None
        try:
            # 严格解码：非法字符 / 填充错误直接判为本轮不可用，不做静默容错。
            raw = base64.b64decode(encoded, validate=True)
        except (binascii.Error, ValueError, TypeError) as exc:
            raise ProviderError("QQ 音乐歌词解码失败") from exc
        text = raw.decode("utf-8", errors="replace").strip()
        return text or None
