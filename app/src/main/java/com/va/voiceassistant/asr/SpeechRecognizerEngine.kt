package com.va.voiceassistant.asr

import com.va.voiceassistant.audio.AudioFrame

interface SpeechRecognizerEngine : AutoCloseable {
    val modelId: String

    /**
     * 引擎自己出麥克風收整句（系統語音辨識服務）才為真：聆聽期間共用 AudioRecord
     * 必須先停掉，由 `VoiceOrchestrator` 交棒給系統；非交棒引擎走音框路徑。
     */
    val takesOverMicrophone: Boolean get() = false

    /**
     * 在真正開始聆聽前（例如播放喚醒回覆「我在」期間）預先準備辨識資源（不可提前開啟麥克風）。
     * 預設無動作，由需要的引擎覆寫。
     */
    fun prepareSession() = Unit
    fun beginSession()
    /** 控制本輪聆聽就緒時是否播放提示音（非接管模式 Follow Up 使用者已開口時抑制，避免疊音）。 */
    fun setPlayReadyCue(enabled: Boolean) = Unit
    /**
     * 設定下一輪等待使用者開口的逾時上限（毫秒）；傳入 `null` 恢復引擎預設值。
     * 系統語音辨識直接接手 Follow Up 視窗時，會以此套用使用者設定的 `followUpSeconds`。
     */
    fun setWaitForSpeechTimeoutMs(timeoutMs: Long?) = Unit
    fun accept(frame: AudioFrame): String?
    fun finish(): AsrResult
    /** Cancels only an in-flight blocking request, without interrupting native decode. */
    fun cancelActiveRequest() = Unit
    fun cancel()
    override fun close()
}

data class AsrResult(
    val text: String,
    val audioDurationMs: Long,
    val recognitionDurationMs: Long,
    val realTimeFactor: Double,
    val finalLatencyMs: Long,
)
