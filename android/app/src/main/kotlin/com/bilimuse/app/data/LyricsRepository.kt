package com.bilimuse.app.data

import android.content.Context
import com.bilimuse.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/**
 * 歌词数据层：严格按 `docs/LYRICS.md` 的服务端规则在本地实现一遍。
 *
 * 来源阶梯（第一个可用的胜出）：
 * ```
 * 本地 LRC → pin → B 站人工字幕
 *   → 在线并行择优（LRCLIB / 网易云 / QQ，按统一打分跨来源排序，≥0.62 且 track≥0.7）
 *   → B 站 AI 字幕 → none
 * ```
 * 歌词永远不能影响播放：任何网络失败都只退化成空状态，不抛给调用方。
 *
 * @param configDir 用户文件目录（`filesDir/lyrics`）：本地 LRC 与偏好。
 * @param cacheDir 抓取缓存目录（`cacheDir/lyrics`）：命中 30 天、未命中 6 小时。
 * @param bili B 站能力（[BiliClient] 实现；单测里可替换）。
 * @param settingsProvider 每次解析读取一次设置，关闭的来源直接跳过。
 * @param lrclibBaseUrl LRCLIB 根地址（单测指向 MockWebServer）。
 * @param lrclibClient LRCLIB 独立 HTTP 客户端（不发 Cookie / Referer）。
 * @param providers 在线歌词来源；空列表表示只用 LRCLIB（旧用例不访问真实网络）。
 * @param clock 缓存时间源（单测可拨快）。
 * @param onlineSearchBudgetMs 在线搜索单来源预算；超时的来源按空结果处理（单测可缩短）。
 */
class LyricsRepository(
    private val configDir: File,
    private val cacheDir: File,
    private val bili: LyricsBiliSource,
    private val settingsProvider: () -> EngineSettings = { EngineSettings() },
    private val lrclibBaseUrl: String = LRCLIB_BASE,
    private val lrclibClient: OkHttpClient = defaultLrclibClient(),
    private val providers: List<LyricsProvider> = listOf(
        NeteaseProvider(),
        QQMusicProvider(),
    ),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onlineSearchBudgetMs: Long = ONLINE_SEARCH_BUDGET_MS,
) {
    constructor(
        context: Context,
        bili: LyricsBiliSource,
        settingsProvider: () -> EngineSettings,
    ) : this(
        configDir = File(context.filesDir, "lyrics"),
        cacheDir = File(context.cacheDir, "lyrics"),
        bili = bili,
        settingsProvider = settingsProvider,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 同一个 bvid 的解析用锁合并，避免切歌/重试时重复打 LRCLIB。 */
    private val locks = ConcurrentHashMap<String, Mutex>()

    // 查询结果只驻内存：key 是已发给 LRCLIB 的清洗后查询参数，不落盘
    private val searchCacheLock = Any()
    private val searchCache = LinkedHashMap<String, SearchCacheEntry>()
    private val searchInflight =
        ConcurrentHashMap<String, Deferred<List<LrclibRecord>?>>()
    private val searchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lrclibSemaphore = Semaphore(LRCLIB_CONCURRENCY)

    // B 站轨道短缓存与换源快照
    private val biliTracksMutex = Mutex()
    private val biliTracksCache = ConcurrentHashMap<String, BiliTracksEntry>()
    private val snapshots = ConcurrentHashMap<String, ProbeSnapshot>()

    // ---------------------------------------------------------------- 公开接口

    /**
     * 解析一首歌的歌词。[refresh] 为 true 时绕过缓存（只清缓存，不动本地文件与偏好）。
     *
     * bvid 非法时直接返回 `none/error`，任何情况下都不拼路径。
     */
    suspend fun resolve(
        bvid: String,
        title: String = "",
        upper: String = "",
        durationSec: Int = 0,
        refresh: Boolean = false,
    ): LyricsResult {
        if (!VALID_BVID.matches(bvid)) return LyricsResult.none(LyricsResult.REASON_ERROR)
        val settings = settingsProvider()
        val result = lockFor(bvid).withLock {
            resolveLocked(bvid, title, upper, durationSec, refresh)
        }
        // 本地 / 演示 / 带 pin 的来源没有完整探测阶梯，不能拿它当换源可用性快照；
        // timeout / error 是瞬时失败，也不该在 5 分钟内锁成「不可用」。
        val transient = result.status == LyricsResult.STATUS_NONE &&
            (result.reason == LyricsResult.REASON_TIMEOUT ||
                result.reason == LyricsResult.REASON_ERROR)
        val pinned = readPrefs(bvid).pinSource
        if (!transient && result.source != SOURCE_LOCAL && result.source != SOURCE_DEMO &&
            pinned == null
        ) {
            putSnapshot(
                bvid,
                ProbeSnapshot(
                    expiresAt = clock() + PROBE_SNAPSHOT_TTL_MS,
                    online = settings.lyricsOnline,
                    biliEnabled = settings.lyricsBili,
                    loggedIn = bili.loggedIn,
                    durationSec = durationSec,
                    biliKind = result.meta.available.bili,
                    onlineMatched = result.meta.matched?.let { matched ->
                        mapOf(matched.source.ifBlank { result.source } to matched)
                    }.orEmpty(),
                ),
            )
        }
        return applyOffsetSource(result, readPrefs(bvid))
    }

    /** 换源菜单：各来源可用性与标签（不写缓存）。 */
    suspend fun sources(
        bvid: String,
        title: String = "",
        upper: String = "",
        durationSec: Int = 0,
    ): List<LyricsSourceOption> {
        if (!VALID_BVID.matches(bvid)) return emptyList()
        val settings = settingsProvider()
        val demo = isDemoBvid(bvid)
        val localAvailable = readLocal(bvid) != null

        // 快照只复用 B 站字幕类型：在线可用性必须逐来源现算。
        // 自动解析写进快照的只有胜出来源，直接沿用会让其它在线来源被误报为不可用。
        val snapshot = snapshots[bvid]?.takeIf {
            it.expiresAt > clock() &&
                it.online == settings.lyricsOnline &&
                it.biliEnabled == settings.lyricsBili &&
                it.loggedIn == bili.loggedIn
        }

        val probe = Probe(bvid)
        var biliKind = snapshot?.biliKind.orEmpty()
        if (snapshot == null && !demo && settings.lyricsBili) {
            try {
                val tracks = probe.subtitleTracks()
                val manual = tracks?.firstOrNull { !it.isAi }
                val ai = tracks?.firstOrNull { it.isAi && it.lan == "ai-zh" }
                    ?: tracks?.firstOrNull { it.isAi }
                biliKind = when {
                    manual != null -> "manual"
                    ai != null -> "ai"
                    else -> ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 字幕探测失败只影响 B 站一项，继续计算在线来源。
            }
        }

        val onlineMatched = LinkedHashMap<String, LyricsMatched?>()
        if (!demo && settings.lyricsOnline) {
            try {
                onlineMatched.putAll(
                    bestMatchPerSource(probe, title, upper, durationSec, settings),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 在线探测失败：来源按不可用展示，不影响换源菜单本身。
            }
        }
        putSnapshot(
            bvid,
            ProbeSnapshot(
                expiresAt = clock() + PROBE_SNAPSHOT_TTL_MS,
                online = settings.lyricsOnline,
                biliEnabled = settings.lyricsBili,
                loggedIn = bili.loggedIn,
                durationSec = durationSec,
                biliKind = biliKind,
                onlineMatched = onlineMatched,
            ),
        )
        return sourceItems(localAvailable, biliKind, null, onlineMatched, demo)
    }

    private fun putSnapshot(bvid: String, snapshot: ProbeSnapshot) {
        snapshots[bvid] = snapshot
        if (snapshots.size > SNAPSHOT_CACHE_MAX) {
            snapshots.keys.firstOrNull()?.let { snapshots.remove(it) }
        }
    }

    private fun sourceItems(
        localAvailable: Boolean,
        biliKind: String,
        biliEntryId: Int?,
        onlineMatched: Map<String, LyricsMatched?>,
        demo: Boolean,
    ): List<LyricsSourceOption> {
        val biliLabel = when (biliKind) {
            "manual" -> LABEL_BILI_MANUAL
            "ai" -> LABEL_BILI_AI
            else -> LABEL_BILI
        }
        return listOf(
            LyricsSourceOption(SOURCE_LOCAL, localAvailable, LABEL_LOCAL),
            LyricsSourceOption(
                source = SOURCE_BILI,
                available = biliKind.isNotEmpty(),
                label = biliLabel,
                kind = biliKind,
            ),
            LyricsSourceOption(
                source = SOURCE_LRCLIB,
                available = onlineMatched[SOURCE_LRCLIB] != null,
                label = LABEL_LRCLIB,
                matched = onlineMatched[SOURCE_LRCLIB],
            ),
            LyricsSourceOption(
                source = SOURCE_NETEASE,
                available = onlineMatched[SOURCE_NETEASE] != null,
                label = LABEL_NETEASE,
                matched = onlineMatched[SOURCE_NETEASE],
            ),
            LyricsSourceOption(
                source = SOURCE_QQ,
                available = onlineMatched[SOURCE_QQ] != null,
                label = LABEL_QQ,
                matched = onlineMatched[SOURCE_QQ],
            ),
            LyricsSourceOption(SOURCE_DEMO, demo, LABEL_DEMO),
        )
    }

    /** 在线搜索（搜索面板）：并行查询 LRCLIB / 网易云 / QQ，按来源分组，每组最多 5 条、总计 15 条。 */
    suspend fun search(query: String): List<LyricsCandidate> {
        val keyword = query.trim()
        if (keyword.isEmpty() || !settingsProvider().lyricsOnline) return emptyList()
        val settings = settingsProvider()
        return coroutineScope {
            val lrclibDeferred = async(Dispatchers.IO) {
                try {
                    cachedSearch(mapOf("q" to keyword), Probe(""), refresh = false)
                        ?.take(SEARCH_RESULTS_PER_SOURCE)
                        ?.map { it.toCandidate() }
                        ?: emptyList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }
            val providerDeferred = providers
                .filter { providerEnabled(it.source, settings) }
                .map { provider ->
                    async(Dispatchers.IO) {
                        try {
                            providerRecords(provider, keyword, refresh = false)
                                .take(SEARCH_RESULTS_PER_SOURCE)
                                .map { it.toCandidate() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                    }
                }

            // 每个来源单独计时：慢来源超时只丢它自己的结果，已完成的来源仍然保留。
            val lrclibBudgeted = async {
                withTimeoutOrNull(SEARCH_PANEL_BUDGET_MS) { lrclibDeferred.await() }
            }
            val providerBudgeted = providerDeferred.map { deferred ->
                async {
                    withTimeoutOrNull(SEARCH_PANEL_BUDGET_MS) { deferred.await() }
                }
            }

            val lrclibItems = lrclibBudgeted.await()
            if (lrclibItems == null) lrclibDeferred.cancel()
            val providerItems = providerBudgeted.zip(providerDeferred).flatMap { (wrapper, deferred) ->
                val found = wrapper.await()
                if (found == null) {
                    deferred.cancel()
                    emptyList()
                } else {
                    found
                }
            }
            (lrclibItems.orEmpty() + providerItems).take(SEARCH_RESULTS_TOTAL)
        }
    }

    /** 采用某条在线候选取代当前歌词并锁定（pin），之后解析优先用这条来源与 id。 */
    suspend fun useCandidate(bvid: String, candidate: LyricsCandidate): LyricsResult {
        if (!VALID_BVID.matches(bvid)) return LyricsResult.none(LyricsResult.REASON_ERROR)
        val settings = settingsProvider()
        if (!settings.lyricsOnline) {
            return LyricsResult.none(LyricsResult.REASON_DISABLED)
        }
        return lockFor(bvid).withLock {
            val prefs = readPrefs(bvid)
            val probe = Probe(bvid)
            val hit = when (candidate.source) {
                SOURCE_LRCLIB -> {
                    val id = candidate.id.toLongOrNull()
                        ?: return@withLock LyricsResult.none(LyricsResult.REASON_NOT_FOUND)
                    val record = fetchRecordById(id, probe)
                        ?: return@withLock LyricsResult.none(
                            when {
                                probe.timeout -> LyricsResult.REASON_TIMEOUT
                                probe.error -> LyricsResult.REASON_ERROR
                                else -> LyricsResult.REASON_NOT_FOUND
                            },
                            prefs.offsetMs,
                        )
                    OnlineHit(
                        source = SOURCE_LRCLIB,
                        id = record.id.toString(),
                        track = record.track,
                        artist = record.artist,
                        album = record.album,
                        duration = record.duration,
                        instrumental = record.instrumental,
                        syncedLyrics = record.syncedLyrics,
                        plainLyrics = record.plainLyrics,
                        score = 1.0,
                        synced = record.syncedLyrics != null,
                    )
                }
                SOURCE_NETEASE, SOURCE_QQ -> {
                    if (!providerEnabled(candidate.source, settings)) {
                        return@withLock LyricsResult.none(LyricsResult.REASON_DISABLED)
                    }
                    val provider = providers.firstOrNull { it.source == candidate.source }
                        ?: return@withLock LyricsResult.none(LyricsResult.REASON_DISABLED)
                    val text = try {
                        provider.lyric(candidate.toProviderTrack())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    } ?: return@withLock LyricsResult.none(LyricsResult.REASON_NOT_FOUND)
                    OnlineHit(
                        source = candidate.source,
                        id = candidate.id,
                        track = candidate.track,
                        artist = candidate.artist,
                        album = candidate.album,
                        duration = candidate.duration,
                        instrumental = candidate.instrumental,
                        syncedLyrics = text,
                        plainLyrics = null,
                        score = 1.0,
                        synced = true,
                    )
                }
                else -> return@withLock LyricsResult.none(LyricsResult.REASON_NOT_FOUND)
            }
            val available = LyricsAvailable(
                lrclib = hit.source == SOURCE_LRCLIB,
                netease = hit.source == SOURCE_NETEASE,
                qq = hit.source == SOURCE_QQ,
            )
            val base = onlineResult(hit, prefs.offsetMs, available)
                ?: return@withLock LyricsResult.none(LyricsResult.REASON_NOT_FOUND, prefs.offsetMs)
            val subtitle = if (settings.lyricsBili && base.synced) {
                probe.biliLines(ai = false) ?: probe.biliLines(ai = true)
            } else {
                null
            }
            val (calibrated, updated) = calibrate(
                bvid, base, prefs, hit.syncedLyrics, hit.plainLyrics, subtitle,
            )
            val pinned = updated.copy(
                pinSource = hit.source,
                pinId = hit.id,
                pinTrack = hit.track,
                pinArtist = hit.artist,
                pinDuration = hit.duration,
            )
            writePrefs(bvid, pinned)
            val result = applyOffsetSource(calibrated, pinned)
            saveCache(bvid, result)
            result
        }
    }

    private fun LyricsCandidate.toProviderTrack(): ProviderTrack = ProviderTrack(
        source = source,
        id = id,
        track = track,
        artist = artist,
        album = album,
        duration = duration,
        instrumental = instrumental,
        syncedLyrics = null,
        plainLyrics = null,
    )

    /** 搜索结果里的归一化曲目 → 播放候选（是否带歌词只影响展示与后续拉取）。 */
    private fun ProviderTrack.toCandidate(): LyricsCandidate = LyricsCandidate(
        source = source,
        id = id,
        track = track,
        artist = artist,
        album = album,
        duration = duration,
        instrumental = instrumental,
        synced = syncedLyrics != null,
        hasLyrics = syncedLyrics != null || plainLyrics != null,
    )

    /**
     * 导入本地 LRC：[text] 按 UTF-8 落到 `lyrics/<bvid>.lrc` 并立即返回 local 结果。
     *
     * 超过 [LyricsLrc.MAX_BYTES]、bvid 非法或解析不出歌词时返回 null（调用方提示失败）。
     */
    suspend fun importLocal(bvid: String, text: String): LyricsResult? {
        if (!VALID_BVID.matches(bvid)) return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > LyricsLrc.MAX_BYTES) return null
        // 统一按 UTF-8 写入：先按编码回退规则解出文本，再以 UTF-8 落盘。
        val decoded = LyricsLrc.decode(bytes)
        val parsed = LyricsLrc.parse(decoded)
        if (parsed.lines.isEmpty()) return null
        return lockFor(bvid).withLock {
            withContext(Dispatchers.IO) {
                writeFileAtomically(localFile(bvid), decoded)
                // 本地文件优先，同时清掉旧缓存，避免删除本地后读到过期的抓取结果。
                cacheFile(bvid).delete()
            }
            val prefs = readPrefs(bvid)
            applyOffsetSource(
                LyricsResult(
                    status = LyricsResult.STATUS_OK,
                    source = SOURCE_LOCAL,
                    sourceLabel = LABEL_LOCAL,
                    synced = parsed.synced,
                    offsetMs = prefs.offsetMs,
                    lines = parsed.lines,
                    meta = LyricsMeta(available = LyricsAvailable(local = true)),
                ),
                prefs,
            )
        }
    }

    /** 删除本地 LRC 与抓取缓存（保留偏移 / pin 等用户偏好）。 */
    suspend fun deleteLocal(bvid: String) {
        if (!VALID_BVID.matches(bvid)) return
        lockFor(bvid).withLock {
            withContext(Dispatchers.IO) {
                localFile(bvid).delete()
                cacheFile(bvid).delete()
            }
        }
    }

    /**
     * 设置偏移（毫秒）。范围 [-30s, +30s]，步进 0.5s 由界面控制；这里只做 clamp。
     * 手动调偏即进入 `manual`；调回 0 则允许下次重新自动校准。
     */
    fun setOffset(bvid: String, offsetMs: Long) {
        if (!VALID_BVID.matches(bvid)) return
        val prefs = readPrefs(bvid)
        val clamped = clampOffset(offsetMs)
        writePrefs(
            bvid,
            prefs.copy(
                offsetMs = clamped,
                offsetMode = if (clamped != 0L) OFFSET_MODE_MANUAL else OFFSET_MODE_AUTO,
            ),
        )
    }

    /** 恢复自动校准：偏移归零并允许下一次解析重新估计。 */
    fun setOffsetModeAuto(bvid: String) {
        if (!VALID_BVID.matches(bvid)) return
        val prefs = readPrefs(bvid)
        writePrefs(bvid, prefs.copy(offsetMs = 0L, offsetMode = OFFSET_MODE_AUTO))
    }

    /** 读取某首歌的偏移 / 锁定偏好（界面或测试用）。 */
    fun preferences(bvid: String): LyricsPrefs = readPrefs(bvid)

    /**
     * 锁定歌词来源；[source] 传 null 表示回到自动阶梯。
     *
     * `lrclib` / `netease` / `qq` 必须带候选 [candidate]（记下 id 与展示信息）；
     * `bili` 可以只锁来源（阶梯内部人工优先、AI 兜底）；
     * `local` / `demo` 只锁来源。非法来源直接忽略，不影响已有偏好。
     */
    fun setPin(bvid: String, source: String?, candidate: LyricsCandidate? = null) {
        if (!VALID_BVID.matches(bvid)) return
        val next = source?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (next != null && next !in PIN_SOURCES) return
        if (next in setOf(SOURCE_LRCLIB, SOURCE_NETEASE, SOURCE_QQ) && candidate == null) return
        if (candidate != null && candidate.source != next) return
        val prefs = readPrefs(bvid)
        writePrefs(
            bvid,
            prefs.copy(
                pinSource = next,
                pinId = candidate?.id,
                pinTrack = candidate?.track.orEmpty(),
                pinArtist = candidate?.artist.orEmpty(),
                pinDuration = candidate?.duration ?: 0,
            ),
        )
    }

    // ---------------------------------------------------------------- 来源阶梯

    private suspend fun resolveLocked(
        bvid: String,
        title: String,
        upper: String,
        durationSec: Int,
        refresh: Boolean,
    ): LyricsResult {
        var prefs = readPrefs(bvid)

        // 1. 本地 LRC：文件存在即最高优先（演示曲目也一样）。
        readLocal(bvid)?.let { parsed ->
            return applyOffsetSource(
                LyricsResult(
                    status = LyricsResult.STATUS_OK,
                    source = SOURCE_LOCAL,
                    sourceLabel = LABEL_LOCAL,
                    synced = parsed.synced,
                    offsetMs = prefs.offsetMs,
                    lines = parsed.lines,
                    meta = LyricsMeta(available = LyricsAvailable(local = true)),
                ),
                prefs,
            )
        }

        // 演示曲目没有本地文件时给演示歌词，且不联网。
        if (isDemoBvid(bvid)) return applyOffsetSource(demoResult(prefs.offsetMs), prefs)

        val settings = settingsProvider()

        // 缓存只存抓取结果；偏移始终以当前偏好的最新值为准，避免调完偏移又跳回旧值。
        // 有 pin 时绝不读缓存：否则上一次自动阶梯的命中会遮蔽用户锁定的来源。
        if (!refresh && prefs.pinSource == null) {
            readCache(bvid)
                ?.takeIf { isCacheUsable(it, settings) }
                ?.let { cached ->
                    var offset = prefs.offsetMs
                    if (prefs.offsetMode == OFFSET_MODE_AUTO && offset == 0L) {
                        cached.meta.autoOffsetMs?.let { auto ->
                            offset = clampOffset(auto)
                            prefs = prefs.copy(
                                offsetMs = offset,
                                offsetMode = OFFSET_MODE_AUTO,
                            )
                            writePrefs(bvid, prefs)
                        }
                    }
                    return applyOffsetSource(cached.copy(offsetMs = offset), prefs)
                }
        }

        val probe = Probe(bvid)

        // 2. 用户锁定的来源（pin）。
        if (prefs.pinSource != null) {
            resolvePinned(bvid, prefs, upper, durationSec, settings, probe)?.let { pinned ->
                return cacheResult(bvid, prefs, applyOffsetSource(pinned, prefs))
            }
        }

        // 3. B 站人工字幕（lan 不以 ai- 开头）。
        if (settings.lyricsBili) {
            biliResult(probe, prefs, ai = false)?.let {
                return cacheResult(bvid, prefs, applyOffsetSource(it, prefs))
            }
        }

        // 4. 在线并行择优：LRCLIB / 网易云 / QQ；AI 字幕并行预取。
        if (settings.lyricsOnline) {
            val (ranked, subtitle) = coroutineScope {
                val aiDeferred = if (settings.lyricsBili) {
                    async(Dispatchers.IO) { probe.biliLines(ai = true) }
                } else {
                    null
                }
                val ranked = try {
                    findOnline(probe, title, upper, durationSec, settings, refresh)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                val subtitle = aiDeferred?.let { runCatching { it.await() }.getOrNull() }
                ranked to subtitle
            }
            for (hit in ranked.take(LYRIC_FETCH_TOP)) {
                val available = LyricsAvailable(
                    local = false,
                    bili = probe.biliKind,
                    lrclib = hit.source == SOURCE_LRCLIB,
                    netease = hit.source == SOURCE_NETEASE,
                    qq = hit.source == SOURCE_QQ,
                )
                val base = onlineResult(hit, prefs.offsetMs, available) ?: continue
                val (calibrated, updated) = if (base.synced) {
                    calibrate(
                        bvid, base, prefs, hit.syncedLyrics, hit.plainLyrics, subtitle,
                    )
                } else {
                    base to prefs
                }
                prefs = updated
                return cacheResult(bvid, prefs, applyOffsetSource(calibrated, prefs))
            }
        }

        // 5. B 站 AI 字幕（过滤占位内容后至少 4 行有效文本）。
        if (settings.lyricsBili) {
            biliResult(probe, prefs, ai = true)?.let {
                return cacheResult(bvid, prefs, applyOffsetSource(it, prefs))
            }
        }

        // 6. none：按失败原因分类，交给界面显示不同空状态。
        val reason = when {
            !settings.lyricsOnline && !settings.lyricsBili -> LyricsResult.REASON_DISABLED
            probe.timeout -> LyricsResult.REASON_TIMEOUT
            probe.error -> LyricsResult.REASON_ERROR
            probe.notLoggedIn -> LyricsResult.REASON_NOT_LOGGED_IN
            else -> LyricsResult.REASON_NOT_FOUND
        }
        val none = applyOffsetSource(LyricsResult.none(reason, prefs.offsetMs), prefs)
        // 设置关闭 / 未登录不该缓存：用户改完设置或登录后要立刻能重新解析。
        return if (reason == LyricsResult.REASON_DISABLED ||
            reason == LyricsResult.REASON_NOT_LOGGED_IN
        ) {
            none
        } else {
            cacheResult(bvid, prefs, none)
        }
    }

    /**
     * 写入抓取缓存，但**有 pin 时只缓存锁定来源的命中**。
     *
     * 用户锁定了某个来源却临时降级成别的内容时，绝不能把这个降级结果写进缓存，
     * 否则下次解析会一直吃缓存、永远不再尝试 pin。
     */
    private suspend fun cacheResult(
        bvid: String,
        prefs: LyricsPrefs,
        result: LyricsResult,
    ): LyricsResult {
        if (prefs.pinSource != null && result.source != prefs.pinSource) return result
        return saveCache(bvid, result)
    }

    /** pin 命中时按锁定来源解析；来源被设置关闭或本就不存在时返回 null 继续降级。 */
    private suspend fun resolvePinned(
        bvid: String,
        prefs: LyricsPrefs,
        upper: String,
        durationSec: Int,
        settings: EngineSettings,
        probe: Probe,
    ): LyricsResult? {
        val source = prefs.pinSource ?: return null
        return when (source) {
            SOURCE_DEMO -> demoResult(prefs.offsetMs)
            SOURCE_LRCLIB -> {
                if (!settings.lyricsOnline) {
                    null
                } else {
                    val id = prefs.pinId?.toLongOrNull()
                    if (id == null) {
                        null
                    } else {
                        coroutineScope {
                            // 字幕探测与 pin 记录并行，避免为校准多等 2-3 个串行往返
                            val recordDeferred = async(Dispatchers.IO) {
                                fetchRecordById(id, probe)
                            }
                            val subtitleDeferred = if (settings.lyricsBili) {
                                async(Dispatchers.IO) {
                                    probe.biliLines(ai = false) ?: probe.biliLines(ai = true)
                                }
                            } else {
                                null
                            }
                            val record = recordDeferred.await()
                            if (record == null) {
                                subtitleDeferred?.cancel()
                                return@coroutineScope null
                            }
                            val base = lrclibResult(record, prefs.offsetMs)
                            if (base == null || !base.synced || subtitleDeferred == null) {
                                subtitleDeferred?.cancel()
                                return@coroutineScope base
                            }
                            val subtitle = runCatching { subtitleDeferred.await() }.getOrNull()
                            val (calibrated, updated) =
                                calibrate(bvid, base, prefs, record, subtitle)
                            if (updated != prefs) writePrefs(bvid, updated)
                            calibrated
                        }
                    }
                }
            }
            SOURCE_NETEASE, SOURCE_QQ -> {
                if (!providerEnabled(source, settings)) {
                    null
                } else {
                    val id = prefs.pinId
                    val provider = providers.firstOrNull { it.source == source }
                    if (id == null || provider == null) {
                        null
                    } else {
                        val text = try {
                            provider.lyric(
                                ProviderTrack(
                                    source = source,
                                    id = id,
                                    track = prefs.pinTrack,
                                    artist = prefs.pinArtist,
                                    duration = prefs.pinDuration,
                                ),
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        if (text == null) {
                            null
                        } else {
                            val hit = OnlineHit(
                                source = source,
                                id = id,
                                track = prefs.pinTrack,
                                artist = prefs.pinArtist,
                                album = "",
                                duration = prefs.pinDuration,
                                instrumental = false,
                                syncedLyrics = text,
                                plainLyrics = null,
                                score = 1.0,
                                synced = true,
                            )
                            val base = onlineResult(
                                hit,
                                prefs.offsetMs,
                                LyricsAvailable(
                                    netease = source == SOURCE_NETEASE,
                                    qq = source == SOURCE_QQ,
                                ),
                            )
                            if (base != null && base.synced && settings.lyricsBili) {
                                val subtitle = probe.biliLines(ai = false)
                                    ?: probe.biliLines(ai = true)
                                calibrate(
                                    bvid, base, prefs, hit.syncedLyrics, hit.plainLyrics, subtitle,
                                ).first
                            } else {
                                base
                            }
                        }
                    }
                }
            }
            SOURCE_BILI -> {
                if (!settings.lyricsBili) {
                    null
                } else {
                    biliResult(probe, prefs, ai = false) ?: biliResult(probe, prefs, ai = true)
                }
            }
            // 本地 LRC 已在阶梯最前面检查过；文件被删掉就继续降级。
            else -> null
        }
    }

    /** 取 B 站字幕并转成歌词结果；不足 4 行或下载失败返回 null。 */
    private suspend fun biliResult(
        probe: Probe,
        prefs: LyricsPrefs,
        ai: Boolean,
    ): LyricsResult? {
        val lines = probe.biliLines(ai) ?: return null
        return LyricsResult(
            status = LyricsResult.STATUS_OK,
            source = SOURCE_BILI,
            sourceLabel = if (ai) LABEL_BILI_AI else LABEL_BILI_MANUAL,
            synced = true,
            offsetMs = prefs.offsetMs,
            lines = lines,
            meta = LyricsMeta(
                available = LyricsAvailable(local = false, bili = probe.biliKind),
            ),
        )
    }

    private fun demoResult(offsetMs: Long): LyricsResult = LyricsResult(
        status = LyricsResult.STATUS_OK,
        source = SOURCE_DEMO,
        sourceLabel = LABEL_DEMO,
        synced = true,
        offsetMs = offsetMs,
        lines = DEMO_LINES,
        meta = LyricsMeta(),
    )

    // ---------------------------------------------------------------- LRCLIB

    /**
     * 并行执行 LRCLIB 查询计划，合并去重后全局排序；返回可依次尝试的候选列表。
     * 结果与 Python `_search_lrclib` 一致。
     */
    private suspend fun findLrclib(
        probe: Probe,
        title: String,
        upper: String,
        durationSec: Int,
        refresh: Boolean = false,
    ): List<Pair<LrclibRecord, LyricsMatch.MatchScore>> {
        val queries = LyricsMatch.candidates(title, upper)
        if (queries.isEmpty()) return emptyList()
        val effectiveDuration = if (durationSec > 0) durationSec else probe.pageDurationSec
        val plan = LyricsMatch.queryPlan(queries, LyricsMatch.cleanTitle(title))
        if (plan.isEmpty()) return emptyList()

        val collected = coroutineScope {
            plan.map { params ->
                async(Dispatchers.IO) { cachedSearch(params, probe, refresh) }
            }.awaitAll()
                .flatMap { it ?: emptyList() }
        }
        val merged = LinkedHashMap<Long, LrclibRecord>()
        for (record in collected) {
            val existing = merged[record.id]
            merged[record.id] = if (existing == null) record else mergeRecord(existing, record)
        }
        val records = merged.values.toList()
        val ranked = LyricsMatch.rank(
            candidates = records.map { it.toCandidate() },
            queries = queries,
            upper = upper,
            videoDurationSec = effectiveDuration,
        )
        val byId = records.associateBy { it.id.toString() }
        return ranked.mapNotNull { (candidate, score) ->
            byId[candidate.id]?.let { it to score }
        }
    }

    /** 单条 LRCLIB 搜索：内存缓存 + 同参数在途合并，正结果 1h、空结果 10min。 */
    private suspend fun cachedSearch(
        params: Map<String, String>,
        probe: Probe,
        refresh: Boolean = false,
    ): List<LrclibRecord>? {
        val key = params.entries.sortedBy { it.key }
            .joinToString("&") { "${it.key}=${it.value}" }
        if (!refresh) {
            synchronized(searchCacheLock) {
                val entry = searchCache[key]
                if (entry != null) {
                    if (entry.expiresAt > clock()) return entry.records
                    searchCache.remove(key)
                }
            }
        }
        var task = searchInflight[key]
        if (task == null) {
            val created = searchScope.async { searchLrclib(params, probe) }
            val existing = searchInflight.putIfAbsent(key, created)
            if (existing != null) {
                // 另一个调用方刚好先注册了同一查询，取消自己这份
                created.cancel()
                task = existing
            } else {
                created.invokeOnCompletion { searchInflight.remove(key, created) }
                task = created
            }
        }
        // 调用方被取消时不连带取消共享查询；任务自己负责清理在途表
        val records = task.await()
        if (records != null) {
            val ttl = if (records.isEmpty()) SEARCH_MISS_TTL_MS else SEARCH_TTL_MS
            synchronized(searchCacheLock) {
                searchCache[key] = SearchCacheEntry(clock() + ttl, records)
                while (searchCache.size > SEARCH_CACHE_MAX) {
                    val oldest = searchCache.keys.firstOrNull() ?: break
                    searchCache.remove(oldest)
                }
            }
        }
        return records
    }

    private val providerCacheLock = Any()
    private val providerCache = LinkedHashMap<String, ProviderCacheEntry>()
    private val providerInflight =
        ConcurrentHashMap<String, Deferred<List<ProviderTrack>>>()

    /** 单家 provider 单关键词搜索：内存缓存 + 同参数在途合并，正结果 1h、空结果 10min。 */
    private suspend fun providerRecords(
        provider: LyricsProvider,
        keyword: String,
        refresh: Boolean,
    ): List<ProviderTrack> {
        val key = "${provider.source}:$keyword"
        if (!refresh) {
            synchronized(providerCacheLock) {
                val entry = providerCache[key]
                if (entry != null) {
                    if (entry.expiresAt > clock()) return entry.records
                    providerCache.remove(key)
                }
            }
        }
        var task = providerInflight[key]
        if (task == null) {
            val created = searchScope.async { provider.search(keyword) }
            val existing = providerInflight.putIfAbsent(key, created)
            if (existing != null) {
                created.cancel()
                task = existing
            } else {
                created.invokeOnCompletion { providerInflight.remove(key, created) }
                task = created
            }
        }
        val records = task.await()
        val ttl = if (records.isEmpty()) SEARCH_MISS_TTL_MS else SEARCH_TTL_MS
        synchronized(providerCacheLock) {
            providerCache[key] = ProviderCacheEntry(clock() + ttl, records)
            while (providerCache.size > PROVIDER_CACHE_MAX) {
                val oldest = providerCache.keys.firstOrNull() ?: break
                providerCache.remove(oldest)
            }
        }
        return records
    }

    /**
     * 每个已启用的在线来源**各自**选出的最佳匹配，供换源菜单展示可用性。
     *
     * 与 [findOnline] 的全局 top-N 不同：每个来源独立排名，全局排序在前 5 之外的来源
     * 也能正确显示为可用。LRCLIB 直接取有序结果的第一个；provider 先按关键词收集、
     * 按 id 去重，再用同一套 [LyricsMatch.rank]（`requireLyrics = false`）取第一个。
     */
    private suspend fun bestMatchPerSource(
        probe: Probe,
        title: String,
        upper: String,
        durationSec: Int,
        settings: EngineSettings,
        refresh: Boolean = false,
    ): Map<String, LyricsMatched?> {
        val matched = LinkedHashMap<String, LyricsMatched?>()
        matched[SOURCE_LRCLIB] = null
        val queries = LyricsMatch.candidates(title, upper)
        if (queries.isEmpty()) return matched
        val effectiveDuration = if (durationSec > 0) durationSec else probe.pageDurationSec
        val keywords = providerKeywords(queries, LyricsMatch.cleanTitle(title))

        return coroutineScope {
            val lrclibDeferred = async(Dispatchers.IO) {
                try {
                    findLrclib(probe, title, upper, durationSec, refresh)
                        .firstOrNull()
                        ?.let { (record, _) ->
                            LyricsMatched(
                                source = SOURCE_LRCLIB,
                                id = record.id.toString(),
                                track = record.track,
                                artist = record.artist,
                                duration = record.duration,
                            )
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
            val providerDeferred = providers
                .filter { providerEnabled(it.source, settings) }
                .map { provider ->
                    async(Dispatchers.IO) {
                        val tracks = keywords.flatMap { keyword ->
                            try {
                                providerRecords(provider, keyword, refresh)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                emptyList()
                            }
                        }.distinctBy { it.id }
                        val best = LyricsMatch.rank(
                            candidates = tracks.map { it.toCandidate() },
                            queries = queries,
                            upper = upper,
                            videoDurationSec = effectiveDuration,
                            requireLyrics = false,
                        ).firstOrNull()?.first
                        provider.source to best?.let {
                            LyricsMatched(
                                source = it.source,
                                id = it.id,
                                track = it.track,
                                artist = it.artist,
                                duration = it.duration,
                            )
                        }
                    }
                }

            // 每个来源的超时同时开始计时，总耗时不超过一个搜索预算。
            val lrclibBudgeted = async {
                withTimeoutOrNull(onlineSearchBudgetMs) { lrclibDeferred.await() }
            }
            val providerBudgeted = providerDeferred.map { deferred ->
                async {
                    withTimeoutOrNull(onlineSearchBudgetMs) { deferred.await() }
                }
            }

            matched[SOURCE_LRCLIB] = lrclibBudgeted.await()
            if (matched[SOURCE_LRCLIB] == null) lrclibDeferred.cancel()
            providerBudgeted.zip(providerDeferred).forEach { (wrapper, deferred) ->
                val found = wrapper.await()
                if (found == null) {
                    // 单个来源超预算：取消它，其它来源仍照常展示。
                    deferred.cancel()
                } else {
                    matched[found.first] = found.second
                }
            }
            matched
        }
    }

    /**
     * 并行搜索 LRCLIB 与已启用的 provider，按统一打分跨来源排序；
     * 每个来源最多等 [onlineSearchBudgetMs]（超时按空结果处理），
     * 默认再为前 [LYRIC_FETCH_TOP] 条各拉取歌词（单条 3 秒预算，超时只丢该条）。
     */
    private suspend fun findOnline(
        probe: Probe,
        title: String,
        upper: String,
        durationSec: Int,
        settings: EngineSettings,
        refresh: Boolean = false,
        fetchLyrics: Boolean = true,
    ): List<OnlineHit> {
        val queries = LyricsMatch.candidates(title, upper)
        if (queries.isEmpty()) return emptyList()
        val effectiveDuration = if (durationSec > 0) durationSec else probe.pageDurationSec
        val keywords = providerKeywords(queries, LyricsMatch.cleanTitle(title))

        return coroutineScope {
            val lrclibDeferred = async(Dispatchers.IO) {
                try {
                    findLrclib(probe, title, upper, durationSec, refresh)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }
            val providerDeferred = providers
                .filter { providerEnabled(it.source, settings) }
                .map { provider ->
                    async(Dispatchers.IO) {
                        keywords.flatMap { keyword ->
                            try {
                                providerRecords(provider, keyword, refresh)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: java.net.SocketTimeoutException) {
                                probe.timeout = true
                                emptyList()
                            } catch (e: Exception) {
                                probe.error = true
                                emptyList()
                            }
                        }
                    }
                }

            // 预算在启动等待时统一计时：每个来源的超时同时开始，
            // 总耗时不超过一个预算，而不是串行累加。
            val lrclibBudgeted = async {
                withTimeoutOrNull(onlineSearchBudgetMs) { lrclibDeferred.await() }
            }
            val providerBudgeted = providerDeferred.map { deferred ->
                async {
                    withTimeoutOrNull(onlineSearchBudgetMs) { deferred.await() }
                }
            }

            val lrclibFound = lrclibBudgeted.await()
            if (lrclibFound == null) {
                // 搜索预算耗尽：取消仍在等待的查询，按空结果继续，不拖住整次解析。
                probe.timeout = true
                lrclibDeferred.cancel()
            }
            val lrclibHits = lrclibFound.orEmpty().map { (record, score) ->
                OnlineHit(
                    source = SOURCE_LRCLIB,
                    id = record.id.toString(),
                    track = record.track,
                    artist = record.artist,
                    album = record.album,
                    duration = record.duration,
                    instrumental = record.instrumental,
                    syncedLyrics = record.syncedLyrics,
                    plainLyrics = record.plainLyrics,
                    score = score.total,
                    synced = record.syncedLyrics != null,
                )
            }
            val providerTracks = providerBudgeted.zip(providerDeferred).flatMap { (wrapper, deferred) ->
                val found = wrapper.await()
                if (found == null) {
                    // 单个来源超预算：取消它，但保留其它已完成来源的结果。
                    probe.timeout = true
                    deferred.cancel()
                    emptyList()
                } else {
                    found
                }
            }.distinctBy { "${it.source}:${it.id}" }
            val providerHits = providerTracks.map { track ->
                OnlineHit(
                    source = track.source,
                    id = track.id,
                    track = track.track,
                    artist = track.artist,
                    album = track.album,
                    duration = track.duration,
                    instrumental = track.instrumental,
                    syncedLyrics = track.syncedLyrics,
                    plainLyrics = track.plainLyrics,
                    score = 0.0,
                    synced = track.syncedLyrics != null,
                )
            }
            val byKey = (lrclibHits + providerHits).associateBy { "${it.source}:${it.id}" }
            val ranked = LyricsMatch.rank(
                candidates = byKey.values.map { it.toCandidate() },
                queries = queries,
                upper = upper,
                videoDurationSec = effectiveDuration,
                requireLyrics = false,
            )
            val top = ranked.take(LYRIC_FETCH_TOP)
            if (!fetchLyrics) {
                return@coroutineScope top.map { (candidate, score) ->
                    byKey.getValue("${candidate.source}:${candidate.id}")
                        .copy(score = score.total)
                }
            }
            coroutineScope {
                top.map { (candidate, score) ->
                    async(Dispatchers.IO) {
                        val hit = byKey.getValue("${candidate.source}:${candidate.id}")
                        val lyrics = if (hit.syncedLyrics != null || hit.plainLyrics != null) {
                            hit.syncedLyrics
                        } else {
                            val provider = providers.firstOrNull { it.source == hit.source }
                            if (provider == null) {
                                null
                            } else {
                                // 每条候选独立预算：慢候选变 null，快候选仍保留已抓到的歌词。
                                withTimeoutOrNull(LYRIC_FETCH_BUDGET_MS) {
                                    try {
                                        provider.lyric(hit.toTrack())
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        null
                                    }
                                }
                            }
                        }
                        hit.copy(syncedLyrics = lyrics, score = score.total)
                    }
                }.awaitAll()
            }
        }
    }

    /** 同一 id 被多个查询返回时，优先保留真正带歌词的那一份（与 Python `_merge_record` 一致）。 */
    private fun mergeRecord(existing: LrclibRecord, incoming: LrclibRecord): LrclibRecord =
        when {
            existing.syncedLyrics == null && incoming.syncedLyrics != null -> incoming
            existing.plainLyrics == null && incoming.plainLyrics != null -> incoming
            else -> existing
        }

    private suspend fun searchLrclib(
        params: Map<String, String>,
        probe: Probe,
    ): List<LrclibRecord>? {
        lrclibSemaphore.acquire()
        try {
            val url = "$lrclibBaseUrl/api/search".toHttpUrl().newBuilder().apply {
                params.forEach { (key, value) -> addQueryParameter(key, value) }
            }.build()
            return when (val fetched = fetchJson(url, probe)) {
                is Fetch.Ok -> {
                    val array = fetched.element as? JsonArray ?: return emptyList()
                    array.mapNotNull { parseRecord(it) }
                }
                Fetch.Missing -> emptyList()
                is Fetch.Failed -> null
            }
        } finally {
            lrclibSemaphore.release()
        }
    }

    private suspend fun fetchRecordById(id: Long, probe: Probe): LrclibRecord? =
        when (val fetched = fetchJson("$lrclibBaseUrl/api/get/$id".toHttpUrl(), probe)) {
            is Fetch.Ok -> parseRecord(fetched.element)
            else -> null
        }

    /** LRCLIB 独立请求：不带 Cookie / Referer / 账号信息，超时 6 秒。 */
    private suspend fun fetchJson(url: HttpUrl, probe: Probe): Fetch = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent())
            .header("Accept", "application/json")
            .get()
            .build()
        try {
            lrclibClient.newCall(request).execute().use { response ->
                when {
                    response.code == 404 -> Fetch.Missing
                    // 429 / 5xx：直接降级，不做重试轰炸。
                    response.code == 429 || response.code >= 500 -> {
                        probe.error = true
                        Fetch.Failed()
                    }
                    !response.isSuccessful -> {
                        probe.error = true
                        Fetch.Failed()
                    }
                    else -> {
                        val body = response.body
                        if (body == null) {
                            probe.error = true
                            return@use Fetch.Failed()
                        }
                        val source = body.source()
                        // 与 Python 一致：LRCLIB / 字幕响应上限 4 MB
                        if (source.request(MAX_REMOTE_BYTES.toLong() + 1)) {
                            probe.error = true
                            return@use Fetch.Failed()
                        }
                        val text = source.readUtf8()
                        val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
                        if (element == null) {
                            probe.error = true
                            Fetch.Failed()
                        } else {
                            Fetch.Ok(element)
                        }
                    }
                }
            }
        } catch (e: SocketTimeoutException) {
            probe.timeout = true
            Fetch.Failed()
        } catch (e: IOException) {
            probe.error = true
            Fetch.Failed()
        }
    }

    private fun parseRecord(element: JsonElement): LrclibRecord? {
        val obj = element as? JsonObject ?: return null
        val id = obj["id"].asLongOrNull() ?: return null
        val track = obj["trackName"].asStringOrNull().orEmpty()
        if (track.isBlank()) return null
        return LrclibRecord(
            id = id,
            track = track,
            artist = obj["artistName"].asStringOrNull().orEmpty(),
            album = obj["albumName"].asStringOrNull().orEmpty(),
            duration = obj["duration"].asIntOrNull() ?: 0,
            instrumental = obj["instrumental"].asBooleanOrNull() ?: false,
            syncedLyrics = obj["syncedLyrics"].asStringOrNull()?.takeIf { it.isNotBlank() },
            plainLyrics = obj["plainLyrics"].asStringOrNull()?.takeIf { it.isNotBlank() },
        )
    }

    /** 优先 syncedLyrics，只有 plainLyrics 时按静态歌词返回。 */
    private fun lrclibResult(record: LrclibRecord, offsetMs: Long): LyricsResult? {
        val syncText = record.syncedLyrics
        if (syncText != null) {
            val parsed = LyricsLrc.parse(syncText)
            if (parsed.lines.isNotEmpty()) return lrclibResult(record, parsed, offsetMs)
        }
        val plainText = record.plainLyrics ?: return null
        val parsed = LyricsLrc.parse(plainText)
        if (parsed.lines.isEmpty()) return null
        return lrclibResult(record, parsed, offsetMs)
    }

    private fun lrclibResult(
        record: LrclibRecord,
        parsed: LyricsLrc.ParseResult,
        offsetMs: Long,
    ): LyricsResult = LyricsResult(
        status = LyricsResult.STATUS_OK,
        source = SOURCE_LRCLIB,
        sourceLabel = LABEL_LRCLIB,
        synced = parsed.synced,
        offsetMs = offsetMs,
        lines = parsed.lines,
        meta = LyricsMeta(
            matched = LyricsMatched(
                source = SOURCE_LRCLIB,
                id = record.id.toString(),
                track = record.track,
                artist = record.artist,
                duration = record.duration,
            ),
            available = LyricsAvailable(lrclib = true),
        ),
    )

    /** 在线命中的统一结果构造：优先同步歌词，其次纯文本；都解析不出时返回 null。 */
    private fun onlineResult(
        hit: OnlineHit,
        offsetMs: Long,
        available: LyricsAvailable,
    ): LyricsResult? {
        val syncText = hit.syncedLyrics
        val parsed = if (syncText != null) {
            LyricsLrc.parse(syncText).takeIf { it.lines.isNotEmpty() }
        } else {
            null
        } ?: hit.plainLyrics?.let { LyricsLrc.parse(it).takeIf { p -> p.lines.isNotEmpty() } }
            ?: return null
        return LyricsResult(
            status = LyricsResult.STATUS_OK,
            source = hit.source,
            sourceLabel = labelFor(hit.source),
            synced = parsed.synced,
            offsetMs = offsetMs,
            lines = parsed.lines,
            meta = LyricsMeta(
                matched = LyricsMatched(
                    source = hit.source,
                    id = hit.id,
                    track = hit.track,
                    artist = hit.artist,
                    duration = hit.duration,
                ),
                available = available,
            ),
        )
    }

    // ---------------------------------------------------------------- B 站字幕

    /** 字幕 JSON 的 `body[{from,to,content}]` → 歌词行；AI 字幕按碎片合并。 */
    private fun parseSubtitleBody(body: JsonObject, ai: Boolean): List<LyricsLine> {
        val elements = body["body"].asArrayOrNull() ?: return emptyList()
        val segments = ArrayList<SubtitleSegment>(elements.size)
        for (element in elements) {
            val item = element.asObjectOrNull() ?: continue
            val raw = item["content"].asStringOrNull()?.trim().orEmpty()
            if (raw.isEmpty() || PLACEHOLDER_LINE.matches(raw)) continue
            // AI 字幕里 ♪ ♫ ♬ ♩ 只是「整句唱词」的分段标记：显示前去掉，压缩多余空白。
            val text = if (ai) stripMusicMarks(raw) else raw
            if (text.isEmpty()) continue
            val standalone = ai && raw.any { it in MUSIC_MARKS }
            val fromMs = secondsToMillis(item["from"]) ?: continue
            val toMs = secondsToMillis(item["to"]) ?: fromMs
            segments += SubtitleSegment(fromMs, toMs, text, standalone)
        }
        if (!ai) {
            return segments.sortedBy { it.fromMs }.map { LyricsLine(it.fromMs, it.text) }
        }
        // AI 字幕是句子级碎片：间隔 ≤0.3s、合并后 ≤24 字、总跨度 ≤8s 时并成一行。
        // 带 ♪ 标记的段本身是完整唱词，独立成行，不与相邻碎片合并。
        val merged = ArrayList<LyricsLine>(segments.size)
        var current: SubtitleSegment? = null
        for (segment in segments) {
            val previous = current
            if (previous != null && !previous.standalone && !segment.standalone &&
                segment.fromMs - previous.toMs <= AI_MERGE_GAP_MS &&
                previous.text.length + segment.text.length <= AI_MERGE_MAX_CHARS &&
                maxOf(previous.toMs, segment.toMs) - previous.fromMs <= AI_MERGE_MAX_SPAN_MS
            ) {
                current = previous.copy(
                    toMs = maxOf(previous.toMs, segment.toMs),
                    text = previous.text + segment.text,
                )
            } else {
                if (previous != null) merged += LyricsLine(previous.fromMs, previous.text)
                current = segment
            }
        }
        current?.let { merged += LyricsLine(it.fromMs, it.text) }
        return merged.sortedBy { it.timeMs }
    }

    /** 去掉 AI 字幕的 ♪ 标记并把因此产生的多余空白压成一个空格。 */
    private fun stripMusicMarks(text: String): String {
        var result = text
        for (mark in MUSIC_MARKS) result = result.replace(mark.toString(), " ")
        return result.replace(WHITESPACE, " ").trim()
    }

    private fun secondsToMillis(element: JsonElement?): Long? {
        val value = (element as? JsonPrimitive)?.doubleOrNull ?: return null
        return (value * 1000).roundToLong()
    }

    /** B 站 page_info + 字幕轨的短缓存（换源面板紧跟解析时不再重复请求）。 */
    private suspend fun loadBiliTracks(bvid: String): Pair<List<SubtitleTrack>, Int> {
        biliTracksCache[bvid]?.takeIf { it.expiresAt > clock() }?.let {
            return it.tracks to it.pageDurationSec
        }
        return biliTracksMutex.withLock {
            biliTracksCache[bvid]?.takeIf { it.expiresAt > clock() }?.let {
                return@withLock it.tracks to it.pageDurationSec
            }
            val page = bili.pageInfo(bvid)
            val tracks = if (page.cid <= 0) emptyList() else bili.subtitleTracks(bvid, page.cid)
            biliTracksCache[bvid] = BiliTracksEntry(
                expiresAt = clock() + BILI_TRACKS_TTL_MS,
                tracks = tracks,
                pageDurationSec = page.duration,
            )
            if (biliTracksCache.size > BILI_CACHE_MAX) {
                biliTracksCache.keys.firstOrNull()?.let { biliTracksCache.remove(it) }
            }
            tracks to page.duration
        }
    }

    /** 一次解析里的 B 站探测状态：字幕轨只拉一次，失败只记原因不抛。 */
    private inner class Probe(private val bvid: String) {
        @Volatile var timeout = false
        @Volatile var error = false
        @Volatile var notLoggedIn = false
        @Volatile var biliKind = ""
        @Volatile var pageDurationSec = 0
        private val tracksMutex = Mutex()
        private var tracksLoaded = false
        private var tracks: List<SubtitleTrack> = emptyList()
        private val linesMutex = Mutex()
        private var aiLoaded = false
        private var aiLines: List<LyricsLine>? = null

        suspend fun subtitleTracks(): List<SubtitleTrack>? = loadTracks()

        private suspend fun loadTracks(): List<SubtitleTrack>? = tracksMutex.withLock {
            if (tracksLoaded) return@withLock tracks
            tracksLoaded = true
            if (!bili.loggedIn) {
                notLoggedIn = true
                return@withLock null
            }
            try {
                val (loaded, duration) = loadBiliTracks(bvid)
                tracks = loaded
                pageDurationSec = duration
            } catch (e: SocketTimeoutException) {
                timeout = true
                return@withLock null
            } catch (e: IOException) {
                error = true
                return@withLock null
            } catch (e: Exception) {
                error = true
                return@withLock null
            }
            tracks
        }

        suspend fun biliLines(ai: Boolean): List<LyricsLine>? {
            if (!ai) return downloadLines(ai = false)
            // AI 字幕只下载一次：自动校准预取与第 5 步兜底共用
            return linesMutex.withLock {
                if (!aiLoaded) {
                    aiLines = downloadLines(ai = true)
                    aiLoaded = true
                }
                aiLines
            }
        }

        private suspend fun downloadLines(ai: Boolean): List<LyricsLine>? {
            val list = loadTracks() ?: return null
            val track = if (ai) {
                list.firstOrNull { it.isAi && it.lan == "ai-zh" } ?: list.firstOrNull { it.isAi }
            } else {
                list.firstOrNull { !it.isAi }
            } ?: return null
            val lines = try {
                parseSubtitleBody(bili.subtitleBody(track.url), ai = ai)
            } catch (e: SocketTimeoutException) {
                timeout = true
                return null
            } catch (e: IOException) {
                error = true
                return null
            } catch (e: Exception) {
                error = true
                return null
            }
            if (lines.isEmpty()) return null
            // 「至少 4 行」只约束 AI 转写（碎片合并后仍太少说明没有歌词）；
            // 人工字幕是 UP 主逐句录入的，1 行也必须能用。
            if (ai && lines.size < MIN_AI_LINES) return null
            biliKind = if (ai) "ai" else "manual"
            return lines
        }
    }

    // ---------------------------------------------------------------- 本地文件 / 偏好 / 缓存

    /** 按当前偏好写 `offsetSource`；与 Python `_apply_offset_source` 语义一致。 */
    private fun applyOffsetSource(result: LyricsResult, prefs: LyricsPrefs): LyricsResult {
        val source = when {
            prefs.offsetMode == OFFSET_MODE_MANUAL -> OFFSET_MODE_MANUAL
            prefs.offsetMs != 0L -> OFFSET_MODE_AUTO
            else -> ""
        }
        return result.copy(offsetSource = source)
    }

    /**
     * 用本视频字幕行估计整首偏移；手动模式下只记录 `meta.autoOffsetMs`，不覆盖用户值。
     */
    private fun calibrate(
        bvid: String,
        result: LyricsResult,
        prefs: LyricsPrefs,
        record: LrclibRecord,
        subtitleLines: List<LyricsLine>?,
    ): Pair<LyricsResult, LyricsPrefs> = calibrate(
        bvid, result, prefs, record.syncedLyrics, record.plainLyrics, subtitleLines,
    )

    private fun calibrate(
        bvid: String,
        result: LyricsResult,
        prefs: LyricsPrefs,
        syncedLyrics: String?,
        plainLyrics: String?,
        subtitleLines: List<LyricsLine>?,
    ): Pair<LyricsResult, LyricsPrefs> {
        if (!result.synced || subtitleLines.isNullOrEmpty()) return result to prefs
        val refLines = LyricsLrc.parse(syncedLyrics ?: plainLyrics ?: "").lines
        if (refLines.isEmpty()) return result to prefs
        val estimate = LyricsOffset.estimate(
            refLines.map { it.timeMs / 1000.0 to it.text },
            subtitleLines.map { it.timeMs / 1000.0 to it.text },
        ) ?: return result to prefs
        val autoMs = clampOffset((estimate.offset * 1000).roundToLong())
        val meta = result.meta.copy(
            autoOffsetMs = autoMs,
            autoOffsetConfidence = estimate.confidence,
        )
        if (prefs.offsetMode == OFFSET_MODE_MANUAL) {
            return result.copy(meta = meta) to prefs
        }
        val updated = prefs.copy(offsetMs = autoMs, offsetMode = OFFSET_MODE_AUTO)
        writePrefs(bvid, updated)
        return result.copy(offsetMs = updated.offsetMs, meta = meta) to updated
    }

    private suspend fun readLocal(bvid: String): LyricsLrc.ParseResult? =
        withContext(Dispatchers.IO) {
            val file = localFile(bvid)
            if (!file.isFile || file.length() > LyricsLrc.MAX_BYTES) return@withContext null
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
            val parsed = runCatching { LyricsLrc.parseBytes(bytes) }.getOrNull()
                ?: return@withContext null
            parsed.takeIf { it.lines.isNotEmpty() }
        }

    private fun localFile(bvid: String): File = File(configDir, "$bvid.lrc")

    private fun prefsFile(bvid: String): File = File(configDir, "$bvid.json")

    private fun cacheFile(bvid: String): File = File(cacheDir, "$bvid.json")

    private fun readPrefs(bvid: String): LyricsPrefs {
        val file = prefsFile(bvid)
        if (!file.isFile) return LyricsPrefs(offsetMode = OFFSET_MODE_AUTO)
        return runCatching {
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
                        v = PREFS_VERSION,
                    )
                }
                else -> LyricsPrefs(offsetMode = OFFSET_MODE_AUTO)
            }
        }.getOrElse { LyricsPrefs(offsetMode = OFFSET_MODE_AUTO) }
    }

    private fun writePrefs(bvid: String, prefs: LyricsPrefs) {
        runCatching {
            writeFileAtomically(
                prefsFile(bvid),
                json.encodeToString(LyricsPrefs.serializer(), prefs),
            )
        }
    }

    private fun readCache(bvid: String): LyricsResult? {
        val file = cacheFile(bvid)
        if (!file.isFile) return null
        val envelope = runCatching {
            json.decodeFromString(LyricsCacheFile.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (envelope.v != CACHE_VERSION) return null
        val ttl = if (envelope.result.status == LyricsResult.STATUS_OK) {
            OK_CACHE_TTL_MS
        } else {
            NONE_CACHE_TTL_MS
        }
        val age = clock() - envelope.cachedAt
        if (age < 0 || age > ttl) return null
        return envelope.result.copy(meta = envelope.result.meta.copy(cached = true))
    }

    private suspend fun saveCache(bvid: String, result: LyricsResult): LyricsResult {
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
        val tmp = File(dir, "${file.name}.tmp")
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

    /**
     * 同一 bvid 的解析锁；数量超过 [MAX_LOCKS] 且锁当前空闲时清理，
     * 避免长时间使用后按 bvid 无界增长。
     */
    private fun lockFor(bvid: String): Mutex {
        if (locks.size > MAX_LOCKS) {
            locks.entries.removeAll { !it.value.isLocked }
        }
        return locks.computeIfAbsent(bvid) { Mutex() }
    }

    /** 设置关闭后对应来源直接跳过：缓存里来自该来源的结果也不再用。 */
    private fun isCacheUsable(result: LyricsResult, settings: EngineSettings): Boolean =
        when (result.source) {
            SOURCE_LRCLIB -> settings.lyricsOnline
            SOURCE_BILI -> settings.lyricsBili
            SOURCE_NETEASE -> settings.lyricsOnline && settings.lyricsNetease
            SOURCE_QQ -> settings.lyricsOnline && settings.lyricsQq
            else -> true
        }

    /** 来源是否由当前设置启用；LRCLIB 由在线总开关控制。 */
    private fun providerEnabled(source: String, settings: EngineSettings): Boolean = when (source) {
        SOURCE_NETEASE -> settings.lyricsOnline && settings.lyricsNetease
        SOURCE_QQ -> settings.lyricsOnline && settings.lyricsQq
        else -> false
    }

    private fun labelFor(source: String): String = when (source) {
        SOURCE_LRCLIB -> LABEL_LRCLIB
        SOURCE_NETEASE -> LABEL_NETEASE
        SOURCE_QQ -> LABEL_QQ
        SOURCE_BILI -> LABEL_BILI
        SOURCE_LOCAL -> LABEL_LOCAL
        SOURCE_DEMO -> LABEL_DEMO
        else -> ""
    }

    private fun clampOffset(offsetMs: Long): Long = offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)

    // ---------------------------------------------------------------- 内部数据类型

    private sealed interface Fetch {
        data class Ok(val element: JsonElement) : Fetch
        object Missing : Fetch
        class Failed : Fetch
    }

    private data class SubtitleSegment(
        val fromMs: Long,
        val toMs: Long,
        val text: String,
        /** AI 字幕里带 ♪ 等标记的段：本身是完整唱词，独立成行不参与合并。 */
        val standalone: Boolean = false,
    )

    private data class LrclibRecord(
        val id: Long,
        val track: String,
        val artist: String,
        val album: String,
        val duration: Int,
        val instrumental: Boolean,
        val syncedLyrics: String?,
        val plainLyrics: String?,
    ) {
        fun toCandidate(): LyricsCandidate = LyricsCandidate(
            source = SOURCE_LRCLIB,
            id = id.toString(),
            track = track,
            artist = artist,
            album = album,
            duration = duration,
            instrumental = instrumental,
            synced = syncedLyrics != null,
            hasLyrics = syncedLyrics != null || plainLyrics != null,
        )
    }

    /** 在线并行择优的归一化命中（LRCLIB 与各 provider 共用）。 */
    private data class OnlineHit(
        val source: String,
        val id: String,
        val track: String,
        val artist: String,
        val album: String,
        val duration: Int,
        val instrumental: Boolean,
        val syncedLyrics: String?,
        val plainLyrics: String?,
        val score: Double,
        val synced: Boolean,
    ) {
        fun toCandidate(): LyricsCandidate = LyricsCandidate(
            source = source,
            id = id,
            track = track,
            artist = artist,
            album = album,
            duration = duration,
            instrumental = instrumental,
            synced = synced,
            hasLyrics = syncedLyrics != null || plainLyrics != null,
        )

        fun toTrack(): ProviderTrack = ProviderTrack(
            source = source,
            id = id,
            track = track,
            artist = artist,
            album = album,
            duration = duration,
            instrumental = instrumental,
            syncedLyrics = syncedLyrics,
            plainLyrics = plainLyrics,
        )
    }

    /** 抓取缓存文件：带结构版本与写入时间。 */
    @Serializable
    private data class LyricsCacheFile(
        val v: Int = CACHE_VERSION,
        val cachedAt: Long = 0L,
        val result: LyricsResult,
    )

    private data class SearchCacheEntry(
        val expiresAt: Long,
        val records: List<LrclibRecord>,
    )

    private data class ProviderCacheEntry(
        val expiresAt: Long,
        val records: List<ProviderTrack>,
    )

    private data class BiliTracksEntry(
        val expiresAt: Long,
        val tracks: List<SubtitleTrack>,
        val pageDurationSec: Int,
    )

    private data class ProbeSnapshot(
        val expiresAt: Long,
        val online: Boolean,
        val biliEnabled: Boolean,
        val loggedIn: Boolean,
        val durationSec: Int,
        val biliKind: String,
        val onlineMatched: Map<String, LyricsMatched?> = emptyMap(),
    )

    companion object {
        /** LRCLIB 根地址。 */
        const val LRCLIB_BASE = "https://lrclib.net"

        /** 偏移上下限（毫秒）。 */
        const val MAX_OFFSET_MS = 30_000L

        /** 演示模式 bvid 前缀（DEMO0001 / DEMO0002 / DEMO0003）。 */
        const val DEMO_PREFIX = "DEMO"

        /** 演示曲目：不联网、不搜索在线歌词。 */
        fun isDemoBvid(bvid: String): Boolean = bvid.startsWith(DEMO_PREFIX)

        const val SOURCE_LOCAL = "local"
        const val SOURCE_BILI = "bili"
        const val SOURCE_LRCLIB = "lrclib"
        const val SOURCE_DEMO = "demo"
        const val SOURCE_NETEASE = "netease"
        const val SOURCE_QQ = "qq"

        /** 允许锁定的来源；local / demo 只锁来源，lrclib 需要候选 id。 */
        val PIN_SOURCES: Set<String> =
            setOf(
                SOURCE_LOCAL, SOURCE_BILI, SOURCE_LRCLIB,
                SOURCE_NETEASE, SOURCE_QQ, SOURCE_DEMO,
            )

        const val LABEL_LOCAL = "本地歌词"
        const val LABEL_BILI = "B 站字幕"
        const val LABEL_BILI_MANUAL = "B 站字幕（人工）"
        const val LABEL_BILI_AI = "B 站字幕（AI 转写）"
        const val LABEL_LRCLIB = "LRCLIB"
        const val LABEL_DEMO = "演示歌词"
        const val LABEL_NETEASE = "网易云音乐"
        const val LABEL_QQ = "QQ 音乐"

        /** LRCLIB User-Agent，按 `docs/LYRICS.md` 固定格式。 */
        fun userAgent(): String =
            "BiliMuse/${BuildConfig.VERSION_NAME} (https://github.com/Jackiechen259/bilimuse)"

        /** LRCLIB 专用客户端：6 秒超时、不自动重试；与本机 B 站客户端完全隔离。 */
        fun defaultLrclibClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        /** 合法 bvid：只允许字母数字，避免任何路径拼接风险。 */
        private val VALID_BVID = Regex("^[A-Za-z0-9]{1,24}$")
    }
}

// ---------------------------------------------------------------- 文件级常量

private const val CACHE_VERSION = 3
private const val PREFS_VERSION = 2
private const val OK_CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000
private const val NONE_CACHE_TTL_MS = 6L * 60 * 60 * 1000
private const val MIN_AI_LINES = 4
private const val MAX_LOCKS = 256
private const val AI_MERGE_GAP_MS = 300L
private const val AI_MERGE_MAX_CHARS = 24
private const val AI_MERGE_MAX_SPAN_MS = 8_000L

/** LRCLIB 查询与缓存参数（与 Python 一致）。 */
private const val LRCLIB_CONCURRENCY = 4
private const val SEARCH_TTL_MS = 3_600_000L
private const val SEARCH_MISS_TTL_MS = 600_000L
private const val SEARCH_CACHE_MAX = 128
private const val BILI_TRACKS_TTL_MS = 60_000L
private const val PROBE_SNAPSHOT_TTL_MS = 300_000L
private const val BILI_CACHE_MAX = 128
private const val SNAPSHOT_CACHE_MAX = 256
private const val MAX_REMOTE_BYTES = 4 * 1024 * 1024

/** 在线并行择优的预算与上限。 */
private const val ONLINE_SEARCH_BUDGET_MS = 7_000L
private const val SEARCH_PANEL_BUDGET_MS = 6_000L
private const val LYRIC_FETCH_BUDGET_MS = 3_000L
private const val LYRIC_FETCH_TOP = 5
private const val SEARCH_RESULTS_PER_SOURCE = 5
private const val SEARCH_RESULTS_TOTAL = 15
private const val PROVIDER_CACHE_MAX = 128

/** 偏移来源：系统自动校准 / 用户手动。 */
private const val OFFSET_MODE_AUTO = "auto"
private const val OFFSET_MODE_MANUAL = "manual"

/** AI 字幕里标记「整句唱词」边界的音符；显示前去掉。 */
private val MUSIC_MARKS = charArrayOf('♪', '♫', '♬', '♩')

/** 空白压缩（AI 字幕去标记后可能留下多余空格）。 */
private val WHITESPACE = Regex("""\s+""")

/** 占位内容：`♪ 音乐 ♪` 之类，没有实际歌词。 */
private val PLACEHOLDER_LINE = Regex("""^[♪♫\s]*音乐?[♪♫\s]*$""")

/** 演示歌词：三端同一份文案，不落盘、不联网。 */
private val DEMO_LINES = listOf(
    LyricsLine(2_000L, "这是 45 秒的合成器演示音轨"),
    LyricsLine(7_000L, "由本地 BTR 引擎分块并发加载"),
    LyricsLine(12_000L, "右下角可以看到节点与实时速度"),
    LyricsLine(17_000L, "关闭多线程，缓冲会明显变慢"),
    LyricsLine(22_000L, "歌词来自本机演示数据"),
    LyricsLine(27_000L, "不访问网络，也不属于任何歌曲"),
    LyricsLine(32_000L, "打开设置可以切换三套界面风格"),
    LyricsLine(37_000L, "按 L 可以随时收起歌词"),
)
