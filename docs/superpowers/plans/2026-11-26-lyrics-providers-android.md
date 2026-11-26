# 新增网易云 / QQ 歌词源（安卓）实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让安卓端的歌词来源与 Python 服务端保持一致：新增网易云音乐和 QQ 音乐，在线来源并行搜索、统一打分择优，搜索 / 换源 / pin / 设置全部支持字符串 id 与新来源。

**Architecture:** 新增 `data/LyricsProviders.kt` 封装两家的搜索与歌词下载；`LyricsRepository` 负责并行编排、跨来源排序、前 5 条歌词拉取与结果构造；`LyricsModels.kt` 把候选 / 匹配 / pin 的 id 改成字符串并兼容旧偏好；Compose 层只加来源徽标与两个设置开关。

**Tech Stack:** Kotlin、Jetpack Compose、OkHttp 4.12、kotlinx.serialization 1.7.3、JUnit4、MockWebServer、minSdk 26（可用 `java.util.Base64`）。

## Global Constraints

- 不新增依赖；只使用现有 OkHttp 与 kotlinx.serialization。
- 来源常量：`local`、`bili`、`lrclib`、`netease`、`qq`、`demo`。
- 候选、`LyricsMatched`、`LyricsPrefs.pinId` 的 id 一律字符串；QQ 用 `mid`。
- 设置键：`lyrics_netease`、`lyrics_qq`，默认 `true`；`lyrics_online` 仍是在线总开关。
- 在线搜索预算 7 秒；歌词拉取预算 3 秒；每来源最多 3 个关键词；前 5 条候选拉取歌词。
- 单请求 6 秒超时、不重试、响应体上限 4 MB；失败只让该来源本轮不可用。
- 隐私：provider 客户端与 B 站客户端完全隔离；不带 B 站 Cookie；网易云固定 `Cookie: os=pc`。
- 歌词永远不能影响播放；所有异常只降级为空状态。

---

### Task 1: 数据模型、设置与旧偏好迁移

**Files:**
- Create: `android/app/src/main/kotlin/com/bilimuse/app/data/FlexibleStringSerializer.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/LyricsModels.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/Models.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/SettingsStore.kt`
- Test: `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsModelsTest.kt`

**Interfaces:**
- Produces:
  - `FlexibleStringSerializer`（接受 JSON 数字或字符串，输出字符串）
  - `LyricsCandidate.source: String`、`LyricsCandidate.id: String`
  - `LyricsMatched.source: String`、`LyricsMatched.id: String`
  - `LyricsAvailable.netease: Boolean`、`LyricsAvailable.qq: Boolean`
  - `LyricsPrefs.pinId: String?`、`pinTrack`、`pinArtist`、`pinDuration`、`v = 2`
  - `EngineSettings.lyricsNetease`、`EngineSettings.lyricsQq`
  - `SettingsStore.setLyricsNetease` / `setLyricsQq`

- [ ] **Step 1: 写模型与迁移的失败测试**

创建 `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsModelsTest.kt`：

```kotlin
package com.bilimuse.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsModelsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun prefsReadLegacyNumericPinIdAsString() {
        val raw = """
            {"offsetMs":500,"offsetMode":"manual","pinSource":"lrclib","pinId":42,"v":1}
        """.trimIndent()
        val prefs = json.decodeFromString(LyricsPrefs.serializer(), raw)
        assertEquals("42", prefs.pinId)
    }

    @Test
    fun prefsNullPinIdStaysNull() {
        val prefs = json.decodeFromString(
            LyricsPrefs.serializer(),
            """{"pinSource":null,"pinId":null,"v":2}""",
        )
        assertNull(prefs.pinId)
    }

    @Test
    fun candidateIdIsString() {
        val candidate = LyricsCandidate(
            source = "qq",
            id = "001HGu5r2X2t6f",
            track = "夜航星",
        )
        assertEquals("qq", candidate.source)
        assertEquals("001HGu5r2X2t6f", candidate.id)
    }
}
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsModelsTest"`
Expected: 编译失败（`LyricsPrefs` 没有 `pinId: String`；`LyricsCandidate` 没有 `source`）

- [ ] **Step 3: 新增宽松字符串序列化器**

创建 `FlexibleStringSerializer.kt`：

```kotlin
package com.bilimuse.app.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** 旧偏好里的数字 id 与新车候选的字符串 id 都能读；写出统一字符串。 */
object FlexibleStringSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleString", PrimitiveKind.STRING).nullable

    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String? {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeString()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> null
            is JsonPrimitive -> element.content
            else -> null
        }
    }
}
```

- [ ] **Step 4: 扩展 `LyricsModels.kt`**

把 `LyricsMatched` 改为：

```kotlin
@Serializable
data class LyricsMatched(
    val source: String = "",
    val id: String = "",
    val track: String = "",
    val artist: String = "",
    val duration: Int = 0,
)
```

把 `LyricsAvailable` 改为：

```kotlin
@Serializable
data class LyricsAvailable(
    val local: Boolean = false,
    /** B 站字幕类型：空串表示不可用，`manual` 人工，`ai` AI 转写。 */
    val bili: String = "",
    val lrclib: Boolean = false,
    val netease: Boolean = false,
    val qq: Boolean = false,
)
```

把 `LyricsCandidate` 改为：

```kotlin
@Serializable
data class LyricsCandidate(
    val source: String = "",
    val id: String = "",
    val track: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: Int = 0,
    val instrumental: Boolean = false,
    val synced: Boolean = false,
    /** 是否至少有 synced/plain 歌词；默认 true 兼容旧调用方。 */
    val hasLyrics: Boolean = true,
)
```

把 `LyricsPrefs` 改为：

```kotlin
@Serializable
data class LyricsPrefs(
    val offsetMs: Long = 0L,
    /** `auto` 系统可覆盖；`manual` 用户手动值。空串表示旧文件，读取时迁移。 */
    val offsetMode: String = "",
    /** `local` / `bili` / `lrclib` / `netease` / `qq` / `demo`，null 表示未锁定。 */
    val pinSource: String? = null,
    @Serializable(with = FlexibleStringSerializer::class)
    val pinId: String? = null,
    /** pin 候选的展示信息；旧偏好没有时为空。 */
    val pinTrack: String = "",
    val pinArtist: String = "",
    val pinDuration: Int = 0,
    /** 偏好文件结构版本；v1 的数字 pinId 会迁移成字符串。 */
    val v: Int = 2,
)
```

- [ ] **Step 5: 扩展 `EngineSettings` 与 `SettingsStore`**

在 `EngineSettings` 的 `lyricsBili` 后加入：

```kotlin
    /** 允许查询网易云音乐（在线总开关仍由 lyricsOnline 控制）。 */
    val lyricsNetease: Boolean = true,
    /** 允许查询 QQ 音乐。 */
    val lyricsQq: Boolean = true,
```

在 `SettingsStore` 的 `update` 中追加：

```kotlin
            .putBoolean(KEY_LYRICS_NETEASE, next.lyricsNetease)
            .putBoolean(KEY_LYRICS_QQ, next.lyricsQq)
```

加 setter：

```kotlin
    /** 允许查询网易云音乐。 */
    fun setLyricsNetease(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsNetease = enabled) }

    /** 允许查询 QQ 音乐。 */
    fun setLyricsQq(enabled: Boolean): EngineSettings =
        update { it.copy(lyricsQq = enabled) }
```

在 `restore()` 的 `lyricsBili` 后加入：

```kotlin
        lyricsNetease = prefs.getBoolean(KEY_LYRICS_NETEASE, true),
        lyricsQq = prefs.getBoolean(KEY_LYRICS_QQ, true),
```

在 `companion object` 中加入：

```kotlin
        const val KEY_LYRICS_NETEASE = "lyrics_netease"
        const val KEY_LYRICS_QQ = "lyrics_qq"
```

- [ ] **Step 6: 运行测试**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsModelsTest"`
Expected: PASS

- [ ] **Step 7: 提交**

```bash
git add android/app/src/main/kotlin/com/bilimuse/app/data/FlexibleStringSerializer.kt \
  android/app/src/main/kotlin/com/bilimuse/app/data/LyricsModels.kt \
  android/app/src/main/kotlin/com/bilimuse/app/data/Models.kt \
  android/app/src/main/kotlin/com/bilimuse/app/data/SettingsStore.kt \
  android/app/src/test/kotlin/com/bilimuse/app/data/LyricsModelsTest.kt
git commit -m "feat(android): 歌词模型支持字符串 id 与额外来源设置"
```

---

### Task 2: 网易云 / QQ 客户端

**Files:**
- Create: `android/app/src/main/kotlin/com/bilimuse/app/data/LyricsProviders.kt`
- Test: `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsProvidersTest.kt`

**Interfaces:**
- Produces:
  - `data class ProviderTrack(source: String, id: String, track: String, artist: String = "", album: String = "", duration: Int = 0, instrumental: Boolean = false, syncedLyrics: String? = null, plainLyrics: String? = null)`
  - `interface LyricsProvider { val source: String; suspend fun search(keyword: String): List<ProviderTrack>; suspend fun lyric(track: ProviderTrack): String? }`
  - `class NeteaseProvider(client, baseUrl = NETEASE_BASE, userAgent = defaultUserAgent())`
  - `class QQMusicProvider(client, baseUrl = QQ_BASE, userAgent = defaultUserAgent())`
  - `object LyricsProviderIds { fun valid(source: String, id: String): Boolean }`
  - `fun providerKeywords(candidates: List<LyricsMatch.Query>, cleanedTitle: String, limit: Int = 3): List<String>`

- [ ] **Step 1: 写失败测试**

创建 `LyricsProvidersTest.kt`：

```kotlin
package com.bilimuse.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class LyricsProvidersTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client() = OkHttpClient.Builder().build()
    private fun base() = server.url("/").toString().trimEnd('/')

    private fun respond(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handler(request)
        }
    }

    @Test
    fun neteaseSearchNormalizesSong() = runBlocking {
        respond {
            MockResponse().setBody(
                """
                {"result":{"songs":[{"id":1910486894,"name":"夜航星 (Night Voyager)",
                "artists":[{"name":"不才"},{"name":"三体"}],"album":{"name":"夜航星"},
                "duration":302027}]}}
                """.trimIndent(),
            ).setHeader("Content-Type", "application/json")
        }
        val tracks = NeteaseProvider(client(), base()).search("夜航星 不才")
        assertEquals(1, tracks.size)
        assertEquals("1910486894", tracks[0].id)
        assertEquals("不才/三体", tracks[0].artist)
        assertEquals(302, tracks[0].duration)
        val request = server.takeRequest()
        assertEquals("/api/search/get", request.requestUrl!!.encodedPath)
        assertEquals("os=pc", request.getHeader("Cookie"))
        assertEquals("https://music.163.com/", request.getHeader("Referer"))
    }

    @Test
    fun neteaseEncryptedResponseIsMiss() = runBlocking {
        respond { MockResponse().setBody("""{"result":"<hex>"}""") }
        assertTrue(NeteaseProvider(client(), base()).search("夜航星").isEmpty())
    }

    @Test
    fun neteaseLyricReturnsLrc() = runBlocking {
        respond {
            MockResponse().setBody("""{"lrc":{"lyric":"[00:01.00]夜航星"}}""")
        }
        val text = NeteaseProvider(client(), base()).lyric(
            ProviderTrack(source = "netease", id = "1", track = "夜航星"),
        )
        assertEquals("[00:01.00]夜航星", text)
    }

    @Test
    fun qqSearchNormalizesMid() = runBlocking {
        respond {
            MockResponse().setBody(
                """
                {"req":{"code":0,"data":{"body":{"song":{"list":[
                {"mid":"001HGu5r2X2t6f","title":"夜航星","singer":[{"name":"不才"}],
                 "album":{"name":"夜航星"},"interval":303}]}}}}}
                """.trimIndent(),
            ).setHeader("Content-Type", "application/json")
        }
        val tracks = QQMusicProvider(client(), base()).search("夜航星 不才")
        assertEquals("001HGu5r2X2t6f", tracks[0].id)
        assertEquals(303, tracks[0].duration)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("DoSearchForQQMusicDesktop"))
    }

    @Test
    fun qqLyricDecodesBase64() = runBlocking {
        val lrc = "[00:01.00]夜航星\n[00:02.00]第二行"
        val encoded = Base64.getEncoder().encodeToString(lrc.toByteArray(Charsets.UTF_8))
        respond {
            MockResponse().setBody("""{"req":{"code":0,"data":{"lyric":"$encoded"}}}""")
        }
        val text = QQMusicProvider(client(), base()).lyric(
            ProviderTrack(source = "qq", id = "001HGu5r2X2t6f", track = "夜航星"),
        )
        assertEquals(lrc, text)
    }

    @Test
    fun qqEmptyLyricIsNull() = runBlocking {
        respond { MockResponse().setBody("""{"req":{"code":0,"data":{"lyric":""}}}""") }
        assertNull(
            QQMusicProvider(client(), base()).lyric(
                ProviderTrack(source = "qq", id = "001HGu5r2X2t6f", track = "夜航星"),
            ),
        )
    }

    @Test
    fun providerIdsAreValidated() {
        assertTrue(LyricsProviderIds.valid("lrclib", "42"))
        assertTrue(LyricsProviderIds.valid("netease", "1910486894"))
        assertTrue(LyricsProviderIds.valid("qq", "001HGu5r2X2t6f"))
        assertTrue(!LyricsProviderIds.valid("qq", "../../etc"))
        assertTrue(!LyricsProviderIds.valid("netease", "abc"))
    }
}
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsProvidersTest"`
Expected: 编译失败（`NeteaseProvider` / `QQMusicProvider` 不存在）

- [ ] **Step 3: 实现 `LyricsProviders.kt`**

```kotlin
package com.bilimuse.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** 一家来源的归一化曲目。 */
data class ProviderTrack(
    val source: String,
    val id: String,
    val track: String,
    val artist: String = "",
    val album: String = "",
    val duration: Int = 0,
    val instrumental: Boolean = false,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null,
)

interface LyricsProvider {
    val source: String
    suspend fun search(keyword: String): List<ProviderTrack>
    suspend fun lyric(track: ProviderTrack): String?
}

object LyricsProviderIds {
    private val NUMERIC = Regex("""^\d{1,20}$""")
    private val QQ_MID = Regex("""^[A-Za-z0-9]{5,32}$""")

    fun valid(source: String, id: String): Boolean = when (source) {
        "lrclib", "netease" -> NUMERIC.matches(id)
        "qq" -> QQ_MID.matches(id)
        else -> true
    }
}

fun defaultProviderUserAgent(): String =
    "BiliMuse/${com.bilimuse.app.BuildConfig.VERSION_NAME} (https://github.com/Jackiechen259/bilimuse)"

fun defaultProviderClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(6, TimeUnit.SECONDS)
    .readTimeout(6, TimeUnit.SECONDS)
    .writeTimeout(6, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

private const val MAX_PROVIDER_BYTES = 4L * 1024 * 1024
private const val NETEASE_BASE = "https://music.163.com"
private const val QQ_BASE = "https://u.y.qq.com"
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

private val providerJson = Json { ignoreUnknownKeys = true }

private fun JsonElement.stringOrEmpty(): String =
    (this as? JsonPrimitive)?.content.orEmpty()

private fun JsonElement.objectOrNull(): JsonObject? = this as? JsonObject

private class ProviderHttp(
    private val client: OkHttpClient,
    private val userAgent: String,
) {
    suspend fun get(url: String, headers: Map<String, String>): JsonElement =
        execute(Request.Builder().url(url).headers(userAgentHeaders(headers)).get().build())

    suspend fun postJson(url: String, body: String, headers: Map<String, String>): JsonElement =
        execute(
            Request.Builder()
                .url(url)
                .headers(userAgentHeaders(headers))
                .post(body.toRequestBody(JSON_MEDIA))
                .build(),
        )

    private fun userAgentHeaders(extra: Map<String, String>): okhttp3.Headers =
        okhttp3.Headers.Builder()
            .add("User-Agent", userAgent)
            .add("Accept", "application/json")
            .apply { extra.forEach { (key, value) -> add(key, value) } }
            .build()

    private suspend fun execute(request: Request): JsonElement = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("empty body")
            if (body.contentLength() > MAX_PROVIDER_BYTES) throw IOException("too large")
            val text = body.source().apply {
                request(MAX_PROVIDER_BYTES + 1)
            }.readUtf8()
            providerJson.parseToJsonElement(text)
        }
    }
}

class NeteaseProvider(
    client: OkHttpClient = defaultProviderClient(),
    private val baseUrl: String = NETEASE_BASE,
    userAgent: String = defaultProviderUserAgent(),
) : LyricsProvider {
    override val source: String = "netease"
    private val http = ProviderHttp(client, userAgent)

    override suspend fun search(keyword: String): List<ProviderTrack> {
        val url = "$baseUrl/api/search/get".toHttpUrl().newBuilder()
            .addQueryParameter("s", keyword)
            .addQueryParameter("type", "1")
            .addQueryParameter("limit", "10")
            .addQueryParameter("offset", "0")
            .build()
        val root = http.get(
            url.toString(),
            mapOf("Referer" to "https://music.163.com/", "Cookie" to "os=pc"),
        ).objectOrNull() ?: return emptyList()
        val result = root["result"].objectOrNull() ?: return emptyList()
        val songs = result["songs"] as? JsonArray ?: return emptyList()
        return songs.mapNotNull { element ->
            val song = element.objectOrNull() ?: return@mapNotNull null
            val id = song["id"]?.let { (it as? JsonPrimitive)?.longOrNull }?.toString()
                ?: return@mapNotNull null
            val name = song["name"].stringOrEmpty().trim()
            if (name.isEmpty() || !LyricsProviderIds.valid(source, id)) return@mapNotNull null
            val artists = (song["artists"] as? JsonArray).orEmpty()
                .mapNotNull {
                    it.objectOrNull()?.get("name")?.stringOrEmpty()?.takeIf { name -> name.isNotBlank() }
                }
                .joinToString("/")
            val album = song["album"].objectOrNull()?.get("name")?.stringOrEmpty().orEmpty()
            val durationMs = (song["duration"] as? JsonPrimitive)?.longOrNull ?: 0L
            ProviderTrack(
                source = source,
                id = id,
                track = name,
                artist = artists,
                album = album,
                duration = (durationMs / 1000L).toInt(),
            )
        }
    }

    override suspend fun lyric(track: ProviderTrack): String? {
        if (!LyricsProviderIds.valid(source, track.id)) throw IOException("invalid id")
        val url = "$baseUrl/api/song/lyric".toHttpUrl().newBuilder()
            .addQueryParameter("id", track.id)
            .addQueryParameter("lv", "-1")
            .addQueryParameter("kv", "-1")
            .addQueryParameter("tv", "-1")
            .build()
        val root = http.get(
            url.toString(),
            mapOf("Referer" to "https://music.163.com/", "Cookie" to "os=pc"),
        ).objectOrNull() ?: return null
        if ((root["nolyric"] as? JsonPrimitive)?.booleanOrNull == true) return null
        if ((root["uncollected"] as? JsonPrimitive)?.booleanOrNull == true) return null
        val text = root["lrc"].objectOrNull()?.get("lyric")?.stringOrEmpty().orEmpty().trim()
        return text.ifBlank { null }
    }
}

class QQMusicProvider(
    client: OkHttpClient = defaultProviderClient(),
    private val baseUrl: String = QQ_BASE,
    userAgent: String = defaultProviderUserAgent(),
) : LyricsProvider {
    override val source: String = "qq"
    private val http = ProviderHttp(client, userAgent)

    private fun payload(method: String, module: String, param: String): String =
        """{"comm":{"ct":"19","cv":"1859","uin":"0"},"req":{"method":"$method","module":"$module","param":$param}}"""

    override suspend fun search(keyword: String): List<ProviderTrack> {
        val escaped = JsonPrimitive(keyword).toString()
        val body = payload(
            "DoSearchForQQMusicDesktop",
            "music.search.SearchCgiService",
            """{"grp":1,"num_per_page":10,"page_num":1,"query":$escaped,"search_type":0}""",
        )
        val root = http.postJson(
            "$baseUrl/cgi-bin/musicu.fcg",
            body,
            mapOf("Referer" to "https://y.qq.com/"),
        ).objectOrNull() ?: return emptyList()
        val songs = root["req"].objectOrNull()
            ?.get("data")?.objectOrNull()
            ?.get("body")?.objectOrNull()
            ?.get("song")?.objectOrNull()
            ?.get("list") as? JsonArray ?: return emptyList()
        return songs.mapNotNull { element ->
            val song = element.objectOrNull() ?: return@mapNotNull null
            val mid = song["mid"].stringOrEmpty()
            val title = song["title"].stringOrEmpty().trim()
            if (title.isEmpty() || !LyricsProviderIds.valid(source, mid)) return@mapNotNull null
            val artists = (song["singer"] as? JsonArray).orEmpty()
                .mapNotNull {
                    it.objectOrNull()?.get("name")?.stringOrEmpty()?.takeIf { name -> name.isNotBlank() }
                }
                .joinToString("/")
            val album = song["album"].objectOrNull()?.get("name")?.stringOrEmpty().orEmpty()
            val interval = (song["interval"] as? JsonPrimitive)?.intOrNull ?: 0
            ProviderTrack(
                source = source,
                id = mid,
                track = title,
                artist = artists,
                album = album,
                duration = interval.coerceAtLeast(0),
            )
        }
    }

    override suspend fun lyric(track: ProviderTrack): String? {
        if (!LyricsProviderIds.valid(source, track.id)) throw IOException("invalid id")
        val mid = JsonPrimitive(track.id).toString()
        val body = payload(
            "GetPlayLyricInfo",
            "music.musichallSong.PlayLyricInfo",
            """{"songMid":$mid,"format":1}""",
        )
        val root = http.postJson(
            "$baseUrl/cgi-bin/musicu.fcg",
            body,
            mapOf("Referer" to "https://y.qq.com/"),
        ).objectOrNull() ?: return null
        val encoded = root["req"].objectOrNull()
            ?.get("data")?.objectOrNull()
            ?.get("lyric")?.stringOrEmpty().orEmpty()
        if (encoded.isBlank()) return null
        val raw = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw IOException("lyric decode failed", e)
        }
        return raw.toString(Charsets.UTF_8).trim().ifBlank { null }
    }
}

/** 与 Python `search_keywords` 一致：候选 1 的「歌名 歌手」、歌名、清洗后完整标题。 */
fun providerKeywords(
    candidates: List<LyricsMatch.Query>,
    cleanedTitle: String,
    limit: Int = 3,
): List<String> {
    val result = LinkedHashSet<String>()
    val first = candidates.firstOrNull()
    if (first != null) {
        result += listOf(first.track, first.artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        result += first.track
    }
    if (cleanedTitle.isNotBlank()) result += cleanedTitle
    return result.map { it.trim() }.filter { it.isNotEmpty() }.take(limit)
}
```

注意：`encodeToString` 的调用需要 `import kotlinx.serialization.encodeToString`；若不使用扩展，可写 `providerJson.encodeToString(String.serializer(), keyword)` 并 `import kotlinx.serialization.builtins.serializer`。

- [ ] **Step 4: 运行测试**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsProvidersTest"`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/kotlin/com/bilimuse/app/data/LyricsProviders.kt \
  android/app/src/test/kotlin/com/bilimuse/app/data/LyricsProvidersTest.kt
git commit -m "feat(android): 新增网易云与 QQ 歌词客户端"
```

---

### Task 3: 仓库并行搜索与跨来源择优

**Files:**
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/LyricsRepository.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/LyricsMatch.kt`
- Test: `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsRepositoryTest.kt`

**Interfaces:**
- Consumes: Task 1 模型、Task 2 providers
- Produces:
  - `LyricsRepository(..., providers: List<LyricsProvider> = emptyList())`（空列表时使用默认两家）
  - `LyricsMatch.rank(..., requireLyrics: Boolean = true)`
  - `private data class OnlineHit(...)`
  - `private suspend fun findOnline(probe, title, upper, durationSec, settings, refresh): List<OnlineHit>`

- [ ] **Step 1: 写跨来源择优的失败测试**

在 `LyricsRepositoryTest.kt` 追加：

```kotlin
@Test
fun onlineMergePrefersHigherScoreAcrossProviders() {
    settings = EngineSettings(lyricsBili = false)
    respond { request ->
        val path = request.requestUrl!!.encodedPath
        when {
            path == "/api/search" -> json(JsonArray(emptyList()))
            path == "/api/search/get" -> MockResponse().setBody(
                """
                {"result":{"songs":[{"id":1910486894,"name":"夜航星","artists":[{"name":"不才"}],
                "album":{"name":"夜航星"},"duration":304000}]}}
                """.trimIndent(),
            )
            path == "/api/song/lyric" -> MockResponse().setBody(
                """{"lrc":{"lyric":"[00:12.00]执念的鱼\n[00:15.00]我"}}""",
            )
            else -> MockResponse().setResponseCode(404)
        }
    }
    val repo = repository(providers = testProviders())
    val result = runBlocking { repo.resolve(bvid, "夜航星 - 不才", "不才", 304) }
    assertEquals("ok", result.status)
    assertEquals("netease", result.source)
    assertEquals("网易云音乐", result.sourceLabel)
    assertEquals("1910486894", result.meta.matched?.id)
    assertTrue(result.meta.available.netease)
}
```

`repository()` 辅助函数改为支持注入 providers（默认空列表，避免旧用例访问真实网络）：

```kotlin
private fun repository(
    lrclibClient: OkHttpClient = LyricsRepository.defaultLrclibClient(),
    providers: List<LyricsProvider> = emptyList(),
): LyricsRepository = LyricsRepository(
    configDir = configDir,
    cacheDir = cacheDir,
    bili = fakeBili,
    settingsProvider = { settings },
    lrclibBaseUrl = server.url("/").toString().trimEnd('/'),
    lrclibClient = lrclibClient,
    providers = providers,
    clock = { now },
)

private fun testProviders(): List<LyricsProvider> {
    val base = server.url("/").toString().trimEnd('/')
    return listOf(
        NeteaseProvider(LyricsRepository.defaultLrclibClient(), base),
        QQMusicProvider(LyricsRepository.defaultLrclibClient(), base),
    )
}
```

新用例使用 `repository(providers = testProviders())`；旧的 LRCLIB / 缓存 / 字幕用例保持
`repository()`，不触碰新来源。

- [ ] **Step 2: 运行测试，确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsRepositoryTest.onlineMergePrefersHigherScoreAcrossProviders"`
Expected: 编译失败（构造器没有 `providers`）

- [ ] **Step 3: 扩展 `LyricsMatch.rank`**

把 `rank` 签名改为：

```kotlin
    fun rank(
        candidates: List<LyricsCandidate>,
        queries: List<Query>,
        upper: String,
        videoDurationSec: Int,
        requireLyrics: Boolean = true,
    ): List<Pair<LyricsCandidate, MatchScore>> {
```

把 `if (!candidate.hasLyrics) continue` 改为：

```kotlin
            if (requireLyrics && !candidate.hasLyrics) continue
```

排序的 `thenBy { it.first.id }` 现在比较字符串，保持原样即可。

把 `findLrclib` 里的映射改为字符串键：

```kotlin
        val byId = records.associateBy { it.id.toString() }
        return ranked.mapNotNull { (candidate, score) ->
            byId[candidate.id]?.let { it to score }
        }
```

- [ ] **Step 4: 仓库构造器与常量**

在 `LyricsRepository` 构造器中加入参数（放在 `lrclibClient` 之后）：

```kotlin
    private val providers: List<LyricsProvider> = listOf(
        NeteaseProvider(),
        QQMusicProvider(),
    ),
```

在 `companion object` 中加入：

```kotlin
        const val SOURCE_NETEASE = "netease"
        const val SOURCE_QQ = "qq"
        const val LABEL_NETEASE = "网易云音乐"
        const val LABEL_QQ = "QQ 音乐"
```

把 `PIN_SOURCES` 改为：

```kotlin
        val PIN_SOURCES: Set<String> =
            setOf(
                SOURCE_LOCAL, SOURCE_BILI, SOURCE_LRCLIB,
                SOURCE_NETEASE, SOURCE_QQ, SOURCE_DEMO,
            )
```

在文件级常量区加入：

```kotlin
private const val ONLINE_SEARCH_BUDGET_MS = 7_000L
private const val SEARCH_PANEL_BUDGET_MS = 6_000L
private const val LYRIC_FETCH_BUDGET_MS = 3_000L
private const val LYRIC_FETCH_TOP = 5
private const val SEARCH_RESULTS_PER_SOURCE = 5
private const val SEARCH_RESULTS_TOTAL = 15
private const val PROVIDER_CACHE_MAX = 128
```

- [ ] **Step 5: 新增 `OnlineHit` 与来源可用性**

在 `LrclibRecord` 旁加入：

```kotlin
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
```

把 `LrclibRecord.toCandidate()` 改为：

```kotlin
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
```

把所有现有的 `LyricsMatched(id = record.id, ...)` 改为：

```kotlin
            LyricsMatched(
                source = SOURCE_LRCLIB,
                id = record.id.toString(),
                track = record.track,
                artist = record.artist,
                duration = record.duration,
            )
```

涉及 `lrclibResult` 与 `sources()` 里的 LRCLIB matched 构造。

新增辅助：

```kotlin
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
```

- [ ] **Step 6: provider 搜索缓存与 `findOnline`**

在 `cachedSearch` 后加入：

```kotlin
    private val providerCacheLock = Any()
    private val providerCache = LinkedHashMap<String, ProviderCacheEntry>()
    private val providerInflight =
        ConcurrentHashMap<String, Deferred<List<ProviderTrack>>>()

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

            val lrclibHits = lrclibDeferred.await().map { (record, score) ->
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
            val providerTracks = providerDeferred.awaitAll().flatten()
                .distinctBy { "${it.source}:${it.id}" }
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
            val filled = withTimeoutOrNull(LYRIC_FETCH_BUDGET_MS) {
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
                                    try {
                                        provider.lyric(hit.toTrack())
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        null
                                    }
                                }
                            }
                            hit.copy(syncedLyrics = lyrics, score = score.total)
                        }
                    }.awaitAll()
                }
            }
            filled ?: top.map { (candidate, score) ->
                byKey.getValue("${candidate.source}:${candidate.id}")
                    .copy(score = score.total)
            }
        }
    }
```

需要新增导入：

```kotlin
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
```

`ProviderCacheEntry` 数据类：

```kotlin
    private data class ProviderCacheEntry(
        val expiresAt: Long,
        val records: List<ProviderTrack>,
    )
```

- [ ] **Step 7: 结果构造与阶梯替换**

在 `lrclibResult` 后加入：

```kotlin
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
```

把 `calibrate` 重载：

```kotlin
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
```

把 `resolveLocked` 的第 4 步整块替换为：

```kotlin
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
```

- [ ] **Step 8: 运行测试**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsRepositoryTest"`
Expected: 新用例 PASS；旧用例中依赖 `matched.id` 为 `Long` 的断言需要同步改为字符串（见 Task 4 Step 1）。

- [ ] **Step 9: 提交**

```bash
git add android/app/src/main/kotlin/com/bilimuse/app/data/LyricsRepository.kt \
  android/app/src/main/kotlin/com/bilimuse/app/data/LyricsMatch.kt \
  android/app/src/test/kotlin/com/bilimuse/app/data/LyricsRepositoryTest.kt
git commit -m "feat(android): 在线来源并行搜索与跨来源择优"
```

---

### Task 4: pin / use / 搜索 / 换源 / 缓存 / 设置

**Files:**
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/data/LyricsRepository.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/MainViewModel.kt`
- Test: `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsRepositoryTest.kt`

**Interfaces:**
- `suspend fun useCandidate(bvid: String, candidate: LyricsCandidate): LyricsResult`
- `fun setPin(bvid: String, source: String?, candidate: LyricsCandidate? = null)`
- `search(query)` 返回带 `source` 的候选，按来源分组、每组最多 5 条
- `sources(...)` 返回 6 项
- pin 偏好带 `pinTrack` / `pinArtist` / `pinDuration`

- [ ] **Step 1: 更新既有测试与新增失败测试**

先把现有测试中的数字 id 断言改为字符串，并给 `useCandidate` 传候选：

```kotlin
assertEquals("31664182", result.meta.matched?.id)
```

```kotlin
val used = runBlocking {
    repo.useCandidate(
        bvid,
        LyricsCandidate(source = "lrclib", id = "42", track = "夜航星", artist = "不才", duration = 304),
    )
}
```

`setPin` 的旧调用：

```kotlin
repo.setPin(bvid, LyricsRepository.SOURCE_LRCLIB, 42L)
```

改为：

```kotlin
repo.setPin(
    bvid,
    LyricsRepository.SOURCE_LRCLIB,
    LyricsCandidate(source = "lrclib", id = "42", track = "夜航星", artist = "不才", duration = 304),
)
```

完成后用下面的命令确认没有残留的数字 id 断言：

Run: `rg -n "matched\\?\\.id|matched\\.id|candidates\\[[0-9]+\\]\\.id" android/app/src/test/kotlin/com/bilimuse/app/data/LyricsRepositoryTest.kt`
Expected: 只出现字符串断言（引号包裹的 id）。

另外把 `searchMapsAtMostTenCandidates` 的预期从 10 条改为 5 条（每个来源上限 5），
断言第一项 `id` 为 `"1"`。

追加新测试：

```kotlin
@Test
fun pinNeteaseByStringIdReturnsCachedLyrics() {
    settings = EngineSettings(lyricsBili = false)
    respond { request ->
        when (request.requestUrl!!.encodedPath) {
            "/api/song/lyric" -> MockResponse().setBody(
                """{"lrc":{"lyric":"[00:12.00]执念的鱼\n[00:15.00]我"}}""",
            )
            else -> MockResponse().setResponseCode(404)
        }
    }
    val repo = repository(providers = testProviders())
    repo.setPin(
        bvid,
        LyricsRepository.SOURCE_NETEASE,
        LyricsCandidate(
            source = LyricsRepository.SOURCE_NETEASE,
            id = "1910486894",
            track = "夜航星",
            artist = "不才",
            duration = 304,
        ),
    )
    val result = runBlocking { repo.resolve(bvid, "", "", 0) }
    assertEquals("ok", result.status)
    assertEquals("netease", result.source)
    assertEquals("1910486894", result.meta.matched?.id)
}

@Test
fun searchGroupsSources() {
    settings = EngineSettings(lyricsBili = false)
    respond { request ->
        when (request.requestUrl!!.encodedPath) {
            "/api/search" -> json(JsonArray(listOf(recordJson())))
            "/api/search/get" -> MockResponse().setBody(
                """
                {"result":{"songs":[{"id":1910486894,"name":"夜航星","artists":[{"name":"不才"}],
                "album":{"name":"夜航星"},"duration":304000}]}}
                """.trimIndent(),
            )
            else -> MockResponse().setResponseCode(404)
        }
    }
    val items = runBlocking { repository(providers = testProviders()).search("夜航星") }
    assertEquals(listOf("lrclib", "netease"), items.map { it.source })
    assertTrue(items.all { it.id.isNotEmpty() })
}
```

- [ ] **Step 2: 运行测试，确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.bilimuse.app.data.LyricsRepositoryTest"`
Expected: 编译失败（`useCandidate` 签名、`setPin` 参数、`search` 源字段）

- [ ] **Step 3: 重写 `useCandidate` 与 `setPin`**

把 `useCandidate` 替换为：

```kotlin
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
```

把 `setPin` 替换为：

```kotlin
    fun setPin(bvid: String, source: String?, candidate: LyricsCandidate? = null) {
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
```

- [ ] **Step 4: pin 解析与偏好版本迁移**

`readPrefs` 中的版本判断改为：

```kotlin
            val prefs = json.decodeFromString(LyricsPrefs.serializer(), file.readText(Charsets.UTF_8))
            when (prefs.v) {
                1, 2 -> {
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
```

把 `PREFS_VERSION` 从 `1` 改为 `2`，`CACHE_VERSION` 从 `2` 改为 `3`。

在 `resolvePinned` 的 `when (prefs.pinSource)` 中加入：

> 同时把 LRCLIB 分支里的 `val id = prefs.pinId` 改为
> `val id = prefs.pinId?.toLongOrNull()`，因为 `pinId` 现在是字符串，而
> `fetchRecordById` 仍接收 `Long`。

```kotlin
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
                        val base = onlineResult(hit, prefs.offsetMs, LyricsAvailable(
                            netease = source == SOURCE_NETEASE,
                            qq = source == SOURCE_QQ,
                        ))
                        if (base != null && base.synced && settings.lyricsBili) {
                            val subtitle = probe.biliLines(ai = false) ?: probe.biliLines(ai = true)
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
```

注意 `resolvePinned` 是 `when` 表达式，先把可空来源收敛成非空：

```kotlin
        val source = prefs.pinSource ?: return null
        return when (source) {
```

原来的 `when (prefs.pinSource)` 改成上面的写法。

- [ ] **Step 5: 搜索与换源**

把 `search` 替换为：

```kotlin
    suspend fun search(query: String): List<LyricsCandidate> {
        val keyword = query.trim()
        if (keyword.isEmpty() || !settingsProvider().lyricsOnline) return emptyList()
        val settings = settingsProvider()
        return withTimeoutOrNull(SEARCH_PANEL_BUDGET_MS) {
            coroutineScope {
                val lrclibDeferred = async(Dispatchers.IO) {
                    runCatching {
                        cachedSearch(mapOf("q" to keyword), Probe(""), refresh = false)
                    }.getOrNull()
                        ?.take(SEARCH_RESULTS_PER_SOURCE)
                        ?.map { it.toCandidate() }
                        ?: emptyList()
                }
                val providerDeferred = providers
                    .filter { providerEnabled(it.source, settings) }
                    .map { provider ->
                        async(Dispatchers.IO) {
                            runCatching {
                                providerRecords(provider, keyword, refresh = false)
                            }.getOrNull().orEmpty()
                                .take(SEARCH_RESULTS_PER_SOURCE)
                                .map { track ->
                                    LyricsCandidate(
                                        source = track.source,
                                        id = track.id,
                                        track = track.track,
                                        artist = track.artist,
                                        album = track.album,
                                        duration = track.duration,
                                        instrumental = track.instrumental,
                                        synced = track.syncedLyrics != null,
                                        hasLyrics = track.syncedLyrics != null ||
                                            track.plainLyrics != null,
                                    )
                                }
                        }
                    }
                val items = lrclibDeferred.await() + providerDeferred.awaitAll().flatten()
                items.take(SEARCH_RESULTS_TOTAL)
            }
        } ?: emptyList()
    }
```

把 `sourceItems` 改为 6 项：

```kotlin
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
```

`LyricsSourceOption` 在 `LyricsModels.kt` 增加 `id: Int? = null` 或保留现有字段；若已有 `id` 字段则复用。

`sources(...)` 中的 `lrclibMatched` 改为 `onlineMatched`：

```kotlin
        val onlineMatched = LinkedHashMap<String, LyricsMatched?>()
        if (!demo && settings.lyricsOnline) {
            runCatching {
                val effectiveDuration = if (durationSec > 0) durationSec else probe.pageDurationSec
                val hits = findOnline(
                    probe, title, upper, effectiveDuration, settings, fetchLyrics = false,
                )
                hits.groupBy { it.source }.forEach { (source, list) ->
                    list.firstOrNull()?.let { hit ->
                        onlineMatched[source] = LyricsMatched(
                            source = hit.source,
                            id = hit.id,
                            track = hit.track,
                            artist = hit.artist,
                            duration = hit.duration,
                        )
                    }
                }
            }
        }
```

`ProbeSnapshot` 增加：

```kotlin
        val onlineMatched: Map<String, LyricsMatched?> = emptyMap(),
```

并在 `putSnapshot` / 快照命中路径中替换 `lrclibMatched`。

`ProbeSnapshot` 的 `lrclibMatched: LyricsMatched?` 改为：

```kotlin
        val onlineMatched: Map<String, LyricsMatched?> = emptyMap(),
```

`resolve()` 里写快照的地方改为：

```kotlin
                ProbeSnapshot(
                    expiresAt = clock() + PROBE_SNAPSHOT_TTL_MS,
                    online = settings.lyricsOnline,
                    biliEnabled = settings.lyricsBili,
                    loggedIn = bili.loggedIn,
                    durationSec = durationSec,
                    biliKind = result.meta.available.bili,
                    onlineMatched = result.meta.matched?.let { matched ->
                        mapOf(
                            matched.source.ifBlank { result.source } to matched,
                        )
                    }.orEmpty(),
                ),
```

`sources()` 的快照命中与写快照处把 `lrclibMatched` 换成 `onlineMatched`：

```kotlin
                return sourceItems(
                    localAvailable,
                    snapshot.biliKind,
                    null,
                    snapshot.onlineMatched,
                    demo = false,
                )
```

```kotlin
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
```

最后返回新鲜结果：

```kotlin
        return sourceItems(localAvailable, biliKind, null, onlineMatched, demo)
```

缓存可用性：

```kotlin
    private fun isCacheUsable(result: LyricsResult, settings: EngineSettings): Boolean =
        when (result.source) {
            SOURCE_LRCLIB -> settings.lyricsOnline
            SOURCE_BILI -> settings.lyricsBili
            SOURCE_NETEASE -> settings.lyricsOnline && settings.lyricsNetease
            SOURCE_QQ -> settings.lyricsOnline && settings.lyricsQq
            else -> true
        }
```

`cacheResult` 的 pin 检查保持 `result.source != prefs.pinSource`。

- [ ] **Step 6: ViewModel 适配**

`useLyricsCandidate` 改为：

```kotlin
            lyricsRepository.useCandidate(bvid, candidate)
```

`selectLyricsSource` 的 when 改为：

```kotlin
                    LyricsRepository.SOURCE_LRCLIB,
                    LyricsRepository.SOURCE_NETEASE,
                    LyricsRepository.SOURCE_QQ,
                    -> {
                        val matched = option.matched
                        if (matched != null) {
                            lyricsRepository.useCandidate(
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
                            lyricsRepository.setPin(bvid, null)
                            resolveLyrics(snapshot, refresh = true)
                        }
                    }
```

设置 setter：

```kotlin
    /** 网易云音乐开关；改动后若歌词正开着，按新设置重新解析一次。 */
    fun setLyricsNetease(enabled: Boolean) {
        if (settingsStore.settings.value.lyricsNetease == enabled) return
        settingsStore.setLyricsNetease(enabled)
        if (_lyrics.value.open) startLyricsLoad(refresh = true)
    }

    /** QQ 音乐开关。 */
    fun setLyricsQq(enabled: Boolean) {
        if (settingsStore.settings.value.lyricsQq == enabled) return
        settingsStore.setLyricsQq(enabled)
        if (_lyrics.value.open) startLyricsLoad(refresh = true)
    }
```

- [ ] **Step 7: 运行测试**

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: PASS；若旧断言仍用 `Long` id，按编译错误逐处改为字符串。

- [ ] **Step 8: 提交**

```bash
git add android/app/src/main/kotlin/com/bilimuse/app/data/LyricsRepository.kt \
  android/app/src/main/kotlin/com/bilimuse/app/MainViewModel.kt \
  android/app/src/test/kotlin/com/bilimuse/app/data/LyricsRepositoryTest.kt
git commit -m "feat(android): 支持网易云与 QQ 的 pin、搜索与换源"
```

---

### Task 5: Compose 界面与设置开关

**Files:**
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/LyricsPanel.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/SettingsSheet.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/App.kt`

- [ ] **Step 1: 来源标签与副标题**

把 `sourceLabel` 改为：

```kotlin
private fun sourceLabel(source: String): String = when (source) {
    "local" -> "本地歌词"
    "bili" -> "B 站字幕"
    "lrclib" -> "LRCLIB"
    "netease" -> "网易云音乐"
    "qq" -> "QQ 音乐"
    "demo" -> "演示歌词"
    else -> "自动"
}
```

把 `sourceOptionDescription` 增加：

```kotlin
    "netease", "qq" -> if (option.available) {
        option.matched?.let { listOf(it.track, it.artist).filter(String::isNotBlank).joinToString(" · ") }
            ?: "已匹配到条目"
    } else {
        "没有匹配到，可在「搜索」里手动选"
    }
```

- [ ] **Step 2: 搜索候选项显示来源**

把 `SearchCandidateRow` 中的 `InfoChip` 段替换为：

```kotlin
        Spacer(Modifier.width(8.dp))
        InfoChip(
            text = sourceLabel(candidate.source),
            color = BiliMuted,
        )
        if (candidate.synced) {
            Spacer(Modifier.width(6.dp))
            InfoChip(text = "同步", color = BiliText2)
        }
```

副标题仍显示歌手与专辑；若想显示时长，保持现有右侧时长文本。

- [ ] **Step 3: 设置面板两个开关**

在 `SettingsSheet` 参数列表中加入：

```kotlin
    onLyricsNetease: (Boolean) -> Unit,
    onLyricsQq: (Boolean) -> Unit,
```

在「在线匹配歌词」与「读取 B 站字幕」之间插入：

```kotlin
            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "网易云音乐",
                description = "作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手",
                checked = settings.lyricsNetease,
                onCheckedChange = onLyricsNetease,
            )

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "QQ 音乐",
                description = "作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手",
                checked = settings.lyricsQq,
                onCheckedChange = onLyricsQq,
            )
```

把「在线匹配歌词」的描述改为：

```kotlin
                description = "通过 LRCLIB / 网易云音乐 / QQ 音乐匹配带时间轴的歌词；关闭后只用本地歌词",
```

- [ ] **Step 4: App 层接线**

在 `App.kt` 的 `SettingsSheet(...)` 调用中加入：

```kotlin
            onLyricsNetease = viewModel::setLyricsNetease,
            onLyricsQq = viewModel::setLyricsQq,
```

- [ ] **Step 5: 构建与测试**

Run: `cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: PASS，APK 构建成功

- [ ] **Step 6: 手动验证**

安装 debug APK，播放一首歌，打开「词」→「搜索」：候选项应显示来源（LRCLIB / 网易云音乐 / QQ 音乐）；选择一个网易云候选后来源标签变为「网易云音乐」；设置中两个新开关可切换，关闭网易云后重新解析不再命中该来源。

- [ ] **Step 7: 提交**

```bash
git add android/app/src/main/kotlin/com/bilimuse/app/ui/LyricsPanel.kt \
  android/app/src/main/kotlin/com/bilimuse/app/ui/SettingsSheet.kt \
  android/app/src/main/kotlin/com/bilimuse/app/ui/App.kt
git commit -m "feat(android): 歌词界面展示多来源并新增设置开关"
```

---

### Task 6: 文档与全量回归

**Files:**
- Modify: `docs/LYRICS.md`
- Modify: `README.md`

- [ ] **Step 1: 更新文档**

在 `docs/LYRICS.md` 中：

- 来源阶梯改为包含「在线并行择优（LRCLIB / 网易云 / QQ）」。
- 「安卓界面」的数据层说明加入 `LyricsProviders.kt`、字符串 id、两个设置开关。
- 「测试矩阵」加入 provider 解析、跨来源排序、pin 字符串 id、偏好迁移。
- 「隐私与安全」加入网易云 / QQ 请求头与独立客户端。

- [ ] **Step 2: 更新 README**

在平台说明或歌词功能行补充「安卓端同样支持网易云 / QQ 音乐搜索与换源」。

- [ ] **Step 3: 全量回归**

Run: `.venv/Scripts/python.exe -m pytest -q`
Expected: PASS

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: PASS

- [ ] **Step 4: 提交**

```bash
git add docs/LYRICS.md README.md
git commit -m "docs(lyrics): 补充安卓端多来源说明"
```

---

## Self-Review

- **Spec coverage:** 模型字符串 id、provider 客户端、并行择优、pin / use、搜索、换源、缓存版本、设置、UI、文档均有任务。
- **Placeholder scan:** 新文件与关键方法给出完整代码；既有测试的改动按字段与签名列出。
- **Type consistency:** `ProviderTrack`、`LyricsProvider`、`OnlineHit`、`useCandidate(bvid, candidate)`、`findOnline` 在任务间保持一致；所有 id 为字符串。
