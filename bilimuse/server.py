"""FastAPI 服务：应用容器、全局状态、安全中间件、静态页面与路由挂载。

浏览器里的 <audio> 只能整段拉流，不能自己发多 Range 请求，所以真正的
多线程逻辑放在服务端：前端只连本地 /api/stream，服务端把远程音频按块
并发拉下来、按序吐给浏览器，并且支持 Range 以便拖动进度条。
"""

from __future__ import annotations

import asyncio
import hmac
import logging
import mimetypes
import re
import sys
import time
import urllib.parse
from collections import OrderedDict
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import httpx
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse

from . import auth, demo
from .api import BiliClient, BiliError, FAV_MAX_PAGE_SIZE, NotLoggedIn
from .btr import StreamError
from .config import CACHE_DIR, REFERER, THEMES, UA, VERSION, WEB_DIR, settings
from .lyrics import LRCLIB_UA, LyricsService

logger = logging.getLogger("bilimuse.server")

MEDIA_HEADERS = {
    "User-Agent": UA,
    "Referer": REFERER,
    "Origin": "https://www.bilibili.com",
    "Accept": "*/*",
    "Accept-Encoding": "identity",
}

MAX_TRACKS = 48

# 随机播放整个收藏夹时，一次把分页全部拉完。
# 注意 ps 不能超过 FAV_MAX_PAGE_SIZE（40），否则 B 站直接返回 -400。
FULL_PAGE_SIZE = FAV_MAX_PAGE_SIZE
FULL_MAX_PAGES = 200
FULL_MAX_EMPTY_PAGES = 3
FULL_PAGE_GAP = 0.1

# 发起后多久还没被桌面壳领走就当作失败，避免前端一直转圈
DESKTOP_LOGIN_CLAIM_TIMEOUT = 30.0

_LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1", "testserver"}
_JS_NAME_RE = re.compile(r"^[a-z0-9_]+\.js$")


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
        snap = self.stream.snapshot()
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
            "mode": snap["mode"],
            "nodes": len(snap["nodes"]),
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


@dataclass
class State:
    bili: BiliClient | None = None
    media: httpx.AsyncClient | None = None
    # 歌词：独立、不带 B 站 Cookie 的 LRCLIB 客户端 + 解析服务
    lrclib: httpx.AsyncClient | None = None
    lyrics: LyricsService | None = None
    tracks: "OrderedDict[str, Track]" = field(default_factory=OrderedDict)
    by_bvid: dict[str, tuple[str, float]] = field(default_factory=dict)
    resolve_locks: dict[str, asyncio.Lock] = field(default_factory=dict)
    demo_mode: bool = False
    demo_files: dict[str, Path] = field(default_factory=dict)
    demo_bvid_to_idx: dict[str, int] = field(default_factory=dict)
    demo_folder_bvids: list[str] | None = None
    # 桌面壳模式：只有边车带 --desktop 时，才允许通过官方登录窗口换 cookie
    desktop_shell: bool = False
    desktop_token: str = ""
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
        follow_redirects=False,
        limits=httpx.Limits(max_connections=8, max_keepalive_connections=4),
    )
    state.lyrics = LyricsService(state.bili, state.lrclib)
    if state.demo_mode:
        state.demo_files = demo.ensure_audio(CACHE_DIR)
        state.demo_bvid_to_idx = {t["bvid"]: i for i, t in enumerate(demo.DEMO_TRACKS)}
    yield
    for track in list(state.tracks.values()):
        close_fn = getattr(track.stream, "close", None)
        if callable(close_fn):
            await close_fn()
    state.tracks.clear()
    state.by_bvid.clear()
    await state.bili.close()
    await state.media.aclose()
    if state.lrclib is not None:
        await state.lrclib.aclose()


app = FastAPI(title="BiliMuse", version=VERSION, lifespan=lifespan)


def _extract_host_name(raw: str | None) -> str:
    if not raw:
        return ""
    value = raw.strip().lower()
    if value.startswith("["):
        end = value.find("]")
        return value[1:end] if end > 0 else value
    return value.split(":", 1)[0]


@app.middleware("http")
async def security_middleware(request: Request, call_next):
    if _extract_host_name(settings.host) in _LOOPBACK_HOSTS:
        req_host = _extract_host_name(request.headers.get("host"))
        if req_host and req_host not in _LOOPBACK_HOSTS:
            return JSONResponse({"detail": "禁止访问"}, status_code=403)
    if request.url.path.startswith("/api/") and request.method in {
        "POST",
        "PUT",
        "DELETE",
        "PATCH",
    }:
        sec_fetch = (request.headers.get("sec-fetch-site") or "").strip().lower()
        if sec_fetch == "cross-site":
            return JSONResponse({"detail": "禁止跨站请求"}, status_code=403)
        origin = request.headers.get("origin")
        if origin:
            origin_host = (urllib.parse.urlsplit(origin).hostname or "").lower()
            req_host = _extract_host_name(request.headers.get("host"))
            allowed_origins = set(_LOOPBACK_HOSTS)
            if req_host:
                allowed_origins.add(req_host)
            if not origin_host or origin_host not in allowed_origins:
                return JSONResponse({"detail": "禁止跨站请求"}, status_code=403)
    return await call_next(request)


# ------------------------------------------------------------------ 工具


def _parse_range_checked(
    header: str | None, total: int
) -> tuple[tuple[int, int] | None, bool]:
    """解析 Range 头，返回 (区间 [start, end), 是否语法有效但不可满足)。"""
    if not header or not total:
        return None, False
    header = header.strip()
    if not header.lower().startswith("bytes="):
        return None, False
    spec = header[6:].split(",")[0].strip()
    if "-" not in spec:
        return None, False
    raw_start, raw_end = spec.split("-", 1)
    try:
        if raw_start == "":
            length = int(raw_end)
            if length <= 0:
                return None, True
            start = max(0, total - length)
            return (start, total), False
        start = int(raw_start)
        end = int(raw_end) + 1 if raw_end else total
    except ValueError:
        return None, False
    if start < 0 or start >= total:
        return None, True
    end = min(end, total)
    if end <= start:
        return None, True
    return (start, end), False


def parse_range(header: str | None, total: int) -> tuple[int, int] | None:
    """解析 Range 头，返回 [start, end) 或 None（不支持/无 Range）。"""
    rng, _ = _parse_range_checked(header, total)
    return rng


def _http_error(exc: Exception) -> HTTPException:
    if isinstance(exc, NotLoggedIn):
        return HTTPException(401, "未登录或登录已失效")
    if isinstance(exc, BiliError):
        return HTTPException(502, f"B 站接口返回错误 {exc.code}：{exc.message}")
    if isinstance(exc, StreamError):
        return HTTPException(502, f"音频流不可用：{exc}")
    logger.exception("未处理的内部异常: %s", exc)
    return HTTPException(500, "服务器内部错误")


def _media_type(track: Track) -> str:
    if track.mime:
        return track.mime.split(";")[0]
    return mimetypes.guess_type(f"x.{track.codecs or ''}")[0] or "audio/mp4"


def _require_desktop() -> None:
    if not state.desktop_shell:
        raise HTTPException(404, "账号密码 / 短信登录只在桌面版提供，网页版请扫码登录")


def _require_desktop_token(request: Request) -> None:
    if not state.desktop_token:
        return
    token = (request.headers.get("x-bilimuse-token") or "").strip()
    if not token or not hmac.compare_digest(token, state.desktop_token):
        raise HTTPException(403, "桌面壳鉴权失败")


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
        # 避免每次启动先闪一下默认淡蓝再切到墨 / 纸 / 米。
        attrs.append(f'data-theme="{settings.theme}"')
    if settings.force_motion:
        # 同上：动效设置也要在首帧生效，否则会先按系统的「减少动态效果」渲染一帧。
        attrs.append('data-motion="force"')
    if attrs:
        html = html.replace(
            '<html lang="zh-CN"', f'<html lang="zh-CN" {" ".join(attrs)}', 1
        )
    return HTMLResponse(html)


@app.get("/app.js")
async def app_js() -> FileResponse:
    return FileResponse(WEB_DIR / "app.js", media_type="application/javascript")


@app.get("/js/{filename}")
async def js_module(filename: str) -> FileResponse:
    if not _JS_NAME_RE.fullmatch(filename):
        raise HTTPException(404, "not found")
    js_root = (WEB_DIR / "js").resolve()
    target = (js_root / filename).resolve()
    if target.parent != js_root or not target.is_file():
        raise HTTPException(404, "not found")
    return FileResponse(target, media_type="application/javascript")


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


def _mount_routes() -> None:
    from .routes import ALL_ROUTERS

    for router in ALL_ROUTERS:
        app.include_router(router)


_mount_routes()


def run() -> None:
    import uvicorn

    uvicorn.run(
        app,
        host=settings.host,
        port=settings.port,
        log_level="warning",
        access_log=False,
    )
