package com.va.voiceassistant.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 合成清脆、響亮的兩段式開始聆聽提示音（16 kHz / 16-bit PCM 單聲道，總長 110 ms）。
 *
 * 相較 `ToneGenerator(STREAM_MUSIC, 60)` 內部衰減約 -22 dBFS 容易過小聲，
 * 直接產生接近滿刻度（峰值 0.95）並含平滑淡入淡出的雙音和弦提示音，
 * 搭配 `AudioTrack` + `LoudnessEnhancer` 可達 2 倍以上清晰響度且無爆音。
 */
object ListeningCueSynth {
    const val SAMPLE_RATE_HZ = 16_000
    const val FIRST_NOTE_HZ = 880.0
    const val FIRST_NOTE_MS = 45
    const val SECOND_NOTE_HZ = 1318.51
    const val SECOND_NOTE_MS = 65
    const val TOTAL_DURATION_MS = FIRST_NOTE_MS + SECOND_NOTE_MS
    private const val FADE_MS = 5
    private const val PEAK_AMPLITUDE = 0.95

    fun generatePcm16Le(): ByteArray {
        val firstSamples = SAMPLE_RATE_HZ * FIRST_NOTE_MS / 1_000
        val secondSamples = SAMPLE_RATE_HZ * SECOND_NOTE_MS / 1_000
        val totalSamples = firstSamples + secondSamples
        val pcm = ByteArray(totalSamples * 2)

        writeTone(pcm, sampleOffset = 0, sampleCount = firstSamples, frequencyHz = FIRST_NOTE_HZ)
        writeTone(pcm, sampleOffset = firstSamples, sampleCount = secondSamples, frequencyHz = SECOND_NOTE_HZ)
        return pcm
    }

    private fun writeTone(
        pcm: ByteArray,
        sampleOffset: Int,
        sampleCount: Int,
        frequencyHz: Double,
    ) {
        val fadeSamples = (SAMPLE_RATE_HZ * FADE_MS / 1_000).coerceAtMost(sampleCount / 2)
        val maxVal = Short.MAX_VALUE * PEAK_AMPLITUDE
        val omega = 2.0 * PI * frequencyHz / SAMPLE_RATE_HZ

        for (i in 0 until sampleCount) {
            val envelope = when {
                fadeSamples > 0 && i < fadeSamples ->
                    0.5 * (1.0 - cos(PI * i / fadeSamples))
                fadeSamples > 0 && i >= sampleCount - fadeSamples ->
                    0.5 * (1.0 - cos(PI * (sampleCount - 1 - i) / fadeSamples))
                else -> 1.0
            }
            val sample = (sin(omega * i) * envelope * maxVal)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            val byteIndex = (sampleOffset + i) * 2
            pcm[byteIndex] = (sample and 0xFF).toByte()
            pcm[byteIndex + 1] = ((sample ushr 8) and 0xFF).toByte()
        }
    }
}
