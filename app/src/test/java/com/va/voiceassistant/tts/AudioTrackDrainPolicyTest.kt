package com.va.voiceassistant.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioTrackDrainPolicyTest {
    @Test
    fun `completes immediately when playback head reaches total frames`() {
        assertEquals(
            AudioTrackDrainPolicy.Decision.COMPLETE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 6_400L,
                totalFrames = 6_400L,
                sampleRateHz = 16_000,
                elapsedMs = 380L,
                stalledMs = 0L,
                maxDrainMs = 800L,
            ),
        )
    }

    @Test
    fun `continues while playback head is still advancing below total frames`() {
        assertEquals(
            AudioTrackDrainPolicy.Decision.CONTINUE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 4_000L,
                totalFrames = 6_400L,
                sampleRateHz = 16_000,
                elapsedMs = 250L,
                stalledMs = 10L,
                maxDrainMs = 800L,
            ),
        )
    }

    @Test
    fun `never cuts off when playback head has not started advancing yet`() {
        // 模擬藍牙／車機 HAL 啟動延遲 300ms：playedFrames 仍為 0，即便已停滯很久也不可提前判完成。
        assertEquals(
            AudioTrackDrainPolicy.Decision.CONTINUE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 0L,
                totalFrames = 4_800L,
                sampleRateHz = 16_000,
                elapsedMs = 350L,
                stalledMs = 350L,
                maxDrainMs = 700L,
            ),
        )
    }

    @Test
    fun `never cuts off long utterance at 90 percent with one second remaining`() {
        // 回歸測試：10 秒長句在 90%（仍剩 1000ms）遇到 100ms HAL 回報停滯，絕不可截尾。
        assertEquals(
            AudioTrackDrainPolicy.Decision.CONTINUE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 144_000L,
                totalFrames = 160_000L,
                sampleRateHz = 16_000,
                elapsedMs = 200L,
                stalledMs = 100L,
                maxDrainMs = 1_500L,
            ),
        )
    }

    @Test
    fun `completes early when HAL stalls within final 80ms tail for stallGraceMs`() {
        // 短音訊剩餘 40ms（640 frames @ 16kHz）時播放頭卡住 80ms 不再前進：視為 HAL 尾端少報而完成。
        assertEquals(
            AudioTrackDrainPolicy.Decision.COMPLETE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 5_760L,
                totalFrames = 6_400L,
                sampleRateHz = 16_000,
                elapsedMs = 390L,
                stalledMs = 80L,
                maxDrainMs = 800L,
            ),
        )
    }

    @Test
    fun `continues when near tail stall has not lasted full stallGraceMs`() {
        assertEquals(
            AudioTrackDrainPolicy.Decision.CONTINUE,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 5_760L,
                totalFrames = 6_400L,
                sampleRateHz = 16_000,
                elapsedMs = 390L,
                stalledMs = 40L,
                maxDrainMs = 800L,
            ),
        )
    }

    @Test
    fun `times out when max drain budget exceeded`() {
        assertEquals(
            AudioTrackDrainPolicy.Decision.TIMED_OUT,
            AudioTrackDrainPolicy.evaluate(
                playedFrames = 1_000L,
                totalFrames = 6_400L,
                sampleRateHz = 16_000,
                elapsedMs = 700L,
                stalledMs = 0L,
                maxDrainMs = 700L,
            ),
        )
    }
}
