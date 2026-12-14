"""登录、会话状态与桌面官方登录窗口路由。"""

from __future__ import annotations

import time
import uuid
from typing import Any

import httpx
from fastapi import APIRouter, HTTPException, Query, Request, Response
from pydantic import BaseModel, Field

from .. import auth
from .. import server as srv
from ..api import BiliError, NotLoggedIn
from ..config import VERSION, settings

router = APIRouter()


class DesktopLoginStart(BaseModel):
    mode: str = "sms"


class DesktopLoginCookies(BaseModel):
    request_id: str
    cookies: dict[str, str] = Field(default_factory=dict)


class DesktopLoginCancel(BaseModel):
    request_id: str
    message: str = "已取消登录"


@router.get("/api/state")
async def api_state() -> dict[str, Any]:
    bili = srv.state.bili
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
        "demo": srv.state.demo_mode,
        "desktop": srv.state.desktop_shell,
        "user": user,
        "settings": settings.public(),
    }


@router.post("/api/login/qr")
async def api_login_qr() -> dict[str, Any]:
    bili = srv.state.bili
    assert bili is not None
    try:
        data = await bili.qr_generate()
        import segno

        qr = segno.make(data["url"], error="m")
        svg = qr.svg_data_uri(scale=6, dark="#0b0d12", light="#ffffff")
        return {"key": data["key"], "url": data["url"], "qr": svg}
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)


@router.get("/api/login/poll")
async def api_login_poll(key: str = Query(..., min_length=8)) -> dict[str, Any]:
    bili = srv.state.bili
    assert bili is not None
    try:
        result = await bili.qr_poll(key)
    except (BiliError, httpx.HTTPError) as exc:
        raise srv._http_error(exc)
    if result["status"] == "success":
        auth.save(bili.session)
        srv.state.tracks.clear()
        srv.state.by_bvid.clear()
        result["user"] = bili.session.public()
        result.pop("cookies", None)
    return result


@router.post("/api/desktop/login/request")
async def api_desktop_login_request(payload: DesktopLoginStart) -> dict[str, Any]:
    """前端发起一次官方登录窗口请求，桌面壳会轮询领取。"""
    srv._require_desktop()
    mode = payload.mode.strip().lower()
    if mode not in {"password", "sms"}:
        raise HTTPException(422, "mode 只能是 password 或 sms")
    req = srv.DesktopLogin(id=uuid.uuid4().hex, mode=mode)
    srv.state.desktop_login = req
    return req.public()


@router.get("/api/desktop/login/pending")
async def api_desktop_login_pending(request: Request) -> Any:
    """桌面壳轮询：取走一个待打开的登录请求（取走即标记 claimed）。"""
    srv._require_desktop()
    srv._require_desktop_token(request)
    req = srv.state.desktop_login
    if req is None or req.status != "pending":
        return Response(status_code=204)
    if time.time() - req.created > srv.DESKTOP_LOGIN_CLAIM_TIMEOUT:
        req.status = "expired"
        req.message = "登录请求已超时，请重试"
        req.updated = time.time()
        return Response(status_code=204)
    req.status = "claimed"
    req.message = "已打开 B 站官方登录窗口，请在其中完成登录"
    req.updated = time.time()
    return {"request_id": req.id, "mode": req.mode}


@router.get("/api/desktop/login/status")
async def api_desktop_login_status(
    request_id: str = Query(..., min_length=8),
) -> dict[str, Any]:
    """前端轮询登录进度。"""
    srv._require_desktop()
    req = srv.state.desktop_login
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
        and time.time() - req.created > srv.DESKTOP_LOGIN_CLAIM_TIMEOUT
    ):
        req.status = "expired"
        req.message = "登录窗口没有打开，请重试"
        req.updated = time.time()
    return req.public()


@router.post("/api/desktop/login/cookies")
async def api_desktop_login_cookies(
    payload: DesktopLoginCookies, request: Request
) -> dict[str, Any]:
    """桌面壳从官方登录页读到 cookie 后回传，这里校验并落盘。"""
    srv._require_desktop()
    srv._require_desktop_token(request)
    req = srv.state.desktop_login
    if req is None or req.id != payload.request_id:
        raise HTTPException(409, "登录请求已失效，请重新发起")
    if req.status in {"success", "cancelled", "expired"}:
        return req.public()

    bili = srv.state.bili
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
        srv.state.tracks.clear()
        srv.state.by_bvid.clear()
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


@router.post("/api/desktop/login/cancel")
async def api_desktop_login_cancel(payload: DesktopLoginCancel) -> dict[str, Any]:
    """用户关掉登录窗口 / 关掉登录弹窗时取消这次请求。"""
    srv._require_desktop()
    req = srv.state.desktop_login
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


@router.post("/api/logout")
async def api_logout() -> dict[str, Any]:
    bili = srv.state.bili
    assert bili is not None
    auth.clear()
    bili.session.cookies = {}
    bili.session.mid = 0
    bili.session.uname = ""
    bili.session.face = ""
    bili.session.vip = False
    bili.session.updated_at = 0.0
    bili.http.cookies.clear()
    bili.invalidate_caches()
    for track in list(srv.state.tracks.values()):
        close_fn = getattr(track.stream, "close", None)
        if callable(close_fn):
            await close_fn()
    srv.state.tracks.clear()
    srv.state.by_bvid.clear()
    if srv.state.lyrics is not None:
        srv.state.lyrics._bili_cache.clear()
        srv.state.lyrics._snapshots.clear()
    if srv.state.desktop_login is not None and srv.state.desktop_login.status in {
        "pending",
        "claimed",
    }:
        srv.state.desktop_login.status = "cancelled"
        srv.state.desktop_login.message = "已退出登录"
        srv.state.desktop_login.updated = time.time()
    return {"ok": True}
