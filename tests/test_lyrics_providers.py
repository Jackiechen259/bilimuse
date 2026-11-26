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


async def test_snapshot_keeps_all_online_matched_sources(tmp_path, monkeypatch):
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

    result = await service.resolve(bvid, "夜航星 - 不才", "不才", 304)
    assert result["status"] == "ok"

    snapshot = service._snapshot(bvid)
    assert snapshot is not None
    online_matched = snapshot["online_matched"]
    assert set(online_matched) == {"lrclib", "netease", "qq"}
    assert online_matched["lrclib"]["id"] == "31664182"
    assert online_matched["netease"]["id"] == "1"
    assert online_matched["qq"]["id"] == "001HGu5r2X2t6f"
    assert bvid not in service._online_matched  # 已被快照消费

    items = await service.sources(bvid, title="完全不同的标题", duration=304)
    by_source = {item["source"]: item for item in items}
    assert by_source["lrclib"]["available"] is True
    assert by_source["netease"]["available"] is True
    assert by_source["qq"]["available"] is True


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

