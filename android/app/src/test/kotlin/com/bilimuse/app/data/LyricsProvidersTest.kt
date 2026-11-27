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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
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
    fun neteaseNolyricIsMiss() = runBlocking {
        respond {
            MockResponse().setBody("""{"nolyric":true,"lrc":{"lyric":"[00:01.00]夜航星"}}""")
        }
        assertNull(
            NeteaseProvider(client(), base()).lyric(
                ProviderTrack(source = "netease", id = "1", track = "夜航星"),
            ),
        )
    }

    @Test
    fun neteaseUncollectedIsMiss() = runBlocking {
        respond {
            MockResponse().setBody("""{"uncollected":true,"lrc":{"lyric":"[00:01.00]夜航星"}}""")
        }
        assertNull(
            NeteaseProvider(client(), base()).lyric(
                ProviderTrack(source = "netease", id = "1", track = "夜航星"),
            ),
        )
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
    fun oversizedChunkedResponseIsRejected() {
        // 分块响应没有 Content-Length，必须靠预读上限拦截。
        val oversized = "a".repeat(4 * 1024 * 1024 + 1)
        respond { MockResponse().setChunkedBody(oversized, 64 * 1024) }
        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                NeteaseProvider(client(), base()).search("夜航星")
            }
        }
        assertEquals("too large", thrown.message)
    }

    @Test
    fun malformedJsonIsRejectedAsIoException() {
        respond { MockResponse().setBody("{not json") }
        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                NeteaseProvider(client(), base()).search("夜航星")
            }
        }
        assertEquals("invalid json", thrown.message)
    }

    @Test
    fun qqInvalidBase64IsRejectedAsIoException() {
        respond {
            MockResponse().setBody("""{"req":{"code":0,"data":{"lyric":"@@not-base64@@"}}}""")
        }
        assertThrows(IOException::class.java) {
            runBlocking {
                QQMusicProvider(client(), base()).lyric(
                    ProviderTrack(source = "qq", id = "001HGu5r2X2t6f", track = "夜航星"),
                )
            }
        }
    }

    @Test
    fun qqLyricRequestCarriesRefererAndPayload() = runBlocking {
        val encoded = Base64.getEncoder()
            .encodeToString("[00:01.00]夜航星".toByteArray(Charsets.UTF_8))
        respond {
            MockResponse().setBody("""{"req":{"code":0,"data":{"lyric":"$encoded"}}}""")
        }
        QQMusicProvider(client(), base()).lyric(
            ProviderTrack(source = "qq", id = "001HGu5r2X2t6f", track = "夜航星"),
        )
        val request = server.takeRequest()
        assertEquals("https://y.qq.com/", request.getHeader("Referer"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"songMid\""))
        assertTrue(body.contains("\"format\""))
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
