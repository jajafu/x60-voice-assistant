package com.va.voiceassistant.data

data class AssistantSettings(
    val autoStartListening: Boolean = false,
    val wakePhrase: String = DEFAULT_WAKE_PHRASE,
    val wakeAcknowledgement: String = DEFAULT_WAKE_ACKNOWLEDGEMENT,
    val wakeAudioSource: String = DEFAULT_WAKE_AUDIO_SOURCE,
    val wakeSoftwareAgcEnabled: Boolean = DEFAULT_WAKE_SOFTWARE_AGC_ENABLED,
    val baseUrl: String = DEFAULT_LLM_BASE_URL,
    val model: String = DEFAULT_LLM_MODEL,
    val endpoint: String = DEFAULT_LLM_ENDPOINT,
    val streaming: Boolean = true,
    val temperature: Double = 0.3,
    val maxOutputTokens: Int = 512,
    val connectTimeoutSeconds: Int = 10,
    val readTimeoutSeconds: Int = 45,
    val contextTurns: Int = 6,
    val systemInstruction: String = DEFAULT_SYSTEM_INSTRUCTION,
    val waitForSpeechMs: Long = 5_000,
    val minSpeechMs: Long = 250,
    val trailingSilenceMs: Long = 800,
    val maxUtteranceMs: Long = 20_000,
    val followUpSeconds: Int = DEFAULT_FOLLOW_UP_SECONDS,
    val audioResumeDelayMs: Long = 300,
    val musicAppName: String = DEFAULT_MUSIC_APP_NAME,
    val musicPackageName: String = DEFAULT_MUSIC_PACKAGE_NAME,
    val musicServiceName: String = DEFAULT_MUSIC_SERVICE_NAME,
    val navAppName: String = DEFAULT_NAV_APP_NAME,
    val navPackageName: String = DEFAULT_NAV_PACKAGE_NAME,
    val llmCorrectionEnabled: Boolean = DEFAULT_LLM_CORRECTION_ENABLED,
    val ttsEngine: String = "",
    val ttsVoice: String = "",
    val ttsVolume: Float = DEFAULT_TTS_VOLUME,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val bargeInEnabled: Boolean = DEFAULT_BARGE_IN_ENABLED,
    val themeMode: String = THEME_MODE_SYSTEM,
    val connectionVerified: Boolean = false,
    val scheduleEnabled: Boolean = false,
    val scheduleStartMinutes: Int = DEFAULT_SCHEDULE_START_MINUTES,
    val scheduleStopMinutes: Int = DEFAULT_SCHEDULE_STOP_MINUTES,
) {
    val wakePhrases: List<String>
        get() = parseWakePhrases(wakePhrase).ifEmpty { listOf(DEFAULT_WAKE_PHRASE) }

    val primaryWakePhrase: String
        get() = wakePhrases.first()

    fun normalized(): AssistantSettings = copy(
        wakePhrase = normalizeWakePhrase(wakePhrase),
        wakeAcknowledgement = wakeAcknowledgement.trim()
            .ifBlank { DEFAULT_WAKE_ACKNOWLEDGEMENT }
            .take(MAX_WAKE_ACKNOWLEDGEMENT_LENGTH),
        wakeAudioSource = when (wakeAudioSource) {
            WAKE_AUDIO_SOURCE_MIC,
            WAKE_AUDIO_SOURCE_VOICE_RECOGNITION,
            WAKE_AUDIO_SOURCE_UNPROCESSED,
            -> wakeAudioSource
            else -> DEFAULT_WAKE_AUDIO_SOURCE
        },
        temperature = temperature.coerceIn(TEMPERATURE_RANGE),
        maxOutputTokens = maxOutputTokens.coerceIn(MAX_OUTPUT_TOKENS_RANGE),
        connectTimeoutSeconds = connectTimeoutSeconds.coerceIn(CONNECT_TIMEOUT_SECONDS_RANGE),
        readTimeoutSeconds = readTimeoutSeconds.coerceIn(READ_TIMEOUT_SECONDS_RANGE),
        contextTurns = contextTurns.coerceIn(CONTEXT_TURNS_RANGE),
        waitForSpeechMs = waitForSpeechMs.coerceIn(WAIT_FOR_SPEECH_MS_RANGE),
        minSpeechMs = minSpeechMs.coerceIn(MIN_SPEECH_MS_RANGE),
        trailingSilenceMs = trailingSilenceMs.coerceIn(TRAILING_SILENCE_MS_RANGE),
        maxUtteranceMs = maxUtteranceMs.coerceIn(MAX_UTTERANCE_MS_RANGE),
        followUpSeconds = followUpSeconds.coerceIn(FOLLOW_UP_SECONDS_RANGE),
        audioResumeDelayMs = audioResumeDelayMs.coerceIn(AUDIO_RESUME_DELAY_MS_RANGE),
        musicAppName = musicAppName.trim().take(100),
        musicPackageName = musicPackageName.trim().take(200),
        musicServiceName = musicServiceName.trim().take(300),
        navAppName = navAppName.trim().take(100),
        navPackageName = navPackageName.trim().take(200),
        ttsEngine = ttsEngine.trim().take(MAX_TTS_IDENTIFIER_LENGTH),
        ttsVoice = ttsVoice.trim().take(MAX_TTS_IDENTIFIER_LENGTH),
        ttsVolume = ttsVolume.coerceIn(TTS_VOLUME_RANGE),
        speechRate = speechRate.coerceIn(SPEECH_RATE_RANGE),
        pitch = pitch.coerceIn(PITCH_RANGE),
        scheduleStartMinutes = scheduleStartMinutes.coerceIn(SCHEDULE_MINUTES_RANGE),
        scheduleStopMinutes = scheduleStopMinutes.coerceIn(SCHEDULE_MINUTES_RANGE),
        themeMode = when (themeMode) {
            THEME_MODE_LIGHT, THEME_MODE_DARK -> themeMode
            else -> THEME_MODE_SYSTEM
        },
    )

    companion object {
        const val DEFAULT_WAKE_PHRASE = "小助手"
        const val MAX_WAKE_PHRASE_LENGTH = 8
        const val MAX_WAKE_PHRASE_COUNT = 5
        const val WAKE_PHRASE_SEPARATOR = "、"
        private val WAKE_PHRASE_SPLIT_REGEX = Regex("[、,，/／;；\\s]+")

        fun parseWakePhrases(raw: String): List<String> = raw
            .split(WAKE_PHRASE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        fun normalizeWakePhrase(raw: String): String {
            val phrases = parseWakePhrases(raw)
                .map { it.take(MAX_WAKE_PHRASE_LENGTH) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_WAKE_PHRASE_COUNT)
            return if (phrases.isEmpty()) DEFAULT_WAKE_PHRASE else phrases.joinToString(WAKE_PHRASE_SEPARATOR)
        }
        const val DEFAULT_WAKE_ACKNOWLEDGEMENT = "我在"
        const val MAX_WAKE_ACKNOWLEDGEMENT_LENGTH = 20
        const val WAKE_AUDIO_SOURCE_MIC = "MIC"
        const val WAKE_AUDIO_SOURCE_VOICE_RECOGNITION = "VOICE_RECOGNITION"
        const val WAKE_AUDIO_SOURCE_UNPROCESSED = "UNPROCESSED"
        /** 喚醒階段預設使用一般麥克風，較符合遠場收音需求；裝置初始化失敗會自動回退。 */
        const val DEFAULT_WAKE_AUDIO_SOURCE = WAKE_AUDIO_SOURCE_MIC
        /** 喚醒階段預設啟用軟體動態增益控制（AGC），提升遠距離或低音量喚醒成功率。 */
        const val DEFAULT_WAKE_SOFTWARE_AGC_ENABLED = true
        /** 預設 LLM 端點採用 Agnes AI（相容 OpenAI Chat Completions；agnes-2.5-flash 將於 2026/11/30 停用）。 */
        const val DEFAULT_LLM_BASE_URL = "https://apihub.agnes-ai.com/v1"
        const val DEFAULT_LLM_MODEL = "agnes-3.0-flash"
        const val DEFAULT_LLM_ENDPOINT = "/chat/completions"
        const val AGNES_CONSOLE_URL = "https://agnes-ai.com"
        const val DEFAULT_MUSIC_APP_NAME = "MusicCabin"
        const val DEFAULT_MUSIC_PACKAGE_NAME = "com.jajafu.musiccabin"
        const val DEFAULT_MUSIC_SERVICE_NAME = "com.metrolist.music.playback.MusicService"

        /**
         * 導航 App 預設為 Google 地圖。已於 2026-09-30 於測試手機（當時為 vivo X60，Android 13）確認
         * `https://www.google.com/maps/dir/?api=1&destination=<地點>` 可直達路線預覽頁。
         * 高德地圖（`androidamap://route/plan/?dname=`）已實測可用但需多一次選點，尚未納入本輪。
         */
        const val DEFAULT_NAV_APP_NAME = "Google 地圖"
        const val DEFAULT_NAV_PACKAGE_NAME = "com.google.android.apps.maps"

        /**
         * 同音錯字的 LLM 校正總開關（Issue #24；1.0.16 起辨識以系統語音為準，校正對所有逐字稿生效）。
         * 開啟時本機 Router 全 miss 才多打一次 LLM，關閉即回舊行為不上網。
         */
        const val DEFAULT_LLM_CORRECTION_ENABLED = true

        /**
         * TTS 輸出的增益（0.0–2.0）。透過 AudioTrack + LoudnessEnhancer／軟體軟限幅實現，
         * 1.0 為原始電平，超過 1.0 會實際放大響度並做平滑防破音。
         */
        const val DEFAULT_TTS_VOLUME = 1.0f
        /** 朗讀或思考期間是否持續以 KWS 監聽插話喚醒詞；預設開啟以維持既有行為。 */
        const val DEFAULT_BARGE_IN_ENABLED = true
        const val MAX_TTS_IDENTIFIER_LENGTH = 200

        /**
         * 外觀模式：畫面顏色跟著手機系統、或強制日間／夜間。
         * 只有 system/light/dark 三個合法值，其他值在 normalized() 會退回 system，
         * 預設 system 維持既有行為（畫面跟著系統日夜模式切換）。
         */
        const val THEME_MODE_SYSTEM = "system"
        const val THEME_MODE_LIGHT = "light"
        const val THEME_MODE_DARK = "dark"

        /**
         * 每日定時啟停（使用者 2026-11-03 核准）：只做每天固定 HH:MM 啟動／停止，
         * 不做每週／每月。分鐘數 0–1439；啟動與停止設同一時間視為無效不排程
         * （`VoiceSchedulePlanner.isValid`）。預設 08:00 啟動、22:00 停止。
         */
        const val DEFAULT_SCHEDULE_START_MINUTES = 8 * 60
        const val DEFAULT_SCHEDULE_STOP_MINUTES = 22 * 60
        val SCHEDULE_MINUTES_RANGE = 0..(24 * 60 - 1)

        /**
         * 喚醒詞開啟新一輪時會清除對話歷史，只有這個視窗內的追問才帶著上一輪。
         * 預設 0 秒（關閉回答後追問）：回答結束即回到待命並恢復媒體播放，需要追問時可在設定頁調為 1–30 秒。
         */
        const val DEFAULT_FOLLOW_UP_SECONDS = 0
        const val DEFAULT_SYSTEM_INSTRUCTION = """使用繁體中文口語回答。先回答重點，50字以內，有必要我會再補充請你說明。
回答將由語音朗讀，避免 Markdown格式碼、emoji、表格、過多符號、網址與太長的清單。記得移除所有引用標記或引用來源。
若答案很長，先提供簡短版本，再詢問是否要繼續。
不知道時直接說明，不要捏造資料。"""

        // 設定頁顯示的上下限、欄位驗證與 normalized() 的夾限共用同一組常數。
        val TEMPERATURE_RANGE = 0.0..2.0
        val MAX_OUTPUT_TOKENS_RANGE = 16..4_096
        val CONNECT_TIMEOUT_SECONDS_RANGE = 3..30
        val READ_TIMEOUT_SECONDS_RANGE = 10..120
        val CONTEXT_TURNS_RANGE = 0..12
        val FOLLOW_UP_SECONDS_RANGE = 0..30
        val WAIT_FOR_SPEECH_MS_RANGE = 3_000L..10_000L
        val MIN_SPEECH_MS_RANGE = 150L..600L
        val TRAILING_SILENCE_MS_RANGE = 500L..1_500L
        val MAX_UTTERANCE_MS_RANGE = 10_000L..60_000L
        val AUDIO_RESUME_DELAY_MS_RANGE = 250L..500L
        val TTS_VOLUME_RANGE = 0.0f..2.0f
        val SPEECH_RATE_RANGE = 0.5f..2.0f
        val PITCH_RANGE = 0.5f..2.0f
        val WAIT_FOR_SPEECH_SECONDS_RANGE =
            (WAIT_FOR_SPEECH_MS_RANGE.first / 1_000.0)..(WAIT_FOR_SPEECH_MS_RANGE.last / 1_000.0)
        val MAX_UTTERANCE_SECONDS_RANGE =
            (MAX_UTTERANCE_MS_RANGE.first / 1_000.0)..(MAX_UTTERANCE_MS_RANGE.last / 1_000.0)
    }
}
