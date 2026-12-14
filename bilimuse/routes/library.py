"""收藏夹列表与分页/全量拉取路由。"""

from __future__ import annotations

from typing import Any

import httpx
from fastapi import APIRouter, Query

from .. import demo
from .. import server as srv
from ..api import BiliError

router = APIRouter()


@router.get("/api/folders")
async def api_folders() -> dict[str, Any]:
    if srv.state.demo_mode:
        return {"folders": demo.DEMO_FOLDERS}
    bili = srv.state.bili
    assert bili is not None
    try:
        return {"folders": await bili.folders(force=True)}
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.get("/api/folder/{fid}/all")
async def api_folder_all(fid: int, keyword: str = "") -> dict[str, Any]:
    """整夹内容：随机播放要覆盖全部视频，不能只取第一页。"""
    if srv.state.demo_mode:
        items = [dict(t) for t in demo.DEMO_TRACKS]
        if keyword:
            items = [t for t in items if keyword.lower() in t["title"].lower()]
        return {"items": items, "total": len(items)}
    bili = srv.state.bili
    assert bili is not None
    try:
        return await srv.load_all_folder_items(bili, fid, keyword)
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.get("/api/folder/{fid}")
async def api_folder(
    fid: int,
    pn: int = Query(1, ge=1),
    # 上限仍放行到 50，兼容可能被缓存的旧前端；api.folder_items 会统一压到 40
    ps: int = Query(30, ge=1, le=50),
    keyword: str = "",
) -> dict[str, Any]:
    if srv.state.demo_mode:
        items = [dict(t) for t in demo.DEMO_TRACKS]
        if keyword:
            items = [t for t in items if keyword.lower() in t["title"].lower()]
        return {
            "title": demo.DEMO_FOLDERS[0]["title"],
            "items": items,
            "has_more": False,
            "total": len(items),
        }
    bili = srv.state.bili
    assert bili is not None
    try:
        data = await bili.folder_items(fid, pn, ps, keyword)
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)
    # 标题只在第一页取一次；翻页时不必再拉整个收藏夹列表
    if pn == 1:
        folders = {f["id"]: f["title"] for f in (await bili.folders())}
        data["title"] = folders.get(fid, "收藏夹")
    else:
        data["title"] = ""
    # 过滤掉"已失效"的稿件
    data["items"] = [i for i in data["items"] if i["bvid"] and not (i["attr"] & 9)]
    return data
