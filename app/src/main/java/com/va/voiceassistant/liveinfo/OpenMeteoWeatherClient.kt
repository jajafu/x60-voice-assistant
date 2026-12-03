package com.va.voiceassistant.liveinfo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import kotlin.math.roundToInt

sealed interface WeatherLookupResult {
    data object MissingLocation : WeatherLookupResult
    data class NotFound(val requestedLocation: String) : WeatherLookupResult
    data class Found(val summary: String) : WeatherLookupResult
}

class OpenMeteoWeatherClient(
    private val client: OkHttpClient,
    private val geocodingBaseUrl: HttpUrl = DEFAULT_GEOCODING_BASE_URL,
    private val forecastBaseUrl: HttpUrl = DEFAULT_FORECAST_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun getWeather(
        city: String,
        country: String? = null,
        days: Int = DEFAULT_FORECAST_DAYS,
    ): WeatherLookupResult {
        val rawCity = city.trim()
        if (isMissingOrVagueLocation(rawCity)) {
            return WeatherLookupResult.MissingLocation
        }
        val (strippedCity, inferredCountry) = extractCountryPrefix(rawCity)
        val effectiveCountry = country?.trim()?.takeIf { it.isNotEmpty() } ?: inferredCountry
        val candidates = buildGeocodingCandidates(rawCity, strippedCity)
        var resolved: GeoPlace? = null
        for (candidate in candidates) {
            val places = geocode(candidate)
            if (places.isNotEmpty()) {
                resolved = selectBestPlace(places, effectiveCountry)
                break
            }
        }
        val place = resolved ?: return WeatherLookupResult.NotFound(rawCity)
        val forecastDays = days.coerceIn(1, MAX_FORECAST_DAYS)
        val forecastBody = client.awaitGetText(
            buildForecastUrl(place.latitude, place.longitude, forecastDays),
            ACCEPT_JSON,
        )
        return WeatherLookupResult.Found(formatForecast(place, forecastBody))
    }

    internal fun buildGeocodingUrl(name: String): HttpUrl = geocodingBaseUrl.newBuilder()
        .addPathSegments("v1/search")
        .addQueryParameter("name", name)
        .addQueryParameter("count", "5")
        .addQueryParameter("language", "zh")
        .addQueryParameter("format", "json")
        .build()

    internal fun buildForecastUrl(latitude: Double, longitude: Double, days: Int): HttpUrl =
        forecastBaseUrl.newBuilder()
            .addPathSegments("v1/forecast")
            .addQueryParameter("latitude", latitude.toString())
            .addQueryParameter("longitude", longitude.toString())
            .addQueryParameter(
                "current",
                "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m",
            )
            .addQueryParameter(
                "daily",
                "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
            )
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", days.toString())
            .build()

    private suspend fun geocode(name: String): List<GeoPlace> {
        val body = client.awaitGetText(buildGeocodingUrl(name), ACCEPT_JSON)
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val placeName = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val lat = (obj["latitude"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: return@mapNotNull null
            val lon = (obj["longitude"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: return@mapNotNull null
            if (placeName.isEmpty()) return@mapNotNull null
            GeoPlace(
                name = placeName,
                admin1 = (obj["admin1"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                country = (obj["country"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                countryCode = (obj["country_code"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase(),
                latitude = lat,
                longitude = lon,
            )
        }
    }

    private fun selectBestPlace(places: List<GeoPlace>, countryHint: String?): GeoPlace {
        if (countryHint.isNullOrBlank()) return places.first()
        val normalizedHint = countryHint.trim().lowercase()
        val targetCode = COUNTRY_CODE_HINTS[normalizedHint]
        if (targetCode != null) {
            places.firstOrNull { it.countryCode == targetCode }?.let { return it }
        }
        places.firstOrNull { place ->
            place.country?.lowercase()?.contains(normalizedHint) == true ||
                place.countryCode?.lowercase() == normalizedHint
        }?.let { return it }
        return places.first()
    }

    internal fun formatForecast(place: GeoPlace, forecastJson: String): String {
        val root = json.parseToJsonElement(forecastJson).jsonObject
        val locationLabel = buildLocationLabel(place)
        val sb = StringBuilder("地點：$locationLabel")
        var hasWeatherData = false

        val current = root["current"] as? JsonObject
        if (current != null) {
            val temp = (current["temperature_2m"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
            val apparent = (current["apparent_temperature"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
            val humidity = (current["relative_humidity_2m"] as? JsonPrimitive)?.intOrNull
            val code = (current["weather_code"] as? JsonPrimitive)?.intOrNull
            val wind = (current["wind_speed_10m"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
            val parts = mutableListOf<String>()
            code?.let { parts += describeWmoCode(it) }
            temp?.let { parts += "氣溫 ${formatTemp(it)}°C" }
            apparent?.let { parts += "體感 ${formatTemp(it)}°C" }
            humidity?.let { parts += "濕度 $it%" }
            wind?.let { parts += "風速 ${it.roundToInt()} km/h" }
            if (parts.isNotEmpty()) {
                hasWeatherData = true
                sb.append("\n目前天氣：").append(parts.joinToString("，"))
            }
        }

        val daily = root["daily"] as? JsonObject
        if (daily != null) {
            val times = (daily["time"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val codes = (daily["weather_code"] as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull }.orEmpty()
            val maxTemps = (daily["temperature_2m_max"] as? JsonArray)
                ?.map { (it as? JsonPrimitive)?.doubleOrNull?.takeIf { d -> d.isFinite() } }.orEmpty()
            val minTemps = (daily["temperature_2m_min"] as? JsonArray)
                ?.map { (it as? JsonPrimitive)?.doubleOrNull?.takeIf { d -> d.isFinite() } }.orEmpty()
            val rainProbs = (daily["precipitation_probability_max"] as? JsonArray)
                ?.map { (it as? JsonPrimitive)?.intOrNull }.orEmpty()
            if (times.isNotEmpty()) {
                val dailyLines = mutableListOf<String>()
                times.forEachIndexed { idx, date ->
                    val desc = codes.getOrNull(idx)?.let(::describeWmoCode)
                    val min = minTemps.getOrNull(idx)?.let(::formatTemp)
                    val max = maxTemps.getOrNull(idx)?.let(::formatTemp)
                    val rain = rainProbs.getOrNull(idx)
                    val dayParts = mutableListOf<String>()
                    desc?.let { dayParts += it }
                    if (min != null && max != null) {
                        dayParts += "${min}～${max}°C"
                    }
                    rain?.let { dayParts += "降雨機率 $it%" }
                    if (dayParts.isNotEmpty()) {
                        dailyLines += "- $date：${dayParts.joinToString("，")}"
                    }
                }
                if (dailyLines.isNotEmpty()) {
                    hasWeatherData = true
                    sb.append("\n每日預報：\n").append(dailyLines.joinToString("\n"))
                }
            }
        }
        if (!hasWeatherData) {
            sb.append("\n目前查無此地點的即時氣象數據。")
        }
        return sb.toString()
    }

    private fun buildLocationLabel(place: GeoPlace): String {
        val parts = mutableListOf<String>()
        place.country?.let { parts += it }
        if (!place.admin1.isNullOrBlank() && place.admin1 != place.name) {
            parts += place.admin1
        }
        parts += place.name
        return parts.distinct().joinToString(" ")
    }

    private fun formatTemp(value: Double): String = value.roundToInt().toString()

    internal data class GeoPlace(
        val name: String,
        val admin1: String?,
        val country: String?,
        val countryCode: String?,
        val latitude: Double,
        val longitude: Double,
    )

    companion object {
        val DEFAULT_GEOCODING_BASE_URL: HttpUrl = "https://geocoding-api.open-meteo.com/".toHttpUrl()
        val DEFAULT_FORECAST_BASE_URL: HttpUrl = "https://api.open-meteo.com/".toHttpUrl()
        private const val ACCEPT_JSON = "application/json"
        private const val DEFAULT_FORECAST_DAYS = 3
        private const val MAX_FORECAST_DAYS = 7

        internal fun isMissingOrVagueLocation(raw: String): Boolean {
            if (raw.isBlank()) return true
            val normalized = raw.trim().lowercase()
            return normalized in VAGUE_LOCATIONS
        }

        internal fun extractCountryPrefix(rawCity: String): Pair<String, String?> {
            val trimmed = rawCity.trim()
            for (prefix in COUNTRY_PREFIXES) {
                if (trimmed.startsWith(prefix) && trimmed.length > prefix.length) {
                    val rest = trimmed.removePrefix(prefix).trimStart(' ', ',', '，', '、', '的', '省')
                    if (rest.isNotEmpty()) {
                        return rest to prefix
                    }
                }
            }
            return trimmed to null
        }

        internal fun buildGeocodingCandidates(rawCity: String, strippedCity: String): List<String> {
            val candidates = LinkedHashSet<String>()
            if (strippedCity != rawCity) {
                candidates += strippedCity
                stripAdminSuffix(strippedCity)?.let { candidates += it }
                candidates += rawCity
            } else {
                candidates += rawCity
                stripAdminSuffix(rawCity)?.let { candidates += it }
            }
            return candidates.toList()
        }

        private fun stripAdminSuffix(name: String): String? {
            if (name.length < 3) return null
            val last = name.last()
            return if (last in ADMIN_SUFFIXES) name.dropLast(1) else null
        }

        internal fun describeWmoCode(code: Int): String = when (code) {
            0 -> "晴朗"
            1 -> "大致晴朗"
            2 -> "局部多雲"
            3 -> "陰天"
            45, 48 -> "有霧"
            51 -> "小毛毛雨"
            53 -> "毛毛雨"
            55 -> "較強毛毛雨"
            56, 57 -> "凍毛毛雨"
            61 -> "小雨"
            63 -> "中雨"
            65 -> "大雨"
            66, 67 -> "凍雨"
            71 -> "小雪"
            73 -> "中雪"
            75 -> "大雪"
            77 -> "雪粒"
            80 -> "短暫陣雨"
            81 -> "陣雨"
            82 -> "強陣雨"
            85, 86 -> "陣雪"
            95 -> "雷雨"
            96, 99 -> "雷雨夾帶冰雹"
            else -> "天氣代碼 $code"
        }

        private val VAGUE_LOCATIONS = setOf(
            "current",
            "current location",
            "local",
            "here",
            "my location",
            "unknown",
            "unspecified",
            "null",
            "none",
            "n/a",
            "我的位置",
            "目前位置",
            "現在位置",
            "當前位置",
            "這裡",
            "這裏",
            "本地",
            "當地",
            "附近",
            "未提供",
            "未指定",
            "未知",
            "不知道",
        )

        private val COUNTRY_PREFIXES = listOf(
            "中華民國",
            "台灣",
            "臺灣",
            "日本",
            "韓國",
            "南韓",
            "中國",
            "美國",
            "英國",
            "香港",
            "澳門",
            "新加坡",
            "馬來西亞",
            "澳洲",
            "加拿大",
            "法國",
            "德國",
        )

        private val ADMIN_SUFFIXES = setOf('市', '縣', '區', '鎮', '鄉')

        private val COUNTRY_CODE_HINTS = mapOf(
            "台灣" to "TW",
            "臺灣" to "TW",
            "中華民國" to "TW",
            "taiwan" to "TW",
            "tw" to "TW",
            "日本" to "JP",
            "japan" to "JP",
            "jp" to "JP",
            "韓國" to "KR",
            "南韓" to "KR",
            "korea" to "KR",
            "south korea" to "KR",
            "kr" to "KR",
            "中國" to "CN",
            "china" to "CN",
            "cn" to "CN",
            "香港" to "HK",
            "hong kong" to "HK",
            "hk" to "HK",
            "澳門" to "MO",
            "macau" to "MO",
            "mo" to "MO",
            "美國" to "US",
            "usa" to "US",
            "united states" to "US",
            "us" to "US",
            "英國" to "GB",
            "uk" to "GB",
            "united kingdom" to "GB",
            "gb" to "GB",
            "新加坡" to "SG",
            "singapore" to "SG",
            "sg" to "SG",
            "馬來西亞" to "MY",
            "malaysia" to "MY",
            "my" to "MY",
            "澳洲" to "AU",
            "australia" to "AU",
            "au" to "AU",
            "加拿大" to "CA",
            "canada" to "CA",
            "ca" to "CA",
            "法國" to "FR",
            "france" to "FR",
            "fr" to "FR",
            "德國" to "DE",
            "germany" to "DE",
            "de" to "DE",
        )
    }
}
