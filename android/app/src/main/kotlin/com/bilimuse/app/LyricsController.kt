package com.bilimuse.app

import com.bilimuse.app.data.LyricsCandidate
import com.bilimuse.app.data.LyricsRepository
import com.bilimuse.app.data.LyricsResult
import com.bilimuse.app.data.LyricsSourceOption
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 歌词控制器：持有歌词 UI 状态、异步解析任务和防抖/token 校验。
 * 由 [MainViewModel] 委托调用，与播放控制链路完全隔离。
 */
internal class LyricsController(
    private val repo: LyricsRepository,
    private val scope: CoroutineScope,
    private val currentTrack: () -> PlayerUiState,
    private val isDemoMode: () -> Boolean,
    private val onMessage: (String) -> Unit,
) {
    private val _lyrics = MutableStateFlow(LyricsUiState())
    val lyrics: StateFlow<LyricsUiState> = _lyrics.asStateFlow()

    /** 当前这一轮歌词解析；关闭视图或切歌时取消，避免迟到结果覆盖新曲目。 */
    private var lyricsJob: Job? = null

    /** 自增 token：和 bvid 一起校验，迟到的解析结果直接丢弃。 */
    private var lyricsToken = 0L

    fun onTrackBvidChanged(bvid: String) {
        if (!_lyrics.value.open) return
        if (bvid.isEmpty()) {
            lyricsJob?.cancel()
            lyricsJob = null
            lyricsToken += 1
            _lyrics.update {
                it.copy(loading = false, result = null, error = "没有正在播放的曲目")
            }
        } else {
            startLyricsLoad(refresh = false)
        }
    }

    fun onSettingsFlagChanged() {
        if (_lyrics.value.open) startLyricsLoad(refresh = true)
    }

    fun toggle() {
        if (_lyrics.value.open) close() else open()
    }

    fun open() {
        if (_lyrics.value.open) return
        _lyrics.update { it.copy(open = true) }
        startLyricsLoad(refresh = false)
    }

    fun close() {
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsToken += 1
        _lyrics.update { it.copy(open = false, loading = false, error = "") }
    }

    fun reload() {
        if (!_lyrics.value.open) return
        startLyricsLoad(refresh = true)
    }

    private fun startLyricsLoad(refresh: Boolean) {
        val snapshot = currentTrack()
        val bvid = snapshot.bvid
        lyricsJob?.cancel()
        lyricsJob = null
        val token = ++lyricsToken
        if (bvid.isEmpty()) {
            _lyrics.update { it.copy(loading = false, result = null, error = "没有正在播放的曲目") }
            return
        }
        _lyrics.update { it.copy(loading = true, result = null, error = "") }
        lyricsJob = scope.launch {
            val result = try {
                resolveLyrics(snapshot, refresh = refresh)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (token != lyricsToken || !_lyrics.value.open || currentTrack().bvid != bvid) {
                return@launch
            }
            if (result == null) {
                _lyrics.update {
                    it.copy(loading = false, result = null, error = "歌词解析失败，请稍后重试")
                }
            } else {
                _lyrics.update { it.copy(loading = false, result = result, error = "") }
            }
        }
    }

    suspend fun sources(): List<LyricsSourceOption> {
        val snapshot = currentTrack()
        if (snapshot.bvid.isEmpty()) return emptyList()
        return try {
            repo.sources(
                bvid = snapshot.bvid,
                title = snapshot.title,
                upper = snapshot.upper,
                durationSec = (snapshot.durationMs / 1000L).toInt(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun search(query: String): List<LyricsCandidate> {
        if (LyricsRepository.isDemoBvid(currentTrack().bvid) || isDemoMode()) {
            onMessage("演示模式不搜索在线歌词")
            return emptyList()
        }
        val keyword = query.trim()
        if (keyword.isEmpty()) return emptyList()
        return try {
            repo.search(keyword)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun useCandidate(candidate: LyricsCandidate) {
        val snapshot = currentTrack()
        val bvid = snapshot.bvid
        if (bvid.isEmpty()) return
        val token = beginLyricsLoad()
        lyricsJob = scope.launch {
            val result = try {
                repo.useCandidate(bvid, candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            finishLyricsLoad(token, bvid, result)
        }
    }

    fun selectSource(option: LyricsSourceOption) {
        if (!option.available) return
        val snapshot = currentTrack()
        val bvid = snapshot.bvid
        if (bvid.isEmpty()) return
        val token = beginLyricsLoad()
        lyricsJob = scope.launch {
            val result = try {
                when (option.source) {
                    LyricsRepository.SOURCE_LRCLIB,
                    LyricsRepository.SOURCE_NETEASE,
                    LyricsRepository.SOURCE_QQ,
                    -> {
                        val matched = option.matched
                        if (matched != null) {
                            repo.useCandidate(
                                bvid,
                                LyricsCandidate(
                                    source = option.source,
                                    id = matched.id,
                                    track = matched.track,
                                    artist = matched.artist,
                                    duration = matched.duration,
                                ),
                            )
                        } else {
                            repo.setPin(bvid, null)
                            resolveLyrics(snapshot, refresh = true)
                        }
                    }
                    LyricsRepository.SOURCE_BILI,
                    LyricsRepository.SOURCE_LOCAL,
                    LyricsRepository.SOURCE_DEMO,
                    -> {
                        repo.setPin(bvid, option.source)
                        resolveLyrics(snapshot, refresh = true)
                    }
                    else -> {
                        repo.setPin(bvid, null)
                        resolveLyrics(snapshot, refresh = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            finishLyricsLoad(token, bvid, result)
            if (option.source == LyricsRepository.SOURCE_BILI &&
                result?.source != LyricsRepository.SOURCE_BILI
            ) {
                onMessage("没能切换到 B 站字幕：未登录或没有可用字幕")
            }
        }
    }

    private fun beginLyricsLoad(): Long {
        lyricsJob?.cancel()
        lyricsJob = null
        val token = ++lyricsToken
        _lyrics.update { it.copy(loading = true, result = null, error = "") }
        return token
    }

    private fun finishLyricsLoad(token: Long, bvid: String, result: LyricsResult?) {
        if (token != lyricsToken || !_lyrics.value.open || currentTrack().bvid != bvid) return
        if (result == null) {
            _lyrics.update { it.copy(loading = false, result = null, error = "歌词解析失败，请稍后重试") }
        } else {
            _lyrics.update { it.copy(loading = false, result = result, error = "") }
        }
    }

    private suspend fun resolveLyrics(snapshot: PlayerUiState, refresh: Boolean): LyricsResult =
        repo.resolve(
            bvid = snapshot.bvid,
            title = snapshot.title,
            upper = snapshot.upper,
            durationSec = (snapshot.durationMs / 1000L).toInt(),
            refresh = refresh,
        )

    fun setOffset(deltaMs: Long) {
        val result = _lyrics.value.result ?: return
        if (!result.synced) return
        val bvid = currentTrack().bvid
        if (bvid.isEmpty()) return
        val next = (result.offsetMs + deltaMs)
            .coerceIn(-LyricsRepository.MAX_OFFSET_MS, LyricsRepository.MAX_OFFSET_MS)
        if (next == result.offsetMs) return
        scope.launch(Dispatchers.IO) {
            repo.setOffset(bvid, next)
        }
        _lyrics.update { state ->
            val current = state.result ?: return@update state
            state.copy(
                result = current.copy(
                    offsetMs = next,
                    offsetSource = if (next == 0L) "" else "manual",
                ),
            )
        }
    }

    fun resetOffset() {
        val result = _lyrics.value.result ?: return
        if (!result.synced) return
        val bvid = currentTrack().bvid
        if (bvid.isEmpty()) return
        _lyrics.update { state ->
            val current = state.result ?: return@update state
            state.copy(result = current.copy(offsetMs = 0L, offsetSource = ""))
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                repo.setOffsetModeAuto(bvid)
            }
            if (currentTrack().bvid == bvid) reload()
        }
    }

    fun importLrc(text: String) {
        val bvid = currentTrack().bvid
        if (bvid.isEmpty()) {
            onMessage("没有正在播放的曲目，无法导入歌词")
            return
        }
        scope.launch {
            val imported = try {
                repo.importLocal(bvid, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (currentTrack().bvid != bvid) return@launch
            if (imported == null) {
                onMessage("导入失败：LRC 为空、超过 256 KB 或无法解析")
                return@launch
            }
            lyricsJob?.cancel()
            lyricsJob = null
            lyricsToken += 1
            _lyrics.update {
                it.copy(loading = false, result = imported, error = "")
            }
            onMessage("已导入本地歌词")
        }
    }

    fun closeRepository() {
        repo.close()
    }
}
