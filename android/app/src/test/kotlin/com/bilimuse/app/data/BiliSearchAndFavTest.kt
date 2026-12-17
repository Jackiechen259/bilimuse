package com.bilimuse.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class BiliSearchAndFavTest {
    private class MemorySessionSink(private var data: SessionData) : SessionSink {
        override fun load(): SessionData = data
        override fun save(data: SessionData) {
            this.data = data
        }
        override fun clear() {
            this.data = SessionData()
        }
    }

    @Test
    fun cleansHtmlTagsAndParsesDuration() {
        assertEquals(
            "夜航星 & Cover <Live>",
            BiliClient.cleanBiliHtml("""<em class="keyword">夜航星</em> &amp; Cover &lt;Live&gt;"""),
        )
        assertEquals(225, BiliClient.parseDurationSeconds("3:45"))
        assertEquals(3750, BiliClient.parseDurationSeconds("1:02:30"))
        assertEquals(90, BiliClient.parseDurationSeconds("90"))
        assertEquals(0, BiliClient.parseDurationSeconds("bad"))
    }

    @Test
    fun searchVideosUsesPercent20InWbiQueryAndParsesItems() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{"b_3":"b3","b_4":"b4"}}"""))
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "code": 0,
                      "data": {
                        "isLogin": true,
                        "mid": 42,
                        "wbi_img": {
                          "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                          "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "code": 0,
                      "data": {
                        "page": 1,
                        "numPages": 2,
                        "numResults": 25,
                        "result": [
                          {
                            "aid": 9001,
                            "bvid": "BV1xx411c7mD",
                            "title": "<em class=\"keyword\">Neon</em> City &amp; Rain",
                            "pic": "//i0.hdslb.com/bfs/archive/demo.jpg",
                            "author": "SynthUp",
                            "duration": "04:15",
                            "pubdate": 1700000000,
                            "description": "desc"
                          }
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val client = BiliClient(
                sessionSink = MemorySessionSink(
                    SessionData(cookies = mapOf("SESSDATA" to "ok", "bili_jct" to "csrf"), mid = 42L),
                ),
                apiBase = server.url("").toString().removeSuffix("/"),
            )
            val page = client.searchVideos("Neon City", page = 1, size = 20)

            assertEquals(25, page.total)
            assertTrue(page.hasMore)
            assertEquals(1, page.items.size)
            val item = page.items.first()
            assertEquals(9001L, item.aid)
            assertEquals("BV1xx411c7mD", item.bvid)
            assertEquals("Neon City & Rain", item.title)
            assertEquals("https://i0.hdslb.com/bfs/archive/demo.jpg", item.cover)
            assertEquals(255, item.duration)

            server.takeRequest() // spi
            server.takeRequest() // nav
            val searchReq = server.takeRequest()
            val rawPath = searchReq.path.orEmpty()
            assertTrue(rawPath.contains("keyword=Neon%20City"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun foldersDealAndBatchDelSendExpectedFormAndRequireCsrf() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "code": 0,
                      "data": {
                        "list": [
                          {"id": 11, "title": "默认收藏夹", "media_count": 5, "fav_state": 1},
                          {"id": 22, "title": "歌单", "media_count": 8, "fav_state": 0}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{}}"""))

            val client = BiliClient(
                sessionSink = MemorySessionSink(
                    SessionData(cookies = mapOf("SESSDATA" to "ok", "bili_jct" to "csrf123"), mid = 42L),
                ),
                apiBase = server.url("").toString().removeSuffix("/"),
            )

            val folders = client.foldersForVideo(9001L)
            assertEquals(2, folders.size)
            assertEquals(1, folders[0].favState)
            assertEquals(0, folders[1].favState)

            client.dealFavResource(9001L, listOf(22L), listOf(11L))
            val removed = client.batchDelFavResources(22L, (1..25).map { (1000L + it) to 2 })
            assertEquals(25, removed)

            val foldersReq = server.takeRequest()
            assertTrue(foldersReq.path.orEmpty().contains("rid=9001"))

            val dealReq = server.takeRequest()
            val dealBody = URLDecoder.decode(dealReq.body.readUtf8(), "UTF-8")
            assertTrue(dealBody.contains("rid=9001"))
            assertTrue(dealBody.contains("add_media_ids=22"))
            assertTrue(dealBody.contains("del_media_ids=11"))
            assertTrue(dealBody.contains("csrf=csrf123"))

            val batch1 = URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
            val batch2 = URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
            assertTrue(batch1.contains("media_id=22"))
            assertTrue(batch2.contains("media_id=22"))
        } finally {
            server.shutdown()
        }
    }

    @Test(expected = NotLoggedInException::class)
    fun dealFavThrowsWhenCsrfMissing() = runTest {
        val client = BiliClient(
            sessionSink = MemorySessionSink(
                SessionData(cookies = mapOf("SESSDATA" to "ok"), mid = 42L),
            ),
        )
        client.dealFavResource(1L, listOf(2L), emptyList())
    }
}
