package com.va.voiceassistant.liveinfo

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenMeteoWeatherClientTest {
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
    fun `missing or vague location returns MissingLocation without network request`() = runTest {
        val client = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/"))

        assertEquals(WeatherLookupResult.MissingLocation, client.getWeather(""))
        assertEquals(WeatherLookupResult.MissingLocation, client.getWeather("目前位置"))
        assertEquals(WeatherLookupResult.MissingLocation, client.getWeather("current location"))
        assertEquals(WeatherLookupResult.MissingLocation, client.getWeather("這裡"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `strips country prefix selects matching country and formats forecast`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "results": [
                    {"name":"Taipei","country":"United States","country_code":"US","latitude":40.0,"longitude":-80.0},
                    {"name":"台北","admin1":"台北市","country":"台灣","country_code":"TW","latitude":25.0478,"longitude":121.5319}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "current": {
                    "temperature_2m": 21.6,
                    "apparent_temperature": 22.1,
                    "relative_humidity_2m": 78,
                    "weather_code": 61,
                    "wind_speed_10m": 12.4
                  },
                  "daily": {
                    "time": ["2026-12-03", "2026-12-04"],
                    "weather_code": [61, 2],
                    "temperature_2m_max": [23.4, 25.0],
                    "temperature_2m_min": [18.2, 19.1],
                    "precipitation_probability_max": [80, 20]
                  }
                }
                """.trimIndent(),
            ),
        )
        val client = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/"))

        val result = client.getWeather("台灣台北", days = 2)

        assertTrue(result is WeatherLookupResult.Found)
        val summary = (result as WeatherLookupResult.Found).summary
        assertTrue(summary.contains("台灣"))
        assertTrue(summary.contains("台北"))
        assertTrue(summary.contains("小雨"))
        assertTrue(summary.contains("氣溫 22°C"))
        assertTrue(summary.contains("2026-12-03：小雨，18～23°C，降雨機率 80%"))
        assertTrue(summary.contains("2026-12-04：局部多雲，19～25°C，降雨機率 20%"))

        val geoReq = server.takeRealRequest()
        assertEquals("/v1/search", geoReq.requestUrl!!.encodedPath)
        assertEquals("台北", geoReq.requestUrl!!.queryParameter("name"))

        val forecastReq = server.takeRealRequest()
        assertEquals("/v1/forecast", forecastReq.requestUrl!!.encodedPath)
        assertEquals("25.0478", forecastReq.requestUrl!!.queryParameter("latitude"))
        assertEquals("121.5319", forecastReq.requestUrl!!.queryParameter("longitude"))
    }

    @Test
    fun `falls back by stripping trailing administrative suffix when full city name misses`() = runTest {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "results": [
                    {"name":"台中","country":"台灣","country_code":"TW","latitude":24.1477,"longitude":120.6736}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "current": {"temperature_2m": 24.0, "weather_code": 0}
                }
                """.trimIndent(),
            ),
        )
        val client = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/"))

        val result = client.getWeather("台中市", country = "台灣")

        assertTrue(result is WeatherLookupResult.Found)
        assertTrue((result as WeatherLookupResult.Found).summary.contains("晴朗"))
        assertEquals("台中市", server.takeRealRequest().requestUrl!!.queryParameter("name"))
        assertEquals("台中", server.takeRealRequest().requestUrl!!.queryParameter("name"))
    }

    @Test
    fun `returns NotFound when geocoding has no results`() = runTest {
        server.enqueue(MockResponse().setBody("{}"))
        val client = OpenMeteoWeatherClient(httpClient, server.url("/"), server.url("/"))

        assertEquals(WeatherLookupResult.NotFound("火星基地"), client.getWeather("火星基地"))
    }
}
