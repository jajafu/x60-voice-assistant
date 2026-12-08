package com.va.voiceassistant.tts

/**
 * `AudioTrack` 播畢排空（drain）的純邏輯判定，避免裝置 HAL 在尾端少報幾幀不推進
 * `playbackHeadPosition` 時一路乾等到逾時才釋放，同時保證長句與高延遲 HAL（藍牙／車機）絕不截尾。
 */
internal object AudioTrackDrainPolicy {
    enum class Decision {
        CONTINUE,
        COMPLETE,
        TIMED_OUT,
    }

    /** 預設近尾門檻（毫秒）：僅在剩餘未播音訊 <= 80 ms 且播放頭停滯時才視為 HAL 尾端少報。 */
    const val DEFAULT_NEAR_TAIL_MS = 80L

    /** 預設停滯寬限（毫秒）：大於常見 10–40 ms AudioFlinger／HAL 週期，避免誤判正常播音。 */
    const val DEFAULT_STALL_GRACE_MS = 80L

    /**
     * 依已播放幀數、總幀數、取樣率、經過時間與播放頭停滯時間決定是否結束排空等待：
     * - `playedFrames >= totalFrames`：已完整播畢，立即結束。
     * - `elapsedMs >= maxDrainMs`：達到硬逾時保護上限。
     * - `playedFrames > 0` 且剩餘音訊時長 `<= nearTailMs` 且連續停滯 `>= stallGraceMs`：
     *   部分 Android 裝置的 Audio HAL／重取樣器在短音訊結束後會停在 `totalFrames - N` 不再更新，
     *   於尾端 80 ms 內停滯即視為播畢提前退出，絕不在 `playedFrames == 0` 或長句中段截斷。
     */
    fun evaluate(
        playedFrames: Long,
        totalFrames: Long,
        sampleRateHz: Int,
        elapsedMs: Long,
        stalledMs: Long,
        maxDrainMs: Long,
        nearTailMs: Long = DEFAULT_NEAR_TAIL_MS,
        stallGraceMs: Long = DEFAULT_STALL_GRACE_MS,
    ): Decision {
        if (totalFrames <= 0L || playedFrames >= totalFrames) return Decision.COMPLETE
        if (elapsedMs >= maxDrainMs) return Decision.TIMED_OUT
        if (playedFrames > 0L && sampleRateHz > 0 && stalledMs >= stallGraceMs) {
            val remainingFrames = (totalFrames - playedFrames).coerceAtLeast(0L)
            val remainingAudioMs = (remainingFrames * 1_000L) / sampleRateHz.toLong()
            if (remainingAudioMs <= nearTailMs) {
                return Decision.COMPLETE
            }
        }
        return Decision.CONTINUE
    }
}
