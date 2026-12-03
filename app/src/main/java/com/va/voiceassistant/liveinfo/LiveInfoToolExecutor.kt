package com.va.voiceassistant.liveinfo

import com.va.voiceassistant.llm.LlmToolExecutor
import com.va.voiceassistant.llm.ToolCall
import com.va.voiceassistant.llm.ToolDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 免費免申請 API Key 的即時資訊工具執行器：
 * - `search_news`：Google News RSS（繁中台灣語系）
 * - `get_weather`：Open-Meteo Geocoding + Forecast API
 */
class LiveInfoToolExecutor(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val ownsHttpClient: Boolean = true,
    private val newsClient: GoogleNewsRssClient = GoogleNewsRssClient(httpClient),
    private val weatherClient: OpenMeteoWeatherClient = OpenMeteoWeatherClient(httpClient),
) : LlmToolExecutor, AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override val definitions: List<ToolDefinition> = listOf(
        ToolDefinition(
            name = TOOL_SEARCH_NEWS,
            description = "查詢最新新聞、近期時事或頭條新聞（Google News 繁中台灣來源）。回傳新聞標題、來源、時間與簡短摘要。",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "精簡的搜尋關鍵字，例如「黃仁勳 聽證會」或「台積電法說會」；若問今日頭條新聞請傳空字串。")
                    })
                    put("days", buildJsonObject {
                        put("type", "integer")
                        put("description", "選填，限制最近幾天內的新聞（1 到 30）。")
                    })
                })
                put("required", buildJsonArray { add("query") })
            },
        ),
        ToolDefinition(
            name = TOOL_GET_WEATHER,
            description = "查詢指定城市的目前天氣與未來幾天預報（Open-Meteo）。必須由使用者提供明確城市名稱；若使用者沒說城市，請勿自行猜測，直接回答不知道地點並請使用者告知城市名稱。",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("city", buildJsonObject {
                        put("type", "string")
                        put("description", "城市或地區名稱（不含國家名），例如「台北」「高雄」「東京」。不可填入「目前位置」或猜測的城市。")
                    })
                    put("country", buildJsonObject {
                        put("type", "string")
                        put("description", "選填，國家名稱，例如「台灣」「日本」。")
                    })
                    put("days", buildJsonObject {
                        put("type", "integer")
                        put("description", "選填，預報天數（1 到 7，預設 3）。")
                    })
                })
                put("required", buildJsonArray { add("city") })
            },
        ),
    )

    override suspend fun execute(call: ToolCall): String {
        val args = parseArguments(call.argumentsJson)
        return when (call.name) {
            TOOL_SEARCH_NEWS -> executeNews(args)
            TOOL_GET_WEATHER -> executeWeather(args)
            else -> "不支援的工具：${call.name}"
        }
    }

    private suspend fun executeNews(args: JsonObject): String {
        val query = parseOptionalString(args, "query")?.take(MAX_QUERY_LENGTH).orEmpty()
        val days = parseOptionalInt(args, "days")
        return try {
            val items = newsClient.searchNews(query = query, days = days)
            newsClient.formatForLlm(query, items)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            "目前無法連線取得新聞資料，請直接告知使用者暫時查不到新聞，不要捏造內容。"
        }
    }

    private suspend fun executeWeather(args: JsonObject): String {
        val city = (parseOptionalString(args, "city") ?: parseOptionalString(args, "location"))
            ?.take(MAX_LOCATION_LENGTH)
            .orEmpty()
        val country = parseOptionalString(args, "country")?.take(MAX_COUNTRY_LENGTH)
        val days = parseOptionalInt(args, "days") ?: 3
        return try {
            when (val result = weatherClient.getWeather(city = city, country = country, days = days)) {
                WeatherLookupResult.MissingLocation ->
                    "無法取得城市名稱。請直接回覆使用者你不知道要查詢哪個地點的天氣，請使用者直接告知城市名稱（例如台灣台北）。"
                is WeatherLookupResult.NotFound ->
                    "找不到「${result.requestedLocation}」的天氣地點資料，請告知使用者無法找到該地點並請確認城市名稱。"
                is WeatherLookupResult.Found -> result.summary
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            "目前無法連線取得天氣資料，請直接告知使用者暫時查不到天氣，不要捏造資料。"
        }
    }

    private fun parseArguments(raw: String): JsonObject = runCatching {
        json.parseToJsonElement(raw).jsonObject
    }.getOrElse { buildJsonObject {} }

    private fun parseOptionalString(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseOptionalInt(args: JsonObject, key: String): Int? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toIntOrNull()
    }

    override fun close() {
        if (!ownsHttpClient) return
        httpClient.dispatcher.cancelAll()
        val executor = httpClient.dispatcher.executorService
        runCatching {
            executor.execute {
                try {
                    httpClient.connectionPool.evictAll()
                } finally {
                    executor.shutdown()
                }
            }
        }.onFailure {
            executor.shutdown()
        }
    }

    companion object {
        const val TOOL_SEARCH_NEWS = "search_news"
        const val TOOL_GET_WEATHER = "get_weather"
        private const val MAX_QUERY_LENGTH = 120
        private const val MAX_LOCATION_LENGTH = 80
        private const val MAX_COUNTRY_LENGTH = 40

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
