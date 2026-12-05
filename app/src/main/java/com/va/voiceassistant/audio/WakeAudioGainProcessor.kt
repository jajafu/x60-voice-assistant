package com.va.voiceassistant.audio

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 喚醒階段專用的輕量自適應軟體動態增益控制（Software AGC）。
 * 針對 20 ms 浮點音訊幀（[-1, 1]）：
 * - 追蹤自適應底噪（下降快、上升慢），冷氣／電風扇／車內穩定底噪不持續放大；
 * - 僅在訊號明顯高於底噪（超過 [speechGateRatio]）時平滑放大微弱語音（上限 [maxGain]）；
 * - 突發近距離大聲或車內瞬間強音時即時壓低增益（instant attack）並以峰值保護避免開頭削波；
 * - 單幀內線性過渡增益並保留軟限幅作為最終防護，避免幀間接縫爆音。
 */
class WakeAudioGainProcessor(
    private val targetRms: Float = DEFAULT_TARGET_RMS,
    private val minNoiseFloorRms: Float = DEFAULT_MIN_NOISE_FLOOR_RMS,
    private val maxNoiseFloorRms: Float = DEFAULT_MAX_NOISE_FLOOR_RMS,
    private val initialNoiseFloorRms: Float = DEFAULT_INITIAL_NOISE_FLOOR_RMS,
    private val speechGateRatio: Float = DEFAULT_SPEECH_GATE_RATIO,
    private val minGain: Float = DEFAULT_MIN_GAIN,
    private val maxGain: Float = DEFAULT_MAX_GAIN,
    private val releaseAlpha: Float = DEFAULT_RELEASE_ALPHA,
    private val noiseDecayAlpha: Float = DEFAULT_NOISE_DECAY_ALPHA,
    private val noiseFloorRiseAlpha: Float = DEFAULT_NOISE_FLOOR_RISE_ALPHA,
    private val noiseFloorFallAlpha: Float = DEFAULT_NOISE_FLOOR_FALL_ALPHA,
    private val peakLimit: Float = DEFAULT_PEAK_LIMIT,
) {
    var currentGain: Float = minGain
        private set

    var noiseFloorRms: Float = initialNoiseFloorRms.coerceIn(minNoiseFloorRms, maxNoiseFloorRms)
        private set

    fun processInPlace(samples: FloatArray, length: Int = samples.size): Float {
        if (length <= 0) return currentGain
        val count = length.coerceAtMost(samples.size)
        var sumSquares = 0.0
        var peak = 0f
        for (i in 0 until count) {
            val s = samples[i]
            val mag = abs(s)
            if (mag > peak) peak = mag
            val d = s.toDouble()
            sumSquares += d * d
        }
        val rms = sqrt(sumSquares / count).toFloat()

        // 自適應底噪追蹤：環境變安靜時快速跟低，環境變吵時慢速上升（避免短句人聲拉高底噪）。
        val floorAlpha = if (rms < noiseFloorRms) noiseFloorFallAlpha else noiseFloorRiseAlpha
        noiseFloorRms = (noiseFloorRms + floorAlpha * (rms - noiseFloorRms))
            .coerceIn(minNoiseFloorRms, maxNoiseFloorRms)

        val prevGain = currentGain
        val peakLimitGain = if (peak > 0f) (peakLimit / peak).coerceAtLeast(minGain) else maxGain
        val speechDetected = rms >= noiseFloorRms * speechGateRatio

        val smoothedGain = if (!speechDetected) {
            prevGain + noiseDecayAlpha * (minGain - prevGain)
        } else {
            val desiredGain = (targetRms / rms).coerceIn(minGain, maxGain)
            if (desiredGain < prevGain) {
                // Instant attack：整幀資料已在手中，大聲時本幀直接降增益，避免開頭音節削波。
                desiredGain
            } else {
                prevGain + releaseAlpha * (desiredGain - prevGain)
            }
        }

        val endGain = min(smoothedGain, peakLimitGain).coerceIn(minGain, maxGain)
        val startGain = min(prevGain, peakLimitGain).coerceIn(minGain, maxGain)
        currentGain = endGain

        if (startGain != 1.0f || endGain != 1.0f) {
            val step = if (count > 1) (endGain - startGain) / (count - 1) else 0f
            var gain = startGain
            for (i in 0 until count) {
                samples[i] = softClip(samples[i] * gain)
                gain += step
            }
        }
        return endGain
    }

    fun reset() {
        currentGain = minGain
        noiseFloorRms = initialNoiseFloorRms.coerceIn(minNoiseFloorRms, maxNoiseFloorRms)
    }

    private fun softClip(sample: Float): Float {
        val magnitude = abs(sample)
        if (magnitude <= SOFT_CLIP_KNEE) return sample
        val sign = if (sample >= 0f) 1f else -1f
        val headroom = 1f - SOFT_CLIP_KNEE
        val excess = (magnitude - SOFT_CLIP_KNEE) / headroom
        return (sign * (SOFT_CLIP_KNEE + headroom * tanh(excess.toDouble()).toFloat()))
            .coerceIn(-1.0f, 1.0f)
    }

    companion object {
        const val DEFAULT_TARGET_RMS = 0.14f
        const val DEFAULT_MIN_NOISE_FLOOR_RMS = 0.004f
        const val DEFAULT_MAX_NOISE_FLOOR_RMS = 0.12f
        const val DEFAULT_INITIAL_NOISE_FLOOR_RMS = 0.010f
        const val DEFAULT_SPEECH_GATE_RATIO = 1.6f
        const val DEFAULT_MIN_GAIN = 1.0f
        const val DEFAULT_MAX_GAIN = 6.0f
        const val DEFAULT_RELEASE_ALPHA = 0.15f
        const val DEFAULT_NOISE_DECAY_ALPHA = 0.05f
        const val DEFAULT_NOISE_FLOOR_RISE_ALPHA = 0.008f
        const val DEFAULT_NOISE_FLOOR_FALL_ALPHA = 0.12f
        const val DEFAULT_PEAK_LIMIT = 0.90f
        private const val SOFT_CLIP_KNEE = 0.85f
    }
}
