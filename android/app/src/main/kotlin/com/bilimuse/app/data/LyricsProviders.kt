package com.bilimuse.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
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

fun createProviderClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
    .connectTimeout(6, TimeUnit.SECONDS)
    .readTimeout(6, TimeUnit.SECONDS)
    .writeTimeout(6, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

fun defaultProviderClient(): OkHttpClient = createProviderClient(OkHttpClient())

private const val MAX_PROVIDER_BYTES = 4L * 1024 * 1024
private const val NETEASE_BASE = "https://music.163.com"
private const val QQ_BASE = "https://u.y.qq.com"
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

private val providerJson = Json { ignoreUnknownKeys = true }

private fun JsonElement?.stringOrEmpty(): String =
    (this as? JsonPrimitive)?.content.orEmpty()

private fun JsonElement?.objectOrNull(): JsonObject? = this as? JsonObject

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
            // 分块或 gzip 响应没有 Content-Length，只能按上限预读，
            // 避免 readUtf8() 把无界响应体整个读进内存。
            val source = body.source()
            source.request(MAX_PROVIDER_BYTES + 1)
            if (source.buffer.size > MAX_PROVIDER_BYTES) throw IOException("too large")
            val text = source.buffer.readUtf8()
            try {
                providerJson.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw IOException("invalid json", e)
            }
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
            Base64.getMimeDecoder().decode(encoded)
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
