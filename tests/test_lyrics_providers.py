"""网易云 / QQ 歌词来源客户端测试（全部离线）。"""

from __future__ import annotations

import asyncio
import base64
import json
import time

import httpx
import pytest

from bilimuse import lyrics_providers as providers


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


async def test_netease_lyric_respects_uncollected():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={"uncollected": True, "lrc": {"lyric": "[00:01.00]不该返回"}},
        )

    async with make_client(handler) as client:
        text = await providers.NeteaseProvider(client).lyric(
            providers.ProviderTrack(source="netease", id="2", track="夜航星")
        )
    assert text is None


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


async def test_qq_lyric_ignores_retcode():
    """实现不判断 req.retcode：只要 lyric 有内容就返回。"""
    lrc = "[00:01.00]夜航星"
    encoded = base64.b64encode(lrc.encode("utf-8")).decode("ascii")

    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200, json={"req": {"code": 1000, "data": {"lyric": encoded}}}
        )

    async with make_client(handler) as client:
        text = await providers.QQMusicProvider(client).lyric(
            providers.ProviderTrack(source="qq", id="001HGu5r2X2t6f", track="夜航星")
        )
    assert text == lrc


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
    assert providers.valid_source_id("bili", "11")
    assert not providers.valid_source_id("bili", "abc")
    assert not providers.valid_source_id("qq", "../../etc")
    assert not providers.valid_source_id("netease", "abc")


async def test_provider_requests_use_expected_host_and_user_agent():
    async def netease_handler(request: httpx.Request) -> httpx.Response:
        assert request.url.host == "music.163.com"
        assert request.headers["user-agent"] == providers.config.UA
        return httpx.Response(200, json={"result": {"songs": []}})

    async with make_client(netease_handler) as client:
        assert await providers.NeteaseProvider(client).search("夜航星") == []

    async def qq_handler(request: httpx.Request) -> httpx.Response:
        assert request.url.host == "u.y.qq.com"
        assert request.headers["user-agent"] == providers.config.UA
        assert request.headers["content-type"] == "application/json"
        return httpx.Response(200, json={})

    async with make_client(qq_handler) as client:
        assert await providers.QQMusicProvider(client).search("夜航星") == []


async def test_provider_rejects_oversized_response():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b" " * (providers.MAX_PROVIDER_BYTES + 1))

    async with make_client(handler) as client:
        with pytest.raises(providers.ProviderError):
            await providers.NeteaseProvider(client).search("夜航星")


async def test_provider_rejects_invalid_json():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b"<html>not json</html>")

    async with make_client(handler) as client:
        with pytest.raises(providers.ProviderError):
            await providers.NeteaseProvider(client).search("夜航星")
        with pytest.raises(providers.ProviderError):
            await providers.QQMusicProvider(client).search("夜航星")


async def test_provider_lyric_rejects_invalid_id():
    async def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError("非法 id 不应发出请求")

    async with make_client(handler) as client:
        with pytest.raises(providers.ProviderError):
            await providers.NeteaseProvider(client).lyric(
                providers.ProviderTrack(source="netease", id="abc", track="夜航星")
            )
        with pytest.raises(providers.ProviderError):
            await providers.QQMusicProvider(client).lyric(
                providers.ProviderTrack(source="qq", id="../../etc", track="夜航星")
            )


async def test_qq_invalid_base64_raises_provider_error():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200, json={"req": {"code": 0, "data": {"lyric": "!!!not-base64!!!"}}}
        )

    async with make_client(handler) as client:
        with pytest.raises(providers.ProviderError):
            await providers.QQMusicProvider(client).lyric(
                providers.ProviderTrack(source="qq", id="001HGu5r2X2t6f", track="夜航星")
            )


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


async def test_provider_falls_back_to_other_keywords(tmp_path, monkeypatch):
    class KeywordFallbackProvider(FakeProvider):
        async def search(self, keyword: str):
            self.searches.append(keyword)
            if keyword == "夜航星 不才":
                return []
            return [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 303)]

    provider = KeywordFallbackProvider("qq", lyric_text="[00:01.00]夜航星")

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, qq=provider)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["status"] == "ok"
    assert result["source"] == "qq"
    assert "夜航星 不才" in provider.searches
    assert any(keyword != "夜航星 不才" for keyword in provider.searches)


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


# ---------------------------------------------------------------- 降级与预算


class _TimeoutFakeProvider(FakeProvider):
    """search 直接超时的来源。"""

    async def search(self, keyword: str):
        self.searches.append(keyword)
        raise httpx.ReadTimeout("超时")


class _SlowSearchFakeProvider(FakeProvider):
    """search 比预算慢的来源。"""

    def __init__(self, source, tracks=(), lyric_text=None, *, delay: float):
        super().__init__(source, tracks, lyric_text)
        self.delay = delay

    async def search(self, keyword: str):
        self.searches.append(keyword)
        await asyncio.sleep(self.delay)
        return list(self.tracks)


class _SlowLyricFakeProvider(FakeProvider):
    """元数据命中、但 lyric 比预算慢的来源。"""

    def __init__(self, source, tracks=(), lyric_text=None, *, delay: float):
        super().__init__(source, tracks, lyric_text)
        self.delay = delay

    async def lyric(self, track):
        self.lyric_ids.append(track.id)
        await asyncio.sleep(self.delay)
        return self.lyric_text


async def _cancel_inflight(service) -> None:
    """取消被 shield 保护的后台搜索任务，避免测试结束时遗留 pending task。"""
    pending = list(service._search_inflight.values())
    for task in pending:
        task.cancel()
    if pending:
        await asyncio.gather(*pending, return_exceptions=True)


class _ConcurrencyTrackingProvider(FakeProvider):
    """记录 search 的最大并发数。"""

    def __init__(self, source, tracks=(), lyric_text=None):
        super().__init__(source, tracks, lyric_text)
        self.active = 0
        self.max_active = 0

    async def search(self, keyword: str):
        self.active += 1
        self.max_active = max(self.max_active, self.active)
        try:
            await asyncio.sleep(0.01)
            return list(self.tracks)
        finally:
            self.active -= 1
            self.searches.append(keyword)


async def test_provider_search_concurrency_capped_at_two(tmp_path, monkeypatch):
    provider = _ConcurrencyTrackingProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=provider)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)
    await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)

    assert len(provider.searches) == 3  # 三个关键词都执行了
    assert provider.max_active == 2  # 每个来源最多 2 个并发请求


async def test_search_keeps_other_sources_when_one_fails(tmp_path, monkeypatch):
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 303)],
    )

    async def lrclib(params):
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

    service = online_service(
        tmp_path, monkeypatch, netease=_TimeoutFakeProvider("netease"), qq=qq
    )
    monkeypatch.setattr(service, "_fetch_search", lrclib)

    items = await service.search("夜航星")
    assert [item["source"] for item in items] == ["lrclib", "qq"]


async def test_provider_timeout_degrades_only_that_source(tmp_path, monkeypatch):
    netease = _TimeoutFakeProvider("netease")
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["status"] == "ok"
    assert result["source"] == "qq"
    assert result["meta"]["available"]["qq"] is True
    assert result["meta"]["available"]["netease"] is False


async def test_all_provider_timeouts_yield_timeout_reason(tmp_path, monkeypatch):
    async def no_lrclib(params):
        return []

    service = online_service(
        tmp_path,
        monkeypatch,
        netease=_TimeoutFakeProvider("netease"),
        qq=_TimeoutFakeProvider("qq"),
    )
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["status"] == "none"
    assert result["reason"] == "timeout"


async def test_online_search_budget_cancels_slow_provider(tmp_path, monkeypatch):
    monkeypatch.setattr(lyrics, "ONLINE_SEARCH_BUDGET", 0.05)
    slow = _SlowSearchFakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
        delay=1.0,
    )

    async def lrclib(params):
        return [
            {
                "id": 31664182,
                "trackName": "夜航星",
                "artistName": "不才",
                "albumName": "",
                "duration": 304,
                "instrumental": False,
                "syncedLyrics": "[00:01.00]夜航星",
                "plainLyrics": "夜航星",
            }
        ]

    service = online_service(tmp_path, monkeypatch, netease=slow)
    monkeypatch.setattr(service, "_fetch_search", lrclib)

    started = time.monotonic()
    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    elapsed = time.monotonic() - started

    assert elapsed < 0.5  # 远小于慢来源的 1s
    assert result["status"] == "ok"
    assert result["source"] == "lrclib"
    await _cancel_inflight(service)


async def test_lyric_fetch_budget_bounds_slow_provider(tmp_path, monkeypatch):
    monkeypatch.setattr(lyrics, "LYRIC_FETCH_BUDGET", 0.05)
    slow = _SlowLyricFakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
        delay=1.0,
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=slow)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    started = time.monotonic()
    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    elapsed = time.monotonic() - started

    assert elapsed < 0.5  # 不等待 lyric 的 1s
    assert result["status"] == "none"
    assert result["reason"] in {"not_found", "timeout"}


async def test_failed_top_lyric_fetch_falls_through_to_next(tmp_path, monkeypatch):
    provider = FakeProvider(
        "netease",
        [
            provider_track("netease", "1", "夜航星", "不才", 304),
            provider_track("netease", "2", "夜航星", "不才", 304),
        ],
    )
    lrc = "[00:01.00]夜航星\n[00:02.00]第二行"

    async def lyric(track):
        provider.lyric_ids.append(track.id)
        return None if track.id == "1" else lrc

    async def no_lrclib(params):
        return []

    monkeypatch.setattr(provider, "lyric", lyric)
    service = online_service(tmp_path, monkeypatch, netease=provider)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["status"] == "ok"
    assert result["source"] == "netease"
    assert result["meta"]["matched"]["id"] == "2"
    assert [line["text"] for line in result["lines"]] == ["夜航星", "第二行"]
    assert set(provider.lyric_ids) == {"1", "2"}


# ---------------------------------------------------------------- pin / 搜索 / 换源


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


async def test_sources_probe_respects_online_search_budget(tmp_path, monkeypatch):
    monkeypatch.setattr(lyrics, "ONLINE_SEARCH_BUDGET", 0.05)
    slow = _SlowSearchFakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        delay=1.0,
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 304)],
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=slow, qq=qq)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    started = time.monotonic()
    items = await service.sources(
        "BV1xx411c7mD", title="夜航星 - 不才", upper="不才", duration=304
    )
    elapsed = time.monotonic() - started

    assert elapsed < 0.5  # 远小于慢来源的 1s
    by_source = {item["source"]: item for item in items}
    assert by_source["qq"]["available"] is True
    assert by_source["netease"]["available"] is False
    await _cancel_inflight(service)


# ---------------------------------------------------------------- 来源开关


async def test_provider_pin_respects_disabled_switch(tmp_path, monkeypatch):
    """关闭的网易云即使被 pin 也不能调用 provider，并继续走正常阶梯。"""
    netease = FakeProvider("netease", [], lyric_text="[00:01.00]夜航星")
    service = online_service(tmp_path, monkeypatch, netease=netease)

    async def no_lrclib(params):
        return []

    monkeypatch.setattr(service, "_fetch_search", no_lrclib)
    monkeypatch.setattr(config.settings, "lyrics_netease", False)

    bvid = "BV1xx411c7mD"
    service.update_prefs(
        bvid, pin_source="netease", pin_id="1910486894",
        pin_track="夜航星", pin_artist="不才", pin_duration=304,
    )
    result = await service.resolve(bvid, "夜航星 - 不才", "不才", 304)

    assert netease.lyric_ids == []
    assert netease.searches == []
    assert result["status"] == "none"
    assert result["source"] != "netease"


async def test_cached_netease_result_ignored_when_switch_off(tmp_path, monkeypatch):
    service = online_service(tmp_path, monkeypatch)
    bvid = "BV1xx411c7mD"
    prefs = service._read_prefs(bvid)
    result = lyrics._ok_result(
        "netease",
        "",
        [lyrics.LyricLine(1.0, "夜航星")],
        True,
        matched={
            "source": "netease",
            "id": "1",
            "track": "夜航星",
            "artist": "不才",
            "duration": 304,
        },
    )
    service._write_cache(bvid, result, prefs)
    assert service._read_cache(bvid, prefs) is not None

    monkeypatch.setattr(config.settings, "lyrics_netease", False)
    assert service._read_cache(bvid, prefs) is None


async def test_cached_online_result_ignored_when_master_switch_off(tmp_path, monkeypatch):
    """lyrics_online 是总开关：关闭后已缓存的在线结果也必须失效。"""
    netease = FakeProvider("netease", [], lyric_text="[00:01.00]夜航星")
    service = online_service(tmp_path, monkeypatch, netease=netease)
    bvid = "BV1xx411c7mD"
    prefs = service._read_prefs(bvid)
    result = lyrics._ok_result(
        "netease",
        "",
        [lyrics.LyricLine(1.0, "夜航星")],
        True,
        matched={
            "source": "netease",
            "id": "1",
            "track": "夜航星",
            "artist": "不才",
            "duration": 304,
        },
    )
    service._write_cache(bvid, result, prefs)
    assert service._read_cache(bvid, prefs) is not None

    async def no_lrclib(params):
        return []

    monkeypatch.setattr(service, "_fetch_search", no_lrclib)
    monkeypatch.setattr(config.settings, "lyrics_online", False)

    assert service._read_cache(bvid, prefs) is None
    resolved = await service.resolve(bvid, "夜航星 - 不才", "不才", 304)
    assert resolved["status"] == "none"
    assert resolved["reason"] == "disabled"
    assert netease.lyric_ids == []


async def test_snapshot_invalidated_when_either_switch_flips(tmp_path, monkeypatch):
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=netease)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)
    bvid = "BV1xx411c7mD"

    await service.resolve(bvid, "夜航星 - 不才", "不才", 304)
    assert service._snapshot(bvid) is not None

    monkeypatch.setattr(config.settings, "lyrics_netease", False)
    assert service._snapshot(bvid) is None

    monkeypatch.setattr(config.settings, "lyrics_netease", True)
    assert service._snapshot(bvid) is not None

    monkeypatch.setattr(config.settings, "lyrics_qq", False)
    assert service._snapshot(bvid) is None


async def test_search_omits_disabled_provider(tmp_path, monkeypatch):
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
    monkeypatch.setattr(config.settings, "lyrics_netease", False)

    items = await service.search("夜航星")

    assert [item["source"] for item in items] == ["lrclib", "qq"]
    assert netease.searches == []
    assert qq.searches


async def test_sources_reports_online_after_manual_subtitle_resolve(tmp_path, monkeypatch):
    """人工字幕让解析提前结束后，换源菜单仍要报告各在线来源的命中。"""
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 303)],
        lyric_text="[00:01.00]夜航星",
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)
    service.bili = FakeBiliWithManual()
    monkeypatch.setattr(config.settings, "lyrics_bili", True)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)

    result = await service.resolve("BV1xx411c7mD", "夜航星 - 不才", "不才", 304)
    assert result["source"] == "bili"
    assert netease.searches == []  # 人工字幕存在时解析不请求在线来源

    items = await service.sources(
        "BV1xx411c7mD", title="夜航星 - 不才", upper="不才", duration=304
    )
    by_source = {item["source"]: item for item in items}
    assert by_source["bili"]["available"] is True
    assert by_source["netease"]["available"] is True
    assert by_source["netease"]["matched"]["id"] == "1"
    assert by_source["qq"]["available"] is True
    assert by_source["qq"]["matched"]["id"] == "001HGu5r2X2t6f"


async def test_sources_reports_all_matches_after_cached_resolve(tmp_path, monkeypatch):
    """命中缓存后胜出集缩小，换源菜单仍按来源现算、报告全部匹配。"""
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )
    qq = FakeProvider(
        "qq",
        [provider_track("qq", "001HGu5r2X2t6f", "夜航星", "不才", 303)],
        lyric_text="[00:01.00]夜航星",
    )

    async def lrclib(params):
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

    service = online_service(tmp_path, monkeypatch, netease=netease, qq=qq)
    monkeypatch.setattr(service, "_fetch_search", lrclib)
    bvid = "BV1xx411c7mD"

    first = await service.resolve(bvid, "夜航星 - 不才", "不才", 304)
    assert first["source"] == "lrclib"
    second = await service.resolve(bvid, "夜航星 - 不才", "不才", 304)
    assert second["meta"]["cached"] is True  # 第二次命中缓存，胜出集只剩 lrclib

    items = await service.sources(bvid, title="夜航星 - 不才", upper="不才", duration=304)
    by_source = {item["source"]: item for item in items}
    assert by_source["lrclib"]["available"] is True
    assert by_source["netease"]["available"] is True
    assert by_source["qq"]["available"] is True


async def test_snapshot_no_longer_carries_online_matches(tmp_path, monkeypatch):
    """快照只保留 B 站探测信息；在线可用性由 sources() 现算。"""
    netease = FakeProvider(
        "netease",
        [provider_track("netease", "1", "夜航星", "不才", 304)],
        lyric_text="[00:01.00]夜航星",
    )

    async def no_lrclib(params):
        return []

    service = online_service(tmp_path, monkeypatch, netease=netease)
    monkeypatch.setattr(service, "_fetch_search", no_lrclib)
    bvid = "BV1xx411c7mD"
    await service.resolve(bvid, "夜航星 - 不才", "不才", 304)

    snapshot = service._snapshot(bvid)
    assert snapshot is not None
    assert "online_matched" not in snapshot


def test_update_prefs_normalizes_pin_metadata(tmp_path, monkeypatch):
    service = online_service(tmp_path, monkeypatch)
    bvid = "BV1xx411c7mD"

    updated = service.update_prefs(
        bvid,
        pin_source="netease",
        pin_id=" 1910486894 ",
        pin_track="  夜航星 ",
        pin_artist=" 不才 ",
        pin_duration="304",
    )

    assert updated["pin"] == {
        "source": "netease",
        "id": "1910486894",
        "track": "夜航星",
        "artist": "不才",
        "duration": 304,
    }
    assert service.preferences(bvid)["pin"] == updated["pin"]

