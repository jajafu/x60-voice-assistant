package com.va.voiceassistant.tts

data class TtsStatus(
    val available: Boolean,
    val engine: String = "—",
    val voice: String = "—",
    val locale: String = "—",
    val message: String = "",
)

interface SpeechOutputEngine : AutoCloseable {
    suspend fun initialize(): TtsStatus
    /** 預先合成常用短語（例如喚醒回覆「我在」）並留在記憶體，縮短喚醒後的播報延遲。 */
    suspend fun prewarmPhrase(text: String) = Unit
    suspend fun speak(text: String)
    /** 開始一整輪連續朗讀（可跨多句共用同一次 Audio Focus，避免句間焦點閃爍）。 */
    fun beginSpeakingSession() = Unit
    /** 結束整輪連續朗讀並釋放 Audio Focus。 */
    fun endSpeakingSession() = Unit
    fun stop()
    override fun close()
}

class TtsException(message: String, cause: Throwable? = null) : Exception(message, cause)
