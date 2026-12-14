"""歌词解析服务：来源阶梯、本地 LRC、磁盘缓存、偏好与自动偏移校准。"""

from __future__ import annotations

import asyncio
import json
import sys
import time
from collections import OrderedDict
from pathlib import Path
from typing import Any

import httpx

from .. import config
from ..api import BiliClient
from ..lyrics_offset import estimate_offset
from ..lyrics_providers import (
    PROVIDER_SOURCES,
    LyricsProvider,
    NeteaseProvider,
    ProviderTrack,
    QQMusicProvider,
    search_keywords,
    valid_source_id,
)
from .lrc import parse_lrc_file, parse_lrc_text
from .matching import _duration_diff, _merge_record, clean_title, query_plan, rank_matches, title_candidates
from .models import (
    BILI_TRACKS_TTL,
    CACHE_TTL,
    CACHE_VERSION,
    LRCLIB_API,
    LRCLIB_BUDGET,
    LRCLIB_CONCURRENCY,
    LYRIC_FETCH_BUDGET,
    LYRIC_FETCH_TOP,
    MAX_LRC_BYTES,
    MAX_LRC_LINES,
    MAX_REMOTE_BYTES,
    MAX_SEARCH_RESULTS_PER_SOURCE,
    MAX_SEARCH_RESULTS_TOTAL,
    MISS_TTL,
    ONLINE_SEARCH_BUDGET,
    PIN_SOURCES,
    PROBE_SNAPSHOT_TTL,
    PROVIDER_CONCURRENCY,
    SEARCH_CACHE_MAX,
    SEARCH_MISS_TTL,
    SEARCH_PANEL_BUDGET,
    SEARCH_TTL,
    SOURCE_PRIORITY,
    LyricLine,
    LyricsError,
    _PREFS_LOCK,
    _UNSET,
    _apply_offset_source,
    _as_float,
    _clean_pin_duration,
    _clean_pin_text,
    _empty_available,
    _id_sort_key,
    _ok_result,
    _with_pin,
    clamp_offset,
    demo_lines,
    is_demo_bvid,
    is_valid_bvid,
    none_result,
)
from .subtitles import _bili_kind, _matched, _pick_bili_tracks, _record_lines, _search_items, subtitle_lines


def _pkg_value(name: str, default: Any) -> Any:
    """支持测试里直接 monkeypatch ``bilimuse.lyrics.<CONST>``。"""
    return getattr(sys.modules.get("bilimuse.lyrics"), name, default)


class LyricsService:
    """解析一首歌的歌词：来源阶梯 + 缓存 + 偏好。

    ``bili`` / ``http`` 由 server.py 在 lifespan 里注入：``bili`` 是带登录态的
    B 站客户端，``http`` 必须是独立、不带任何 B 站 Cookie 的 LRCLIB 客户端。
    """

    def __init__(
        self,
        bili: BiliClient | None = None,
        http: httpx.AsyncClient | None = None,
        *,
        providers: dict[str, LyricsProvider] | None = None,
        lyrics_dir: str | Path | None = None,
        cache_dir: str | Path | None = None,
    ) -> None:
        self.bili = bili
        self.http = http
        self.lyrics_dir = Path(lyrics_dir) if lyrics_dir else config.LYRICS_DIR
        self.cache_dir = Path(cache_dir) if cache_dir else (config.CACHE_DIR / "lyrics")
        self._locks: dict[str, asyncio.Lock] = {}
        # 查询结果只驻内存：key 是已经发给 LRCLIB 的清洗后查询参数，不落盘
        self._search_cache: OrderedDict[
            tuple[Any, ...], tuple[float, list[dict[str, Any]]]
        ] = OrderedDict()
        self._search_inflight: dict[
            tuple[Any, ...], asyncio.Task[list[dict[str, Any]]]
        ] = {}
        self._lrclib_sem = asyncio.Semaphore(LRCLIB_CONCURRENCY)
        # B 站轨道探测短缓存：bvid -> (expires, tracks, page_duration)
        self._bili_cache: OrderedDict[
            str, tuple[float, list[dict[str, Any]], float]
        ] = OrderedDict()
        # 换源快照：bvid -> (expires, snapshot)；只记录 B 站字幕探测结果，
        # 在线来源可用性由 sources() 逐来源现算（搜索缓存让重复探测很便宜）。
        self._snapshots: OrderedDict[str, tuple[float, dict[str, Any]]] = OrderedDict()
        # 每个在线来源各自的并发上限（规格：网易云 / QQ 各 2），覆盖搜索与歌词请求。
        self._provider_sems: dict[str, asyncio.Semaphore] = {}
        if providers is None:
            providers = (
                {
                    "netease": NeteaseProvider(http),
                    "qq": QQMusicProvider(http),
                }
                if http is not None
                else {}
            )
        self.providers = dict(providers)
        self._now = time.monotonic

    # ------------------------------------------------------------ 路径

    def lrc_path(self, bvid: str) -> Path:
        return self.lyrics_dir / f"{bvid}.lrc"

    def prefs_path(self, bvid: str) -> Path:
        return self.lyrics_dir / f"{bvid}.json"

    def cache_path(self, bvid: str) -> Path:
        return self.cache_dir / f"{bvid}.json"

    def _local_exists(self, bvid: str) -> bool:
        try:
            return self.lrc_path(bvid).is_file()
        except OSError:
            return False

    def _lock_for(self, bvid: str) -> asyncio.Lock:
        """取（或创建）按 bvid 的解析锁；表太大时顺手清掉已释放的旧锁。"""
        if len(self._locks) > 256:
            for key, lock in list(self._locks.items()):
                if key != bvid and not lock.locked():
                    self._locks.pop(key, None)
        lock = self._locks.get(bvid)
        if lock is None:
            lock = asyncio.Lock()
            self._locks[bvid] = lock
        return lock

    # ------------------------------------------------------------ 偏好

    @staticmethod
    def _default_prefs() -> dict[str, Any]:
        return {"offset": 0.0, "offset_mode": "auto", "pin": None}

    def _read_prefs(self, bvid: str) -> dict[str, Any]:
        with _PREFS_LOCK:
            return self._read_prefs_unlocked(bvid)

    def _read_prefs_unlocked(self, bvid: str) -> dict[str, Any]:
        prefs = self._default_prefs()
        try:
            raw = json.loads(self.prefs_path(bvid).read_text(encoding="utf-8"))
        except (OSError, ValueError, TypeError):
            return prefs
        if not isinstance(raw, dict):
            return prefs
        prefs["offset"] = clamp_offset(raw.get("offset", 0.0))
        mode = raw.get("offset_mode")
        if mode in {"auto", "manual"}:
            prefs["offset_mode"] = mode
        else:
            # 旧文件没有模式：非零偏移尊重为手动，零偏移允许自动校准
            prefs["offset_mode"] = "manual" if prefs["offset"] else "auto"
        pin = raw.get("pin")
        if isinstance(pin, dict) and str(pin.get("source") or "") in PIN_SOURCES:
            source = str(pin["source"])
            pin_id: str | None = None
            if pin.get("id") is not None:
                try:
                    pin_id = str(pin["id"]).strip() or None
                except (TypeError, ValueError):
                    pin_id = None
            entry: dict[str, Any] = {"source": source, "id": pin_id}
            for key in ("track", "artist"):
                value = pin.get(key)
                if isinstance(value, str) and value.strip():
                    entry[key] = value.strip()
            duration = pin.get("duration")
            if isinstance(duration, (int, float)) and duration > 0:
                entry["duration"] = int(duration)
            prefs["pin"] = entry
        return prefs

    def _write_prefs(self, bvid: str, prefs: dict[str, Any]) -> None:
        with _PREFS_LOCK:
            self._write_prefs_unlocked(bvid, prefs)

    def _write_prefs_unlocked(self, bvid: str, prefs: dict[str, Any]) -> None:
        try:
            config.atomic_write_text(
                self.prefs_path(bvid),
                json.dumps(prefs, ensure_ascii=False, indent=2),
                mode=0o600,
            )
        except OSError:
            pass

    def preferences(self, bvid: str) -> dict[str, Any]:
        return self._read_prefs(bvid)

    def update_prefs(
        self,
        bvid: str,
        *,
        offset: Any = _UNSET,
        offset_mode: Any = _UNSET,
        pin_source: Any = _UNSET,
        pin_id: Any = _UNSET,
        pin_track: Any = _UNSET,
        pin_artist: Any = _UNSET,
        pin_duration: Any = _UNSET,
    ) -> dict[str, Any]:
        """更新并持久化偏好；传 None 表示清除，未传的字段保持不变。"""
        with _PREFS_LOCK:
            return self._update_prefs_unlocked(
                bvid,
                offset=offset,
                offset_mode=offset_mode,
                pin_source=pin_source,
                pin_id=pin_id,
                pin_track=pin_track,
                pin_artist=pin_artist,
                pin_duration=pin_duration,
            )

    def _update_prefs_unlocked(
        self,
        bvid: str,
        *,
        offset: Any = _UNSET,
        offset_mode: Any = _UNSET,
        pin_source: Any = _UNSET,
        pin_id: Any = _UNSET,
        pin_track: Any = _UNSET,
        pin_artist: Any = _UNSET,
        pin_duration: Any = _UNSET,
    ) -> dict[str, Any]:
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        prefs = self._read_prefs(bvid)
        if offset is not _UNSET:
            prefs["offset"] = 0.0 if offset is None else clamp_offset(offset)
            # 用户手动调偏即进入 manual；手动归零则允许下次重新自动校准
            prefs["offset_mode"] = "manual" if prefs["offset"] else "auto"
        if offset_mode is not _UNSET:
            mode = "auto" if offset_mode is None else str(offset_mode).strip().lower()
            if mode not in {"auto", "manual"}:
                raise ValueError("未知的偏移模式")
            prefs["offset_mode"] = mode
            if mode == "auto":
                prefs["offset"] = 0.0

        if (
            pin_source is not _UNSET
            or pin_id is not _UNSET
            or pin_track is not _UNSET
            or pin_artist is not _UNSET
            or pin_duration is not _UNSET
        ):
            if pin_source is not _UNSET:
                if pin_source is None:
                    prefs["pin"] = None
                else:
                    source = str(pin_source).strip().lower()
                    if source not in PIN_SOURCES:
                        raise ValueError("未知的歌词来源")
                    new_id: str | None = None
                    if pin_id is not _UNSET and pin_id is not None:
                        new_id = str(pin_id).strip()
                        if not new_id or not valid_source_id(source, new_id):
                            raise ValueError("pin_id 不合法")
                    elif pin_id is _UNSET and prefs.get("pin") and prefs["pin"].get("source") == source:
                        new_id = prefs["pin"].get("id")
                    if source in {"lrclib", "netease", "qq"} and new_id is None:
                        raise ValueError("该来源需要提供 id")
                    entry: dict[str, Any] = {"source": source, "id": new_id}
                    if pin_track is not _UNSET and pin_track is not None:
                        track_text = _clean_pin_text(pin_track)
                        if track_text is not None:
                            entry["track"] = track_text
                    if pin_artist is not _UNSET and pin_artist is not None:
                        artist_text = _clean_pin_text(pin_artist)
                        if artist_text is not None:
                            entry["artist"] = artist_text
                    if pin_duration is not _UNSET and pin_duration is not None:
                        duration_value = _clean_pin_duration(pin_duration)
                        if duration_value is not None:
                            entry["duration"] = duration_value
                    prefs["pin"] = entry
            else:  # 只更新 pin 的附加字段 / id
                if not prefs.get("pin"):
                    raise ValueError("还没有锁定来源")
                if pin_id is not _UNSET:
                    if pin_id is None:
                        if prefs["pin"]["source"] in {"lrclib", "netease", "qq"}:
                            raise ValueError("该来源需要提供 id")
                        prefs["pin"]["id"] = None
                    else:
                        text = str(pin_id).strip()
                        if not text or not valid_source_id(prefs["pin"]["source"], text):
                            raise ValueError("pin_id 不合法")
                        prefs["pin"]["id"] = text
                # 附加字段写入前统一规范化，保证 update_prefs 的返回值与之后
                # preferences() 从磁盘读到的值一致。
                for key, raw_value in (("track", pin_track), ("artist", pin_artist)):
                    if raw_value is _UNSET:
                        continue
                    text = None if raw_value is None else _clean_pin_text(raw_value)
                    if text is None:
                        prefs["pin"].pop(key, None)
                    else:
                        prefs["pin"][key] = text
                if pin_duration is not _UNSET:
                    duration_value = (
                        None
                        if pin_duration is None
                        else _clean_pin_duration(pin_duration)
                    )
                    if duration_value is None:
                        prefs["pin"].pop("duration", None)
                    else:
                        prefs["pin"]["duration"] = duration_value
        self._write_prefs(bvid, prefs)
        return prefs

    # ------------------------------------------------------------ 缓存

    def _read_cache(
        self, bvid: str, prefs: dict[str, Any]
    ) -> dict[str, Any] | None:
        try:
            raw = json.loads(self.cache_path(bvid).read_text(encoding="utf-8"))
        except (OSError, ValueError, TypeError):
            return None
        if not isinstance(raw, dict) or raw.get("v") != CACHE_VERSION:
            return None
        try:
            expires = float(raw.get("expires", 0))
        except (TypeError, ValueError):
            return None
        if expires <= time.time():
            return None
        if raw.get("pin") != prefs.get("pin"):
            return None
        result = raw.get("result")
        if not isinstance(result, dict) or result.get("status") not in {"ok", "none"}:
            return None
        if result.get("status") == "none" and str(result.get("reason") or "") in {
            "disabled",
            "not_logged_in",
        }:
            # 旧版本可能留下这类缓存；开关 / 登录态已经变了，直接丢弃
            return None
        source = str(result.get("source") or "")
        if result["status"] == "ok":
            if source not in {"lrclib", "bili", "netease", "qq"}:
                return None
            # lyrics_online 是三家在线来源的总开关；关闭后连缓存也不认，
            # 否则已缓存的网易云 / QQ 结果会绕过总开关继续展示。
            if source in {"lrclib", "netease", "qq"} and not config.settings.lyrics_online:
                return None
            if source == "bili" and not config.settings.lyrics_bili:
                return None
            if source == "netease" and not config.settings.lyrics_netease:
                return None
            if source == "qq" and not config.settings.lyrics_qq:
                return None
        return result

    def _write_cache(
        self, bvid: str, result: dict[str, Any], prefs: dict[str, Any]
    ) -> None:
        source = str(result.get("source") or "")
        pin = prefs.get("pin")
        if isinstance(pin, dict) and source != str(pin.get("source") or ""):
            # 有 pin 时只缓存真正命中 pin 的结果；降级结果不能被缓存遮蔽
            return
        if result.get("status") == "none" and str(result.get("reason") or "") in {
            "disabled",
            "not_logged_in",
        }:
            # 来源开关 / 登录态是可变的：这类空结果缓存后用户改设置也看不到新结果
            return
        if result.get("status") == "ok" and source not in {
            "lrclib",
            "bili",
            "netease",
            "qq",
        }:
            return
        if source in {"lrclib", "netease", "qq"} and not config.settings.lyrics_online:
            return
        if source == "netease" and not config.settings.lyrics_netease:
            return
        if source == "qq" and not config.settings.lyrics_qq:
            return
        ttl = (
            _pkg_value("CACHE_TTL", CACHE_TTL)
            if result.get("status") == "ok"
            else _pkg_value("MISS_TTL", MISS_TTL)
        )
        payload = {
            "v": CACHE_VERSION,
            "expires": time.time() + ttl,
            "pin": prefs.get("pin"),
            "result": {
                **result,
                "offset": 0.0,
                "meta": {**(result.get("meta") or {}), "cached": False},
            },
        }
        try:
            config.atomic_write_text(
                self.cache_path(bvid),
                json.dumps(payload, ensure_ascii=False),
                mode=0o600,
            )
        except OSError:
            pass

    def _delete_cache(self, bvid: str) -> None:
        try:
            self.cache_path(bvid).unlink()
        except OSError:
            pass

    # ------------------------------------------------------------ 远端请求

    async def _fetch_search(self, params: dict[str, str]) -> list[dict[str, Any]]:
        if self.http is None:
            raise LyricsError("LRCLIB 不可用")
        response = await self.http.get(f"{LRCLIB_API}/search", params=params)
        if response.status_code == 404:
            return []
        response.raise_for_status()
        if len(response.content) > MAX_REMOTE_BYTES:
            raise LyricsError("LRCLIB 返回内容过大")
        try:
            data = response.json()
        except ValueError as exc:
            raise LyricsError("LRCLIB 返回了无法解析的内容") from exc
        if not isinstance(data, list):
            return []
        return [item for item in data if isinstance(item, dict)]

    async def _fetch_record(self, lrclib_id: int) -> dict[str, Any] | None:
        if self.http is None:
            raise LyricsError("LRCLIB 不可用")
        response = await self.http.get(f"{LRCLIB_API}/get/{int(lrclib_id)}")
        if response.status_code == 404:
            return None
        response.raise_for_status()
        if len(response.content) > MAX_REMOTE_BYTES:
            raise LyricsError("LRCLIB 返回内容过大")
        try:
            data = response.json()
        except ValueError as exc:
            raise LyricsError("LRCLIB 返回了无法解析的内容") from exc
        return data if isinstance(data, dict) else None

    async def _fetch_bili_tracks(self, bvid: str) -> list[dict[str, Any]]:
        now = self._now()
        cached = self._bili_cache.get(bvid)
        if cached is not None and cached[0] > now:
            self._bili_cache.move_to_end(bvid)
            return [dict(track) for track in cached[1]]
        bili = self.bili
        if bili is None:
            return []
        page = await bili.page_info(bvid)
        cid = int(page.get("cid") or 0) if isinstance(page, dict) else 0
        duration = _as_float(page.get("duration")) if isinstance(page, dict) else 0.0
        tracks: list[dict[str, Any]] = []
        if cid:
            tracks = [
                item
                for item in await bili.subtitle_tracks(bvid, cid)
                if isinstance(item, dict)
            ]
        self._bili_cache[bvid] = (now + BILI_TRACKS_TTL, tracks, duration)
        self._bili_cache.move_to_end(bvid)
        while len(self._bili_cache) > 128:
            self._bili_cache.popitem(last=False)
        return [dict(track) for track in tracks]

    def _page_duration(self, bvid: str) -> float:
        cached = self._bili_cache.get(bvid)
        if cached is None or cached[0] <= self._now():
            return 0.0
        return cached[2]

    def _logged_in(self) -> bool:
        bili = self.bili
        return bool(
            bili is not None
            and getattr(getattr(bili, "session", None), "logged_in", False)
        )

    def _store_snapshot(
        self,
        bvid: str,
        bili_kind: str,
        bili_entry_id: int | None,
    ) -> None:
        self._snapshots[bvid] = (
            self._now() + PROBE_SNAPSHOT_TTL,
            {
                "online": bool(config.settings.lyrics_online),
                "bili_enabled": bool(config.settings.lyrics_bili),
                "netease_enabled": bool(config.settings.lyrics_netease),
                "qq_enabled": bool(config.settings.lyrics_qq),
                "logged_in": self._logged_in(),
                "bili_kind": bili_kind,
                "bili_entry_id": bili_entry_id,
            },
        )
        self._snapshots.move_to_end(bvid)
        while len(self._snapshots) > 128:
            self._snapshots.popitem(last=False)

    def _remember_snapshot(self, bvid: str, result: dict[str, Any]) -> None:
        if str(result.get("source") or "") in {"local", "demo"}:
            return
        if result.get("status") == "none" and str(result.get("reason") or "") in {
            "timeout",
            "error",
        }:
            return
        meta = result.get("meta") or {}
        if meta.get("pin"):
            return
        entry_id: int | None = None
        cached = self._bili_cache.get(bvid)
        if cached is not None:
            manual_entry, ai_entry = _pick_bili_tracks(cached[1])
            entry = manual_entry or ai_entry
            if entry is not None:
                entry_id = int(_as_float(entry.get("id")))
        self._store_snapshot(
            bvid,
            str((meta.get("available") or {}).get("bili") or ""),
            entry_id,
        )

    def _snapshot(self, bvid: str) -> dict[str, Any] | None:
        entry = self._snapshots.get(bvid)
        if entry is None:
            return None
        expires, snapshot = entry
        if expires <= self._now():
            self._snapshots.pop(bvid, None)
            return None
        if snapshot["online"] != bool(config.settings.lyrics_online):
            return None
        if snapshot["bili_enabled"] != bool(config.settings.lyrics_bili):
            return None
        if snapshot["netease_enabled"] != bool(config.settings.lyrics_netease):
            return None
        if snapshot["qq_enabled"] != bool(config.settings.lyrics_qq):
            return None
        if snapshot["logged_in"] != self._logged_in():
            return None
        return snapshot

    async def _fetch_bili_subtitle(self, url: str) -> dict[str, Any]:
        bili = self.bili
        if bili is None:
            raise LyricsError("B 站字幕不可用")
        return await bili.subtitle_body(url)

    async def _download_subtitle(
        self, track: dict[str, Any]
    ) -> tuple[list[LyricLine], str] | None:
        kind = "ai" if str(track.get("lan") or "").startswith("ai-") else "manual"
        body = await self._fetch_bili_subtitle(str(track.get("url") or ""))
        raw = body.get("body") if isinstance(body, dict) else None
        lines = subtitle_lines(raw, ai=(kind == "ai"))
        if not lines:
            return None
        return lines, kind

    # ------------------------------------------------------------ 匹配

    async def _search_cached(
        self, params: dict[str, str], *, refresh: bool = False
    ) -> list[dict[str, Any]]:
        key = ("lrclib",) + tuple(sorted(params.items()))

        async def fetch() -> list[dict[str, Any]]:
            async with self._lrclib_sem:
                return await self._fetch_search(params)

        return await self._cached_search(key, fetch, refresh=refresh)

    async def _provider_records_cached(
        self, provider: LyricsProvider, keyword: str, *, refresh: bool = False
    ) -> list[dict[str, Any]]:
        key = (provider.source, "keyword", keyword)

        async def fetch() -> list[dict[str, Any]]:
            async with self._provider_sem(provider.source):
                hits = await provider.search(keyword)
            return [hit.record() for hit in hits]

        return await self._cached_search(key, fetch, refresh=refresh)

    async def _cached_search(
        self,
        key: tuple[Any, ...],
        fetch: Any,
        *,
        refresh: bool = False,
    ) -> list[dict[str, Any]]:
        now = self._now()
        if not refresh:
            entry = self._search_cache.get(key)
            if entry is not None:
                expires, records = entry
                if expires > now:
                    self._search_cache.move_to_end(key)
                    return [dict(item) for item in records]
                self._search_cache.pop(key, None)

        task = self._search_inflight.get(key)
        if task is None:
            task = asyncio.create_task(fetch())
            self._search_inflight[key] = task

            def _done(finished: asyncio.Task[list[dict[str, Any]]]) -> None:
                if not finished.cancelled():
                    finished.exception()
                if self._search_inflight.get(key) is finished:
                    self._search_inflight.pop(key, None)

            task.add_done_callback(_done)

        records = await asyncio.shield(task)
        ttl = (
            _pkg_value("SEARCH_TTL", SEARCH_TTL)
            if records
            else _pkg_value("SEARCH_MISS_TTL", SEARCH_MISS_TTL)
        )
        self._search_cache[key] = (self._now() + ttl, list(records or []))
        self._search_cache.move_to_end(key)
        while len(self._search_cache) > SEARCH_CACHE_MAX:
            self._search_cache.popitem(last=False)
        return [dict(item) for item in records or []]

    async def _search_lrclib(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
        *,
        refresh: bool = False,
    ) -> list[tuple[dict[str, Any], float]]:
        """并行执行查询计划，合并去重后全局排序；返回可依次尝试的候选列表。"""
        plan = query_plan(candidates, cleaned_title)
        if not plan:
            return []
        tasks = [
            asyncio.create_task(self._search_cached(params, refresh=refresh))
            for params in plan
        ]
        done, pending = await asyncio.wait(
            tasks, timeout=_pkg_value("LRCLIB_BUDGET", LRCLIB_BUDGET)
        )
        records: list[dict[str, Any]] = []
        failure: str | None = None
        for task in done:
            try:
                records.extend(task.result())
            except httpx.TimeoutException:
                failure = failure or "timeout"
            except asyncio.CancelledError:
                failure = failure or "timeout"
            except Exception:
                failure = failure or "error"
        for task in pending:
            if not task.done():
                task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)
            if not records:
                failure = failure or "timeout"

        merged: dict[Any, dict[str, Any]] = {}
        for record in records:
            if not isinstance(record, dict):
                continue
            key = record.get("id")
            if key is None:
                key = id(record)
            existing = merged.get(key)
            merged[key] = _merge_record(existing, record) if existing else record

        ranked = rank_matches(merged.values(), candidates, upper, video_duration)
        if not ranked and not records:
            if failure == "timeout":
                raise httpx.ReadTimeout("LRCLIB 超时")
            if failure == "error":
                raise LyricsError("LRCLIB 不可用")
        return ranked

    def _provider_enabled(self, source: str) -> bool:
        if source == "netease":
            return bool(config.settings.lyrics_netease)
        if source == "qq":
            return bool(config.settings.lyrics_qq)
        return False

    def _enabled_providers(self) -> dict[str, LyricsProvider]:
        return {
            source: provider
            for source, provider in self.providers.items()
            if self._provider_enabled(source)
        }

    def _provider_sem(self, source: str) -> asyncio.Semaphore:
        """每个来源独立的并发闸门（2），搜索与歌词请求共用。"""
        sem = self._provider_sems.get(source)
        if sem is None:
            sem = asyncio.Semaphore(PROVIDER_CONCURRENCY)
            self._provider_sems[source] = sem
        return sem

    def _online_sort_key(self, video_duration: float):
        def key(item: tuple[dict[str, Any], float]):
            record, score = item
            _lines, synced = _record_lines(record)
            return (
                -score,
                not synced,
                _duration_diff(record.get("duration"), video_duration),
                SOURCE_PRIORITY.get(str(record.get("source") or ""), 9),
                _id_sort_key(record.get("id")),
            )

        return key

    async def _search_all_online(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
        *,
        refresh: bool = False,
    ) -> tuple[list[tuple[dict[str, Any], float]], bool, bool]:
        if not candidates or not config.settings.lyrics_online:
            return [], False, False

        saw_timeout = False
        saw_error = False
        lrclib_task: asyncio.Task[Any] | None = None
        plan = query_plan(candidates, cleaned_title)
        if plan:
            lrclib_task = asyncio.create_task(
                self._search_lrclib(
                    candidates, cleaned_title, upper, video_duration, refresh=refresh
                )
            )

        provider_tasks: list[
            tuple[str, asyncio.Task[list[dict[str, Any]]]]
        ] = []
        for source, provider in self._enabled_providers().items():
            for keyword in search_keywords(candidates, cleaned_title):
                provider_tasks.append(
                    (
                        source,
                        asyncio.create_task(
                            self._provider_records_cached(
                                provider, keyword, refresh=refresh
                            )
                        ),
                    )
                )

        all_tasks = ([lrclib_task] if lrclib_task is not None else []) + [
            task for _source, task in provider_tasks
        ]
        done: set[asyncio.Task[Any]] = set()
        pending: set[asyncio.Task[Any]] = set()
        if all_tasks:
            done, pending = await asyncio.wait(
                all_tasks, timeout=_pkg_value("ONLINE_SEARCH_BUDGET", ONLINE_SEARCH_BUDGET)
            )
            for task in pending:
                task.cancel()
            if pending:
                await asyncio.gather(*pending, return_exceptions=True)

        ranked: list[tuple[dict[str, Any], float]] = []
        if lrclib_task is not None:
            if lrclib_task in done:
                try:
                    for record, score in lrclib_task.result():
                        ranked.append(
                            (
                                {
                                    **record,
                                    "source": "lrclib",
                                    "id": str(record.get("id")),
                                },
                                score,
                            )
                        )
                except httpx.TimeoutException:
                    saw_timeout = True
                except Exception:
                    saw_error = True
            else:
                saw_timeout = True

        provider_records: dict[tuple[str, str], dict[str, Any]] = {}
        for source, task in provider_tasks:
            if task not in done:
                saw_timeout = True
                continue
            try:
                for record in task.result():
                    provider_records[
                        (str(record.get("source") or source), str(record.get("id")))
                    ] = record
            except httpx.TimeoutException:
                saw_timeout = True
            except Exception:
                saw_error = True

        if provider_records:
            ranked.extend(
                rank_matches(
                    provider_records.values(),
                    candidates,
                    upper,
                    video_duration,
                    require_lyrics=False,
                )
            )

        ranked.sort(key=self._online_sort_key(video_duration))
        return ranked, saw_timeout, saw_error

    async def _fill_provider_lyrics(self, records: list[dict[str, Any]]) -> None:
        async def fill(record: dict[str, Any]) -> None:
            lines, _synced = _record_lines(record)
            if lines:
                return
            source = str(record.get("source") or "")
            provider = self.providers.get(source)
            if provider is None:
                return
            track = ProviderTrack(
                source=source,
                id=str(record.get("id") or ""),
                track=str(record.get("trackName") or ""),
                artist=str(record.get("artistName") or ""),
                album=str(record.get("albumName") or ""),
                duration=_as_float(record.get("duration")),
            )
            try:
                async with self._provider_sem(source):
                    text = await provider.lyric(track)
            except Exception:
                return
            if text:
                record["syncedLyrics"] = text

        tasks = [asyncio.create_task(fill(record)) for record in records]
        if not tasks:
            return
        _done, pending = await asyncio.wait(
            tasks, timeout=_pkg_value("LYRIC_FETCH_BUDGET", LYRIC_FETCH_BUDGET)
        )
        for task in pending:
            task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)

    async def _online_ranked(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
        *,
        refresh: bool = False,
    ) -> tuple[list[tuple[dict[str, Any], float]], bool, bool]:
        ranked, saw_timeout, saw_error = await self._search_all_online(
            candidates,
            cleaned_title,
            upper,
            video_duration,
            refresh=refresh,
        )
        top = ranked[:LYRIC_FETCH_TOP]
        await self._fill_provider_lyrics([record for record, _score in top])
        return top, saw_timeout, saw_error

    def _record_result(
        self, record: dict[str, Any], available: dict[str, Any]
    ) -> dict[str, Any] | None:
        lines, synced = _record_lines(record)
        if not lines:
            return None
        source = str(record.get("source") or "lrclib")
        return _ok_result(
            source,
            "",
            lines,
            synced,
            matched=_matched(record),
            available={**available, source: True},
        )

    def _lrclib_result(
        self, record: dict[str, Any], available: dict[str, Any]
    ) -> dict[str, Any] | None:
        """兼容旧调用方：LRCLIB 记录直接走统一构造。"""
        return self._record_result({**record, "source": "lrclib"}, available)

    # ------------------------------------------------------------ 解析

    async def resolve(
        self,
        bvid: str,
        title: str = "",
        upper: str = "",
        duration: Any = 0,
        refresh: bool = False,
    ) -> dict[str, Any]:
        """按来源阶梯解析；永远返回统一结果体，不向调用方抛远端错误。"""
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        prefs = self._read_prefs(bvid)
        if is_demo_bvid(bvid):
            # 演示曲目默认给演示歌词，但用户自己导入的本地 LRC 仍然是最高优先。
            local = self._load_local(bvid)
            if local is not None:
                lines, synced = local
                result = _with_pin(
                    _apply_offset_source(
                        _ok_result(
                            "local",
                            "",
                            lines,
                            synced,
                            offset=prefs["offset"],
                            available={**_empty_available(), "local": True},
                        ),
                        prefs,
                    ),
                    prefs,
                )
            else:
                result = _with_pin(
                    _apply_offset_source(
                        _ok_result(
                            "demo",
                            "",
                            demo_lines(),
                            True,
                            offset=prefs["offset"],
                            available=_empty_available(),
                        ),
                        prefs,
                    ),
                    prefs,
                )
            self._remember_snapshot(bvid, result)
            return result
        async with self._lock_for(bvid):
            result = await self._resolve_locked(
                bvid, str(title or ""), str(upper or ""), _as_float(duration), bool(refresh)
            )
        self._remember_snapshot(bvid, result)
        return result

    async def _resolve_locked(
        self,
        bvid: str,
        title: str,
        upper: str,
        duration: float,
        refresh: bool,
    ) -> dict[str, Any]:
        prefs = self._read_prefs(bvid)
        local = self._load_local(bvid)
        if local is not None:
            lines, synced = local
            return _with_pin(
                _apply_offset_source(
                    _ok_result(
                        "local",
                        "",
                        lines,
                        synced,
                        offset=prefs["offset"],
                        available={"local": True, "bili": False, "lrclib": False},
                    ),
                    prefs,
                ),
                prefs,
            )

        # 有 pin 时跳过缓存读取：pin 源可能只是瞬时失败，不能被降级缓存挡住重试
        if not refresh and not prefs.get("pin"):
            cached = self._read_cache(bvid, prefs)
            if cached is not None:
                offset = prefs["offset"]
                if prefs.get("offset_mode") == "auto" and not offset:
                    cached_auto = (cached.get("meta") or {}).get("auto_offset")
                    if isinstance(cached_auto, (int, float)):
                        offset = clamp_offset(cached_auto)
                        prefs["offset"] = offset
                return _with_pin(
                    _apply_offset_source(
                        {
                            **cached,
                            "offset": offset,
                            "lines": [dict(line) for line in cached.get("lines") or []],
                            "meta": {**(cached.get("meta") or {}), "cached": True},
                        },
                        prefs,
                    ),
                    prefs,
                )

        result = await self._ladder(bvid, title, upper, duration, prefs, refresh)
        result["offset"] = prefs["offset"]
        _apply_offset_source(result, prefs)
        _with_pin(result, prefs)
        self._write_cache(bvid, result, prefs)
        return result

    def _load_local(self, bvid: str) -> tuple[list[LyricLine], bool] | None:
        try:
            lines, synced = parse_lrc_file(self.lrc_path(bvid))
        except (OSError, ValueError):
            return None
        if not lines:
            return None
        return lines, synced

    async def _calibration_lines(self, bvid: str) -> list[LyricLine] | None:
        """取本视频自己的字幕行用于校准；人工优先、AI 兜底，失败只返回 None。"""
        bili = self.bili
        logged_in = bool(
            bili is not None
            and getattr(getattr(bili, "session", None), "logged_in", False)
        )
        if not (config.settings.lyrics_bili and logged_in):
            return None
        try:
            tracks = await self._fetch_bili_tracks(bvid)
        except Exception:
            return None
        manual_entry, ai_entry = _pick_bili_tracks(tracks)
        entry = manual_entry or ai_entry
        if entry is None:
            return None
        try:
            downloaded = await self._download_subtitle(entry)
        except Exception:
            return None
        return downloaded[0] if downloaded is not None else None

    def _calibrate(
        self,
        bvid: str,
        result: dict[str, Any],
        prefs: dict[str, Any],
        record: dict[str, Any],
        subtitle_lines: list[LyricLine] | None,
    ) -> dict[str, Any]:
        """用字幕行估计偏移；手动模式下只记录候选值，不覆盖用户设置。"""
        if not subtitle_lines or not result.get("synced"):
            return _apply_offset_source(result, prefs)
        lrclib_lines, _synced = _record_lines(record)
        if not lrclib_lines:
            return _apply_offset_source(result, prefs)
        estimate = estimate_offset(
            [(line.t, line.text) for line in lrclib_lines],
            [(line.t, line.text) for line in subtitle_lines],
        )
        if estimate is None:
            return _apply_offset_source(result, prefs)
        auto_offset, confidence = estimate
        meta = dict(result.get("meta") or {})
        meta["auto_offset"] = round(auto_offset, 3)
        meta["auto_offset_confidence"] = round(confidence, 3)
        result["meta"] = meta
        # 解析期间用户可能刚手动调过偏移：写盘前在锁内重读一次，manual 永不被覆盖
        with _PREFS_LOCK:
            fresh = self._read_prefs(bvid)
            prefs["offset"] = fresh["offset"]
            prefs["offset_mode"] = fresh["offset_mode"]
            if fresh.get("pin") is not None:
                prefs["pin"] = fresh["pin"]
            if str(prefs.get("offset_mode") or "auto") == "manual":
                return _apply_offset_source(result, prefs)
            prefs["offset"] = clamp_offset(auto_offset)
            prefs["offset_mode"] = "auto"
            self._write_prefs_unlocked(bvid, prefs)
        result["offset"] = prefs["offset"]
        return _apply_offset_source(result, prefs)

    async def _calibrate_async(
        self,
        bvid: str,
        result: dict[str, Any],
        prefs: dict[str, Any],
        record: dict[str, Any],
        subtitle_lines: list[LyricLine] | None,
    ) -> dict[str, Any]:
        return await asyncio.to_thread(
            self._calibrate, bvid, result, prefs, record, subtitle_lines
        )

    async def _ladder(
        self,
        bvid: str,
        title: str,
        upper: str,
        duration: float,
        prefs: dict[str, Any],
        refresh: bool = False,
    ) -> dict[str, Any]:
        online = bool(config.settings.lyrics_online)
        bili_enabled = bool(config.settings.lyrics_bili)
        bili = self.bili
        logged_in = bool(
            bili is not None
            and getattr(getattr(bili, "session", None), "logged_in", False)
        )
        available = _empty_available()
        saw_timeout = False
        saw_error = False
        tracks: list[dict[str, Any]] | None = None
        tracks_loaded = False

        async def ensure_tracks() -> list[dict[str, Any]] | None:
            nonlocal tracks, tracks_loaded, saw_timeout, saw_error
            if tracks_loaded:
                return tracks
            tracks_loaded = True
            if not (bili_enabled and logged_in):
                return None
            try:
                tracks = await self._fetch_bili_tracks(bvid)
            except httpx.TimeoutException:
                saw_timeout = True
                tracks = None
            except Exception:
                saw_error = True
                tracks = None
            return tracks

        # 1) 用户锁定的来源优先于自动阶梯（本地文件在上面已处理）
        pin = prefs.get("pin")
        if isinstance(pin, dict):
            source = str(pin.get("source") or "")
            pin_id = pin.get("id")
            if source == "lrclib" and online and pin_id is not None:
                # 字幕探测与 pin 记录并行，避免为校准多等 2-3 个串行往返
                subtitle_task: asyncio.Task[Any] | None = None
                if bili_enabled and logged_in:
                    subtitle_task = asyncio.create_task(self._calibration_lines(bvid))
                try:
                    record = await self._fetch_record(int(pin_id))
                except httpx.TimeoutException:
                    saw_timeout = True
                    record = None
                except Exception:
                    saw_error = True
                    record = None
                pinned = None
                if record:
                    pinned = self._lrclib_result(record, available)
                    if pinned is not None and pinned.get("synced"):
                        subtitle = None
                        if subtitle_task is not None:
                            try:
                                subtitle = await subtitle_task
                            except Exception:
                                subtitle = None
                        pinned = await self._calibrate_async(
                            bvid, pinned, prefs, record, subtitle
                        )
                if subtitle_task is not None and not subtitle_task.done():
                    subtitle_task.cancel()
                    await asyncio.gather(subtitle_task, return_exceptions=True)
                if pinned is not None:
                    return pinned
            elif (
                source in PROVIDER_SOURCES
                and online
                and pin_id is not None
                and self._provider_enabled(source)
            ):
                provider = self.providers.get(source)
                if provider is not None:
                    text: str | None = None
                    try:
                        async with self._provider_sem(source):
                            text = await provider.lyric(
                                ProviderTrack(
                                    source=source,
                                    id=str(pin_id),
                                    track=str(pin.get("track") or ""),
                                    artist=str(pin.get("artist") or ""),
                                    duration=_as_float(pin.get("duration")),
                                )
                            )
                    except httpx.TimeoutException:
                        saw_timeout = True
                    except Exception:
                        saw_error = True
                    if text:
                        record = {
                            "source": source,
                            "id": str(pin_id),
                            "trackName": str(pin.get("track") or ""),
                            "artistName": str(pin.get("artist") or ""),
                            "albumName": "",
                            "duration": _as_float(pin.get("duration")),
                            "instrumental": False,
                            "syncedLyrics": text,
                            "plainLyrics": "",
                        }
                        result = self._record_result(record, available)
                        if result is not None:
                            if result.get("synced") and bili_enabled and logged_in:
                                subtitle = await self._calibration_lines(bvid)
                                result = await self._calibrate_async(
                                    bvid, result, prefs, record, subtitle
                                )
                            return result
            elif source == "bili" and bili_enabled and logged_in:
                pinned_tracks = await ensure_tracks()
                entry = None
                wanted_id: int | None = None
                if pin_id is not None:
                    try:
                        wanted_id = int(pin_id)
                    except (TypeError, ValueError):
                        # 旧偏好/手改文件里可能有非数字 id：视为没锁具体轨道，沿用默认挑法。
                        wanted_id = None
                if wanted_id is not None:
                    entry = next(
                        (
                            item
                            for item in pinned_tracks or []
                            if int(_as_float(item.get("id"))) == wanted_id
                        ),
                        None,
                    )
                else:
                    # 只锁来源时沿用阶梯自己的挑法：人工字幕优先，AI 兜底。
                    manual_pin, ai_pin = _pick_bili_tracks(pinned_tracks)
                    entry = manual_pin or ai_pin
                if entry is not None:
                    try:
                        downloaded = await self._download_subtitle(entry)
                    except httpx.TimeoutException:
                        saw_timeout = True
                        downloaded = None
                    except Exception:
                        saw_error = True
                        downloaded = None
                    if downloaded is not None:
                        lines, kind = downloaded
                        return _ok_result(
                            "bili",
                            kind,
                            lines,
                            True,
                            available={**available, "bili": kind},
                        )

        # 2) B 站人工字幕
        all_tracks = await ensure_tracks()
        manual_entry, ai_entry = _pick_bili_tracks(all_tracks)
        available["bili"] = _bili_kind(all_tracks) or False
        # 没有人工字幕时，AI 字幕与 LRCLIB 搜索并行下载：命中 LRCLIB 就用于校准，
        # 没命中就作为兜底，避免为了校准多等一次 CDN。
        ai_task: asyncio.Task[Any] | None = None
        if online and manual_entry is None and ai_entry is not None:
            ai_task = asyncio.create_task(self._download_subtitle(ai_entry))
        if manual_entry is not None:
            try:
                downloaded = await self._download_subtitle(manual_entry)
            except httpx.TimeoutException:
                saw_timeout = True
                downloaded = None
            except Exception:
                saw_error = True
                downloaded = None
            if downloaded is not None:
                lines, kind = downloaded
                return _ok_result(
                    "bili", kind, lines, True, available=dict(available)
                )
            # 人工字幕下载失败：仍可用 AI 字幕做校准 / 兜底
            if online and ai_entry is not None and ai_task is None:
                ai_task = asyncio.create_task(self._download_subtitle(ai_entry))

        # 3) 在线并行择优：LRCLIB / 网易云 / QQ
        if online:
            candidates = title_candidates(title, upper)
            if candidates:
                effective_duration = duration
                if effective_duration <= 0:
                    effective_duration = self._page_duration(bvid)
                try:
                    ranked, online_timeout, online_error = await self._online_ranked(
                        candidates,
                        clean_title(title),
                        upper,
                        effective_duration,
                        refresh=refresh,
                    )
                except httpx.TimeoutException:
                    saw_timeout = True
                    ranked = []
                except Exception:
                    saw_error = True
                    ranked = []
                else:
                    saw_timeout = saw_timeout or online_timeout
                    saw_error = saw_error or online_error
                # 换源快照不再记录在线命中：sources() 逐来源现算。
                for record, _score in ranked:
                    rec_source = str(record.get("source") or "")
                    if (
                        rec_source in {"lrclib", "netease", "qq"}
                        and _record_lines(record)[0]
                    ):
                        available[rec_source] = True
                for record, _score in ranked:
                    result = self._record_result(record, available)
                    if result is None:
                        continue
                    subtitle: list[LyricLine] | None = None
                    if ai_task is not None:
                        try:
                            downloaded = await ai_task
                        except httpx.TimeoutException:
                            saw_timeout = True
                            downloaded = None
                        except Exception:
                            saw_error = True
                            downloaded = None
                        if downloaded is not None:
                            subtitle = downloaded[0]
                    if result.get("synced"):
                        result = await self._calibrate_async(
                            bvid, result, prefs, record, subtitle
                        )
                    return result

        # 4) B 站 AI 字幕兜底
        if ai_entry is not None:
            downloaded: tuple[list[LyricLine], str] | None = None
            if ai_task is not None:
                try:
                    downloaded = await ai_task
                except httpx.TimeoutException:
                    saw_timeout = True
                    downloaded = None
                except Exception:
                    saw_error = True
                    downloaded = None
            else:
                try:
                    downloaded = await self._download_subtitle(ai_entry)
                except httpx.TimeoutException:
                    saw_timeout = True
                    downloaded = None
                except Exception:
                    saw_error = True
                    downloaded = None
            if downloaded is not None:
                lines, kind = downloaded
                return _ok_result(
                    "bili", kind, lines, True, available={**available, "bili": "ai"}
                )

        # 5) 空状态：给前端一个可操作的 reason
        if not online and not bili_enabled:
            reason = "disabled"
        elif saw_timeout:
            reason = "timeout"
        elif saw_error:
            reason = "error"
        elif bili_enabled and not logged_in:
            # B 站字幕开着但没登录：与安卓一致，即使在线源开着但没匹配到也提示登录
            reason = "not_logged_in"
        else:
            reason = "not_found"
        return none_result(reason, available=available)

    # ------------------------------------------------------------ 换源菜单 / 搜索 / 采用

    async def sources(
        self,
        bvid: str,
        title: str = "",
        upper: str = "",
        duration: Any = 0,
    ) -> list[dict[str, Any]]:
        """换源菜单：各来源是否可用。演示曲目不联网。

        快照只提供 B 站字幕类型 / 轨道 id；在线来源可用性逐来源现算（搜索缓存加速），
        这样即使解析被人工字幕或缓存命中提前结束，也不会把其它来源误报为不可用。
        """
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        if is_demo_bvid(bvid):
            return self._source_items(
                self._local_exists(bvid),
                "",
                None,
                {},
                demo=True,
            )

        snapshot = self._snapshot(bvid)
        if snapshot is not None:
            kind = str(snapshot.get("bili_kind") or "")
            bili_entry_id = snapshot.get("bili_entry_id")
        else:
            kind = ""
            bili_entry_id = None
            bili_enabled = bool(config.settings.lyrics_bili)
            bili = self.bili
            logged_in = bool(
                bili is not None
                and getattr(getattr(bili, "session", None), "logged_in", False)
            )
            if bili_enabled and logged_in:
                try:
                    bili_tracks = await self._fetch_bili_tracks(bvid)
                    kind = _bili_kind(bili_tracks)
                    manual_entry, ai_entry = _pick_bili_tracks(bili_tracks)
                    entry = manual_entry or ai_entry
                    if entry is not None:
                        bili_entry_id = int(_as_float(entry.get("id")))
                except Exception:
                    kind = ""
            self._store_snapshot(bvid, kind, bili_entry_id)

        online_matched: dict[str, dict[str, Any]] = {}
        if config.settings.lyrics_online:
            candidates = title_candidates(title, upper)
            if candidates:
                effective_duration = _as_float(duration)
                if effective_duration <= 0:
                    effective_duration = self._page_duration(bvid)
                online_matched = await self._online_best_per_source(
                    candidates,
                    clean_title(title),
                    upper,
                    effective_duration,
                )

        return self._source_items(
            self._local_exists(bvid),
            kind,
            bili_entry_id,
            online_matched,
            demo=False,
        )

    async def _online_best_per_source(
        self,
        candidates: list[tuple[str, str]],
        cleaned_title: str,
        upper: str,
        video_duration: float,
    ) -> dict[str, dict[str, Any]]:
        """逐来源取最佳匹配（镜像安卓 bestMatchPerSource），供换源菜单展示可用性。

        与 ``_search_all_online`` 的全局 top-N 不同：每个来源独立排名，全局排序在前 5
        之外的来源也能正确显示为可用。全部走搜索缓存；单个来源失败只让它显示不可用。
        各来源并行探测，整体受 ``ONLINE_SEARCH_BUDGET`` 约束，慢来源不会拖住换源面板。
        """
        matched: dict[str, dict[str, Any]] = {}
        if not candidates or not config.settings.lyrics_online:
            return matched

        async def lrclib_best() -> dict[str, Any] | None:
            if not query_plan(candidates, cleaned_title):
                return None
            try:
                ranked = await self._search_lrclib(
                    candidates, cleaned_title, upper, video_duration
                )
            except Exception:
                return None
            return ranked[0][0] if ranked else None

        async def provider_best(
            source: str, provider: LyricsProvider
        ) -> dict[str, Any] | None:
            records: dict[tuple[str, str], dict[str, Any]] = {}
            for keyword in search_keywords(candidates, cleaned_title):
                try:
                    hits = await self._provider_records_cached(provider, keyword)
                except Exception:
                    continue
                for record in hits or []:
                    if not isinstance(record, dict):
                        continue
                    records[
                        (str(record.get("source") or source), str(record.get("id")))
                    ] = record
            ranked = rank_matches(
                records.values(),
                candidates,
                upper,
                video_duration,
                require_lyrics=False,
            )
            return ranked[0][0] if ranked else None

        plan: list[tuple[str, Any]] = [("lrclib", lrclib_best())]
        for source, provider in self._enabled_providers().items():
            plan.append((source, provider_best(source, provider)))
        tasks: list[tuple[str, asyncio.Task[dict[str, Any] | None]]] = [
            (source, asyncio.create_task(coro)) for source, coro in plan
        ]
        done, pending = await asyncio.wait(
            [task for _source, task in tasks],
            timeout=_pkg_value("ONLINE_SEARCH_BUDGET", ONLINE_SEARCH_BUDGET),
        )
        for task in pending:
            task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)
        for source, task in tasks:
            if task not in done:
                continue
            try:
                record = task.result()
            except Exception:
                continue
            if record is None:
                continue
            matched[source] = _matched(record)
        return matched

    @staticmethod
    def _source_items(
        local_available: bool,
        bili_kind: str,
        bili_entry_id: int | None,
        online_matched: dict[str, dict[str, Any]],
        *,
        demo: bool,
    ) -> list[dict[str, Any]]:
        label = "B 站字幕"
        if bili_kind == "manual":
            label = "B 站字幕（人工）"
        elif bili_kind == "ai":
            label = "B 站字幕（AI 转写）"
        bili_item: dict[str, Any] = {
            "source": "bili",
            "available": bool(bili_kind),
            "label": label,
        }
        if bili_kind:
            bili_item["kind"] = bili_kind
        if bili_entry_id is not None:
            bili_item["id"] = int(bili_entry_id)
        items: list[dict[str, Any]] = [
            {"source": "local", "available": local_available, "label": "本地歌词"},
            bili_item,
        ]
        for source, source_label_text in (
            ("lrclib", "LRCLIB"),
            ("netease", "网易云音乐"),
            ("qq", "QQ 音乐"),
        ):
            matched = online_matched.get(source)
            item: dict[str, Any] = {
                "source": source,
                "available": matched is not None,
                "label": source_label_text,
            }
            if matched is not None:
                item["matched"] = matched
            items.append(item)
        items.append({"source": "demo", "available": demo, "label": "演示歌词"})
        return items

    async def search(self, query: str) -> list[dict[str, Any]]:
        """LRCLIB / 网易云 / QQ 关键词搜索；按来源分组，每组最多 5 条。"""
        keyword = str(query or "").strip()
        if not keyword or not config.settings.lyrics_online:
            return []

        async def lrclib_items() -> list[dict[str, Any]]:
            try:
                records = await self._search_cached({"q": keyword})
            except Exception:
                return []
            return _search_items(records, "lrclib", MAX_SEARCH_RESULTS_PER_SOURCE)

        tasks: list[tuple[str, asyncio.Task[list[dict[str, Any]]]]] = [
            ("lrclib", asyncio.create_task(lrclib_items()))
        ]
        for source, provider in self._enabled_providers().items():
            async def provider_items(
                source: str = source, provider: LyricsProvider = provider
            ) -> list[dict[str, Any]]:
                records = await self._provider_records_cached(provider, keyword)
                return _search_items(
                    records, source, MAX_SEARCH_RESULTS_PER_SOURCE
                )

            tasks.append((source, asyncio.create_task(provider_items())))

        items: list[dict[str, Any]] = []
        done, pending = await asyncio.wait(
            [task for _source, task in tasks],
            timeout=_pkg_value("SEARCH_PANEL_BUDGET", SEARCH_PANEL_BUDGET),
        )
        for task in pending:
            task.cancel()
        if pending:
            await asyncio.gather(*pending, return_exceptions=True)
        for source, task in tasks:
            if task not in done:
                continue
            try:
                items.extend(task.result())
            except Exception:
                continue
        return items[:MAX_SEARCH_RESULTS_TOTAL]

    async def use_source(
        self,
        bvid: str,
        source: Any,
        item_id: Any,
        *,
        track: str = "",
        artist: str = "",
        duration: Any = 0,
    ) -> dict[str, Any]:
        """采用某条候选并锁定；LRCLIB / 网易云 / QQ 都要求具体 id。"""
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        origin = str(source or "lrclib").strip().lower()
        if origin not in {"lrclib", *PROVIDER_SOURCES}:
            raise ValueError("未知的歌词来源")
        if origin in PROVIDER_SOURCES and not self._provider_enabled(origin):
            return none_result("disabled")
        if not config.settings.lyrics_online:
            return none_result("disabled")
        item_id = str(item_id or "").strip()
        if not item_id or not valid_source_id(origin, item_id):
            raise ValueError("id 不合法")

        record: dict[str, Any] | None = None
        if origin == "lrclib":
            try:
                fetched = await self._fetch_record(int(item_id))
            except httpx.TimeoutException:
                return none_result("timeout")
            except Exception:
                return none_result("error")
            if fetched:
                record = {**fetched, "source": "lrclib", "id": str(fetched.get("id"))}
        else:
            provider = self.providers.get(origin)
            if provider is None:
                return none_result("disabled")
            try:
                async with self._provider_sem(origin):
                    text = await provider.lyric(
                        ProviderTrack(
                            source=origin,
                            id=item_id,
                            track=str(track or ""),
                            artist=str(artist or ""),
                            duration=_as_float(duration),
                        )
                    )
            except httpx.TimeoutException:
                return none_result("timeout")
            except Exception:
                return none_result("error")
            if text:
                record = {
                    "source": origin,
                    "id": item_id,
                    "trackName": str(track or ""),
                    "artistName": str(artist or ""),
                    "albumName": "",
                    "duration": _as_float(duration),
                    "instrumental": False,
                    "syncedLyrics": text,
                    "plainLyrics": "",
                }
        if record is None:
            return none_result("not_found")

        async with self._lock_for(bvid):
            result = self._record_result(record, _empty_available())
            if result is None:
                return none_result("not_found")
            if origin == "lrclib":
                track = str(record.get("trackName") or track)
                artist = str(record.get("artistName") or artist)
                if _as_float(record.get("duration")) > 0:
                    duration = _as_float(record.get("duration"))
            entry: dict[str, Any] = {"source": origin, "id": item_id}
            if track:
                entry["track"] = str(track)
            if artist:
                entry["artist"] = str(artist)
            if _as_float(duration) > 0:
                entry["duration"] = int(_as_float(duration))
            with _PREFS_LOCK:
                prefs = self._read_prefs(bvid)
                prefs["pin"] = entry
                self._write_prefs_unlocked(bvid, prefs)
            if result.get("synced"):
                subtitle = await self._calibration_lines(bvid)
                result = await self._calibrate_async(bvid, result, prefs, record, subtitle)
            with _PREFS_LOCK:
                prefs = self._read_prefs(bvid)
            result["offset"] = prefs["offset"]
            _apply_offset_source(result, prefs)
            _with_pin(result, prefs)
            self._write_cache(bvid, result, prefs)
            return result

    async def use_lrclib(
        self,
        bvid: str,
        lrclib_id: Any,
        title: str = "",
        upper: str = "",
        duration: Any = 0,
    ) -> dict[str, Any]:
        return await self.use_source(
            bvid, "lrclib", lrclib_id, duration=duration
        )

    # ------------------------------------------------------------ 本地文件

    async def import_lrc(self, bvid: str, text: Any) -> dict[str, Any]:
        """保存用户导入的 LRC（UTF-8）并返回本地歌词结果。"""
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        raw = str(text or "")
        data = raw.encode("utf-8")
        if len(data) > MAX_LRC_BYTES:
            raise ValueError("歌词文件超过 256 KB")
        lines, synced = parse_lrc_text(raw.lstrip("\ufeff"))
        if not lines:
            raise ValueError("歌词内容为空")
        try:
            config.atomic_write_text(self.lrc_path(bvid), raw, mode=0o600)
        except OSError as exc:
            raise LyricsError("歌词保存失败") from exc
        # 本地文件优先，旧的远程缓存不再有意义
        self._delete_cache(bvid)
        prefs = self._read_prefs(bvid)
        return _with_pin(
            _apply_offset_source(
                _ok_result(
                    "local",
                    "",
                    lines[:MAX_LRC_LINES],
                    synced,
                    offset=prefs["offset"],
                    available={**_empty_available(), "local": True},
                ),
                prefs,
            ),
            prefs,
        )

    async def delete(self, bvid: str) -> dict[str, Any]:
        """删除本地 LRC 与缓存，不动用户偏好。"""
        if not is_valid_bvid(bvid):
            raise ValueError("bvid 不合法")
        for path in (self.lrc_path(bvid), self.cache_path(bvid)):
            try:
                path.unlink()
            except OSError:
                pass
        return {"ok": True}
