package com.va.voiceassistant.liveinfo

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId

class GoogleNewsRssClientTest {
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { dispatcher = ProbeSafeQueueDispatcher() }
        server.start()
        httpClient = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        server.shutdown()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    @Test
    fun `parses rss search items converts timezone strips trailing source and cleans html`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <item>
                      <title>黃仁勳出席聽證會強調台灣供應鏈重要性 - 中央社</title>
                      <pubDate>Wed, 02 Dec 2026 08:30:00 GMT</pubDate>
                      <source url="https://www.cna.com.tw">中央社</source>
                      <description>&lt;a href="https://news.google.com/1"&gt;黃仁勳出席聽證會強調台灣供應鏈重要性&lt;/a&gt;&amp;nbsp;&amp;nbsp;&lt;font color="#6f6f6f"&gt;中央社&lt;/font&gt;</description>
                    </item>
                    <item>
                      <title>聽證會重點整理：AI 出口規範與投資計畫 - 經濟日報</title>
                      <pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate>
                      <source url="https://money.udn.com">經濟日報</source>
                      <description>&lt;p&gt;輝達執行長在聽證會說明晶片出口規範對產業的影響與後續布局。&lt;/p&gt;</description>
                    </item>
                  </channel>
                </rss>
                """.trimIndent(),
            ),
        )
        val client = GoogleNewsRssClient(
            client = httpClient,
            baseUrl = server.url("/"),
            zoneIdProvider = { ZoneId.of("Asia/Taipei") },
        )

        val items = client.searchNews("黃仁勳 聽證會")

        assertEquals(2, items.size)
        assertEquals("黃仁勳出席聽證會強調台灣供應鏈重要性", items[0].title)
        assertEquals("中央社", items[0].source)
        assertEquals("2026-12-02 16:30", items[0].publishedAt)
        assertNull("重複標題與來源的摘要應省略", items[0].snippet)

        assertEquals("聽證會重點整理：AI 出口規範與投資計畫", items[1].title)
        assertEquals("2026-12-02 18:00", items[1].publishedAt)
        assertTrue(items[1].snippet!!.contains("輝達執行長在聽證會說明"))

        val recorded = server.takeRealRequest()
        assertEquals("/rss/search", recorded.requestUrl!!.encodedPath)
        assertEquals("黃仁勳 聽證會", recorded.requestUrl!!.queryParameter("q"))
        assertEquals("zh-TW", recorded.requestUrl!!.queryParameter("hl"))
        assertEquals("TW", recorded.requestUrl!!.queryParameter("gl"))
    }

    @Test
    fun `retries without when filter when day-constrained search returns empty`() = runTest {
        server.enqueue(MockResponse().setBody("<rss><channel></channel></rss>"))
        server.enqueue(
            MockResponse().setBody(
                """
                <rss><channel>
                  <item>
                    <title>最新科技新聞 - 數位時代</title>
                    <source>數位時代</source>
                  </item>
                </channel></rss>
                """.trimIndent(),
            ),
        )
        val client = GoogleNewsRssClient(httpClient, server.url("/"))

        val items = client.searchNews("科技", days = 2)

        assertEquals(1, items.size)
        assertEquals("科技 when:2d", server.takeRealRequest().requestUrl!!.queryParameter("q"))
        assertEquals("科技", server.takeRealRequest().requestUrl!!.queryParameter("q"))
    }

    @Test
    fun `blank or headline query uses top headlines endpoint`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                <rss><channel>
                  <item><title>今日焦點 - 公視新聞網</title><source>公視新聞網</source></item>
                </channel></rss>
                """.trimIndent(),
            ),
        )
        val client = GoogleNewsRssClient(httpClient, server.url("/"))

        val items = client.searchNews("頭條新聞")

        assertEquals(1, items.size)
        val req = server.takeRealRequest()
        assertEquals("/rss", req.requestUrl!!.encodedPath)
        assertFalse(req.requestUrl!!.queryParameterNames.contains("q"))
    }

    @Test
    fun `handles utf8 bom and rejects doctype xxe payload safely`() {
        val client = GoogleNewsRssClient(httpClient, server.url("/"))
        val withBom = "\uFEFF<rss><channel><item><title>BOM 測試 &amp;lt;新聞&amp;gt;</title></item></channel></rss>"
        val items = client.parseRss(withBom)
        assertEquals(1, items.size)
        assertEquals("BOM 測試 &lt;新聞&gt;", items[0].title)

        val xxeXml = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <rss><channel><item><title>&xxe;</title></item></channel></rss>
        """.trimIndent()
        val parsed = runCatching { client.parseRss(xxeXml) }
        assertTrue(
            "DOCTYPE XXE 應被拒絕或不展開外部實體",
            parsed.isFailure || parsed.getOrNull().orEmpty().none { it.title.contains("root:") },
        )
    }
}
