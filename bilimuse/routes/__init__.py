"""FastAPI 路由模块汇总。"""

from __future__ import annotations

from .auth import router as auth_router
from .library import router as library_router
from .lyrics import router as lyrics_router
from .playback import router as playback_router
from .settings import router as settings_router

ALL_ROUTERS = (
    auth_router,
    library_router,
    playback_router,
    lyrics_router,
    settings_router,
)

__all__ = [
    "ALL_ROUTERS",
    "auth_router",
    "library_router",
    "lyrics_router",
    "playback_router",
    "settings_router",
]
