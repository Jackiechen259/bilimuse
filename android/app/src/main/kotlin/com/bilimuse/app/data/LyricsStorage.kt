package com.bilimuse.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val STORAGE_CACHE_VERSION = 3
internal const val STORAGE_PREFS_VERSION = 2
internal const val STORAGE_OK_CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000
internal const val STORAGE_NONE_CACHE_TTL_MS = 6L * 60 * 60 * 1000
internal const val OFFSET_MODE_AUTO = "auto"
internal const val OFFSET_MODE_MANUAL = "manual"

@Serializable
internal data class LyricsCacheFile(
    val v: Int = STORAGE_CACHE_VERSION,
    val cachedAt: Long = 0L,
    val result: LyricsResult,
)

/**
 * 本地 LRC、歌词偏好（偏移 / pin）与磁盘缓存管理。
 * 与 [LyricsRepository] 解耦文件系统与原子写入细节。
 */
internal class LyricsStorage(
    private val configDir: File,
    private val cacheDir: File,
    private val json: Json,
    private val clock: () -> Long,
) {
    val prefsLock = Any()

    fun localFile(bvid: String): File = File(configDir, "$bvid.lrc")

    fun prefsFile(bvid: String): File = File(configDir, "$bvid.json")

    fun cacheFile(bvid: String): File = File(cacheDir, "$bvid.json")

    suspend fun readLocal(bvid: String): LyricsLrc.ParseResult? = withContext(Dispatchers.IO) {
        val file = localFile(bvid)
        if (!file.isFile || file.length() > LyricsLrc.MAX_BYTES) return@withContext null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
        val parsed = runCatching { LyricsLrc.parseBytes(bytes) }.getOrNull()
            ?: return@withContext null
        parsed.takeIf { it.lines.isNotEmpty() }
    }

    suspend fun saveLocalAndClearCache(bvid: String, decoded: String) {
        withContext(Dispatchers.IO) {
            writeFileAtomically(localFile(bvid), decoded)
            // 本地文件优先，同时清掉旧缓存，避免删除本地后读到过期的抓取结果。
            cacheFile(bvid).delete()
        }
    }

    suspend fun deleteLocalAndCache(bvid: String) {
        withContext(Dispatchers.IO) {
            localFile(bvid).delete()
            cacheFile(bvid).delete()
        }
    }

    fun readPrefs(bvid: String): LyricsPrefs = synchronized(prefsLock) {
        val file = prefsFile(bvid)
        if (!file.isFile) return@synchronized LyricsPrefs(offsetMode = OFFSET_MODE_AUTO)
        runCatching {
            val prefs = json.decodeFromString(LyricsPrefs.serializer(), file.readText(Charsets.UTF_8))
            when (prefs.v) {
                1, 2 -> {
                    // 旧文件没有 offsetMode：非零偏移按 manual 迁移，零偏移允许自动校准
                    val mode = when (prefs.offsetMode) {
                        OFFSET_MODE_AUTO, OFFSET_MODE_MANUAL -> prefs.offsetMode
                        else -> if (prefs.offsetMs != 0L) OFFSET_MODE_MANUAL else OFFSET_MODE_AUTO
                    }
                    prefs.copy(
                        offsetMs = clampOffset(prefs.offsetMs),
                        offsetMode = mode,
                        v = STORAGE_PREFS_VERSION,
                    )
                }
                else -> LyricsPrefs(offsetMode = OFFSET_MODE_AUTO)
            }
        }.getOrElse { LyricsPrefs(offsetMode = OFFSET_MODE_AUTO) }
    }

    fun writePrefs(bvid: String, prefs: LyricsPrefs) {
        synchronized(prefsLock) {
            runCatching {
                writeFileAtomically(
                    prefsFile(bvid),
                    json.encodeToString(LyricsPrefs.serializer(), prefs),
                )
            }
        }
    }

    fun readCache(bvid: String): LyricsResult? {
        val file = cacheFile(bvid)
        if (!file.isFile) return null
        val envelope = runCatching {
            json.decodeFromString(LyricsCacheFile.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (envelope.v != STORAGE_CACHE_VERSION) return null
        val ttl = if (envelope.result.status == LyricsResult.STATUS_OK) {
            STORAGE_OK_CACHE_TTL_MS
        } else {
            STORAGE_NONE_CACHE_TTL_MS
        }
        val age = clock() - envelope.cachedAt
        if (age < 0 || age > ttl) return null
        return envelope.result.copy(meta = envelope.result.meta.copy(cached = true))
    }

    suspend fun saveCache(bvid: String, result: LyricsResult): LyricsResult {
        val envelope = LyricsCacheFile(
            cachedAt = clock(),
            result = result.copy(meta = result.meta.copy(cached = false)),
        )
        withContext(Dispatchers.IO) {
            runCatching {
                writeFileAtomically(
                    cacheFile(bvid),
                    json.encodeToString(LyricsCacheFile.serializer(), envelope),
                )
            }
        }
        return result
    }

    /**
     * 原子写：先写 `*.tmp` 再 replace，避免进程被杀 / 写一半时留下半截文件。
     *
     * 与 Python 的 tmp + `os.replace` 对齐；失败时删除 tmp，不影响已有文件。
     */
    private fun writeFileAtomically(file: File, text: String) {
        val dir = file.parentFile
        dir?.mkdirs()
        val tmp = File.createTempFile(".${file.name}.", ".tmp", dir)
        try {
            tmp.writeText(text, Charsets.UTF_8)
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun clampOffset(offsetMs: Long): Long =
        offsetMs.coerceIn(-LyricsRepository.MAX_OFFSET_MS, LyricsRepository.MAX_OFFSET_MS)
}
