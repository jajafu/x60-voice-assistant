package com.va.voiceassistant.liveinfo

import com.va.voiceassistant.llm.ToolCall
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LiveInfoToolExecutorTest {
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
    fun `weather tool tells llm to ask for city when location is empty`() = runTest {
        val executor = LiveInfoToolExecutor(
            httpClient = httpClient,
            ownsHttpClient = false,
            newsClient = GoogleNewsRssClient(httpClient, server.url("/")),
            weatherClient = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/")),
        )

        val output = executor.execute(ToolCall("c1", LiveInfoToolExecutor.TOOL_GET_WEATHER, "{\"city\":\"\"}"))

        assertTrue(output.contains("無法取得城市名稱"))
        assertTrue(output.contains("不知道要查詢哪個地點"))
    }

    @Test
    fun `news tool formats search results and handles malformed arguments safely`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                <rss><channel>
                  <item><title>AI 峰會登場 - 中央社</title><source>中央社</source></item>
                </channel></rss>
                """.trimIndent(),
            ),
        )
        val executor = LiveInfoToolExecutor(
            httpClient = httpClient,
            ownsHttpClient = false,
            newsClient = GoogleNewsRssClient(httpClient, server.url("/")),
            weatherClient = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/")),
        )

        val newsOutput = executor.execute(
            ToolCall("c2", LiveInfoToolExecutor.TOOL_SEARCH_NEWS, "{\"query\":\"AI 峰會\"}"),
        )
        assertTrue(newsOutput.contains("AI 峰會登場"))

        val unknownOutput = executor.execute(ToolCall("c3", "unknown_tool", "not-json"))
        assertTrue(unknownOutput.contains("不支援的工具"))
    }

    @Test
    fun `handles non-primitive json arguments safely without throwing`() = runTest {
        val executor = LiveInfoToolExecutor(
            httpClient = httpClient,
            ownsHttpClient = false,
            newsClient = GoogleNewsRssClient(httpClient, server.url("/")),
            weatherClient = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/")),
        )

        val weatherOutput = executor.execute(
            ToolCall("c4", LiveInfoToolExecutor.TOOL_GET_WEATHER, "{\"city\":[\"台北\"],\"country\":{\"code\":\"TW\"}}"),
        )
        assertTrue(weatherOutput.contains("無法取得城市名稱"))
    }
}
