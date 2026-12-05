package com.va.voiceassistant.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeAudioGainProcessorTest {
    @Test
    fun `quiet speech above room ambient noise is smoothly boosted`() {
        val processor = WakeAudioGainProcessor()
        // 模擬安靜房間先有穩定輕微底噪（RMS ~0.006）
        repeat(60) {
            processor.processInPlace(sineFrame(amplitude = 0.0085f))
        }
        assertTrue("Steady room ambient should not stay boosted", processor.currentGain < 1.2f)

        // 1 公尺外說話（amplitude 0.03, RMS ~0.021）應平滑放大
        var lastRms = 0f
        repeat(20) {
            val frame = sineFrame(amplitude = 0.03f)
            processor.processInPlace(frame)
            lastRms = rms(frame)
        }
        assertTrue("Expected gain > 3.0f for 1m speech, was ${processor.currentGain}", processor.currentGain > 3.0f)
        assertTrue("Expected boosted RMS near target, was $lastRms", lastRms > 0.08f)
    }

    @Test
    fun `steady car cabin noise adapts noise floor and is not amplified to max gain`() {
        val processor = WakeAudioGainProcessor()
        // 模擬車內持續路噪（amplitude 0.056, RMS ~0.04），連續 6 秒（300 幀）
        repeat(300) {
            processor.processInPlace(sineFrame(amplitude = 0.056f))
        }
        assertTrue(
            "Adaptive noise floor should track car noise, was ${processor.noiseFloorRms}",
            processor.noiseFloorRms > 0.03f,
        )
        assertTrue(
            "Gain should settle back near 1.0x under steady car noise, was ${processor.currentGain}",
            processor.currentGain < 1.25f,
        )

        // 在車內路噪上開口說話（amplitude 0.14, RMS ~0.10）仍可小幅適度增益
        repeat(10) {
            processor.processInPlace(sineFrame(amplitude = 0.14f))
        }
        assertTrue(
            "Voice rising above car noise should receive moderate boost, was ${processor.currentGain}",
            processor.currentGain > 1.15f,
        )
    }

    @Test
    fun `sudden close-up speech after boosted gain does not clip on the first frame`() {
        val processor = WakeAudioGainProcessor()
        // 先以安靜房間底噪穩定，再以微弱語音把增益拉高
        repeat(40) { processor.processInPlace(sineFrame(amplitude = 0.006f)) }
        repeat(20) { processor.processInPlace(sineFrame(amplitude = 0.025f)) }
        val boostedGain = processor.currentGain
        assertTrue("Expected high gain before loud onset, was $boostedGain", boostedGain > 3.5f)

        // 突然近距離大聲說「小」字（amplitude 0.80）：本幀應立即壓低增益且不發生削波方波
        val loudFrame = sineFrame(amplitude = 0.80f)
        processor.processInPlace(loudFrame)

        assertEquals(
            "Instant attack should immediately drop gain to unity on loud frame",
            1.0f,
            processor.currentGain,
            0.01f,
        )
        var maxSample = 0f
        for (sample in loudFrame) {
            val mag = abs(sample)
            if (mag > maxSample) maxSample = mag
        }
        assertTrue(
            "Peak limiter should prevent clipping on the very first loud frame, peak=$maxSample",
            maxSample <= WakeAudioGainProcessor.DEFAULT_PEAK_LIMIT + 0.01f,
        )
    }

    @Test
    fun `silence below min noise floor is never amplified`() {
        val processor = WakeAudioGainProcessor()
        repeat(30) {
            processor.processInPlace(sineFrame(amplitude = 0.001f))
        }
        assertEquals(1.0f, processor.currentGain, 0.01f)
    }

    @Test
    fun `gain is capped at maxGain and reset restores gain and noise floor`() {
        val processor = WakeAudioGainProcessor(maxGain = 5.0f)
        repeat(50) { processor.processInPlace(sineFrame(amplitude = 0.004f)) }
        repeat(40) { processor.processInPlace(sineFrame(amplitude = 0.02f)) }
        assertTrue(processor.currentGain <= 5.0f + 0.001f)
        assertTrue(processor.currentGain > 4.0f)

        processor.reset()
        assertEquals(1.0f, processor.currentGain, 0.0f)
        assertEquals(
            WakeAudioGainProcessor.DEFAULT_INITIAL_NOISE_FLOOR_RMS,
            processor.noiseFloorRms,
            0.0001f,
        )
    }

    private fun sineFrame(amplitude: Float, samples: Int = AudioCaptureEngine.FRAME_SAMPLES): FloatArray =
        FloatArray(samples) { i -> (amplitude * sin(2.0 * PI * 440.0 * i / AudioCaptureEngine.SAMPLE_RATE_HZ)).toFloat() }

    private fun rms(samples: FloatArray): Float {
        var sum = 0.0
        for (s in samples) sum += s * s
        return sqrt(sum / samples.size).toFloat()
    }
}
