package com.va.voiceassistant.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class PcmAudioGainTest {
    @Test
    fun `parses standard mono 16-bit wav header including extra chunks`() {
        val pcm = shortArrayOf(1000, -1000, 4000, -4000)
        val wav = buildWav(sampleRate = 22_050, channels = 1, samples = pcm, includeListChunk = true)

        val header = PcmAudioGain.parseWavHeader(wav)
        assertNotNull(header)
        assertEquals(22_050, header!!.sampleRateHz)
        assertEquals(1, header.channelCount)
        assertEquals(16, header.bitsPerSample)
        assertEquals(pcm.size * 2, header.dataSize)
    }

    @Test
    fun `rejects non-wav or unsupported format`() {
        assertNull(PcmAudioGain.parseWavHeader(ByteArray(10)))
        assertNull(PcmAudioGain.parseWavHeader("not a wav file at all".repeat(4).toByteArray()))
    }

    @Test
    fun `zero gain silences pcm and sub-unity gain attenuates linearly`() {
        val pcm = toPcmBytes(shortArrayOf(10_000, -20_000, 8_000))
        PcmAudioGain.applyPcm16GainInPlace(pcm, gain = 0.5f)
        val scaled = toShorts(pcm)
        assertEquals(5_000, scaled[0].toInt())
        assertEquals(-10_000, scaled[1].toInt())
        assertEquals(4_000, scaled[2].toInt())

        PcmAudioGain.applyPcm16GainInPlace(pcm, gain = 0.0f)
        assertTrue(toShorts(pcm).all { it.toInt() == 0 })
    }

    @Test
    fun `gain above one amplifies quiet speech and soft-limits peaks without wrapping`() {
        val pcm = toPcmBytes(shortArrayOf(4_000, -4_000, 28_000, -28_000))
        PcmAudioGain.applyPcm16GainInPlace(pcm, gain = 2.0f)
        val out = toShorts(pcm)

        // 安靜片段（低於軟限幅門檻）應接近 2 倍放大
        assertTrue("安靜正樣本應顯著放大：${out[0]}", out[0] in 7_800..8_100)
        assertTrue("安靜負樣本應顯著放大：${out[1]}", out[1] in -8_100..-7_800)
        // 高峰樣本不應溢位反轉正負號，且被平滑壓縮在滿幅內
        assertTrue("正峰值應保持正數且接近滿幅：${out[2]}", out[2] in 28_000..32_767)
        assertTrue("負峰值應保持負數且接近滿幅：${out[3]}", out[3] in -32_768..-28_000)
        assertEquals(abs(out[2].toInt()), abs(out[3].toInt()))
    }

    @Test
    fun `loudness enhancer gain and software gain split cleanly across unity`() {
        assertEquals(0, PcmAudioGain.loudnessEnhancerGainMb(0.5f))
        assertEquals(0, PcmAudioGain.loudnessEnhancerGainMb(1.0f))
        assertEquals(450, PcmAudioGain.loudnessEnhancerGainMb(1.5f))
        assertEquals(900, PcmAudioGain.loudnessEnhancerGainMb(2.0f))

        assertEquals(0.4f, PcmAudioGain.softwareGain(0.4f, enhancerActive = true), 0.0001f)
        assertEquals(1.5f, PcmAudioGain.softwareGain(2.0f, enhancerActive = true), 0.0001f)
        assertEquals(2.0f, PcmAudioGain.softwareGain(2.0f, enhancerActive = false), 0.0001f)
    }

    private fun toPcmBytes(samples: ShortArray): ByteArray {
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buf.putShort(it) }
        return buf.array()
    }

    private fun toShorts(bytes: ByteArray): ShortArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(bytes.size / 2) { buf.short }
    }

    private fun buildWav(
        sampleRate: Int,
        channels: Int,
        samples: ShortArray,
        includeListChunk: Boolean,
    ): ByteArray {
        val pcmBytes = toPcmBytes(samples)
        val extraChunkSize = if (includeListChunk) 12 else 0
        val totalSize = 44 + extraChunkSize + pcmBytes.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(totalSize - 8)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * channels * 2)
        buf.putShort((channels * 2).toShort())
        buf.putShort(16)
        if (includeListChunk) {
            buf.put("LIST".toByteArray(Charsets.US_ASCII))
            buf.putInt(4)
            buf.put("INFO".toByteArray(Charsets.US_ASCII))
        }
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcmBytes.size)
        buf.put(pcmBytes)
        return buf.array()
    }
}
