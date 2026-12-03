package com.va.voiceassistant.llm

import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 組合送給 LLM 的 system instruction：在既有系統提示詞後附加裝置當下日期、星期、時間與時區，
 * 讓模型能正確回答日期／時間並換算相對日期（如「昨天」「下週」），必要時也附帶即時查詢工具指引。
 */
object SystemPromptBuilder {
    private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun build(
        baseInstruction: String,
        now: ZonedDateTime = ZonedDateTime.now(),
        includeLiveToolsGuidance: Boolean = false,
    ): String {
        val parts = mutableListOf<String>()
        val trimmedBase = baseInstruction.trim()
        if (trimmedBase.isNotEmpty()) {
            parts += trimmedBase
        }
        val weekday = formatWeekday(now.dayOfWeek)
        val offset = formatOffset(now)
        val zoneId = now.zone.id
        parts += "目前裝置時間：${now.format(DATE_TIME_FORMATTER)}（$weekday），時區 $zoneId（$offset）。"
        if (includeLiveToolsGuidance) {
            parts += "需要查詢最新新聞、近期事件或即時動態時，請呼叫 search_news 工具後再整理回答。" +
                "詢問天氣時請呼叫 get_weather 工具；若使用者沒有提供城市或地點名稱，請直接回覆無法取得地點，請使用者告知想查詢的城市（例如台灣台北），不要自行猜測城市或捏造天氣。"
        }
        return parts.joinToString("\n")
    }

    private fun formatWeekday(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "星期一"
        DayOfWeek.TUESDAY -> "星期二"
        DayOfWeek.WEDNESDAY -> "星期三"
        DayOfWeek.THURSDAY -> "星期四"
        DayOfWeek.FRIDAY -> "星期五"
        DayOfWeek.SATURDAY -> "星期六"
        DayOfWeek.SUNDAY -> "星期日"
    }

    private fun formatOffset(now: ZonedDateTime): String {
        val id = now.offset.id
        return if (id == "Z") "UTC+00:00" else "UTC$id"
    }
}
