"""FastAPI 服务：登录、收藏夹、音频流代理（BTR）。

浏览器里的 <audio> 只能整段拉流，不能自己发多 Range 请求，所以真正的
多线程逻辑放在服务端：前端只连本地 /api/stream，服务端把远程音频按块
并发拉下来、按序吐给浏览器，并且支持 Range 以便拖动进度条。
"""

from __future__ import annotations

import asyncio
import mimetypes
import sys
import time
import uuid
from collections import OrderedDict
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Literal

import httpx
from fastapi import FastAPI, HTTPException, Query, Request, Response
from fastapi.responses import FileResponse, HTMLResponse, StreamingResponse
from pydantic import BaseModel, Field

from . import auth, demo
from .api import BiliClient, BiliError, FAV_MAX_PAGE_SIZE, NotLoggedIn, pick_audio
from .btr import BTRStream, SimpleStream, StreamError, build_stream
from .config import CACHE_DIR, REFERER, THEMES, UA, VERSION, WEB_DIR, settings
from .lyrics import (
    LRCLIB_UA,
    MAX_LRC_BYTES,
    LyricsService,
    is_valid_bvid,
    none_result,
)

MEDIA_HEADERS = {
    "User-Agent": UA,
    "Referer": REFERER,
    "Origin": "https://www.bilibili.com",
    "Accept": "*/*",
    "Accept-Encoding": "identity",
}

MAX_TRACKS = 48


@dataclass
class Track:
    id: str
    bvid: str
    title: str
    size: int
    quality: str
    bandwidth: int
    codecs: str
    mime: str
    duration: int
    stream: Any
    created: float = field(default_factory=time.time)

    def public(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "bvid": self.bvid,
            "title": self.title,
            "size": self.size,
            "quality": self.quality,
            "bandwidth": self.bandwidth,
            "codecs": self.codecs,
            "mime": self.mime,
            "duration": self.duration,
            "mode": self.stream.snapshot()["mode"],
            "nodes": len(self.stream.snapshot()["nodes"]),
        }


@dataclass
class DesktopLogin:
    """桌面壳官方登录窗口的一次性会话。

    前端发起 -> 桌面壳轮询领取并打开内嵌官方登录页 -> 壳读到 cookie 后回传。
    id 是一次性随机串，避免前端拿错别的登录请求。
    """

    id: str
    mode: str
    status: str = "pending"
    message: str = "正在打开 B 站官方登录窗口…"
    user: dict[str, Any] | None = None
    created: float = field(default_factory=time.time)
    updated: float = field(default_factory=time.time)

    def public(self) -> dict[str, Any]:
        return {
            "request_id": self.id,
            "mode": self.mode,
            "status": self.status,
            "message": self.message,
            "user": self.user,
        }


# 发起后多久还没被桌面壳领走就当作失败，避免前端一直转圈
DESKTOP_LOGIN_CLAIM_TIMEOUT = 30.0


class State:
    bili: BiliClient | None = None
    media: httpx.AsyncClient | None = None
    # 歌词：独立、不带 B 站 Cookie 的 LRCLIB 客户端 + 解析服务
    lrclib: httpx.AsyncClient | None = None
    lyrics: LyricsService | None = None
    tracks: "OrderedDict[str, Track]" = OrderedDict()
    by_bvid: dict[str, tuple[str, float]] = {}
    resolve_locks: dict[str, asyncio.Lock] = {}
    demo_mode: bool = False
    demo_files: dict[str, Path] = {}
    demo_bvid_to_idx: dict[str, int] = {}
    # 桌面壳模式：只有边车带 --desktop 时，才允许通过官方登录窗口换 cookie
    desktop_shell: bool = False
    desktop_login: "DesktopLogin | None" = None


state = State()


@asynccontextmanager
async def lifespan(app: FastAPI):
    session = auth.load()
    state.bili = BiliClient(session)
    state.media = httpx.AsyncClient(
        headers=MEDIA_HEADERS,
        timeout=httpx.Timeout(30.0, connect=10.0),
        follow_redirects=True,
        limits=httpx.Limits(max_connections=96, max_keepalive_connections=48),
    )
    # LRCLIB 必须走独立客户端：绝不带上 B 站 Cookie / Referer（隐私契约）
    state.lrclib = httpx.AsyncClient(
        headers={"User-Agent": LRCLIB_UA, "Accept": "application/json"},
        timeout=httpx.Timeout(6.0, connect=4.0),
        follow_redirects=True,
        limits=httpx.Limits(max_connections=8, max_keepalive_connections=4),
    )
    state.lyrics = LyricsService(state.bili, state.lrclib)
    if state.demo_mode:
        state.demo_files = demo.ensure_audio(CACHE_DIR)
        state.demo_bvid_to_idx = {t["bvid"]: i for i, t in enumerate(demo.DEMO_TRACKS)}
    yield
    await state.bili.close()
    await state.media.aclose()
    if state.lrclib is not None:
        await state.lrclib.aclose()


app = FastAPI(title="BiliMuse", version=VERSION, lifespan=lifespan)


# ------------------------------------------------------------------ 工具


def parse_range(header: str | None, total: int) -> tuple[int, int] | None:
    """解析 Range 头，返回 [start, end) 或 None（不支持/无 Range）。"""
    if not header or not total:
        return None
    header = header.strip()
    if not header.lower().startswith("bytes="):
        return None
    spec = header[6:].split(",")[0].strip()
    if "-" not in spec:
        return None
    raw_start, raw_end = spec.split("-", 1)
    try:
        if raw_start == "":
            length = int(raw_end)
            if length <= 0:
                return None
            start = max(0, total - length)
            return start, total
        start = int(raw_start)
        end = int(raw_end) + 1 if raw_end else total
    except ValueError:
        return None
    if start >= total:
        return None
    end = min(end, total)
    if end <= start:
        return None
    return start, end


def _http_error(exc: Exception) -> HTTPException:
    if isinstance(exc, NotLoggedIn):
        return HTTPException(401, "未登录或登录已失效")
    if isinstance(exc, BiliError):
        return HTTPException(502, f"B 站接口返回错误 {exc.code}：{exc.message}")
    if isinstance(exc, StreamError):
        return HTTPException(502, f"音频流不可用：{exc}")
    return HTTPException(500, f"内部错误：{exc}")


def _media_type(track: Track) -> str:
    if track.mime:
        return track.mime.split(";")[0]
    return mimetypes.guess_type(f"x.{track.codecs or ''}")[0] or "audio/mp4"


# ------------------------------------------------------------------ 生命周期接口


@app.get("/api/state")
async def api_state() -> dict[str, Any]:
    bili = state.bili
    assert bili is not None
    user = bili.session.public()
    if user["logged_in"] and not user["uname"]:
        try:
            await bili.refresh_profile()
            user = bili.session.public()
        except (BiliError, httpx.HTTPError):
            pass
    return {
        "version": VERSION,
        "demo": state.demo_mode,
        "desktop": state.desktop_shell,
        "user": user,
        "settings": settings.public(),
    }


class LoginQR(BaseModel):
    pass


@app.post("/api/login/qr")
async def api_login_qr() -> dict[str, Any]:
    bili = state.bili
    assert bili is not None
    try:
        data = await bili.qr_generate()
        import segno

        qr = segno.make(data["url"], error="m")
        svg = qr.svg_data_uri(scale=6, dark="#0b0d12", light="#ffffff")
        return {"key": data["key"], "url": data["url"], "qr": svg}
    except (BiliError, httpx.HTTPError) as exc:
        raise _http_error(exc)


@app.get("/api/login/poll")
async def api_login_poll(key: str = Query(..., min_length=8)) -> dict[str, Any]:
    bili = state.bili
    assert bili is not None
    try:
        result = await bili.qr_poll(key)
    except (BiliError, httpx.HTTPError) as exc:
        raise _http_error(exc)
    if result["status"] == "success":
        auth.save(bili.session)
        result["user"] = bili.session.public()
        result.pop("cookies", None)
    return result


# -------------------------------------------------- 桌面壳官方登录窗口（密码 / 短信）

class DesktopLoginStart(BaseModel):
    mode: str = "sms"


class DesktopLoginCookies(BaseModel):
    request_id: str
    cookies: dict[str, str] = Field(default_factory=dict)


class DesktopLoginCancel(BaseModel):
    request_id: str
    message: str = "已取消登录"


def _require_desktop() -> None:
    if not state.desktop_shell:
        raise HTTPException(404, "账号密码 / 短信登录只在桌面版提供，网页版请扫码登录")


@app.post("/api/desktop/login/request")
async def api_desktop_login_request(payload: DesktopLoginStart) -> dict[str, Any]:
    """前端发起一次官方登录窗口请求，桌面壳会轮询领取。"""
    _require_desktop()
    mode = payload.mode.strip().lower()
    if mode not in {"password", "sms"}:
        raise HTTPException(422, "mode 只能是 password 或 sms")
    req = DesktopLogin(id=uuid.uuid4().hex, mode=mode)
    state.desktop_login = req
    return req.public()


@app.get("/api/desktop/login/pending")
async def api_desktop_login_pending() -> Any:
    """桌面壳轮询：取走一个待打开的登录请求（取走即标记 claimed）。"""
    _require_desktop()
    req = state.desktop_login
    if req is None or req.status != "pending":
        return Response(status_code=204)
    if time.time() - req.created > DESKTOP_LOGIN_CLAIM_TIMEOUT:
        req.status = "expired"
        req.message = "登录请求已超时，请重试"
        req.updated = time.time()
        return Response(status_code=204)
    req.status = "claimed"
    req.message = "已打开 B 站官方登录窗口，请在其中完成登录"
    req.updated = time.time()
    return {"request_id": req.id, "mode": req.mode}


@app.get("/api/desktop/login/status")
async def api_desktop_login_status(
    request_id: str = Query(..., min_length=8),
) -> dict[str, Any]:
    """前端轮询登录进度。"""
    _require_desktop()
    req = state.desktop_login
    if req is None or req.id != request_id:
        return {
            "request_id": request_id,
            "mode": "",
            "status": "expired",
            "message": "登录请求已失效，请重新发起",
            "user": None,
        }
    # 点了按钮但桌面壳一直没来领：别让前端无限转圈
    if (
        req.status == "pending"
        and time.time() - req.created > DESKTOP_LOGIN_CLAIM_TIMEOUT
    ):
        req.status = "expired"
        req.message = "登录窗口没有打开，请重试"
        req.updated = time.time()
    return req.public()


@app.post("/api/desktop/login/cookies")
async def api_desktop_login_cookies(payload: DesktopLoginCookies) -> dict[str, Any]:
    """桌面壳从官方登录页读到 cookie 后回传，这里校验并落盘。"""
    _require_desktop()
    req = state.desktop_login
    if req is None or req.id != payload.request_id:
        raise HTTPException(409, "登录请求已失效，请重新发起")
    if req.status in {"success", "cancelled", "expired"}:
        return req.public()

    bili = state.bili
    assert bili is not None
    try:
        user = await bili.login_from_cookies(payload.cookies)
    except NotLoggedIn as exc:
        message = f"登录态校验失败：{exc.message}，请重试"
    except BiliError as exc:
        message = f"登录态校验失败：{exc.message or exc.code}"
    except httpx.HTTPError as exc:
        message = f"登录态校验失败：网络错误（{exc}）"
    except ValueError as exc:
        # nav 有时会返回风控 HTML 而不是 JSON
        message = f"登录态校验失败：B 站返回了无法解析的响应（{exc}）"
    else:
        try:
            auth.save(bili.session)
            message = "登录成功"
        except OSError as exc:
            # 本次会话已经可用，只是重启后要重新登录；不要因此把用户卡在失败页
            message = f"登录成功，但登录态保存失败：{exc}"
        # 旧账号的音轨缓存不能带进新会话
        state.tracks.clear()
        state.by_bvid.clear()
        req.status = "success"
        req.message = message
        req.user = user
        req.updated = time.time()
        return req.public()

    req.status = "failed"
    req.message = message
    req.user = None
    req.updated = time.time()
    return req.public()


@app.post("/api/desktop/login/cancel")
async def api_desktop_login_cancel(payload: DesktopLoginCancel) -> dict[str, Any]:
    """用户关掉登录窗口 / 关掉登录弹窗时取消这次请求。"""
    _require_desktop()
    req = state.desktop_login
    if req is not None and req.id == payload.request_id:
        # 已经成功的不再覆盖，避免"登录成功但窗口刚好被关"的竞态
        if req.status in {"pending", "claimed"}:
            req.status = "cancelled"
            req.message = payload.message or "已取消登录"
            req.updated = time.time()
        return req.public()
    return {
        "request_id": payload.request_id,
        "mode": "",
        "status": "expired",
        "message": "登录请求已失效",
        "user": None,
    }


@app.post("/api/logout")
async def api_logout() -> dict[str, Any]:
    bili = state.bili
    assert bili is not None
    auth.clear()
    bili.session.cookies = {}
    bili.session.mid = 0
    bili.session.uname = ""
    bili.session.face = ""
    bili.http.cookies.clear()
    state.tracks.clear()
    state.by_bvid.clear()
    if state.desktop_login is not None and state.desktop_login.status in {
        "pending",
        "claimed",
    }:
        state.desktop_login.status = "cancelled"
        state.desktop_login.message = "已退出登录"
        state.desktop_login.updated = time.time()
    return {"ok": True}


# ------------------------------------------------------------------ 收藏夹

# 随机播放整个收藏夹时，一次把分页全部拉完。
# 注意 ps 不能超过 FAV_MAX_PAGE_SIZE（40），否则 B 站直接返回 -400。
FULL_PAGE_SIZE = FAV_MAX_PAGE_SIZE
FULL_MAX_PAGES = 200
FULL_MAX_EMPTY_PAGES = 3
FULL_PAGE_GAP = 0.1


async def load_all_folder_items(
    bili: BiliClient,
    media_id: int,
    keyword: str = "",
    *,
    page_size: int = FULL_PAGE_SIZE,
    max_pages: int = FULL_MAX_PAGES,
    page_gap: float = FULL_PAGE_GAP,
) -> dict[str, Any]:
    """把一个收藏夹（或搜索结果）的所有分页拉完，供「随机播放整个收藏夹」使用。

    规则与安卓端 FolderPager 保持一致：
    - 按 bvid 去重，保留接口返回顺序；
    - has_more=false 时停止；
    - 整页失效稿件被过滤成空页时继续翻，连续空页超过上限才停止；
    - 整页都是重复数据时停止（接口忽略 pn 的死循环保护）。
    """
    items: list[dict[str, Any]] = []
    seen: set[str] = set()
    total = 0
    page = 1
    empty_pages = 0
    while page <= max_pages:
        data = await bili.folder_items(media_id, page, page_size, keyword)
        raw = data.get("items") or []
        valid = 0
        added = 0
        for item in raw:
            bvid = str(item.get("bvid") or "")
            if not bvid:
                continue
            if int(item.get("attr") or 0) & 9:
                continue
            valid += 1
            if bvid in seen:
                continue
            seen.add(bvid)
            items.append(item)
            added += 1
        if not keyword:
            total = int(data.get("total") or total)
        if not data.get("has_more"):
            break
        if not raw or valid == 0:
            # 空页，或整页都是失效稿件（会被过滤掉）：继续往后翻。
            empty_pages += 1
            if empty_pages >= FULL_MAX_EMPTY_PAGES:
                break
        else:
            empty_pages = 0
            if added == 0:
                # 整页都是重复数据：接口没有按 pn 翻页，继续只会死循环。
                break
        page += 1
        if page <= max_pages and page_gap > 0:
            await asyncio.sleep(page_gap)
    return {"items": items, "total": total or len(items)}


@app.get("/api/folders")
async def api_folders() -> dict[str, Any]:
    if state.demo_mode:
        return {"folders": demo.DEMO_FOLDERS}
    bili = state.bili
    assert bili is not None
    try:
        return {"folders": await bili.folders()}
    except (BiliError, httpx.HTTPError) as exc:
        raise _http_error(exc)


@app.get("/api/folder/{fid}/all")
async def api_folder_all(fid: int, keyword: str = "") -> dict[str, Any]:
    """整夹内容：随机播放要覆盖全部视频，不能只取第一页。"""
    if state.demo_mode:
        items = [dict(t) for t in demo.DEMO_TRACKS]
        if keyword:
            items = [t for t in items if keyword.lower() in t["title"].lower()]
        return {"items": items, "total": len(items)}
    bili = state.bili
    assert bili is not None
    try:
        return await load_all_folder_items(bili, fid, keyword)
    except (BiliError, httpx.HTTPError) as exc:
        raise _http_error(exc)


@app.get("/api/folder/{fid}")
async def api_folder(
    fid: int,
    pn: int = Query(1, ge=1),
    # 上限仍放行到 50，兼容可能被缓存的旧前端；api.folder_items 会统一压到 40
    ps: int = Query(30, ge=1, le=50),
    keyword: str = "",
) -> dict[str, Any]:
    if state.demo_mode:
        items = [dict(t) for t in demo.DEMO_TRACKS]
        if keyword:
            items = [t for t in items if keyword.lower() in t["title"].lower()]
        return {
            "title": demo.DEMO_FOLDERS[0]["title"],
            "items": items,
            "has_more": False,
            "total": len(items),
        }
    bili = state.bili
    assert bili is not None
    try:
        data = await bili.folder_items(fid, pn, ps, keyword)
    except (BiliError, httpx.HTTPError) as exc:
        raise _http_error(exc)
    # 标题只在第一页取一次；翻页时不必再拉整个收藏夹列表
    if pn == 1:
        folders = {f["id"]: f["title"] for f in (await bili.folders())}
        data["title"] = folders.get(fid, "收藏夹")
    else:
        data["title"] = ""
    # 过滤掉"已失效"的稿件
    data["items"] = [i for i in data["items"] if i["bvid"] and not (i["attr"] & 9)]
    return data


# ------------------------------------------------------------------ 取流


async def _demo_track(bvid: str, base_url: str) -> Track:
    idx = state.demo_bvid_to_idx[bvid]
    meta = demo.DEMO_TRACKS[idx]
    path = state.demo_files[bvid]
    url = f"{base_url.rstrip('/')}/demo/audio/{path.name}"
    stream = await build_stream(
        state.media,
        url,
        (),
        headers={"Referer": "http://127.0.0.1"},
        concurrency=settings.concurrency,
        chunk_size=settings.chunk_size,
        btr=settings.btr_enabled,
        use_mirrors=False,  # 演示音频是本机文件，没必要去探测 B 站 CDN
    )
    return Track(
        id=uuid.uuid4().hex[:12],
        bvid=bvid,
        title=meta["title"],
        size=path.stat().st_size,
        quality="演示音轨",
        bandwidth=0,
        codecs="wav",
        mime="audio/wav",
        duration=meta["duration"],
        stream=stream,
    )


async def _real_track(bvid: str, title: str = "") -> Track:
    bili = state.bili
    assert bili is not None
    page = await bili.page_info(bvid)
    data = await bili.playurl(bvid, page["cid"])
    dash = data.get("dash") or {}
    audio = pick_audio(dash, settings.prefer_lossless)
    stream = await build_stream(
        state.media,
        audio["url"],
        audio["backup_urls"],
        headers=MEDIA_HEADERS,
        concurrency=settings.concurrency,
        chunk_size=settings.chunk_size,
        btr=settings.btr_enabled,
    )
    size = getattr(stream, "total_size", 0) or 0
    return Track(
        id=uuid.uuid4().hex[:12],
        bvid=bvid,
        title=title,
        size=int(size),
        quality=audio["quality"],
        bandwidth=audio["bandwidth"],
        codecs=audio["codecs"],
        mime=audio["mime"] or "audio/mp4",
        duration=page["duration"],
        stream=stream,
    )


class TrackRequest(BaseModel):
    bvid: str
    title: str = ""


@app.post("/api/track")
async def api_track(req: TrackRequest, request: Request) -> dict[str, Any]:
    bvid = req.bvid.strip()
    if not bvid or len(bvid) > 24:
        raise HTTPException(400, "bvid 不合法")

    cached = state.by_bvid.get(bvid)
    if cached and cached[1] > time.time() and cached[0] in state.tracks:
        track = state.tracks[cached[0]]
        state.tracks.move_to_end(cached[0])
        if req.title and not track.title:
            track.title = req.title
        return track.public()

    lock = state.resolve_locks.setdefault(bvid, asyncio.Lock())
    async with lock:
        cached = state.by_bvid.get(bvid)
        if cached and cached[1] > time.time() and cached[0] in state.tracks:
            return state.tracks[cached[0]].public()
        try:
            if state.demo_mode and bvid in state.demo_bvid_to_idx:
                track = await _demo_track(bvid, str(request.base_url))
            else:
                track = await _real_track(bvid, req.title)
        except (BiliError, httpx.HTTPError, StreamError) as exc:
            raise _http_error(exc)

        state.tracks[track.id] = track
        state.by_bvid[bvid] = (track.id, time.time() + 1800)
        while len(state.tracks) > MAX_TRACKS:
            old_id, _ = state.tracks.popitem(last=False)
            state.by_bvid = {k: v for k, v in state.by_bvid.items() if v[0] != old_id}
        return track.public()


async def _stream_body(track: Track, start: int, end: int | None):
    async for piece in track.stream.iter_range(start, end):
        yield piece


@app.api_route("/api/stream/{sid}", methods=["GET", "HEAD"])
async def api_stream(sid: str, request: Request):
    track = state.tracks.get(sid)
    if track is None:
        raise HTTPException(404, "音频已过期，请重新点击播放")
    total = int(getattr(track.stream, "total_size", 0) or track.size or 0)
    rng = parse_range(request.headers.get("range"), total)
    media_type = _media_type(track)
    base_headers = {
        "Accept-Ranges": "bytes" if total else "none",
        "Cache-Control": "no-store",
    }

    if rng:
        start, end = rng
        headers = {
            **base_headers,
            "Content-Range": f"bytes {start}-{end - 1}/{total}",
            "Content-Length": str(end - start),
        }
        if request.method == "HEAD":
            return Response(status_code=206, headers=headers, media_type=media_type)
        return StreamingResponse(
            _stream_body(track, start, end),
            status_code=206,
            headers=headers,
            media_type=media_type,
        )

    headers = dict(base_headers)
    if total:
        headers["Content-Length"] = str(total)
    if request.method == "HEAD":
        return Response(status_code=200, headers=headers, media_type=media_type)
    return StreamingResponse(
        _stream_body(track, 0, total or None),
        status_code=200,
        headers=headers,
        media_type=media_type,
    )


@app.get("/api/stats/{sid}")
async def api_stats(sid: str) -> dict[str, Any]:
    track = state.tracks.get(sid)
    if track is None:
        raise HTTPException(404, "音频不存在")
    snap = track.stream.snapshot()
    snap.update({"bvid": track.bvid, "title": track.title, "size": track.size})
    return snap


# ------------------------------------------------------------------ 歌词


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


@app.get("/api/lyrics/search")
async def api_lyrics_search(q: str = "") -> dict[str, Any]:
    """在线来源搜索（换源 / 手改匹配用），每个来源最多 5 条。"""
    svc = state.lyrics
    if svc is None:
        return {"items": []}
    try:
        items = await svc.search(q)
    except Exception:
        items = []
    return {"items": items}


@app.get("/api/lyrics/{bvid}")
async def api_lyrics(
    bvid: str,
    title: str = "",
    upper: str = "",
    duration: float = 0.0,
    refresh: int = 0,
) -> dict[str, Any]:
    """解析歌词；除非法 bvid（400）外永远 200，错误退化成 status:none。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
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


@app.get("/api/lyrics/{bvid}/sources")
async def api_lyrics_sources(
    bvid: str,
    title: str = "",
    upper: str = "",
    duration: float = 0.0,
) -> dict[str, Any]:
    """换源菜单：各来源可用性与标签。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
    if svc is None:
        return {"items": []}
    try:
        items = await svc.sources(bvid, title=title, upper=upper, duration=duration)
    except Exception:
        items = []
    return {"items": items}


@app.post("/api/lyrics/{bvid}")
async def api_lyrics_import(bvid: str, payload: LyricsImport) -> dict[str, Any]:
    """导入本地 LRC；超过 256 KB 或内容为空返回 400。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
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


@app.delete("/api/lyrics/{bvid}")
async def api_lyrics_delete(bvid: str) -> dict[str, Any]:
    """删除本地 LRC 与抓取缓存，不动用户偏好。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
    if svc is None:
        return {"ok": False}
    try:
        return await svc.delete(bvid)
    except Exception:
        return {"ok": False}


@app.post("/api/lyrics/{bvid}/prefs")
async def api_lyrics_prefs(bvid: str, payload: LyricsPrefsPatch) -> dict[str, Any]:
    """更新偏移 / 锁定来源；字段可省略，传 null 表示清除。"""
    _lyrics_bvid(bvid)
    svc = state.lyrics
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


# ------------------------------------------------------------------ 设置


class SettingsPatch(BaseModel):
    btr_enabled: bool | None = None
    concurrency: int | None = None
    chunk_size: int | None = None
    prefer_lossless: bool | None = None
    volume: float | None = None
    autoplay_next: bool | None = None
    lyrics_online: bool | None = None
    lyrics_bili: bool | None = None
    lyrics_netease: bool | None = None
    lyrics_qq: bool | None = None
    hidden_folders: list[int] | None = None
    theme: Literal["ink", "paper", "cream"] | None = None
    force_motion: bool | None = None


@app.get("/api/settings")
async def api_get_settings() -> dict[str, Any]:
    return settings.public()


@app.post("/api/settings")
async def api_set_settings(patch: SettingsPatch) -> dict[str, Any]:
    if patch.btr_enabled is not None:
        settings.btr_enabled = patch.btr_enabled
    if patch.concurrency is not None:
        settings.concurrency = patch.concurrency
    if patch.chunk_size is not None:
        settings.chunk_size = patch.chunk_size
    if patch.prefer_lossless is not None:
        settings.prefer_lossless = patch.prefer_lossless
    if patch.volume is not None:
        settings.volume = patch.volume
    if patch.autoplay_next is not None:
        settings.autoplay_next = patch.autoplay_next
    if patch.lyrics_online is not None:
        settings.lyrics_online = patch.lyrics_online
    if patch.lyrics_bili is not None:
        settings.lyrics_bili = patch.lyrics_bili
    if patch.lyrics_netease is not None:
        settings.lyrics_netease = patch.lyrics_netease
    if patch.lyrics_qq is not None:
        settings.lyrics_qq = patch.lyrics_qq
    if patch.hidden_folders is not None:
        settings.hidden_folders = patch.hidden_folders
    if patch.theme is not None:
        settings.theme = patch.theme
    if patch.force_motion is not None:
        settings.force_motion = patch.force_motion
    settings.clamp()
    settings.save()
    # 已解析的音轨也立刻套用新并发
    for track in state.tracks.values():
        if isinstance(track.stream, BTRStream):
            track.stream.concurrency = settings.concurrency
            track.stream.max_concurrency = settings.concurrency
            track.stream.chunk_size = settings.chunk_size
    return await api_get_settings()


# ------------------------------------------------------------------ 演示音频（限速）


@app.api_route("/demo/audio/{name}", methods=["GET", "HEAD"])
async def demo_audio(name: str, request: Request):
    if not state.demo_mode or "/" in name or ".." in name:
        raise HTTPException(404, "not found")
    path = CACHE_DIR / "demo" / name
    if not path.exists():
        raise HTTPException(404, "not found")
    total = path.stat().st_size
    rng = parse_range(request.headers.get("range"), total)
    start, end = rng if rng else (0, total)

    async def body():
        await asyncio.sleep(0.12)  # 模拟节点首字节延迟
        remaining = end - start
        with path.open("rb") as fh:
            fh.seek(start)
            while remaining > 0:
                block = fh.read(min(16 * 1024, remaining))
                if not block:
                    break
                remaining -= len(block)
                await asyncio.sleep(len(block) / demo.DEMO_RATE)
                yield block

    headers = {"Accept-Ranges": "bytes", "Content-Length": str(end - start)}
    status = 200
    if rng:
        status = 206
        headers["Content-Range"] = f"bytes {start}-{end - 1}/{total}"
    if request.method == "HEAD":
        return Response(status_code=status, headers=headers, media_type="audio/wav")
    return StreamingResponse(body(), status_code=status, headers=headers, media_type="audio/wav")


# ------------------------------------------------------------------ 静态页面


@app.get("/", response_class=HTMLResponse)
async def index() -> HTMLResponse:
    html = (WEB_DIR / "index.html").read_text(encoding="utf-8")
    attrs: list[str] = []
    if state.desktop_shell:
        # 桌面壳在首帧就带上 is-desktop：否则顶栏会先按网页版排版，
        # 等 /api/state 返回后再跳成桌面样式，启动瞬间能看到一次闪动。
        # 只有 Windows 壳是无边框窗口（顶栏右端自带窗口按钮），macOS/Linux
        # 保留系统标题栏，因此再补一个 is-windows 让样式按平台分流。
        classes = "is-desktop is-windows" if sys.platform == "win32" else "is-desktop"
        attrs.append(f'class="{classes}"')
    if settings.theme in THEMES:
        # 桌面版端口随机，localStorage 保不住主题；由服务端在首帧注入，
        # 避免每次启动先闪一下墨色再切到纸 / 米。
        attrs.append(f'data-theme="{settings.theme}"')
    if settings.force_motion:
        # 同上：动效设置也要在首帧生效，否则会先按系统的「减少动态效果」渲染一帧。
        attrs.append('data-motion="force"')
    if attrs:
        html = html.replace('<html lang="zh-CN"', f'<html lang="zh-CN" {" ".join(attrs)}', 1)
    return HTMLResponse(html)


@app.get("/app.js")
async def app_js() -> FileResponse:
    return FileResponse(WEB_DIR / "app.js", media_type="application/javascript")


@app.get("/style.css")
async def style_css() -> FileResponse:
    return FileResponse(WEB_DIR / "style.css", media_type="text/css")


@app.get("/favicon.svg")
async def favicon_svg() -> FileResponse:
    return FileResponse(WEB_DIR / "favicon.svg", media_type="image/svg+xml")


@app.get("/favicon.ico")
async def favicon_ico() -> FileResponse:
    return FileResponse(WEB_DIR / "favicon.ico", media_type="image/x-icon")


def runtime_info() -> dict[str, str]:
    """实际生效的事件循环 / HTTP 解析器（装了 uvloop、httptools 就是它们）。"""
    return {
        "loop": "uvloop" if "uvloop" in sys.modules else "asyncio",
        "http": "httptools" if "httptools" in sys.modules else "h11",
    }


@app.get("/api/health")
async def health() -> dict[str, Any]:
    return {
        "ok": True,
        "version": VERSION,
        "btr": settings.btr_enabled,
        "concurrency": settings.concurrency,
        "tracks": len(state.tracks),
        "demo": state.demo_mode,
        "runtime": runtime_info(),
    }
