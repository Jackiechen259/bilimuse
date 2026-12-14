"""音轨解析、Range 音频流代理、BTR 指标与限速演示音频路由。"""

from __future__ import annotations

import asyncio
import time
import uuid
from typing import Any

import httpx
from fastapi import APIRouter, HTTPException, Request, Response
from fastapi.responses import StreamingResponse
from pydantic import BaseModel

from .. import demo
from .. import server as srv
from ..api import BiliError, pick_audio, validate_audio_url
from ..btr import StreamError, build_stream
from ..config import settings
from ..lyrics import is_valid_bvid

router = APIRouter()


class TrackRequest(BaseModel):
    bvid: str
    title: str = ""


async def _demo_track(bvid: str, base_url: str) -> srv.Track:
    idx = srv.state.demo_bvid_to_idx[bvid]
    meta = demo.DEMO_TRACKS[idx]
    path = srv.state.demo_files[bvid]
    url = f"{base_url.rstrip('/')}/demo/audio/{path.name}"
    stream = await build_stream(
        srv.state.media,
        url,
        (),
        headers={"Referer": "http://127.0.0.1"},
        concurrency=settings.concurrency,
        chunk_size=settings.chunk_size,
        btr=settings.btr_enabled,
        use_mirrors=False,  # 演示音频是本机文件，没必要去探测 B 站 CDN
    )
    return srv.Track(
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


async def _real_track(bvid: str, title: str = "") -> srv.Track:
    bili = srv.state.bili
    assert bili is not None
    page = await bili.page_info(bvid)
    data = await bili.playurl(bvid, page["cid"])
    dash = data.get("dash") or {}
    audio = pick_audio(dash, settings.prefer_lossless)
    primary_url = validate_audio_url(audio["url"])
    safe_backups: list[str] = []
    for backup in audio["backup_urls"]:
        try:
            safe_backups.append(validate_audio_url(backup))
        except BiliError:
            continue
    stream = await build_stream(
        srv.state.media,
        primary_url,
        safe_backups,
        headers=srv.MEDIA_HEADERS,
        concurrency=settings.concurrency,
        chunk_size=settings.chunk_size,
        btr=settings.btr_enabled,
    )
    size = getattr(stream, "total_size", 0) or 0
    return srv.Track(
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


@router.post("/api/track")
async def api_track(req: TrackRequest, request: Request) -> dict[str, Any]:
    bvid = req.bvid.strip()
    if not is_valid_bvid(bvid):
        raise HTTPException(400, "bvid 不合法")

    cached = srv.state.by_bvid.get(bvid)
    if cached and cached[1] > time.time() and cached[0] in srv.state.tracks:
        track = srv.state.tracks[cached[0]]
        srv.state.tracks.move_to_end(cached[0])
        if req.title and not track.title:
            track.title = req.title
        return track.public()

    if len(srv.state.resolve_locks) > 256:
        for k in [
            k for k, lk in list(srv.state.resolve_locks.items()) if not lk.locked()
        ]:
            srv.state.resolve_locks.pop(k, None)
    lock = srv.state.resolve_locks.setdefault(bvid, asyncio.Lock())
    async with lock:
        cached = srv.state.by_bvid.get(bvid)
        if cached and cached[1] > time.time() and cached[0] in srv.state.tracks:
            return srv.state.tracks[cached[0]].public()
        try:
            if srv.state.demo_mode and bvid in srv.state.demo_bvid_to_idx:
                server_scope = request.scope.get("server")
                port = (
                    int(server_scope[1])
                    if server_scope and len(server_scope) > 1 and server_scope[1]
                    else (request.url.port or settings.port)
                )
                track = await _demo_track(bvid, f"http://127.0.0.1:{port}")
            else:
                track = await _real_track(bvid, req.title)
        except (BiliError, httpx.HTTPError, StreamError) as exc:
            raise srv._http_error(exc)

        srv.state.tracks[track.id] = track
        srv.state.by_bvid[bvid] = (track.id, time.time() + 1800)
        while len(srv.state.tracks) > srv.MAX_TRACKS:
            old_id, old_track = srv.state.tracks.popitem(last=False)
            close_fn = getattr(old_track.stream, "close", None)
            if callable(close_fn):
                await close_fn()
            srv.state.by_bvid = {
                k: v for k, v in srv.state.by_bvid.items() if v[0] != old_id
            }
        return track.public()


async def _stream_body(track: srv.Track, start: int, end: int | None):
    async for piece in track.stream.iter_range(start, end):
        yield piece


@router.api_route("/api/stream/{sid}", methods=["GET", "HEAD"])
async def api_stream(sid: str, request: Request):
    track = srv.state.tracks.get(sid)
    if track is None:
        raise HTTPException(404, "音频已过期，请重新点击播放")
    total = int(getattr(track.stream, "total_size", 0) or track.size or 0)
    rng, unsatisfiable = srv._parse_range_checked(request.headers.get("range"), total)
    media_type = srv._media_type(track)
    base_headers = {
        "Accept-Ranges": "bytes" if total else "none",
        "Cache-Control": "no-store",
    }
    if unsatisfiable:
        return Response(
            status_code=416,
            headers={**base_headers, "Content-Range": f"bytes */{total}"},
        )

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


@router.get("/api/stats/{sid}")
async def api_stats(sid: str) -> dict[str, Any]:
    track = srv.state.tracks.get(sid)
    if track is None:
        raise HTTPException(404, "音频不存在")
    snap = track.stream.snapshot()
    snap.update({"bvid": track.bvid, "title": track.title, "size": track.size})
    return snap


@router.api_route("/demo/audio/{name}", methods=["GET", "HEAD"])
async def demo_audio(name: str, request: Request):
    allowed = {p.name: p for p in srv.state.demo_files.values()}
    if not srv.state.demo_mode or name not in allowed:
        raise HTTPException(404, "not found")
    path = allowed[name]
    if not path.exists():
        raise HTTPException(404, "not found")
    total = path.stat().st_size
    rng = srv.parse_range(request.headers.get("range"), total)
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
    return StreamingResponse(
        body(), status_code=status, headers=headers, media_type="audio/wav"
    )
