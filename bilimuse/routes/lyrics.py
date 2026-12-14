"""歌词解析、换源、搜索、本地导入与偏好路由。"""

from __future__ import annotations

from typing import Any

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel

from .. import server as srv
from ..lyrics import MAX_LRC_BYTES, is_valid_bvid, none_result

router = APIRouter()


class LyricsImport(BaseModel):
    lrc: str = ""


class LyricsPrefsPatch(BaseModel):
    offset: float | None = None
    offset_mode: str | None = None
    pin_source: str | None = None
    pin_id: str | int | None = None


class LyricsUse(BaseModel):
    source: str = "lrclib"
    id: str | int
    track: str = ""
    artist: str = ""
    duration: int = 0


def _lyrics_bvid(bvid: str) -> str:
    """bvid 是路径参数：不合法直接 400，任何情况下都不拼路径。"""
    if not is_valid_bvid(bvid):
        raise HTTPException(400, "bvid 不合法")
    return bvid


@router.get("/api/lyrics/search")
async def api_lyrics_search(q: str = "") -> dict[str, Any]:
    """在线来源搜索（换源 / 手改匹配用），每个来源最多 5 条。"""
    svc = srv.state.lyrics
    if svc is None:
        return {"items": []}
    try:
        items = await svc.search(q)
    except Exception:
        items = []
    return {"items": items}


@router.get("/api/lyrics/{bvid}")
async def api_lyrics(
    bvid: str,
    title: str = "",
    upper: str = "",
    duration: float = 0.0,
    refresh: int = 0,
) -> dict[str, Any]:
    """解析歌词；除非法 bvid（400）外永远 200，错误退化成 status:none。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
    if svc is None:
        return none_result("error")
    try:
        return await svc.resolve(
            bvid,
            title=title,
            upper=upper,
            duration=duration,
            refresh=bool(refresh),
        )
    except Exception:
        return none_result("error")


@router.get("/api/lyrics/{bvid}/sources")
async def api_lyrics_sources(
    bvid: str,
    title: str = "",
    upper: str = "",
    duration: float = 0.0,
) -> dict[str, Any]:
    """换源菜单：各来源可用性与标签。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
    if svc is None:
        return {"items": []}
    try:
        items = await svc.sources(bvid, title=title, upper=upper, duration=duration)
    except Exception:
        items = []
    return {"items": items}


@router.post("/api/lyrics/{bvid}")
async def api_lyrics_import(bvid: str, payload: LyricsImport) -> dict[str, Any]:
    """导入本地 LRC；超过 256 KB 或内容为空返回 400。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
    if svc is None:
        return none_result("error")
    text = payload.lrc or ""
    try:
        size = len(text.encode("utf-8"))
    except UnicodeEncodeError:
        raise HTTPException(400, "歌词内容不是有效的文本")
    if size > MAX_LRC_BYTES:
        raise HTTPException(400, "歌词文件超过 256 KB")
    try:
        return await svc.import_lrc(bvid, text)
    except ValueError as exc:
        raise HTTPException(400, str(exc))
    except Exception:
        return none_result("error")


@router.delete("/api/lyrics/{bvid}")
async def api_lyrics_delete(bvid: str) -> dict[str, Any]:
    """删除本地 LRC 与抓取缓存，不动用户偏好。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
    if svc is None:
        return {"ok": False}
    try:
        return await svc.delete(bvid)
    except Exception:
        return {"ok": False}


@router.post("/api/lyrics/{bvid}/prefs")
async def api_lyrics_prefs(bvid: str, payload: LyricsPrefsPatch) -> dict[str, Any]:
    """更新偏移 / 锁定来源；字段可省略，传 null 表示清除。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
    if svc is None:
        raise HTTPException(503, "歌词服务未就绪")
    kwargs: dict[str, Any] = {}
    fields = payload.model_fields_set
    if "offset" in fields:
        kwargs["offset"] = payload.offset
    if "offset_mode" in fields:
        kwargs["offset_mode"] = payload.offset_mode
    if "pin_source" in fields:
        kwargs["pin_source"] = payload.pin_source
    if "pin_id" in fields:
        kwargs["pin_id"] = payload.pin_id
    try:
        return svc.update_prefs(bvid, **kwargs)
    except ValueError as exc:
        raise HTTPException(400, str(exc))
    except Exception:
        return {"offset": 0.0, "pin": None}


@router.post("/api/lyrics/{bvid}/use")
async def api_lyrics_use(bvid: str, payload: LyricsUse) -> dict[str, Any]:
    """采用某条候选并锁定；source 省略时默认 lrclib。"""
    _lyrics_bvid(bvid)
    svc = srv.state.lyrics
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
