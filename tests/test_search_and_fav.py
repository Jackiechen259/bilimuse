"""全站搜索与收藏夹编辑的后端测试。"""

from __future__ import annotations

import hashlib
import urllib.parse

import httpx
import pytest
from fastapi.testclient import TestClient

from bilimuse import server
from bilimuse.api import (
    BiliClient,
    NotLoggedIn,
    clean_search_title,
    parse_duration_seconds,
)
from bilimuse.auth import Session


@pytest.fixture(scope="module")
def demo_api():
    prev_demo = server.state.demo_mode
    prev_bvids = server.state.demo_folder_bvids
    server.state.demo_mode = True
    server.state.demo_folder_bvids = None
    with TestClient(server.app) as client:
        yield client
    server.state.demo_mode = prev_demo
    server.state.demo_folder_bvids = prev_bvids


def test_clean_search_title_and_duration_helpers():
    assert (
        clean_search_title('<em class="keyword">夜航星</em> &amp; Cover &lt;Live&gt;')
        == "夜航星 & Cover <Live>"
    )
    assert parse_duration_seconds(125) == 125
    assert parse_duration_seconds("3:45") == 225
    assert parse_duration_seconds("1:02:30") == 3750
    assert parse_duration_seconds("bad") == 0
    assert parse_duration_seconds(True) == 0


def test_build_wbi_query_uses_percent20_and_filters_chars():
    img = "7cd084941338484aae1ad9425b84077c"
    sub = "4932caff0ff746eab6f01bf08b70ac45"
    q = BiliClient._build_wbi_query({"keyword": "夜 航星!()*"}, img, sub)
    assert "keyword=%E5%A4%9C%20%E8%88%AA%E6%98%9F&" in q
    assert "+" not in q
    body, w_rid = q.rsplit("&w_rid=", 1)
    assert len(w_rid) == 32
    # 验证与标准 mixin key 拼出的 md5 完全一致
    expected_mixin = "ea1db124af3c7062474693fa704f4ff8"
    assert w_rid == hashlib.md5((body + expected_mixin).encode()).hexdigest()


async def test_bili_client_search_videos_and_wbi_url():
    seen_queries: list[str] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/x/frontend/finger/spi":
            return httpx.Response(200, json={"code": 0, "data": {"b_3": "b3", "b_4": "b4"}})
        if request.url.path == "/x/web-interface/nav":
            return httpx.Response(
                200,
                json={
                    "code": 0,
                    "data": {
                        "isLogin": True,
                        "mid": 42,
                        "wbi_img": {
                            "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                            "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png",
                        },
                    },
                },
            )
        if request.url.path == "/x/web-interface/wbi/search/type":
            seen_queries.append(request.url.query.decode("ascii"))
            return httpx.Response(
                200,
                json={
                    "code": 0,
                    "data": {
                        "page": 1,
                        "numPages": 3,
                        "numResults": 45,
                        "result": [
                            {
                                "aid": 9001,
                                "bvid": "BV1xx411c7mD",
                                "title": '<em class="keyword">Neon</em> City &amp; Rain',
                                "pic": "//i0.hdslb.com/bfs/archive/demo.jpg",
                                "author": "SynthUp",
                                "duration": "04:15",
                                "pubdate": 1700000000,
                                "description": "desc <b>1</b>",
                                "play": 12345,
                            },
                            {"aid": 0, "bvid": ""},
                        ],
                    },
                },
            )
        return httpx.Response(404)

    client = BiliClient(Session(cookies={"SESSDATA": "ok", "bili_jct": "csrf"}, mid=42))
    await client.http.aclose()
    client.http = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    try:
        res = await client.search_videos("Neon City", page=1, size=20)
    finally:
        await client.close()

    assert len(seen_queries) == 1
    assert "keyword=Neon%20City" in seen_queries[0]
    assert "+" not in seen_queries[0]
    assert res["total"] == 45
    assert res["has_more"] is True
    assert len(res["items"]) == 1
    item = res["items"][0]
    assert item["aid"] == 9001
    assert item["bvid"] == "BV1xx411c7mD"
    assert item["title"] == "Neon City & Rain"
    assert item["cover"] == "https://i0.hdslb.com/bfs/archive/demo.jpg"
    assert item["upper"] == "SynthUp"
    assert item["duration"] == 255
    assert item["intro"] == "desc 1"
    assert item["play"] == 12345


async def test_bili_client_fav_deal_and_batch_del():
    posts: list[tuple[str, dict[str, str]]] = []
    gets: list[tuple[str, dict[str, str]]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/x/v3/fav/folder/created/list-all":
            gets.append((request.url.path, dict(request.url.params)))
            return httpx.Response(
                200,
                json={
                    "code": 0,
                    "data": {
                        "list": [
                            {"id": 11, "title": "默认收藏夹", "media_count": 5, "fav_state": 1},
                            {"id": 22, "title": "歌单", "media_count": 10, "fav_state": 0},
                        ]
                    },
                },
            )
        if request.url.path in {"/x/v3/fav/resource/deal", "/x/v3/fav/resource/batch-del"}:
            parsed = dict(urllib.parse.parse_qsl(request.content.decode("utf-8")))
            posts.append((request.url.path, parsed))
            return httpx.Response(200, json={"code": 0, "data": {}})
        return httpx.Response(404)

    client = BiliClient(Session(cookies={"SESSDATA": "ok", "bili_jct": "csrf123"}, mid=42))
    await client.http.aclose()
    client.http = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    client._folders_cache = ([{"id": 11, "title": "old"}], 9e18)
    try:
        folders = await client.folders_for_video(aid=9001, media_type=2)
        assert len(folders) == 2
        assert folders[0]["fav_state"] == 1 and folders[1]["fav_state"] == 0
        # folders_for_video 不应覆写普通的 _folders_cache
        assert client._folders_cache is not None

        await client.deal_fav_resource(9001, [22], [11], media_type=2)
        assert client._folders_cache is None

        # 25 条应拆成 20 + 5 两批
        pairs = [(1000 + i, 2) for i in range(25)]
        removed = await client.batch_del_fav_resources(22, pairs)
        assert removed == 25
    finally:
        await client.close()

    assert gets[0][1]["rid"] == "9001"
    assert posts[0] == (
        "/x/v3/fav/resource/deal",
        {
            "rid": "9001",
            "type": "2",
            "add_media_ids": "22",
            "del_media_ids": "11",
            "platform": "web",
            "csrf": "csrf123",
        },
    )
    assert posts[1][0] == "/x/v3/fav/resource/batch-del"
    assert posts[1][1]["media_id"] == "22"
    assert posts[1][1]["csrf"] == "csrf123"
    assert len(posts[1][1]["resources"].split(",")) == 20
    assert len(posts[2][1]["resources"].split(",")) == 5


async def test_fav_mutations_require_csrf_and_handle_minus_101():
    async def expired_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"code": -101, "message": "账号未登录"})

    no_csrf = BiliClient(Session(cookies={"SESSDATA": "ok"}, mid=42))
    try:
        with pytest.raises(NotLoggedIn):
            await no_csrf.deal_fav_resource(1, [2], [])
    finally:
        await no_csrf.close()

    expired = BiliClient(Session(cookies={"SESSDATA": "ok", "bili_jct": "x"}, mid=42))
    await expired.http.aclose()
    expired.http = httpx.AsyncClient(transport=httpx.MockTransport(expired_handler))
    try:
        with pytest.raises(NotLoggedIn):
            await expired.batch_del_fav_resources(1, [(10, 2)])
    finally:
        await expired.close()


def test_demo_search_fav_deal_and_remove_routes(demo_api):
    search = demo_api.get("/api/search", params={"keyword": "夜航星"}).json()
    assert search["total"] == 1
    assert search["items"][0]["bvid"] == "DEMO0001"
    assert search["items"][0]["aid"] == 10001

    empty_search = demo_api.get("/api/search", params={"keyword": "  "}).json()
    assert empty_search["items"] == []

    # 从演示收藏夹移除 DEMO0002
    rem = demo_api.post(
        "/api/folder/-1/remove",
        json={"items": [{"aid": 10002, "bvid": "DEMO0002", "media_type": 2}]},
    )
    assert rem.status_code == 200
    assert rem.json()["removed"] == 1

    folder = demo_api.get("/api/folder/-1").json()
    assert [i["bvid"] for i in folder["items"]] == ["DEMO0001", "DEMO0003"]

    # 查询 DEMO0002 的收藏夹状态应为未收藏 (fav_state=0)
    favs = demo_api.get("/api/fav/folders", params={"bvid": "DEMO0002"}).json()
    assert favs["folders"][0]["fav_state"] == 0

    # 再加回演示收藏夹
    deal = demo_api.post(
        "/api/fav/deal",
        json={"bvid": "DEMO0002", "add_folder_ids": [-1], "del_folder_ids": []},
    )
    assert deal.status_code == 200

    restored = demo_api.get("/api/folder/-1").json()
    assert len(restored["items"]) == 3
