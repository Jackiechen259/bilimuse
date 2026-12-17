"""收藏夹列表、分页/全量拉取、全站搜索与收藏夹编辑路由。"""

from __future__ import annotations

from typing import Any

import httpx
from fastapi import APIRouter, HTTPException, Query
from pydantic import BaseModel, Field

from .. import demo
from .. import server as srv
from ..api import BiliError
from ..lyrics import is_valid_bvid

router = APIRouter()


class FavDealRequest(BaseModel):
    aid: int = 0
    bvid: str = ""
    media_type: int = Field(2, ge=1)
    add_folder_ids: list[int] = Field(default_factory=list)
    del_folder_ids: list[int] = Field(default_factory=list)


class FavResourceRef(BaseModel):
    aid: int = 0
    bvid: str = ""
    media_type: int = Field(2, ge=1)


class FolderRemoveRequest(BaseModel):
    items: list[FavResourceRef] = Field(default_factory=list)


def _demo_folder_bvids() -> list[str]:
    if srv.state.demo_folder_bvids is None:
        srv.state.demo_folder_bvids = [t["bvid"] for t in demo.DEMO_TRACKS]
    return srv.state.demo_folder_bvids


def _demo_folder_tracks() -> list[dict[str, Any]]:
    by_bvid = {t["bvid"]: t for t in demo.DEMO_TRACKS}
    return [dict(by_bvid[b]) for b in _demo_folder_bvids() if b in by_bvid]


def _demo_find_track(aid: int, bvid: str) -> dict[str, Any] | None:
    clean_bvid = bvid.strip()
    for t in demo.DEMO_TRACKS:
        if clean_bvid and t["bvid"] == clean_bvid:
            return t
        if aid > 0 and int(t.get("aid") or 0) == aid:
            return t
    return None


@router.get("/api/folders")
async def api_folders() -> dict[str, Any]:
    if srv.state.demo_mode:
        folder = dict(demo.DEMO_FOLDERS[0])
        folder["count"] = len(_demo_folder_tracks())
        return {"folders": [folder]}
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
        items = _demo_folder_tracks()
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
        items = _demo_folder_tracks()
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


@router.get("/api/search")
async def api_search(
    keyword: str = "",
    pn: int = Query(1, ge=1),
    ps: int = Query(20, ge=1, le=50),
) -> dict[str, Any]:
    kw = keyword.strip()
    if not kw:
        return {"items": [], "page": 1, "num_pages": 0, "total": 0, "has_more": False}
    if srv.state.demo_mode:
        lower = kw.lower()
        matched = [
            dict(t)
            for t in demo.DEMO_TRACKS
            if lower in t["title"].lower()
            or lower in t["upper"].lower()
            or lower in t["intro"].lower()
        ]
        return {
            "items": matched,
            "page": 1,
            "num_pages": 1 if matched else 0,
            "total": len(matched),
            "has_more": False,
        }
    bili = srv.state.bili
    assert bili is not None
    try:
        return await bili.search_videos(kw, page=pn, size=ps)
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.get("/api/fav/folders")
async def api_fav_folders(
    aid: int = Query(0, ge=0),
    bvid: str = "",
    media_type: int = Query(2, ge=1),
) -> dict[str, Any]:
    if srv.state.demo_mode:
        track = _demo_find_track(aid, bvid)
        if track is None:
            raise HTTPException(404, "找不到该演示视频")
        bvids = _demo_folder_bvids()
        folder = dict(demo.DEMO_FOLDERS[0])
        folder["count"] = len(bvids)
        folder["fav_state"] = 1 if track["bvid"] in bvids else 0
        return {"aid": int(track["aid"]), "folders": [folder]}

    bili = srv.state.bili
    assert bili is not None
    clean_bvid = bvid.strip()
    if aid <= 0:
        if not clean_bvid or not is_valid_bvid(clean_bvid):
            raise HTTPException(400, "缺少有效的 aid 或 bvid")
        try:
            aid = await bili.resolve_aid(clean_bvid)
        except (BiliError, httpx.HTTPError) as exc:
            raise srv._http_error(exc)
    try:
        folders = await bili.folders_for_video(aid, media_type)
        return {"aid": aid, "folders": folders}
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.post("/api/fav/deal")
async def api_fav_deal(req: FavDealRequest) -> dict[str, Any]:
    add_ids = list(dict.fromkeys(int(x) for x in req.add_folder_ids))
    del_ids = list(dict.fromkeys(int(x) for x in req.del_folder_ids))
    if not add_ids and not del_ids:
        raise HTTPException(400, "没有需要修改的收藏夹")

    if srv.state.demo_mode:
        track = _demo_find_track(req.aid, req.bvid)
        if track is None:
            raise HTTPException(404, "找不到该演示视频")
        bvids = _demo_folder_bvids()
        demo_fid = int(demo.DEMO_FOLDERS[0]["id"])
        if demo_fid in add_ids and track["bvid"] not in bvids:
            bvids.append(track["bvid"])
        if demo_fid in del_ids and track["bvid"] in bvids:
            bvids.remove(track["bvid"])
        return {"ok": True, "aid": int(track["aid"])}

    bili = srv.state.bili
    assert bili is not None
    aid = req.aid
    clean_bvid = req.bvid.strip()
    if aid <= 0:
        if not clean_bvid or not is_valid_bvid(clean_bvid):
            raise HTTPException(400, "缺少有效的 aid 或 bvid")
        try:
            aid = await bili.resolve_aid(clean_bvid)
        except (BiliError, httpx.HTTPError) as exc:
            raise srv._http_error(exc)
    try:
        await bili.deal_fav_resource(aid, add_ids, del_ids, req.media_type)
        return {"ok": True, "aid": aid}
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.post("/api/folder/{fid}/remove")
async def api_folder_remove(fid: int, req: FolderRemoveRequest) -> dict[str, Any]:
    if not req.items:
        raise HTTPException(400, "请选择要移除的视频")

    if srv.state.demo_mode:
        bvids = _demo_folder_bvids()
        if fid != int(demo.DEMO_FOLDERS[0]["id"]):
            raise HTTPException(404, "演示收藏夹不存在")
        removed = 0
        for ref in req.items:
            track = _demo_find_track(ref.aid, ref.bvid)
            if track and track["bvid"] in bvids:
                bvids.remove(track["bvid"])
                removed += 1
        return {"ok": True, "removed": removed}

    bili = srv.state.bili
    assert bili is not None
    pairs: list[tuple[int, int]] = []
    for ref in req.items:
        aid = ref.aid
        if aid <= 0:
            clean_bvid = ref.bvid.strip()
            if not clean_bvid or not is_valid_bvid(clean_bvid):
                raise HTTPException(400, "包含无效的视频标识")
            try:
                aid = await bili.resolve_aid(clean_bvid)
            except (BiliError, httpx.HTTPError) as exc:
                raise srv._http_error(exc)
        pairs.append((aid, ref.media_type))
    try:
        removed = await bili.batch_del_fav_resources(fid, pairs)
        return {"ok": True, "removed": removed}
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)
