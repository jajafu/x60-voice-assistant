package com.va.voiceassistant.llm

import com.va.voiceassistant.data.AssistantSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

class OpenAiCompatibleLlmProvider(
    private val settings: AssistantSettings,
    private val apiKeyProvider: () -> CharArray?,
    clientBuilder: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val allowHttp: Boolean = false,
    private val random: Random = Random.Default,
) : LlmProvider {
    private val json = Json { ignoreUnknownKeys = true; isLenient = false; explicitNulls = false }
    private val activeCall = AtomicReference<Call?>(null)
    private val client = clientBuilder
        .connectTimeout(settings.connectTimeoutSeconds.toLong(), TimeUnit.SECONDS)
        .readTimeout(settings.readTimeoutSeconds.toLong(), TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val url = ProviderUrl.normalize(settings.baseUrl, settings.endpoint, allowHttp)

    override suspend fun healthCheck(): ProviderHealth = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            var attempt = 0
            var result: ProviderHealth? = null
            while (result == null) {
                val response = execute(
                    ChatRequest(
                        messages = ConversationHistory(0).messages(
                            settings.systemInstruction,
                            "請只回答：好",
                        ),
                        maxOutputTokens = 1,
                        temperature = 0.0,
                        requestId = "health-check",
                    ),
                    tools = emptyList(),
                    stream = false,
                )
                response.use {
                    val latency = (System.nanoTime() - started) / 1_000_000
                    if (it.isSuccessful) {
                        val parsed = parseNonStreaming(it.body?.string().orEmpty())
                        if (parsed.content == null) {
                            throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "缺少回答內容")
                        }
                        result = ProviderHealth(
                            true,
                            "完成",
                            it.code,
                            latency,
                            "DNS、TLS、認證、Model 與 Endpoint 均可用",
                        )
                    } else {
                        val decision = RetryPolicy.decide(
                            attempt = attempt,
                            httpStatus = it.code,
                            jitterMs = random.nextLong(0, 251),
                        )
                        if (!decision.retry) {
                            result = mapHealthError(it.code, latency, it.header("Retry-After"))
                        } else {
                            attempt++
                            delay(decision.delayMs)
                        }
                    }
                }
            }
            result
        } catch (error: Throwable) {
            val latency = (System.nanoTime() - started) / 1_000_000
            when (error) {
                is UnknownHostException -> ProviderHealth(false, "DNS", latencyMs = latency, message = "無法解析主機")
                is SocketTimeoutException -> ProviderHealth(false, "Timeout", latencyMs = latency, message = "連線或讀取逾時")
                is LlmException -> ProviderHealth(false, "回應", error.httpStatus, latency, error.message.orEmpty())
                else -> ProviderHealth(false, "網路", latencyMs = latency, message = "連線失敗：${error.javaClass.simpleName}")
            }
        } finally {
            activeCall.set(null)
        }
    }

    override fun streamChat(request: ChatRequest): Flow<LlmChunk> = flow {
        val toolExecutor = request.toolExecutor
        var toolsEnabled = toolExecutor != null && toolExecutor.definitions.isNotEmpty()
        val messages = request.messages.toMutableList()
        var emittedAnyText = false
        var round = 0
        while (round <= MAX_TOOL_ROUNDS) {
            val activeTools = if (toolsEnabled && round < MAX_TOOL_ROUNDS) {
                toolExecutor!!.definitions
            } else {
                emptyList()
            }
            val roundRequest = request.copy(messages = messages.toList())
            val outcome = executeRound(
                request = roundRequest,
                tools = activeTools,
                canFallbackTools = activeTools.isNotEmpty() && round == 0 && !emittedAnyText,
                emittedAnyText = { emittedAnyText },
                onText = { chunk ->
                    emittedAnyText = true
                    emit(LlmChunk(chunk))
                },
            )
            when (outcome) {
                RoundOutcome.ToolsRejected -> {
                    // 部分 OpenAI 相容端點不支援 tools 參數；退回純文字請求以維持基本問答。
                    toolsEnabled = false
                }
                is RoundOutcome.Completed -> {
                    if (outcome.toolCalls.isEmpty() || toolExecutor == null || round >= MAX_TOOL_ROUNDS) {
                        return@flow
                    }
                    val calls = outcome.toolCalls.take(MAX_TOOL_CALLS_PER_ROUND)
                    messages += ChatMessage(
                        role = "assistant",
                        content = outcome.text,
                        toolCalls = calls,
                    )
                    for (call in calls) {
                        val toolOutput = try {
                            toolExecutor.execute(call)
                        } catch (cancelled: CancellationException) {
                            cancel()
                            throw cancelled
                        } catch (_: Throwable) {
                            "工具查詢失敗，請直接告知使用者目前無法取得這項即時資訊。"
                        }
                        messages += ChatMessage(
                            role = "tool",
                            content = toolOutput,
                            toolCallId = call.id,
                            name = call.name,
                        )
                    }
                    round++
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun executeRound(
        request: ChatRequest,
        tools: List<ToolDefinition>,
        canFallbackTools: Boolean,
        emittedAnyText: () -> Boolean,
        onText: suspend (String) -> Unit,
    ): RoundOutcome {
        var attempt = 0
        while (true) {
            try {
                val response = execute(request, tools = tools, stream = settings.streaming)
                response.use {
                    if (!it.isSuccessful) {
                        if (it.code == 400 && canFallbackTools && tools.isNotEmpty()) {
                            return RoundOutcome.ToolsRejected
                        }
                        val decision = RetryPolicy.decide(
                            attempt,
                            httpStatus = it.code,
                            responseStarted = emittedAnyText(),
                            jitterMs = random.nextLong(0, 251),
                        )
                        if (decision.retry) {
                            attempt++
                            delay(decision.delayMs)
                            return@use
                        }
                        throw mapHttpError(it.code, it.header("Retry-After"))
                    }
                    if (!settings.streaming) {
                        val parsed = parseNonStreaming(it.body?.string().orEmpty())
                        val text = parsed.content.orEmpty()
                        if (text.isNotBlank()) onText(text)
                        return RoundOutcome.Completed(text, parsed.toolCalls)
                    }

                    val pendingChunks = ArrayDeque<String>()
                    var done = false
                    var finishReason: String? = null
                    val roundText = StringBuilder()
                    val toolAccumulator = StreamingToolCallAccumulator()
                    val parser = SseParser { data ->
                        if (data == "[DONE]") {
                            done = true
                        } else {
                            val delta = parseStreamingDelta(data, toolAccumulator)
                            if (!delta.content.isNullOrEmpty()) {
                                pendingChunks.add(delta.content)
                                roundText.append(delta.content)
                            }
                            if (delta.finishReason != null) {
                                finishReason = delta.finishReason
                            }
                        }
                    }
                    val source = it.body?.source() ?: throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "回應沒有內容")
                    while (!source.exhausted() && !done) {
                        parser.acceptLine(source.readUtf8Line())
                        while (pendingChunks.isNotEmpty()) {
                            onText(pendingChunks.removeFirst())
                        }
                    }
                    parser.finish()
                    while (pendingChunks.isNotEmpty()) {
                        onText(pendingChunks.removeFirst())
                    }
                    if (!done && finishReason == null) {
                        throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "SSE 在 [DONE] 前中斷")
                    }
                    return RoundOutcome.Completed(roundText.toString(), toolAccumulator.build())
                }
            } catch (cancelled: CancellationException) {
                cancel()
                throw cancelled
            } catch (failure: Throwable) {
                val decision = RetryPolicy.decide(
                    attempt,
                    failure = failure,
                    responseStarted = emittedAnyText(),
                    jitterMs = random.nextLong(0, 251),
                )
                if (!decision.retry) throw mapNetworkError(failure)
                attempt++
                delay(decision.delayMs)
            } finally {
                activeCall.set(null)
            }
        }
    }

    private fun execute(
        request: ChatRequest,
        tools: List<ToolDefinition>,
        stream: Boolean,
    ): okhttp3.Response {
        val apiKey = apiKeyProvider() ?: throw LlmException(LlmErrorCode.CONFIG_INVALID, message = "尚未設定 API Key")
        val authorization = try {
            "Bearer ${apiKey.concatToString()}"
        } finally {
            apiKey.fill('\u0000')
        }
        val body = buildRequestJson(request, tools, stream).toString().toRequestBody(JSON_MEDIA_TYPE)
        val call = client.newCall(
            Request.Builder()
                .url(url)
                .header("Authorization", authorization)
                .header("Accept", if (stream) "text/event-stream" else "application/json")
                .header("X-Request-ID", request.requestId.take(64))
                .post(body)
                .build(),
        )
        activeCall.set(call)
        return call.execute()
    }

    private fun buildRequestJson(
        request: ChatRequest,
        tools: List<ToolDefinition>,
        stream: Boolean,
    ): JsonObject = buildJsonObject {
        put("model", settings.model)
        put("stream", stream)
        put("temperature", JsonPrimitive(request.temperature))
        put("max_tokens", request.maxOutputTokens)
        put("messages", buildJsonArray {
            request.messages.forEach { message ->
                add(buildJsonObject {
                    put("role", message.role)
                    if (message.toolCalls.isNotEmpty()) {
                        if (message.content.isNotEmpty()) {
                            put("content", message.content)
                        } else {
                            put("content", JsonNull)
                        }
                        put("tool_calls", buildJsonArray {
                            message.toolCalls.forEach { toolCall ->
                                add(buildJsonObject {
                                    put("id", toolCall.id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", toolCall.name)
                                        put("arguments", toolCall.argumentsJson)
                                    })
                                })
                            }
                        })
                    } else {
                        put("content", message.content)
                    }
                    if (message.toolCallId != null) {
                        put("tool_call_id", message.toolCallId)
                    }
                    if (message.name != null && message.role == "tool") {
                        put("name", message.name)
                    }
                })
            }
        })
        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.parameters)
                        })
                    })
                }
            })
            put("tool_choice", "auto")
        }
    }

    private fun parseStreamingDelta(
        data: String,
        toolAccumulator: StreamingToolCallAccumulator,
    ): StreamingDelta {
        val root = parseRoot(data)
        root["error"]?.let { throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "Provider 回傳錯誤") }
        val choices = root["choices"] as? JsonArray
            ?: throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "缺少 choices")
        if (choices.isEmpty()) return StreamingDelta(null, null)
        val choice = choices.first().jsonObject
        val finishReason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
        val delta = choice["delta"] as? JsonObject ?: return StreamingDelta(null, finishReason)
        val content = delta["content"]?.jsonPrimitive?.contentOrNull
        (delta["tool_calls"] as? JsonArray)?.let(toolAccumulator::accept)
        return StreamingDelta(content, finishReason)
    }

    private fun parseNonStreaming(body: String): NonStreamingOutcome {
        val root = parseRoot(body)
        val choices = root["choices"]?.jsonArray
            ?: throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "缺少 choices")
        val message = choices.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "缺少 message")
        val content = message["content"]?.jsonPrimitive?.contentOrNull
        val toolCalls = (message["tool_calls"] as? JsonArray)?.let(::parseNonStreamingToolCalls).orEmpty()
        if (content == null && toolCalls.isEmpty()) {
            throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "缺少回答內容")
        }
        return NonStreamingOutcome(content, toolCalls)
    }

    private fun parseNonStreamingToolCalls(array: JsonArray): List<ToolCall> = array.mapIndexedNotNull { idx, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        val fn = obj["function"] as? JsonObject ?: return@mapIndexedNotNull null
        val name = (fn["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty()) return@mapIndexedNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "call_$idx"
        val args = when (val rawArgs = fn["arguments"]) {
            is JsonPrimitive -> rawArgs.contentOrNull?.ifBlank { "{}" } ?: "{}"
            is JsonObject -> rawArgs.toString()
            else -> "{}"
        }
        ToolCall(id = id, name = name, argumentsJson = args)
    }

    private sealed interface RoundOutcome {
        data object ToolsRejected : RoundOutcome
        data class Completed(val text: String, val toolCalls: List<ToolCall>) : RoundOutcome
    }

    private data class StreamingDelta(
        val content: String?,
        val finishReason: String?,
    )

    private data class NonStreamingOutcome(
        val content: String?,
        val toolCalls: List<ToolCall>,
    )

    private class StreamingToolCallAccumulator {
        private class Builder(val index: Int) {
            var id: String = ""
            val name = StringBuilder()
            val arguments = StringBuilder()
        }

        private val builders = LinkedHashMap<Int, Builder>()
        private var lastIndex: Int? = null

        fun accept(array: JsonArray) {
            array.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val explicitIndex = (obj["index"] as? JsonPrimitive)?.intOrNull
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val targetIndex = when {
                    explicitIndex != null -> explicitIndex
                    id != null -> builders.entries.firstOrNull { it.value.id == id }?.key
                        ?: ((builders.keys.maxOrNull() ?: -1) + 1)
                    else -> lastIndex ?: 0
                }
                lastIndex = targetIndex
                val builder = builders.getOrPut(targetIndex) { Builder(targetIndex) }
                if (id != null && builder.id.isEmpty()) {
                    builder.id = id
                }
                val fn = obj["function"] as? JsonObject
                val namePart = (fn?.get("name") as? JsonPrimitive)?.contentOrNull
                if (!namePart.isNullOrEmpty()) {
                    if (builder.name.isEmpty()) {
                        builder.name.append(namePart)
                    } else if (!(namePart.length > 1 && namePart == builder.name.toString())) {
                        builder.name.append(namePart)
                    }
                }
                val argsPart = when (val rawArgs = fn?.get("arguments")) {
                    is JsonPrimitive -> rawArgs.contentOrNull
                    is JsonObject -> rawArgs.toString()
                    else -> null
                }
                if (!argsPart.isNullOrEmpty()) {
                    builder.arguments.append(argsPart)
                }
            }
        }

        fun build(): List<ToolCall> = builders.entries
            .sortedBy { it.key }
            .mapNotNull { (_, builder) ->
                val name = builder.name.toString().trim()
                if (name.isEmpty()) return@mapNotNull null
                ToolCall(
                    id = builder.id.ifBlank { "call_${builder.index}" },
                    name = name,
                    argumentsJson = builder.arguments.toString().ifBlank { "{}" },
                )
            }
    }

    private fun parseRoot(value: String): JsonObject = try {
        json.parseToJsonElement(value).jsonObject
    } catch (error: Throwable) {
        throw LlmException(LlmErrorCode.RESPONSE_INVALID, message = "JSON 回應格式無效", cause = error)
    }

    private fun mapHttpError(status: Int, retryAfter: String?): LlmException = when (status) {
        400 -> LlmException(LlmErrorCode.RESPONSE_INVALID, status, message = "請求或設定無效")
        401, 403 -> LlmException(LlmErrorCode.AUTH_FAILED, status, message = "API Key 驗證失敗")
        404 -> LlmException(LlmErrorCode.NOT_FOUND, status, message = "找不到 Endpoint 或 Model")
        429 -> LlmException(LlmErrorCode.RATE_LIMITED, status, retryAfter?.toLongOrNull(), "請求過多")
        500, 502, 503, 504 -> LlmException(LlmErrorCode.SERVER_ERROR, status, message = "Provider 暫時無法服務")
        else -> LlmException(LlmErrorCode.RESPONSE_INVALID, status, message = "HTTP $status")
    }

    private fun mapHealthError(status: Int, latency: Long, retryAfter: String?): ProviderHealth {
        val error = mapHttpError(status, retryAfter)
        return ProviderHealth(false, when (status) {
            401, 403 -> "認證"
            404 -> "Endpoint / Model"
            429 -> "Rate limit"
            else -> "HTTP"
        }, status, latency, error.message.orEmpty())
    }

    private fun mapNetworkError(error: Throwable): Throwable = when (error) {
        is LlmException -> error
        is SocketTimeoutException -> LlmException(LlmErrorCode.NETWORK_TIMEOUT, message = "連線或讀取逾時", cause = error)
        is IOException -> LlmException(LlmErrorCode.NETWORK_UNAVAILABLE, message = "網路連線失敗", cause = error)
        else -> error
    }

    override fun cancel() {
        activeCall.getAndSet(null)?.cancel()
    }

    override fun close() {
        cancel()
        val executor = client.dispatcher.executorService
        runCatching {
            executor.execute {
                try {
                    client.connectionPool.evictAll()
                } finally {
                    executor.shutdown()
                }
            }
        }.onFailure {
            executor.shutdown()
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_TOOL_ROUNDS = 2
        private const val MAX_TOOL_CALLS_PER_ROUND = 4
    }
}
