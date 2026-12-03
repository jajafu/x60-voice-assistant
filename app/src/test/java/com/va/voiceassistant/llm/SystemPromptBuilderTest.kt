package com.va.voiceassistant.llm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SystemPromptBuilderTest {
    @Test
    fun `appends formatted device date weekday time and timezone`() {
        val now = ZonedDateTime.of(2026, 12, 3, 8, 25, 0, 0, ZoneId.of("Asia/Taipei"))

        val prompt = SystemPromptBuilder.build(
            baseInstruction = "請使用繁體中文回答。",
            now = now,
            includeLiveToolsGuidance = false,
        )

        assertTrue(prompt.startsWith("請使用繁體中文回答。"))
        assertTrue(prompt.contains("目前裝置時間：2026-12-03 08:25（星期四），時區 Asia/Taipei（UTC+08:00）。"))
        assertFalse(prompt.contains("search_news"))
        assertFalse(prompt.contains("get_weather"))
    }

    @Test
    fun `includes live tools guidance and missing weather location rule when enabled`() {
        val now = ZonedDateTime.of(2026, 12, 6, 14, 5, 0, 0, ZoneId.of("UTC"))

        val prompt = SystemPromptBuilder.build(
            baseInstruction = "簡短回答。",
            now = now,
            includeLiveToolsGuidance = true,
        )

        assertTrue(prompt.contains("2026-12-06 14:05（星期日），時區 UTC（UTC+00:00）。"))
        assertTrue(prompt.contains("search_news"))
        assertTrue(prompt.contains("get_weather"))
        assertTrue(prompt.contains("不要自行猜測城市"))
    }
}
