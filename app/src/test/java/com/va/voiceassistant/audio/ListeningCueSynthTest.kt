package com.va.voiceassistant.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ListeningCueSynthTest {
    @Test
    fun `synthesizes 110ms 16kHz mono PCM16 chime with smooth edges and strong peak`() {
        val pcm = ListeningCueSynth.generatePcm16Le()
        val expectedSamples = ListeningCueSynth.SAMPLE_RATE_HZ * ListeningCueSynth.TOTAL_DURATION_MS / 1_000
        assertEquals(expectedSamples * 2, pcm.size)

        val samples = ShortArray(expectedSamples) { i ->
            val lo = pcm[i * 2].toInt() and 0xFF
            val hi = pcm[i * 2 + 1].toInt()
            ((hi shl 8) or lo).toShort()
        }

        // 首尾淡入淡出收斂至 0，避免開啟或結束播放時出現爆音。
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())

        // 峰值需達 85% 以上滿刻度，提供比原 ToneGenerator(60) 明顯更響亮的提示音且不截波。
        val peak = samples.maxOf { abs(it.toInt()) }
        assertTrue("Expected strong cue peak >= 27000, got $peak", peak >= 27_000)
        assertTrue("Expected cue peak <= Short.MAX_VALUE, got $peak", peak <= Short.MAX_VALUE)

        // 兩段音符都應有明顯能量。
        val firstNoteCount = ListeningCueSynth.SAMPLE_RATE_HZ * ListeningCueSynth.FIRST_NOTE_MS / 1_000
        val firstPeak = (0 until firstNoteCount).maxOf { abs(samples[it].toInt()) }
        val secondPeak = (firstNoteCount until expectedSamples).maxOf { abs(samples[it].toInt()) }
        assertTrue("First note should be audible, peak=$firstPeak", firstPeak >= 27_000)
        assertTrue("Second note should be audible, peak=$secondPeak", secondPeak >= 27_000)
    }

    @Test
    fun `output is deterministic across invocations`() {
        assertArrayEquals(ListeningCueSynth.generatePcm16Le(), ListeningCueSynth.generatePcm16Le())
    }
}
