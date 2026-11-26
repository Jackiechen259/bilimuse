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
