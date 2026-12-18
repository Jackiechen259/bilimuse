package com.bilimuse.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(restore())
    val settings: StateFlow<EngineSettings> = _settings.asStateFlow()

    fun update(transform: (EngineSettings) -> EngineSettings): EngineSettings {
        val next = transform(_settings.value).clamp()
        prefs.edit()
            .putBoolean(KEY_BTR, next.btrEnabled)
            .putInt(KEY_CONCURRENCY, next.concurrency)
            .putInt(KEY_CHUNK, next.chunkSize)
            .putBoolean(KEY_LOSSLESS, next.preferLossless)
            .putBoolean(KEY_SHOW_BTR_DETAILS, next.showBtrDetails)
            .putString(KEY_THEME, next.theme)
            .putBoolean(KEY_MOTION, next.motionEnabled)
            .putStringSet(KEY_HIDDEN_FOLDERS, next.hiddenFolderIds.map { it.toString() }.toSet())
            .putBoolean(KEY_LYRICS_ONLINE, next.lyricsOnline)
            .putBoolean(KEY_LYRICS_BILI, next.lyricsBili)
            .putBoolean(KEY_LYRICS_NETEASE, next.lyricsNetease)
            .putBoolean(KEY_LYRICS_QQ, next.lyricsQq)
            .apply()
        _settings.value = next
        return next
    }

    fun setBtrEnabled(enabled: Boolean): EngineSettings = update { it.copy(btrEnabled = enabled) }

    fun setConcurrency(value: Int): EngineSettings = update { it.copy(concurrency = value) }

    fun setChunkSize(value: Int): EngineSettings = update { it.copy(chunkSize = value) }

    fun setPreferLossless(enabled: Boolean): EngineSettings =
        update { it.copy(preferLossless = enabled) }

    fun setShowBtrDetails(enabled: Boolean): EngineSettings =
        update { it.copy(showBtrDetails = enabled) }

    fun setTheme(theme: String): EngineSettings = update {
        it.copy(theme = if (theme in setOf("sky", "ink", "paper", "cream")) theme else "sky")
    }

    fun setMotionEnabled(enabled: Boolean): EngineSettings =
        update { it.copy(motionEnabled = enabled) }

    /** 允许查询 LRCLIB。 */
    fun setLyricsOnline(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsOnline = enabled) }

    /** 允许读取 B 站字幕。 */
    fun setLyricsBili(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsBili = enabled) }

    /** 允许查询网易云音乐。 */
    fun setLyricsNetease(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsNetease = enabled) }

    /** 允许查询 QQ 音乐。 */
    fun setLyricsQq(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsQq = enabled) }

    fun setFolderHidden(folderId: Long, hidden: Boolean): EngineSettings = update { settings ->
        if (hidden) {
            settings.copy(hiddenFolderIds = settings.hiddenFolderIds + folderId)
        } else {
            settings.copy(hiddenFolderIds = settings.hiddenFolderIds - folderId)
        }
    }

    fun showAllFolders(): EngineSettings = update { it.copy(hiddenFolderIds = emptySet()) }

    /** 一键全不选：把当前可见的收藏夹全部隐藏。 */
    fun hideAllFolders(folderIds: Collection<Long>): EngineSettings =
        update { it.copy(hiddenFolderIds = folderIds.toSet()) }

    private fun restore(): EngineSettings = EngineSettings(
        btrEnabled = prefs.getBoolean(KEY_BTR, true),
        concurrency = prefs.getInt(KEY_CONCURRENCY, 8),
        chunkSize = prefs.getInt(KEY_CHUNK, 512 * 1024),
        preferLossless = prefs.getBoolean(KEY_LOSSLESS, true),
        showBtrDetails = prefs.getBoolean(KEY_SHOW_BTR_DETAILS, true),
        theme = prefs.getString(KEY_THEME, "sky") ?: "sky",
        motionEnabled = prefs.getBoolean(KEY_MOTION, true),
        hiddenFolderIds = prefs.getStringSet(KEY_HIDDEN_FOLDERS, emptySet())
            .orEmpty()
            .mapNotNull { it.toLongOrNull() }
            .toSet(),
        lyricsOnline = prefs.getBoolean(KEY_LYRICS_ONLINE, true),
        lyricsBili = prefs.getBoolean(KEY_LYRICS_BILI, true),
        lyricsNetease = prefs.getBoolean(KEY_LYRICS_NETEASE, true),
        lyricsQq = prefs.getBoolean(KEY_LYRICS_QQ, true),
    ).clamp()

    private companion object {
        const val PREFS = "bilimuse_settings"
        const val KEY_BTR = "btr_enabled"
        const val KEY_CONCURRENCY = "concurrency"
        const val KEY_CHUNK = "chunk_size"
        const val KEY_LOSSLESS = "prefer_lossless"
        const val KEY_SHOW_BTR_DETAILS = "show_btr_details"
        const val KEY_THEME = "theme"
        const val KEY_MOTION = "motion_enabled"
        const val KEY_HIDDEN_FOLDERS = "hidden_folders"
        const val KEY_LYRICS_ONLINE = "lyrics_online"
        const val KEY_LYRICS_BILI = "lyrics_bili"
        const val KEY_LYRICS_NETEASE = "lyrics_netease"
        const val KEY_LYRICS_QQ = "lyrics_qq"
    }
}
