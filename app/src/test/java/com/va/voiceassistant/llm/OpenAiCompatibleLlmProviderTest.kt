package com.va.voiceassistant.llm

import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.liveinfo.ProbeSafeQueueDispatcher
import com.va.voiceassistant.liveinfo.takeRealRequest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleLlmProviderTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { dispatcher = ProbeSafeQueueDispatcher() }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `streams chunks and stops at done`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"。\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        val provider = provider()
        val chunks = provider.streamChat(
            ChatRequest(ConversationHistory(0).messages("請簡答", "測試"), 32, 0.3, "test"),
        ).toList()

        assertEquals(listOf("你好", "。"), chunks.map { it.text })
        val recorded = server.takeRealRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertFalse(recorded.getHeader("Authorization").isNullOrBlank())
        val messages = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject["messages"]!!.jsonArray
        assertEquals(listOf("system", "user"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertEquals("請簡答", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        provider.close()
    }

    @Test
    fun `health check maps auth failure without retry`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        val provider = provider()

        val health = provider.healthCheck()

        assertFalse(health.success)
        assertEquals(401, health.httpStatus)
        assertEquals(1, server.requestCount)
        provider.close()
    }

    @Test
    fun `health check retries two server failures then succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        server.enqueue(
            MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"好\"}}]}"),
        )
        val provider = provider()

        val health = provider.healthCheck()

        assertEquals(true, health.success)
        assertEquals(3, server.requestCount)
        provider.close()
    }

    @Test
    fun `health check includes configured system instruction`() = runTest {
        server.enqueue(
            MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"好\"}}]}"),
        )
        val instruction = "使用繁體中文，回答限 50 字。"
        val provider = provider(AssistantSettings(
            baseUrl = server.url("/v1").toString(),
            model = "test-model",
            systemInstruction = instruction,
        ))

        assertEquals(true, provider.healthCheck().success)
        val messages = Json.parseToJsonElement(server.takeRealRequest().body.readUtf8())
            .jsonObject["messages"]!!.jsonArray
        assertEquals(listOf("system", "user"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertEquals(instruction, messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("請只回答：好", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        provider.close()
    }

    @Test
    fun `streaming tool calls execute tool and stream follow-up answer`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"city\\\":\"}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"台北\\\"}\"}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"台北目前\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"晴朗 24 度。\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        val receivedCalls = mutableListOf<ToolCall>()
        val toolExecutor = singleToolExecutor("get_weather") { call ->
            receivedCalls += call
            "地點：台灣 台北\n目前天氣：晴朗，氣溫 24°C"
        }
        val provider = provider()

        val chunks = provider.streamChat(
            ChatRequest(
                messages = ConversationHistory(0).messages("簡短回答", "台北天氣如何"),
                maxOutputTokens = 64,
                temperature = 0.2,
                requestId = "tool-stream",
                toolExecutor = toolExecutor,
            ),
        ).toList()

        assertEquals(listOf("台北目前", "晴朗 24 度。"), chunks.map { it.text })
        assertEquals(1, receivedCalls.size)
        assertEquals("call_1", receivedCalls[0].id)
        assertEquals("get_weather", receivedCalls[0].name)
        assertEquals("{\"city\":\"台北\"}", receivedCalls[0].argumentsJson)

        val firstReq = Json.parseToJsonElement(server.takeRealRequest().body.readUtf8()).jsonObject
        assertEquals("auto", firstReq["tool_choice"]!!.jsonPrimitive.content)
        assertEquals(1, firstReq["tools"]!!.jsonArray.size)

        val secondReq = Json.parseToJsonElement(server.takeRealRequest().body.readUtf8()).jsonObject
        val secondMessages = secondReq["messages"]!!.jsonArray
        assertEquals(listOf("system", "user", "assistant", "tool"), secondMessages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertEquals("call_1", secondMessages[3].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
        assertTrue(secondMessages[3].jsonObject["content"]!!.jsonPrimitive.content.contains("24°C"))
        provider.close()
    }

    @Test
    fun `non-streaming tool calls execute tool and return final answer`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "choices":[{
                    "message":{
                      "role":"assistant",
                      "content":null,
                      "tool_calls":[{
                        "id":"call_news",
                        "type":"function",
                        "function":{"name":"search_news","arguments":"{\"query\":\"黃仁勳\"}"}
                      }]
                    }
                  }]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"role":"assistant","content":"根據最新新聞整理重點。"}}]}""",
            ),
        )
        val provider = provider(
            AssistantSettings(
                baseUrl = server.url("/v1").toString(),
                model = "test-model",
                streaming = false,
            ),
        )
        val toolExecutor = singleToolExecutor("search_news") { "1. 黃仁勳聽證會重點" }

        val chunks = provider.streamChat(
            ChatRequest(
                messages = ConversationHistory(0).messages("簡短回答", "昨天新聞"),
                maxOutputTokens = 64,
                temperature = 0.2,
                requestId = "tool-nonstream",
                toolExecutor = toolExecutor,
            ),
        ).toList()

        assertEquals(listOf("根據最新新聞整理重點。"), chunks.map { it.text })
        assertEquals(2, server.requestCount)
        provider.close()
    }

    @Test
    fun `falls back to plain chat request when provider rejects tools with HTTP 400`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":\"tools unsupported\"}"))
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"降級成功。\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        val provider = provider()
        val toolExecutor = singleToolExecutor("search_news") { "unused" }

        val chunks = provider.streamChat(
            ChatRequest(
                messages = ConversationHistory(0).messages("簡短回答", "你好"),
                maxOutputTokens = 32,
                temperature = 0.3,
                requestId = "fallback-400",
                toolExecutor = toolExecutor,
            ),
        ).toList()

        assertEquals(listOf("降級成功。"), chunks.map { it.text })
        val firstBody = Json.parseToJsonElement(server.takeRealRequest().body.readUtf8()).jsonObject
        val secondBody = Json.parseToJsonElement(server.takeRealRequest().body.readUtf8()).jsonObject
        assertTrue(firstBody.containsKey("tools"))
        assertNull(secondBody["tools"])
        assertNull(secondBody["tool_choice"])
        provider.close()
    }

    @Test
    fun `streaming tool call tolerates repeated function name without id and json object arguments`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_dup\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"台北\"}}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"台北陰天。\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        val received = mutableListOf<ToolCall>()
        val provider = provider()

        val chunks = provider.streamChat(
            ChatRequest(
                messages = ConversationHistory(0).messages("簡短回答", "台北天氣"),
                maxOutputTokens = 32,
                temperature = 0.2,
                requestId = "dup-name",
                toolExecutor = singleToolExecutor("get_weather") { call ->
                    received += call
                    "陰天"
                },
            ),
        ).toList()

        assertEquals(listOf("台北陰天。"), chunks.map { it.text })
        assertEquals(1, received.size)
        assertEquals("get_weather", received[0].name)
        assertEquals("{\"city\":\"台北\"}", received[0].argumentsJson)
        provider.close()
    }

    private fun singleToolExecutor(
        name: String,
        handler: suspend (ToolCall) -> String,
    ): LlmToolExecutor = object : LlmToolExecutor {
        override val definitions = listOf(
            ToolDefinition(
                name = name,
                description = "test tool",
                parameters = buildJsonObject { put("type", "object") },
            ),
        )

        override suspend fun execute(call: ToolCall): String = handler(call)
    }

    private fun provider(settings: AssistantSettings = AssistantSettings(
            baseUrl = server.url("/v1").toString(),
            model = "test-model",
        )) = OpenAiCompatibleLlmProvider(
        settings = settings,
        apiKeyProvider = { "sk-unit-test-only".toCharArray() },
        allowHttp = true,
    )
}
