"""设置与健康检查路由。"""

from __future__ import annotations

from typing import Any, Literal

from fastapi import APIRouter
from pydantic import BaseModel

from .. import server as srv
from ..btr import BTRStream
from ..config import VERSION, settings

router = APIRouter()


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
    theme: Literal["sky", "ink", "paper", "cream"] | None = None
    force_motion: bool | None = None


@router.get("/api/settings")
async def api_get_settings() -> dict[str, Any]:
    return settings.public()


@router.post("/api/settings")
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
    for track in srv.state.tracks.values():
        if isinstance(track.stream, BTRStream):
            track.stream.concurrency = settings.concurrency
            track.stream.max_concurrency = settings.concurrency
            track.stream.chunk_size = settings.chunk_size
    return await api_get_settings()


@router.get("/api/health")
async def health() -> dict[str, Any]:
    return {
        "ok": True,
        "version": VERSION,
        "btr": settings.btr_enabled,
        "concurrency": settings.concurrency,
        "tracks": len(srv.state.tracks),
        "demo": srv.state.demo_mode,
        "runtime": srv.runtime_info(),
    }
