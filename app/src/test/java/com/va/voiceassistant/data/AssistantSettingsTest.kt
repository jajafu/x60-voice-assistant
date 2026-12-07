package com.va.voiceassistant.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantSettingsTest {
    @Test
    fun `llm defaults prefill Agnes AI base url model and endpoint`() {
        val defaults = AssistantSettings()
        assertEquals("https://apihub.agnes-ai.com/v1", defaults.baseUrl)
        assertEquals("agnes-3.0-flash", defaults.model)
        assertEquals("/chat/completions", defaults.endpoint)
    }

    @Test
    fun `llm transcript correction is enabled by default`() {
        assertEquals(true, AssistantSettings().llmCorrectionEnabled)
    }

    @Test
    fun `theme mode defaults to system and falls back to system on unknown values`() {
        assertEquals(AssistantSettings.THEME_MODE_SYSTEM, AssistantSettings().themeMode)
        assertEquals(
            AssistantSettings.THEME_MODE_SYSTEM,
            AssistantSettings(themeMode = "unknown").normalized().themeMode,
        )
        assertEquals(
            AssistantSettings.THEME_MODE_LIGHT,
            AssistantSettings(themeMode = AssistantSettings.THEME_MODE_LIGHT).normalized().themeMode,
        )
        assertEquals(
            AssistantSettings.THEME_MODE_DARK,
            AssistantSettings(themeMode = AssistantSettings.THEME_MODE_DARK).normalized().themeMode,
        )
    }

    @Test
    fun `follow up defaults to zero and clamps outside range`() {
        assertEquals(0, AssistantSettings().followUpSeconds)
        assertEquals(0, AssistantSettings(followUpSeconds = 0).normalized().followUpSeconds)
        assertEquals(0, AssistantSettings(followUpSeconds = -1).normalized().followUpSeconds)
        assertEquals(30, AssistantSettings(followUpSeconds = 31).normalized().followUpSeconds)
    }

    @Test
    fun `context turns accepts zero so questions can be sent without history`() {
        assertEquals(0, AssistantSettings(contextTurns = 0).normalized().contextTurns)
        assertEquals(AssistantSettings.CONTEXT_TURNS_RANGE.first, AssistantSettings(contextTurns = -1).normalized().contextTurns)
        assertEquals(AssistantSettings.CONTEXT_TURNS_RANGE.last, AssistantSettings(contextTurns = 13).normalized().contextTurns)
    }

    /**
     * issue #9：設定頁顯示的上下限改用 [AssistantSettings] 的共用常數，這裡確認常數與
     * `normalized()` 的夾限一致，避免畫面驗證通過但存檔時被改掉。
     */
    /**
     * issue #14：TTS 音量預設 1.0（維持引擎預設值），範圍 0.0–2.0。
     * 0 是靜音，超過 1.0 可能破音，因此夾限必須兩端都成立。
     */
    @Test
    fun `tts volume defaults to the engine default and clamps both bounds`() {
        assertEquals(1.0f, AssistantSettings().ttsVolume, 0.0f)
        assertEquals(0.0f, AssistantSettings(ttsVolume = 0.0f).normalized().ttsVolume, 0.0f)
        assertEquals(2.0f, AssistantSettings(ttsVolume = 2.0f).normalized().ttsVolume, 0.0f)
        assertEquals(AssistantSettings.TTS_VOLUME_RANGE.start, AssistantSettings(ttsVolume = -1f).normalized().ttsVolume, 0.0f)
        assertEquals(
            AssistantSettings.TTS_VOLUME_RANGE.endInclusive,
            AssistantSettings(ttsVolume = 9f).normalized().ttsVolume,
            0.0f,
        )
    }

    @Test
    fun `tts engine and voice identifiers are length limited before persistence`() {
        val settings = AssistantSettings(ttsEngine = "a".repeat(500), ttsVoice = "b".repeat(500)).normalized()
        assertEquals(AssistantSettings.MAX_TTS_IDENTIFIER_LENGTH, settings.ttsEngine.length)
        assertEquals(AssistantSettings.MAX_TTS_IDENTIFIER_LENGTH, settings.ttsVoice.length)
    }

    @Test
    fun `declared ranges match normalized clamping at both bounds`() {
        AssistantSettings(
            temperature = AssistantSettings.TEMPERATURE_RANGE.endInclusive,
            maxOutputTokens = AssistantSettings.MAX_OUTPUT_TOKENS_RANGE.last,
            connectTimeoutSeconds = AssistantSettings.CONNECT_TIMEOUT_SECONDS_RANGE.last,
            readTimeoutSeconds = AssistantSettings.READ_TIMEOUT_SECONDS_RANGE.first,
            contextTurns = AssistantSettings.CONTEXT_TURNS_RANGE.first,
            followUpSeconds = AssistantSettings.FOLLOW_UP_SECONDS_RANGE.first,
            waitForSpeechMs = AssistantSettings.WAIT_FOR_SPEECH_MS_RANGE.first,
            minSpeechMs = AssistantSettings.MIN_SPEECH_MS_RANGE.last,
            trailingSilenceMs = AssistantSettings.TRAILING_SILENCE_MS_RANGE.first,
            maxUtteranceMs = AssistantSettings.MAX_UTTERANCE_MS_RANGE.last,
        ).let { atBounds ->
            assertEquals(atBounds, atBounds.normalized())
        }

        AssistantSettings(
            temperature = AssistantSettings.TEMPERATURE_RANGE.endInclusive + 0.1,
            maxOutputTokens = AssistantSettings.MAX_OUTPUT_TOKENS_RANGE.last + 1,
            connectTimeoutSeconds = AssistantSettings.CONNECT_TIMEOUT_SECONDS_RANGE.last + 1,
            readTimeoutSeconds = AssistantSettings.READ_TIMEOUT_SECONDS_RANGE.first - 1,
            contextTurns = AssistantSettings.CONTEXT_TURNS_RANGE.last + 1,
            followUpSeconds = AssistantSettings.FOLLOW_UP_SECONDS_RANGE.last + 1,
            waitForSpeechMs = AssistantSettings.WAIT_FOR_SPEECH_MS_RANGE.first - 1,
            minSpeechMs = AssistantSettings.MIN_SPEECH_MS_RANGE.last + 1,
            trailingSilenceMs = AssistantSettings.TRAILING_SILENCE_MS_RANGE.first - 1,
            maxUtteranceMs = AssistantSettings.MAX_UTTERANCE_MS_RANGE.first - 1,
        ).let { outside ->
            assertEquals(AssistantSettings.TEMPERATURE_RANGE.endInclusive, outside.normalized().temperature, 0.0)
            assertEquals(AssistantSettings.MAX_OUTPUT_TOKENS_RANGE.last, outside.normalized().maxOutputTokens)
            assertEquals(AssistantSettings.CONNECT_TIMEOUT_SECONDS_RANGE.last, outside.normalized().connectTimeoutSeconds)
            assertEquals(AssistantSettings.READ_TIMEOUT_SECONDS_RANGE.first, outside.normalized().readTimeoutSeconds)
            assertEquals(AssistantSettings.CONTEXT_TURNS_RANGE.last, outside.normalized().contextTurns)
            assertEquals(AssistantSettings.FOLLOW_UP_SECONDS_RANGE.last, outside.normalized().followUpSeconds)
            assertEquals(AssistantSettings.WAIT_FOR_SPEECH_MS_RANGE.first, outside.normalized().waitForSpeechMs)
            assertEquals(AssistantSettings.MIN_SPEECH_MS_RANGE.last, outside.normalized().minSpeechMs)
            assertEquals(AssistantSettings.TRAILING_SILENCE_MS_RANGE.first, outside.normalized().trailingSilenceMs)
            assertEquals(AssistantSettings.MAX_UTTERANCE_MS_RANGE.first, outside.normalized().maxUtteranceMs)
        }
    }

    @Test
    fun `music app identifiers are normalized for persistence`() {
        val settings = AssistantSettings(
            musicAppName = "  Spotify  ",
            musicPackageName = " com.spotify.music ",
            musicServiceName = " com.spotify.music.MediaService ",
        ).normalized()

        assertEquals("Spotify", settings.musicAppName)
        assertEquals("com.spotify.music", settings.musicPackageName)
        assertEquals("com.spotify.music.MediaService", settings.musicServiceName)
    }

    @Test
    fun `wake acknowledgement defaults and trims to a short spoken response`() {
        assertEquals(
            AssistantSettings.DEFAULT_WAKE_ACKNOWLEDGEMENT,
            AssistantSettings(wakeAcknowledgement = "   ").normalized().wakeAcknowledgement,
        )
        assertEquals(
            "我在",
            AssistantSettings(wakeAcknowledgement = "  我在  ").normalized().wakeAcknowledgement,
        )
        assertEquals(
            AssistantSettings.MAX_WAKE_ACKNOWLEDGEMENT_LENGTH,
            AssistantSettings(wakeAcknowledgement = "嗄".repeat(30)).normalized()
                .wakeAcknowledgement.length,
        )
    }

    @Test
    fun `wake audio source defaults to MIC and falls back to MIC on unknown values`() {
        val defaults = AssistantSettings()
        assertEquals(AssistantSettings.WAKE_AUDIO_SOURCE_MIC, defaults.wakeAudioSource)
        assertEquals(true, defaults.wakeSoftwareAgcEnabled)
        assertEquals(
            AssistantSettings.WAKE_AUDIO_SOURCE_MIC,
            AssistantSettings(wakeAudioSource = "unknown").normalized().wakeAudioSource,
        )
        assertEquals(
            AssistantSettings.WAKE_AUDIO_SOURCE_VOICE_RECOGNITION,
            AssistantSettings(wakeAudioSource = AssistantSettings.WAKE_AUDIO_SOURCE_VOICE_RECOGNITION)
                .normalized().wakeAudioSource,
        )
        assertEquals(
            AssistantSettings.WAKE_AUDIO_SOURCE_UNPROCESSED,
            AssistantSettings(wakeAudioSource = AssistantSettings.WAKE_AUDIO_SOURCE_UNPROCESSED)
                .normalized().wakeAudioSource,
        )
    }

    @Test
    fun `wake phrase supports multiple phrases with canonical separator and primary display`() {
        val settings = AssistantSettings(wakePhrase = " 夥計, 伙計 / 火雞 、 夥計 ").normalized()
        assertEquals("夥計、伙計、火雞", settings.wakePhrase)
        assertEquals(listOf("夥計", "伙計", "火雞"), settings.wakePhrases)
        assertEquals("夥計", settings.primaryWakePhrase)

        val capped = AssistantSettings(wakePhrase = "一二、二三、三四、四五、五六、六七").normalized()
        assertEquals(5, capped.wakePhrases.size)
        assertEquals("一二、二三、三四、四五、五六", capped.wakePhrase)

        assertEquals(
            AssistantSettings.DEFAULT_WAKE_PHRASE,
            AssistantSettings(wakePhrase = "  、 , ").normalized().wakePhrase,
        )
    }
}
