# 新增网易云 / QQ 歌词源（服务端 + 网页/桌面）实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 Python 服务端与网页 / 桌面端接入网易云音乐和 QQ 音乐歌词源，并在没有 B 站人工字幕时让 LRCLIB、网易云、QQ 并行搜索、按统一分数择优。

**Architecture:** 新增 `bilimuse/lyrics_providers.py` 封装两家的搜索与歌词下载，统一成 LRCLIB 形状的记录；`LyricsService` 负责并行编排、跨来源排序、前 5 条歌词拉取、pin / 缓存 / 设置；FastAPI 只做参数与响应转换；网页端增加来源徽标、分组搜索与两个设置开关。安卓端在独立计划 `2026-11-26-lyrics-providers-android.md` 中实现同一套语义。

**Tech Stack:** Python 3.10+、httpx、FastAPI / Pydantic、pytest（asyncio_mode=auto）、原生 JS。

## Global Constraints

- 不新增第三方依赖；只用 httpx 与标准库。
- 所有来源的候选 id 一律字符串：LRCLIB / 网易云为数字字符串，QQ 为 `mid`；接口接受数字或字符串输入，内部统一字符串。
- 来源常量：`lrclib`、`netease`、`qq`；标签：`LRCLIB`、`网易云音乐`、`QQ 音乐`。
- 设置键：`lyrics_netease`、`lyrics_qq`，默认 `true`；`lyrics_online` 仍是在线总开关。
- 在线搜索阶段预算 7 秒；歌词拉取阶段预算 3 秒；每来源最多 3 个关键词；前 5 条候选拉取歌词。
- 单请求 6 秒超时、不重试、响应体上限 4 MB；429 / 5xx / 结构异常只让该来源本轮不可用。
- 隐私：网易云 / QQ 只用独立客户端；只发清洗后的歌名 / 歌手；请求头只允许 `User-Agent`、`Referer`、网易云固定 `Cookie: os=pc`。
- 歌词永远不影响播放；所有远端错误降级为 `status=none`。
- 测试全部离线（httpx.MockTransport 或 monkeypatch），不访问真实网络。

---

### Task 1: 歌词来源客户端（网易云 + QQ）

**Files:**
- Create: `bilimuse/lyrics_providers.py`
- Test: `tests/test_lyrics_providers.py`

**Interfaces:**
- Consumes: `config.UA`
- Produces:
  - `ProviderError(RuntimeError)`
  - `ProviderTrack(source: str, id: str, track: str, artist: str = "", album: str = "", duration: float = 0.0, instrumental: bool = False, synced_lyrics: str = "", plain_lyrics: str = "").record() -> dict`
  - `LyricsProvider`（Protocol：`source`, `async search(keyword) -> list[ProviderTrack]`, `async lyric(track) -> str | None`）
  - `NeteaseProvider(http)`, `QQMusicProvider(http)`
  - `search_keywords(candidates, cleaned_title="", limit=3) -> list[str]`
  - `valid_source_id(source: str, value: Any) -> bool`

- [ ] **Step 1: 写网易云与 QQ 的失败测试**

创建 `tests/test_lyrics_providers.py`：

```python
"""网易云 / QQ 歌词来源客户端测试（全部离线）。"""

from __future__ import annotations

import base64
import json

import httpx
import pytest

from bilimuse import lyrics_providers as providers


def make_client(handler) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler), timeout=2.0)


async def test_netease_search_normalizes_song():
    async def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/search/get"
        assert request.url.params["s"] == "夜航星 不才"
        assert request.headers["cookie"] == "os=pc"
        assert request.headers["referer"] == "https://music.163.com/"
        return httpx.Response(
            200,
            json={
                "result": {
                    "songs": [
                        {
                            "id": 1910486894,
                            "name": "夜航星 (Night Voyager)",
                            "artists": [{"name": "不才"}, {"name": "三体"}],
                            "album": {"name": "夜航星"},
                            "duration": 302027,
                        }
                    ]
                }
            },
        )

    async with make_client(handler) as client:
        tracks = await providers.NeteaseProvider(client).search("夜航星 不才")
    assert len(tracks) == 1
    assert tracks[0].source == "netease"
    assert tracks[0].id == "1910486894"
    assert tracks[0].track == "夜航星 (Night Voyager)"
    assert tracks[0].artist == "不才/三体"
    assert tracks[0].album == "夜航星"
    assert tracks[0].duration == pytest.approx(302.027)


async def test_netease_encrypted_response_is_empty_miss():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"result": "<hex>"})

    async with make_client(handler) as client:
        tracks = await providers.NeteaseProvider(client).search("夜航星")
    assert tracks == []


async def test_netease_lyric_returns_lrc_and_respects_nolyric():
    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.params["id"] == "1":
            return httpx.Response(
                200,
                json={"lrc": {"lyric": "[00:01.00]夜航星\n[00:02.00]第二行"}},
            )
        return httpx.Response(200, json={"nolyric": True})

    async with make_client(handler) as client:
        provider = providers.NeteaseProvider(client)
        text = await provider.lyric(
            providers.ProviderTrack(source="netease", id="1", track="夜航星")
        )
        empty = await provider.lyric(
            providers.ProviderTrack(source="netease", id="2", track="夜航星")
        )
    assert text == "[00:01.00]夜航星\n[00:02.00]第二行"
    assert empty is None


async def test_qq_search_normalizes_mid_and_interval():
    async def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "POST"
        body = json.loads(request.content)
        assert body["req"]["method"] == "DoSearchForQQMusicDesktop"
        assert body["req"]["param"]["query"] == "夜航星 不才"
        assert request.headers["referer"] == "https://y.qq.com/"
        return httpx.Response(
            200,
            json={
                "req": {
                    "code": 0,
                    "data": {
                        "body": {
                            "song": {
                                "list": [
                                    {
                                        "mid": "001HGu5r2X2t6f",
                                        "title": "夜航星 (Night Voyager)",
                                        "singer": [{"name": "不才"}],
                                        "album": {"name": "夜航星"},
                                        "interval": 303,
                                    }
                                ]
                            }
                        }
                    },
                }
            },
        )

    async with make_client(handler) as client:
        tracks = await providers.QQMusicProvider(client).search("夜航星 不才")
    assert len(tracks) == 1
    assert tracks[0].source == "qq"
    assert tracks[0].id == "001HGu5r2X2t6f"
    assert tracks[0].duration == 303.0


async def test_qq_lyric_decodes_base64():
    lrc = "[00:01.00]夜航星\n[00:02.00]第二行"
    encoded = base64.b64encode(lrc.encode("utf-8")).decode("ascii")

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        assert body["req"]["method"] == "GetPlayLyricInfo"
        assert body["req"]["param"]["songMid"] == "001HGu5r2X2t6f"
        return httpx.Response(200, json={"req": {"code": 0, "data": {"lyric": encoded}}})

    async with make_client(handler) as client:
        text = await providers.QQMusicProvider(client).lyric(
            providers.ProviderTrack(source="qq", id="001HGu5r2X2t6f", track="夜航星")
        )
    assert text == lrc


async def test_qq_empty_lyric_is_none():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"req": {"code": 0, "data": {"lyric": ""}}})

    async with make_client(handler) as client:
        text = await providers.QQMusicProvider(client).lyric(
            providers.ProviderTrack(source="qq", id="001HGu5r2X2t6f", track="夜航星")
        )
    assert text is None


def test_search_keywords_are_deduped_and_capped():
    keywords = providers.search_keywords(
        [("夜航星", "不才"), ("不才", "夜航星")],
        "夜航星 不才",
    )
    assert keywords == ["夜航星 不才", "夜航星"]


def test_valid_source_id():
    assert providers.valid_source_id("lrclib", "31664182")
    assert providers.valid_source_id("netease", "1910486894")
    assert providers.valid_source_id("qq", "001HGu5r2X2t6f")
    assert not providers.valid_source_id("qq", "../../etc")
    assert not providers.valid_source_id("netease", "abc")
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py -q`
Expected: FAIL，`ModuleNotFoundError: No module named 'bilimuse.lyrics_providers'`

- [ ] **Step 3: 实现 `bilimuse/lyrics_providers.py`**

```python
"""网易云音乐与 QQ 音乐歌词来源。

两者都是非官方网页接口，只作为 best-effort 来源：网络、结构或接口变化都抛
ProviderError，由 LyricsService 降级成该来源不可用。
"""

from __future__ import annotations

import base64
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
    if source == "qq":
        return bool(QQ_MID_RE.match(text))
    return True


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
            raw = base64.b64decode(encoded, validate=False)
        except (ValueError, TypeError) as exc:
            raise ProviderError("QQ 音乐歌词解码失败") from exc
        text = raw.decode("utf-8", errors="replace").strip()
        return text or None
```

- [ ] **Step 4: 运行测试，确认通过**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py -q`
Expected: PASS（7 passed）

- [ ] **Step 5: 提交**

```bash
git add bilimuse/lyrics_providers.py tests/test_lyrics_providers.py
git commit -m "feat(lyrics): 新增网易云与 QQ 音乐来源客户端"
```

---

### Task 2: 服务端并行搜索与跨来源择优

**Files:**
- Modify: `bilimuse/lyrics.py`
- Test: `tests/test_lyrics_providers.py`（追加）、`tests/test_lyrics.py`（更新既有断言）

**Interfaces:**
- Consumes: Task 1 的 `NeteaseProvider` / `QQMusicProvider` / `ProviderTrack` / `search_keywords` / `ProviderError`
- Produces:
  - `LyricsService(..., providers: dict[str, LyricsProvider] | None = None)`
  - `_search_all_online(candidates, cleaned_title, upper, video_duration, refresh=False) -> tuple[list[tuple[dict, float]], bool, bool]`
  - `_online_ranked(...) -> tuple[list[tuple[dict, float]], bool, bool]`
  - `_record_result(record, available) -> dict | None`
  - `source_label` 支持 `netease` / `qq`
  - `_matched(record)` 返回 `{"source", "id", "track", "artist", "duration"}`

- [ ] **Step 1: 追加跨来源排序的失败测试**

在 `tests/test_lyrics_providers.py` 末尾追加：

```python
from bilimuse import config, lyrics


class FakeProvider:
    def __init__(self, source, tracks=(), lyric_text=None):
        self.source = source
        self.tracks = list(tracks)
        self.lyric_text = lyric_text
        self.searches: list[str] = []
        self.lyric_ids: list[str] = []

    async def search(self, keyword: str):
        self.searches.append(keyword)
        return list(self.tracks)

    async def lyric(self, track):
        self.lyric_ids.append(track.id)
        return self.lyric_text


def provider_track(source, track_id, track, artist, duration, lyrics=None):
    return providers.ProviderTrack(
        source=source,
        id=track_id,
        track=track,
        artist=artist,
        duration=duration,
        synced_lyrics=lyrics or "",
    )


def online_service(tmp_path, monkeypatch, **fake_providers):
    monkeypatch.setattr(config.settings, "lyrics_online", True)
    monkeypatch.setattr(config.settings, "lyrics_bili", False)
    monkeypatch.setattr(config.settings, "lyrics_netease", True)
    monkeypatch.setattr(config.settings, "lyrics_qq", True)
    return lyrics.LyricsService(
        bili=None,
        http=None,
        lyrics_dir=tmp_path / "lyrics",
        cache_dir=tmp_path / "cache",
        providers=fake_providers,
    )


async def test_online_merge_prefers_higher_score_across_sources(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "别人", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["status"] == "ok"
    assert result["source"] == "netease"
    assert result["source_label"] == "网易云音乐"
    assert result["meta"]["matched"]["id"] == "1"
    assert result["meta"]["matched"]["source"] == "netease"
    assert result["meta"]["available"]["netease"] is True
    assert netease.lyric_ids == ["1"]


async def test_online_skips_all_providers_when_manual_subtitle_exists(tmp_path, monkeypatch):
    netease = FakeProvider("netease", [provider_track("netease", "1", "夜航星", "不才", 304)])
    service = online_service(tmp_path, monkeypatch, netease=netease)
    service.bili = FakeBiliWithManual()
    monkeypatch.setattr(config.settings, "lyrics_bili", True)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["source"] == "bili"
    assert netease.searches == []


async def test_online_source_priority_breaks_exact_ties(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)
    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["source"] == "netease"
```

`FakeBiliWithManual` 放在测试文件顶部：

```python
class FakeBiliWithManual:
    class _Session:
        logged_in = True

    def __init__(self):
        self.session = self._Session()

    async def page_info(self, bvid):
        return {"cid": 42, "duration": 304}

    async def subtitle_tracks(self, bvid, cid):
        return [{"id": 11, "lan": "zh-CN", "label": "人工", "url": "https://x.test/a.json"}]

    async def subtitle_body(self, url):
        return {"body": [{"from": 1.0, "to": 2.0, "content": "夜航星"}]}
```

同时把 `tests/test_lyrics.py` 中现有断言按新结构更新：

- `meta.matched` 增加 `"source": "lrclib"`，`id` 改为字符串。
- `source` 为 `lrclib` 时 `meta.available` 至少包含 `lrclib=True` 以及新的 `netease` / `qq` 键（值 False）。
- 所有 `matched["id"] == 31664182` 改为 `== "31664182"`。

- [ ] **Step 2: 运行测试，确认失败**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py -q`
Expected: FAIL，`TypeError: LyricsService.__init__() got an unexpected keyword argument 'providers'`

- [ ] **Step 3: 修改 `bilimuse/lyrics.py` 的导入与常量**

在导入区加入：

```python
from .lyrics_providers import (
    PROVIDER_SOURCES,
    LyricsProvider,
    NeteaseProvider,
    ProviderTrack,
    QQMusicProvider,
    search_keywords,
    valid_source_id,
)
```

在常量区新增 / 修改：

```python
PIN_SOURCES = ("local", "bili", "lrclib", "netease", "qq", "demo")

PROVIDER_SOURCE_LABELS = {"netease": "网易云音乐", "qq": "QQ 音乐"}
SOURCE_PRIORITY = {"lrclib": 0, "netease": 1, "qq": 2}
ONLINE_SEARCH_BUDGET = 7.0
SEARCH_PANEL_BUDGET = 6.0
LYRIC_FETCH_BUDGET = 3.0
LYRIC_FETCH_TOP = 5
MAX_SEARCH_RESULTS_PER_SOURCE = 5
MAX_SEARCH_RESULTS_TOTAL = 15
```

把 `CACHE_VERSION` 从 `2` 改为 `3`。

- [ ] **Step 4: 扩展结果构造与来源标签**

把 `source_label` 改为：

```python
def source_label(source: str, kind: str = "") -> str:
    if source == "bili":
        return "B 站字幕（人工）" if kind == "manual" else "B 站字幕（AI 转写）"
    if source in PROVIDER_SOURCE_LABELS:
        return PROVIDER_SOURCE_LABELS[source]
    return LRCLIB_SOURCE_LABELS.get(source, "")
```

把 `_empty_available` 改为：

```python
def _empty_available() -> dict[str, Any]:
    return {
        "local": False,
        "bili": False,
        "lrclib": False,
        "netease": False,
        "qq": False,
    }
```

- [ ] **Step 5: 字符串 id、排序与匹配信息**

在 `_as_float` 后面新增：

```python
def _id_sort_key(value: Any) -> tuple[int, Any]:
    text = str(value or "")
    return (0, int(text)) if text.isdigit() else (1, text)
```

把 `rank_matches` 签名改为：

```python
def rank_matches(
    records: Iterable[Any],
    candidates: list[tuple[str, str]],
    upper: Any = "",
    video_duration: Any = 0,
    *,
    require_lyrics: bool = True,
) -> list[tuple[dict[str, Any], float]]:
```

函数体只改两处：

```python
        lines, synced = _record_lines(record)
        if require_lyrics and not lines:
            continue
```

```python
                _id_sort_key(record.get("id")),
```

把 `_matched` 改为：

```python
def _matched(record: dict[str, Any]) -> dict[str, Any]:
    return {
        "source": str(record.get("source") or "lrclib"),
        "id": str(record.get("id") or ""),
        "track": str(record.get("trackName") or ""),
        "artist": str(record.get("artistName") or ""),
        "duration": int(_as_float(record.get("duration"))),
    }
```

- [ ] **Step 6: 构造器接收 providers，搜索缓存按来源分键**

把 `__init__` 签名改为：

```python
    def __init__(
        self,
        bili: BiliClient | None = None,
        http: httpx.AsyncClient | None = None,
        *,
        providers: dict[str, LyricsProvider] | None = None,
        lyrics_dir: str | Path | None = None,
        cache_dir: str | Path | None = None,
    ) -> None:
```

在 `self._now = time.monotonic` 之前加入：

```python
        if providers is None:
            providers = (
                {
                    "netease": NeteaseProvider(http),
                    "qq": QQMusicProvider(http),
                }
                if http is not None
                else {}
            )
        self.providers = dict(providers)
```

把 `_search_cache` / `_search_inflight` 的类型注解中的 key 改为 `tuple[Any, ...]`。

把 `_search_cached` 拆成三层：

```python
    async def _search_cached(
        self, params: dict[str, str], *, refresh: bool = False
    ) -> list[dict[str, Any]]:
        key = ("lrclib",) + tuple(sorted(params.items()))

        async def fetch() -> list[dict[str, Any]]:
            async with self._lrclib_sem:
                return await self._fetch_search(params)

        return await self._cached_search(key, fetch, refresh=refresh)

    async def _provider_records_cached(
        self, provider: LyricsProvider, keyword: str, *, refresh: bool = False
    ) -> list[dict[str, Any]]:
        key = (provider.source, "keyword", keyword)

        async def fetch() -> list[dict[str, Any]]:
            hits = await provider.search(keyword)
            return [hit.record() for hit in hits]

        return await self._cached_search(key, fetch, refresh=refresh)

    async def _cached_search(
        self,
        key: tuple[Any, ...],
        fetch: Any,
        *,
        refresh: bool = False,
    ) -> list[dict[str, Any]]:
        now = self._now()
        if not refresh:
            entry = self._search_cache.get(key)
            if entry is not None:
                expires, records = entry
                if expires > now:
                    self._search_cache.move_to_end(key)
                    return [dict(item) for item in records]
                self._search_cache.pop(key, None)

        task = self._search_inflight.get(key)
        if task is None:
            task = asyncio.create_task(fetch())
            self._search_inflight[key] = task

            def _done(finished: asyncio.Task[list[dict[str, Any]]]) -> None:
                if self._search_inflight.get(key) is finished:
                    self._search_inflight.pop(key, None)

            task.add_done_callback(_done)

        records = await asyncio.shield(task)
        ttl = SEARCH_TTL if records else SEARCH_MISS_TTL
        self._search_cache[key] = (self._now() + ttl, list(records or []))
        self._search_cache.move_to_end(key)
        while len(self._search_cache) > SEARCH_CACHE_MAX:
            self._search_cache.popitem(last=False)
        return [dict(item) for item in records or []]
```

注意：`fetch` 不再经过 `self._lrclib_sem`；在 `_fetch_search` 外层保持现有信号量即可，若要沿用全局 LRCLIB 并发限制，在 `_search_cached` 的 `fetch` 里包 `async with self._lrclib_sem`。provider 请求由各自客户端并发控制。

- [ ] **Step 7: 实现在线并行搜索与歌词补全**

在 `_search_lrclib` 之后加入：

```python
    def _provider_enabled(self, source: str) -> bool:
        if source == "netease":
            return bool(config.settings.lyrics_netease)
        if source == "qq":
            return bool(config.settings.lyrics_qq)
        return False

    def _enabled_providers(self) -> dict[str, LyricsProvider]:
        return {
            source: provider
            for source, provider in self.providers.items()
            if self._provider_enabled(source)
        }

    def _online_sort_key(self, video_duration: float):
        def key(item: tuple[dict[str, Any], float]):
            record, score = item
            _lines, synced = _record_lines(record)
            return (
                -score,
                not synced,
                _duration_diff(record.get("duration"), video_duration),
                SOURCE_PRIORITY.get(str(record.get("source") or ""), 9),
                _id_sort_key(record.get("id")),
            )

        return key

    async def _search_all_online(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
        *,
        refresh: bool = False,
    ) -> tuple[list[tuple[dict[str, Any], float]], bool, bool]:
        if not candidates or not config.settings.lyrics_online:
            return [], False, False

        saw_timeout = False
        saw_error = False
        lrclib_task: asyncio.Task[Any] | None = None
        plan = query_plan(candidates, cleaned_title)
        if plan:
            lrclib_task = asyncio.create_task(
                self._search_lrclib(
                    candidates, cleaned_title, upper, video_duration, refresh=refresh
                )
            )

        provider_tasks: list[
            tuple[str, asyncio.Task[list[dict[str, Any]]]]
        ] = []
        for source, provider in self._enabled_providers().items():
            for keyword in search_keywords(candidates, cleaned_title):
                provider_tasks.append(
                    (
                        source,
                        asyncio.create_task(
                            self._provider_records_cached(
                                provider, keyword, refresh=refresh
                            )
                        ),
                    )
                )

        all_tasks = ([lrclib_task] if lrclib_task is not None else []) + [
            task for _source, task in provider_tasks
        ]
        done: set[asyncio.Task[Any]] = set()
        pending: set[asyncio.Task[Any]] = set()
        if all_tasks:
            done, pending = await asyncio.wait(
                all_tasks, timeout=ONLINE_SEARCH_BUDGET
            )
            for task in pending:
                task.cancel()
            if pending:
                await asyncio.gather(*pending, return_exceptions=True)

        ranked: list[tuple[dict[str, Any], float]] = []
        if lrclib_task is not None:
            if lrclib_task in done:
                try:
                    for record, score in lrclib_task.result():
                        ranked.append(
                            (
                                {
                                    **record,
                                    "source": "lrclib",
                                    "id": str(record.get("id")),
                                },
                                score,
                            )
                        )
                except httpx.TimeoutException:
                    saw_timeout = True
                except Exception:
                    saw_error = True
            else:
                saw_timeout = True

        provider_records: dict[tuple[str, str], dict[str, Any]] = {}
        for source, task in provider_tasks:
            if task not in done:
                saw_timeout = True
                continue
            try:
                for record in task.result():
                    provider_records[
                        (str(record.get("source") or source), str(record.get("id")))
                    ] = record
            except httpx.TimeoutException:
                saw_timeout = True
            except Exception:
                saw_error = True

        if provider_records:
            ranked.extend(
                rank_matches(
                    provider_records.values(),
                    candidates,
                    upper,
                    video_duration,
                    require_lyrics=False,
                )
            )

        ranked.sort(key=self._online_sort_key(video_duration))
        return ranked, saw_timeout, saw_error

    async def _fill_provider_lyrics(self, records: list[dict[str, Any]]) -> None:
        async def fill(record: dict[str, Any]) -> None:
            lines, _synced = _record_lines(record)
            if lines:
                return
            source = str(record.get("source") or "")
            provider = self.providers.get(source)
            if provider is None:
                return
            track = ProviderTrack(
                source=source,
                id=str(record.get("id") or ""),
                track=str(record.get("trackName") or ""),
                artist=str(record.get("artistName") or ""),
                album=str(record.get("albumName") or ""),
                duration=_as_float(record.get("duration")),
            )
            try:
                text = await provider.lyric(track)
            except Exception:
                return
            if text:
                record["syncedLyrics"] = text

        tasks = [asyncio.create_task(fill(record)) for record in records]
        if not tasks:
            return
        done, pending = await asyncio.wait(tasks, timeout=LYRIC_FETCH_BUDGET)
        for task in pending:
            task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)

    async def _online_ranked(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
        *,
        refresh: bool = False,
    ) -> tuple[list[tuple[dict[str, Any], float]], bool, bool]:
        ranked, saw_timeout, saw_error = await self._search_all_online(
            candidates,
            cleaned_title,
            upper,
            video_duration,
            refresh=refresh,
        )
        top = ranked[:LYRIC_FETCH_TOP]
        await self._fill_provider_lyrics([record for record, _score in top])
        return top, saw_timeout, saw_error
```

- [ ] **Step 8: 把 `_lrclib_result` 泛化为 `_record_result`**

把原 `_lrclib_result` 替换为：

```python
    def _record_result(
        self, record: dict[str, Any], available: dict[str, Any]
    ) -> dict[str, Any] | None:
        lines, synced = _record_lines(record)
        if not lines:
            return None
        source = str(record.get("source") or "lrclib")
        return _ok_result(
            source,
            "",
            lines,
            synced,
            matched=_matched(record),
            available={**available, source: True},
        )

    def _lrclib_result(
        self, record: dict[str, Any], available: dict[str, Any]
    ) -> dict[str, Any] | None:
        """兼容旧调用方：LRCLIB 记录直接走统一构造。"""
        return self._record_result({**record, "source": "lrclib"}, available)
```

- [ ] **Step 9: 阶梯第 3 步改为并行在线择优**

把 `_ladder` 中 `# 3) LRCLIB` 开始的整个 `if online:` 块替换为：

```python
        # 3) 在线并行择优：LRCLIB / 网易云 / QQ
        if online:
            candidates = title_candidates(title, upper)
            if candidates:
                effective_duration = duration
                if effective_duration <= 0:
                    effective_duration = self._page_duration(bvid)
                try:
                    ranked, online_timeout, online_error = await self._online_ranked(
                        candidates,
                        clean_title(title),
                        upper,
                        effective_duration,
                        refresh=refresh,
                    )
                except httpx.TimeoutException:
                    saw_timeout = True
                    ranked = []
                except Exception:
                    saw_error = True
                    ranked = []
                else:
                    saw_timeout = saw_timeout or online_timeout
                    saw_error = saw_error or online_error
                for record, _score in ranked:
                    result = self._record_result(record, available)
                    if result is None:
                        continue
                    subtitle: list[LyricLine] | None = None
                    if ai_task is not None:
                        try:
                            downloaded = await ai_task
                        except httpx.TimeoutException:
                            saw_timeout = True
                            downloaded = None
                        except Exception:
                            saw_error = True
                            downloaded = None
                        if downloaded is not None:
                            subtitle = downloaded[0]
                    if result.get("synced"):
                        result = self._calibrate(
                            bvid, result, prefs, record, subtitle
                        )
                    return result
```

- [ ] **Step 10: 运行测试**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py tests/test_lyrics.py -q`
Expected: PASS（新用例通过；旧用例按 Step 1 的断言更新后通过）

- [ ] **Step 11: 提交**

```bash
git add bilimuse/lyrics.py tests/test_lyrics_providers.py tests/test_lyrics.py
git commit -m "feat(lyrics): 在线来源并行搜索与跨来源择优"
```

---

### Task 3: pin / use / 搜索 / 换源 / 缓存 / 设置

**Files:**
- Modify: `bilimuse/lyrics.py`
- Modify: `bilimuse/config.py`
- Test: `tests/test_lyrics.py`, `tests/test_lyrics_providers.py`

**Interfaces:**
- `LyricsService.use_source(bvid, source, item_id, *, track="", artist="", duration=0) -> dict`
- `LyricsService.use_lrclib(...)` 保留为 `use_source(..., "lrclib", ...)` 的包装
- `LyricsService.search(query) -> list[dict]` 每项含 `source`
- `LyricsService.sources(...)` 返回 6 项（local / bili / lrclib / netease / qq / demo）
- pin 结构：`{source, id, track?, artist?, duration?}`，id 为字符串
- `config.Settings.lyrics_netease` / `lyrics_qq`

- [ ] **Step 1: 写失败测试**

在 `tests/test_lyrics_providers.py` 追加：

```python
async def test_pin_netease_by_id_returns_provider_lyrics(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [],
        lyric_text="[00:01.00]夜航星",
    )
    service = online_service(tmp_path, monkeypatch, netease=netease)
    bvid = "BV1xx411c7mD"
    service.update_prefs(
        bvid, pin_source="netease", pin_id="1910486894",
        pin_track="夜航星", pin_artist="不才", pin_duration=304,
    )
    result = await service.resolve(bvid, "", "", 0)
    assert result["status"] == "ok"
    assert result["source"] == "netease"
    assert result["meta"]["matched"]["id"] == "1910486894"
    assert result["meta"]["matched"]["track"] == "夜航星"
    assert netease.lyric_ids == ["1910486894"]


async def test_search_groups_sources_and_marks_them(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 303)],
    )
    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)

    async def fake_search(params):
        return [
            {
                "id": 31664182,
                "trackName": "夜航星",
                "artistName": "不才",
                "albumName": "",
                "duration": 304,
                "instrumental": False,
                "syncedLyrics": "[00:01.00]夜航星",
                "plainLyrics": "",
            }
        ]

    monkeypatch.setattr(service, "_fetch_search", fake_search)
    items = await service.search("夜航星")
    assert [item["source"] for item in items] == ["lrclib", "netease", "qq"]
    assert all(isinstance(item["id"], str) for item in items)


async def test_sources_lists_netease_and_qq(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
    )
    qq = FakeProvider("qq", [])
    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)
    items = await service.sources(
        "BV1xx411c7mD", title="夜航星 - 不才", upper="不才", duration=304
    )
    by_source = {item["source"]: item for item in items}
    assert set(by_source) == {"local", "bili", "lrclib", "netease", "qq", "demo"}
    assert by_source["netease"]["available"] is True
    assert by_source["netease"]["matched"]["id"] == "1"
    assert by_source["qq"]["available"] is False
```

在 `tests/test_lyrics.py` 追加缓存版本测试（放在缓存测试段）：

```python
async def test_v2_cache_is_discarded(service, tmp_path):
    bvid = "BV1xx411c7mD"
    service.cache_dir.mkdir(parents=True, exist_ok=True)
    service.cache_path(bvid).write_text(
        json.dumps({"v": 2, "expires": time.time() + 3600, "pin": None, "result": {
            "status": "ok", "source": "lrclib", "source_label": "LRCLIB",
            "synced": True, "offset": 0.0, "lines": [{"t": 1.0, "text": "旧缓存"}],
            "meta": {}, "reason": "",
        }}),
        encoding="utf-8",
    )
    assert service._read_cache(bvid, service._read_prefs(bvid)) is None
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py tests/test_lyrics.py -q`
Expected: FAIL（`update_prefs` 不接受 `pin_track`；`search` 没有 `source`；`sources` 缺两项）

- [ ] **Step 3: 扩展 `config.Settings`**

在 `lyrics_bili` 后加入字段：

```python
    # 额外在线歌词来源：关闭后对应来源直接跳过
    lyrics_netease: bool = field(default_factory=lambda: _env_bool("BILIMUSE_LYRICS_NETEASE", True))
    lyrics_qq: bool = field(default_factory=lambda: _env_bool("BILIMUSE_LYRICS_QQ", True))
```

在 `public()` 中加入：

```python
            "lyrics_netease": self.lyrics_netease,
            "lyrics_qq": self.lyrics_qq,
```

在 `load()` 中加入：

```python
        if isinstance(raw.get("lyrics_netease"), bool):
            self.lyrics_netease = raw["lyrics_netease"]
        if isinstance(raw.get("lyrics_qq"), bool):
            self.lyrics_qq = raw["lyrics_qq"]
```

- [ ] **Step 4: 偏好读写支持字符串 id 与 pin 元数据**

在 `_read_prefs_unlocked` 中，把 pin 解析块替换为：

```python
        pin = raw.get("pin")
        if isinstance(pin, dict) and str(pin.get("source") or "") in PIN_SOURCES:
            source = str(pin["source"])
            pin_id: str | None = None
            if pin.get("id") is not None:
                try:
                    pin_id = str(pin["id"]).strip() or None
                except (TypeError, ValueError):
                    pin_id = None
            entry: dict[str, Any] = {"source": source, "id": pin_id}
            for key in ("track", "artist"):
                value = pin.get(key)
                if isinstance(value, str) and value.strip():
                    entry[key] = value.strip()
            duration = pin.get("duration")
            if isinstance(duration, (int, float)) and duration > 0:
                entry["duration"] = int(duration)
            prefs["pin"] = entry
```

把 `update_prefs` / `_update_prefs_unlocked` 的签名扩展为：

```python
    def update_prefs(
        self,
        bvid: str,
        *,
        offset: Any = _UNSET,
        offset_mode: Any = _UNSET,
        pin_source: Any = _UNSET,
        pin_id: Any = _UNSET,
        pin_track: Any = _UNSET,
        pin_artist: Any = _UNSET,
        pin_duration: Any = _UNSET,
    ) -> dict[str, Any]:
```

重写 pin 处理段：

```python
        if (
            pin_source is not _UNSET
            or pin_id is not _UNSET
            or pin_track is not _UNSET
            or pin_artist is not _UNSET
            or pin_duration is not _UNSET
        ):
            if pin_source is not _UNSET:
                if pin_source is None:
                    prefs["pin"] = None
                else:
                    source = str(pin_source).strip().lower()
                    if source not in PIN_SOURCES:
                        raise ValueError("未知的歌词来源")
                    new_id: str | None = None
                    if pin_id is not _UNSET and pin_id is not None:
                        new_id = str(pin_id).strip()
                        if not new_id or not valid_source_id(source, new_id):
                            raise ValueError("pin_id 不合法")
                    elif pin_id is _UNSET and prefs.get("pin") and prefs["pin"].get("source") == source:
                        new_id = prefs["pin"].get("id")
                    if source in {"lrclib", "netease", "qq"} and new_id is None:
                        raise ValueError("该来源需要提供 id")
                    entry: dict[str, Any] = {"source": source, "id": new_id}
                    for key, raw_value in (
                        ("track", pin_track),
                        ("artist", pin_artist),
                        ("duration", pin_duration),
                    ):
                        if raw_value is not _UNSET and raw_value is not None:
                            entry[key] = raw_value
                    prefs["pin"] = entry
            else:  # 只更新 pin 的附加字段 / id
                if not prefs.get("pin"):
                    raise ValueError("还没有锁定来源")
                if pin_id is not _UNSET:
                    if pin_id is None:
                        prefs["pin"]["id"] = None
                    else:
                        text = str(pin_id).strip()
                        if not text or not valid_source_id(prefs["pin"]["source"], text):
                            raise ValueError("pin_id 不合法")
                        prefs["pin"]["id"] = text
                for key, raw_value in (
                    ("track", pin_track),
                    ("artist", pin_artist),
                    ("duration", pin_duration),
                ):
                    if raw_value is not _UNSET:
                        if raw_value is None:
                            prefs["pin"].pop(key, None)
                        else:
                            prefs["pin"][key] = raw_value
```

- [ ] **Step 5: `use_source` 与 pin 解析**

把 `use_lrclib` 整体替换为：

```python
    async def use_source(
        self,
        bvid: str,
        source: Any,
        item_id: Any,
        *,
        track: str = "",
        artist: str = "",
        duration: Any = 0,
    ) -> dict[str, Any]:
        """采用某条候选并锁定；LRCLIB / 网易云 / QQ 都要求具体 id。"""
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        origin = str(source or "lrclib").strip().lower()
        if origin not in {"lrclib", *PROVIDER_SOURCES}:
            raise ValueError("未知的歌词来源")
        if not config.settings.lyrics_online:
            return none_result("disabled")
        item_id = str(item_id or "").strip()
        if not item_id or not valid_source_id(origin, item_id):
            raise ValueError("id 不合法")

        record: dict[str, Any] | None = None
        if origin == "lrclib":
            try:
                fetched = await self._fetch_record(int(item_id))
            except httpx.TimeoutException:
                return none_result("timeout")
            except Exception:
                return none_result("error")
            if fetched:
                record = {**fetched, "source": "lrclib", "id": str(fetched.get("id"))}
        else:
            provider = self.providers.get(origin)
            if provider is None:
                return none_result("disabled")
            try:
                text = await provider.lyric(
                    ProviderTrack(
                        source=origin,
                        id=item_id,
                        track=str(track or ""),
                        artist=str(artist or ""),
                        duration=_as_float(duration),
                    )
                )
            except httpx.TimeoutException:
                return none_result("timeout")
            except Exception:
                return none_result("error")
            if text:
                record = {
                    "source": origin,
                    "id": item_id,
                    "trackName": str(track or ""),
                    "artistName": str(artist or ""),
                    "albumName": "",
                    "duration": _as_float(duration),
                    "instrumental": False,
                    "syncedLyrics": text,
                    "plainLyrics": "",
                }
        if record is None:
            return none_result("not_found")

        async with self._lock_for(bvid):
            prefs = self._read_prefs(bvid)
            result = self._record_result(record, _empty_available())
            if result is None:
                return none_result("not_found")
            if origin == "lrclib":
                track = str(record.get("trackName") or track)
                artist = str(record.get("artistName") or artist)
                if _as_float(record.get("duration")) > 0:
                    duration = _as_float(record.get("duration"))
            entry: dict[str, Any] = {"source": origin, "id": item_id}
            if track:
                entry["track"] = str(track)
            if artist:
                entry["artist"] = str(artist)
            if _as_float(duration) > 0:
                entry["duration"] = int(_as_float(duration))
            prefs["pin"] = entry
            if result.get("synced"):
                subtitle = await self._calibration_lines(bvid)
                result = self._calibrate(bvid, result, prefs, record, subtitle)
            self._write_prefs(bvid, prefs)
            result["offset"] = prefs["offset"]
            _apply_offset_source(result, prefs)
            _with_pin(result, prefs)
            self._write_cache(bvid, result, prefs)
            return result

    async def use_lrclib(
        self,
        bvid: str,
        lrclib_id: Any,
        title: str = "",
        upper: str = "",
        duration: Any = 0,
    ) -> dict[str, Any]:
        return await self.use_source(
            bvid, "lrclib", lrclib_id, duration=duration
        )
```

在 `_ladder` 的 pin 分支中，在 `elif source == "bili"...` 之前加入：

```python
            elif source in PROVIDER_SOURCES and online and pin_id is not None:
                provider = self.providers.get(source)
                if provider is not None:
                    text: str | None = None
                    try:
                        text = await provider.lyric(
                            ProviderTrack(
                                source=source,
                                id=str(pin_id),
                                track=str(pin.get("track") or ""),
                                artist=str(pin.get("artist") or ""),
                                duration=_as_float(pin.get("duration")),
                            )
                        )
                    except httpx.TimeoutException:
                        saw_timeout = True
                    except Exception:
                        saw_error = True
                    if text:
                        record = {
                            "source": source,
                            "id": str(pin_id),
                            "trackName": str(pin.get("track") or ""),
                            "artistName": str(pin.get("artist") or ""),
                            "albumName": "",
                            "duration": _as_float(pin.get("duration")),
                            "instrumental": False,
                            "syncedLyrics": text,
                            "plainLyrics": "",
                        }
                        result = self._record_result(record, available)
                        if result is not None:
                            if result.get("synced") and bili_enabled and logged_in:
                                subtitle = await self._calibration_lines(bvid)
                                result = self._calibrate(
                                    bvid, result, prefs, record, subtitle
                                )
                            return result
```

- [ ] **Step 6: 搜索、换源与缓存扩展**

把 `search` 替换为：

```python
    async def search(self, query: str) -> list[dict[str, Any]]:
        """LRCLIB / 网易云 / QQ 关键词搜索；按来源分组，每组最多 5 条。"""
        keyword = str(query or "").strip()
        if not keyword or not config.settings.lyrics_online:
            return []

        async def lrclib_items() -> list[dict[str, Any]]:
            if self.http is None:
                return []
            records = await self._search_cached({"q": keyword})
            return _search_items(records, "lrclib", MAX_SEARCH_RESULTS_PER_SOURCE)

        tasks: list[tuple[str, asyncio.Task[list[dict[str, Any]]]]] = [
            ("lrclib", asyncio.create_task(lrclib_items()))
        ]
        for source, provider in self._enabled_providers().items():
            async def provider_items(
                source: str = source, provider: LyricsProvider = provider
            ) -> list[dict[str, Any]]:
                records = await self._provider_records_cached(provider, keyword)
                return _search_items(
                    records, source, MAX_SEARCH_RESULTS_PER_SOURCE
                )

            tasks.append((source, asyncio.create_task(provider_items())))

        items: list[dict[str, Any]] = []
        done, pending = await asyncio.wait(
            [task for _source, task in tasks], timeout=SEARCH_PANEL_BUDGET
        )
        for task in pending:
            task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)
        for source, task in tasks:
            if task not in done:
                continue
            try:
                items.extend(task.result())
            except Exception:
                continue
        return items[:MAX_SEARCH_RESULTS_TOTAL]
```

在模块级新增：

```python
def _search_items(
    records: Iterable[Any], source: str, limit: int
) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    for record in list(records or [])[:limit]:
        if not isinstance(record, dict):
            continue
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
```

在 `sources` 的快照命中路径中，把旧的 `snapshot.get("lrclib_matched")` 参数改为
`dict(snapshot.get("online_matched") or {})`：

```python
        if snapshot is not None:
            return self._source_items(
                self._local_exists(bvid),
                str(snapshot.get("bili_kind") or ""),
                snapshot.get("bili_entry_id"),
                dict(snapshot.get("online_matched") or {}),
                demo=False,
            )
```

在 `sources` 末尾生成新鲜结果时同样传入 `online_matched`。

把 `sources` 的演示曲目分支改为：

```python
        if is_demo_bvid(bvid):
            return self._source_items(
                self._local_exists(bvid),
                "",
                None,
                {},
                demo=True,
            )
```

（演示曲目的本地 LRC 可用性与原来一致；`demo=True` 让演示歌词项可用，网易云 / QQ 两项为不可用。）

把 `sources` 的 LRCLIB 查询段替换为在线元数据搜索：

```python
        online_matched: dict[str, dict[str, Any]] = {}
        if online:
            candidates = title_candidates(title, upper)
            if candidates:
                effective_duration = _as_float(duration)
                if effective_duration <= 0:
                    effective_duration = self._page_duration(bvid)
                try:
                    ranked, _timeout, _error = await self._search_all_online(
                        candidates,
                        clean_title(title),
                        upper,
                        effective_duration,
                    )
                except Exception:
                    ranked = []
                for record, _score in ranked:
                    source = str(record.get("source") or "")
                    if source and source not in online_matched:
                        online_matched[source] = _matched(record)
```

把快照字段从 `lrclib_matched` 改为 `online_matched`，并在 `_store_snapshot` / `_snapshot` / `_remember_snapshot` 中同步：

```python
    def _store_snapshot(
        self,
        bvid: str,
        bili_kind: str,
        bili_entry_id: int | None,
        online_matched: dict[str, dict[str, Any]],
    ) -> None:
        self._snapshots[bvid] = (
            self._now() + PROBE_SNAPSHOT_TTL,
            {
                "online": bool(config.settings.lyrics_online),
                "bili_enabled": bool(config.settings.lyrics_bili),
                "netease_enabled": bool(config.settings.lyrics_netease),
                "qq_enabled": bool(config.settings.lyrics_qq),
                "logged_in": self._logged_in(),
                "bili_kind": bili_kind,
                "bili_entry_id": bili_entry_id,
                "online_matched": dict(online_matched),
            },
        )
        self._snapshots.move_to_end(bvid)
        while len(self._snapshots) > 128:
            self._snapshots.popitem(last=False)
```

`_snapshot` 中在 `logged_in` 比较后追加：

```python
        if snapshot["netease_enabled"] != bool(config.settings.lyrics_netease):
            return None
        if snapshot["qq_enabled"] != bool(config.settings.lyrics_qq):
            return None
```

`_remember_snapshot` 改为：

```python
    def _remember_snapshot(self, bvid: str, result: dict[str, Any]) -> None:
        if str(result.get("source") or "") in {"local", "demo"}:
            return
        if result.get("status") == "none" and str(result.get("reason") or "") in {
            "timeout",
            "error",
        }:
            return
        meta = result.get("meta") or {}
        if meta.get("pin"):
            return
        online_matched: dict[str, dict[str, Any]] = {}
        matched = meta.get("matched")
        source = str(result.get("source") or "")
        if isinstance(matched, dict) and source in {"lrclib", "netease", "qq"}:
            online_matched[source] = matched
        entry_id: int | None = None
        cached = self._bili_cache.get(bvid)
        if cached is not None:
            manual_entry, ai_entry = _pick_bili_tracks(cached[1])
            entry = manual_entry or ai_entry
            if entry is not None:
                entry_id = int(_as_float(entry.get("id")))
        self._store_snapshot(
            bvid,
            str((meta.get("available") or {}).get("bili") or ""),
            entry_id,
            online_matched,
        )
```

```python
    @staticmethod
    def _source_items(
        local_available: bool,
        bili_kind: str,
        bili_entry_id: int | None,
        online_matched: dict[str, dict[str, Any]],
        *,
        demo: bool,
    ) -> list[dict[str, Any]]:
        label = "B 站字幕"
        if bili_kind == "manual":
            label = "B 站字幕（人工）"
        elif bili_kind == "ai":
            label = "B 站字幕（AI 转写）"
        bili_item: dict[str, Any] = {
            "source": "bili",
            "available": bool(bili_kind),
            "label": label,
        }
        if bili_kind:
            bili_item["kind"] = bili_kind
        if bili_entry_id is not None:
            bili_item["id"] = int(bili_entry_id)
        items: list[dict[str, Any]] = [
            {"source": "local", "available": local_available, "label": "本地歌词"},
            bili_item,
        ]
        for source, source_label_text in (
            ("lrclib", "LRCLIB"),
            ("netease", "网易云音乐"),
            ("qq", "QQ 音乐"),
        ):
            matched = online_matched.get(source)
            item: dict[str, Any] = {
                "source": source,
                "available": matched is not None,
                "label": source_label_text,
            }
            if matched is not None:
                item["matched"] = matched
            items.append(item)
        items.append({"source": "demo", "available": demo, "label": "演示歌词"})
        return items
```

把 `_read_cache` 与 `_write_cache` 的来源集合改为：

```python
{"lrclib", "bili", "netease", "qq"}
```

并检查对应设置：

```python
if source == "netease" and not config.settings.lyrics_netease:
    return None
if source == "qq" and not config.settings.lyrics_qq:
    return None
```

- [ ] **Step 7: 运行测试**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_providers.py tests/test_lyrics.py -q`
Expected: PASS

- [ ] **Step 8: 提交**

```bash
git add bilimuse/lyrics.py bilimuse/config.py tests/test_lyrics_providers.py tests/test_lyrics.py
git commit -m "feat(lyrics): 支持网易云与 QQ 的 pin、搜索与换源"
```

---

### Task 4: HTTP 接口与设置

**Files:**
- Modify: `bilimuse/server.py`
- Test: `tests/test_lyrics_api.py`

**Interfaces:**
- `POST /api/lyrics/{bvid}/use` 接受 `{"source": "lrclib"|"netease"|"qq", "id": "...", "track": "...", "artist": "...", "duration": 0}`
- `POST /api/lyrics/{bvid}/prefs` 的 `pin_id` 接受字符串或数字
- `POST /api/settings` 增加 `lyrics_netease` / `lyrics_qq`
- `GET /api/lyrics/search` 每项含 `source`

- [ ] **Step 1: 更新 API 测试夹具并写失败测试**

在 `tests/test_lyrics_api.py` 的 `api` fixture 中，`TestClient` 之前加入：

```python
    monkeypatch.setattr(config.settings, "lyrics_netease", False)
    monkeypatch.setattr(config.settings, "lyrics_qq", False)
```

现有 `/search` 测试里「最多 10 条」的断言改为 5 条（每个来源上限 5）。

追加测试：

```python
def test_search_returns_source_field(api):    async def fake_search(params):
        return [record()]

    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(api.svc, "_fetch_search", fake_search)
    try:
        resp = api.client.get("/api/lyrics/search", params={"q": "夜航星"})
    finally:
        monkeypatch.undo()
    items = resp.json()["items"]
    assert items[0]["source"] == "lrclib"
    assert items[0]["id"] == "31664182"


def test_use_accepts_source_and_string_id(api, monkeypatch):
    async def fake_record(lrclib_id):
        assert lrclib_id == 42
        return record(id=42)

    monkeypatch.setattr(api.svc, "_fetch_record", fake_record)
    resp = api.client.post(
        f"/api/lyrics/{BV}/use",
        json={"source": "lrclib", "id": "42"},
    )
    assert resp.status_code == 200
    data = resp.json()
    assert data["source"] == "lrclib"
    assert data["meta"]["matched"]["id"] == "42"


def test_use_rejects_unknown_source(api):
    resp = api.client.post(
        f"/api/lyrics/{BV}/use",
        json={"source": "kuwo", "id": "1"},
    )
    assert resp.status_code == 400


def test_prefs_accepts_string_pin_id(api):
    resp = api.client.post(
        f"/api/lyrics/{BV}/prefs",
        json={"pin_source": "netease", "pin_id": "1910486894"},
    )
    assert resp.status_code == 200
    assert resp.json()["pin"]["id"] == "1910486894"
    assert resp.json()["pin"]["source"] == "netease"


def test_settings_roundtrip_new_lyrics_sources(api):
    resp = api.client.post(
        "/api/settings",
        json={"lyrics_netease": False, "lyrics_qq": False},
    )
    assert resp.status_code == 200
    data = resp.json()
    assert data["lyrics_netease"] is False
    assert data["lyrics_qq"] is False
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_api.py -q`
Expected: FAIL（`source` 缺失、未知 source 未 400、设置键不生效）

- [ ] **Step 3: 修改 Pydantic 模型与路由**

把 `LyricsPrefsPatch` 的 `pin_id` 改为：

```python
    pin_id: str | int | None = None
```

把 `LyricsUse` 改为：

```python
class LyricsUse(BaseModel):
    source: str = "lrclib"
    id: str | int
    track: str = ""
    artist: str = ""
    duration: int = 0
```

把 `api_lyrics_use` 改为：

```python
@app.post("/api/lyrics/{bvid}/use")
async def api_lyrics_use(bvid: str, payload: LyricsUse) -> dict[str, Any]:
    """采用某条候选并锁定；source 省略时默认 lrclib。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
    if svc is None:
        return none_result("error")
    try:
        return await svc.use_source(
            bvid,
            payload.source,
            payload.id,
            track=payload.track,
            artist=payload.artist,
            duration=payload.duration,
        )
    except ValueError as exc:
        raise HTTPException(400, str(exc))
    except Exception:
        return none_result("error")
```

`SettingsPatch` 增加：

```python
    lyrics_netease: bool | None = None
    lyrics_qq: bool | None = None
```

`api_set_settings` 增加：

```python
    if patch.lyrics_netease is not None:
        settings.lyrics_netease = patch.lyrics_netease
    if patch.lyrics_qq is not None:
        settings.lyrics_qq = patch.lyrics_qq
```

- [ ] **Step 4: 运行测试**

Run: `.venv/Scripts/python.exe -m pytest tests/test_lyrics_api.py -q`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add bilimuse/server.py tests/test_lyrics_api.py
git commit -m "feat(api): 歌词接口支持多来源与字符串 id"
```

---

### Task 5: 网页 / 桌面界面

**Files:**
- Modify: `bilimuse/web/app.js`
- Modify: `bilimuse/web/index.html`
- Modify: `bilimuse/web/style.css`

**Interfaces:**
- 搜索面板按来源分组，候选带来源徽标
- 「用这条」发送 `{source, id, track, artist, duration}`
- 换源菜单显示网易云 / QQ，matched 项点击走 `/use`
- 设置两个开关写入 `lyrics_netease` / `lyrics_qq`

- [ ] **Step 1: 更新来源标签与 state 默认值**

在 `bilimuse/web/app.js` 中：

```javascript
const LYRICS_SOURCE_LABELS = {
  local: '本地歌词',
  bili: 'B 站字幕',
  lrclib: 'LRCLIB',
  netease: '网易云音乐',
  qq: 'QQ 音乐',
  demo: '演示歌词',
};
```

在 `state.settings` 默认值附近加入：

```javascript
    lyrics_netease: true,
    lyrics_qq: true,
```

- [ ] **Step 2: 搜索面板分组与徽标**

把 `lyricsRunSearch` 中的渲染段替换为：

```javascript
    const groups = new Map();
    items.forEach((item) => {
      const key = item.source || 'lrclib';
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(item);
    });
    box.replaceChildren();
    groups.forEach((group, source) => {
      const heading = npEl('p', 'np-lyrics-search-group', LYRICS_SOURCE_LABELS[source] || source);
      box.append(heading);
      group.forEach((item) => box.append(lyricsSearchRow(item)));
    });
```

把 `lyricsSearchRow` 改为：

```javascript
function lyricsSearchRow(item) {
  const row = document.createElement('div');
  row.className = 'np-lyrics-result';
  const copy = document.createElement('div');
  copy.className = 'np-lyrics-result-copy';
  const head = document.createElement('div');
  head.className = 'np-lyrics-result-head';
  head.append(npEl('strong', 'np-lyrics-result-track', item.track || '未知曲目'));
  head.append(npEl('span', 'np-lyrics-result-source',
    LYRICS_SOURCE_LABELS[item.source] || item.source || 'LRCLIB'));
  copy.append(head);
  const meta = [];
  if (item.artist) meta.push(item.artist);
  if (Number(item.duration) > 0) meta.push(fmtTime(Number(item.duration)));
  if (item.synced) meta.push('同步歌词');
  copy.append(npEl('span', 'np-lyrics-result-meta', meta.join(' · ')));
  const use = document.createElement('button');
  use.type = 'button';
  use.className = 'ghost np-lyrics-result-use';
  use.textContent = '用这条';
  use.addEventListener('click', () => lyricsUseCandidate(item));
  row.append(copy, use);
  return row;
}
```

- [ ] **Step 3: 采用候选时保留字符串 id 与来源**

把 `lyricsUseCandidate` 开头改为：

```javascript
async function lyricsUseCandidate(item) {
  const bvid = lyricsBvid();
  const id = item && item.id != null ? String(item.id) : '';
  if (!bvid || !id) return;
  const source = item.source || 'lrclib';
  const token = ++state.lyricsToken;
  try {
    const res = await api(`/api/lyrics/${encodeURIComponent(bvid)}/use`, {
      method: 'POST',
      body: JSON.stringify({
        source,
        id,
        track: item.track || '',
        artist: item.artist || '',
        duration: Number(item.duration) || 0,
      }),
    });
```

并把这行：

```javascript
    state.lyricsPrefs.pinSource = 'lrclib';
```

改为：

```javascript
    state.lyricsPrefs.pinSource = source;
```

- [ ] **Step 4: 换源菜单支持任意有 matched 的来源**

把 `lyricsSourceRow` 中的点击处理替换为：

```javascript
  button.addEventListener('click', () => {
    if (!auto && item.matched && item.matched.id != null) {
      // 任意来源有具体候选时都走 /use，服务端会按 source 拉取并锁定。
      lyricsUseCandidate({
        source,
        id: String(item.matched.id),
        track: item.matched.track,
        artist: item.matched.artist,
        duration: item.matched.duration,
      });
      return;
    }
    lyricsPinSource(source, label);
  });
```

- [ ] **Step 5: 设置开关**

在 `bilimuse/web/index.html` 的歌词设置卡片中，在 B 站字幕开关后加入：

```html
                <div class="setting-row">
                  <div class="setting-copy">
                    <div class="setting-title">网易云音乐</div>
                    <div class="setting-desc">作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手。</div>
                  </div>
                  <label class="switch">
                    <input type="checkbox" id="lyrics-netease" checked />
                    <span></span>
                  </label>
                </div>
                <div class="setting-row">
                  <div class="setting-copy">
                    <div class="setting-title">QQ 音乐</div>
                    <div class="setting-desc">作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手。</div>
                  </div>
                  <label class="switch">
                    <input type="checkbox" id="lyrics-qq" checked />
                    <span></span>
                  </label>
                </div>
```

把「在线歌词」的描述改为：

```html
                    <div class="setting-desc">允许向 LRCLIB / 网易云音乐 / QQ 音乐查询同步歌词，只发送清洗后的歌名与歌手。</div>
```

在 `app.js` 的 `syncSettingsUi` 中加入：

```javascript
  if ($('lyrics-netease')) $('lyrics-netease').checked = s.lyrics_netease !== false;
  if ($('lyrics-qq')) $('lyrics-qq').checked = s.lyrics_qq !== false;
```

在设置事件区加入：

```javascript
$('lyrics-netease').addEventListener('change', (evt) => {
  saveSettings({ lyrics_netease: evt.target.checked });
});
$('lyrics-qq').addEventListener('change', (evt) => {
  saveSettings({ lyrics_qq: evt.target.checked });
});
```

- [ ] **Step 6: 搜索框提示与样式**

把 `index.html` 搜索框 placeholder 改为：

```html
                autocomplete="off" spellcheck="false" placeholder="搜索歌名或歌手（LRCLIB / 网易云 / QQ 音乐）…" aria-label="搜索歌词" />
```

把工具栏搜索按钮 title 改为「搜索在线歌词」。

在 `style.css` 的 `.np-lyrics-result` 附近加入：

```css
.np-lyrics-result-head { display: flex; align-items: center; gap: 8px; min-width: 0; }
.np-lyrics-result-source {
  flex: none;
  padding: 1px 6px;
  border: 1px solid var(--line, rgba(127, 127, 127, 0.3));
  border-radius: 999px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--muted);
}
.np-lyrics-search-group {
  margin: 10px 0 4px;
  font-size: 12px;
  color: var(--muted);
}
```

- [ ] **Step 7: 手动验证**

Run: `.venv/Scripts/python.exe -m bilimuse`
预期：终端打印本地地址；浏览器打开后播放一首歌，点「词」→「搜索」，能看到 LRCLIB / 网易云音乐 / QQ 音乐分组；点网易云候选的「用这条」后来源标签变为「网易云音乐」；设置里两个新开关可切换并持久化。

- [ ] **Step 8: 提交**

```bash
git add bilimuse/web/app.js bilimuse/web/index.html bilimuse/web/style.css
git commit -m "feat(web): 歌词搜索聚合网易云与 QQ 音乐"
```

---

### Task 6: 文档与全量回归

**Files:**
- Modify: `docs/LYRICS.md`
- Modify: `README.md`

- [ ] **Step 1: 更新 `docs/LYRICS.md`**

按已批准的设计文档修改这些段落：

- 「来源阶梯」改为：本地 → pin → B 站人工字幕 → 在线并行择优（LRCLIB / 网易云 / QQ）→ B 站 AI 字幕 → none。
- 新增「网易云音乐」「QQ 音乐」两节，写入请求地址、请求头、字段映射、毫秒 / 秒差异与 base64 解码。
- 「标题清洗与 LRCLIB 匹配」改为「标题清洗与在线匹配」，补充跨来源排序与来源优先级。
- 「服务端接口」更新 `/search`、`/use`、`/sources`、`/prefs` 的字符串 id 与 `source` 字段。
- 「设置」表增加 `lyrics_netease` / `lyrics_qq`，默认 true。
- 「隐私与安全」增加两家的请求头与独立客户端说明。
- 「测试矩阵」增加新来源、跨来源排序、字符串 id、设置门控与缓存 v3。

- [ ] **Step 2: 更新 README 功能行**

把歌词功能行改为：

```markdown
- **整页同步歌词**：三端一致的整页同步歌词，走带「词」键或 `L` 打开；来源依次为本地 LRC、B 站人工字幕、在线并行择优（LRCLIB / 网易云音乐 / QQ 音乐）、B 站 AI 字幕，界面始终标注来源；命中同步歌词且本视频有字幕时自动校准整首偏移；支持点行跳转、偏移 ±0.5s、导入 `.lrc`、搜索并锁定候选；只有打开歌词视图时才请求，失败不影响播放。设计见 [docs/LYRICS.md](docs/LYRICS.md)
```

- [ ] **Step 3: 全量 Python 回归**

Run: `.venv/Scripts/python.exe -m pytest -q`
Expected: PASS（全部用例）

- [ ] **Step 4: 提交**

```bash
git add docs/LYRICS.md README.md
git commit -m "docs(lyrics): 记录网易云与 QQ 音乐来源"
```

---

## Self-Review

- **Spec coverage:** 来源客户端、并行择优、字符串 id、pin / use、搜索分组、换源、缓存 v3、设置、隐私、文档均有对应任务；安卓部分在独立计划中覆盖。
- **Placeholder scan:** 所有新增代码与测试均有完整内容；既有测试的断言更新按具体字段列出。
- **Type consistency:** `ProviderTrack` / `LyricsProvider` / `_search_all_online` / `_record_result` / `use_source` 的签名在 Task 1–4 中保持一致；`source` 与 `id` 在所有层均为字符串。
