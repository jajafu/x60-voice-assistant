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

    @Test
    fun `trims leading and trailing silence from short phrase wav while keeping speech intact`() {
        // 16 kHz 單聲道：開頭 100ms 靜音 + 中段 200ms 語音（振幅 6000）+ 尾端 400ms 靜音
        val sampleRate = 16_000
        val leading = ShortArray(sampleRate / 10) { 0 }
        val speech = ShortArray(sampleRate / 5) { 6_000 }
        val trailing = ShortArray(sampleRate * 2 / 5) { 20 }
        val all = ShortArray(leading.size + speech.size + trailing.size)
        leading.copyInto(all, 0)
        speech.copyInto(all, leading.size)
        trailing.copyInto(all, leading.size + speech.size)

        val wav = buildWav(sampleRate = sampleRate, channels = 1, samples = all, includeListChunk = false)
        val header = requireNotNull(PcmAudioGain.parseWavHeader(wav))
        assertEquals(700L, PcmAudioGain.pcmDurationMs(header))

        val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(wav, header)
        assertEquals(0, trimmedHeader.dataOffset)
        assertEquals(trimmedPcm.size, trimmedHeader.dataSize)
        // 保留 10ms 前緣 + 200ms 語音 + 25ms 後緣 = 235ms（原本 700ms，省下 465ms 無效靜音）
        assertEquals(235L, PcmAudioGain.pcmDurationMs(trimmedHeader))
        val trimmedSamples = toShorts(trimmedPcm)
        // 中間語音電平應保持原樣未被破壞
        assertEquals(6_000, trimmedSamples[trimmedSamples.size / 2].toInt())
    }

    @Test
    fun `preserves all-silent wav without emptying audio`() {
        val sampleRate = 16_000
        val silent = ShortArray(sampleRate / 5) { 10 }
        val wav = buildWav(sampleRate = sampleRate, channels = 1, samples = silent, includeListChunk = false)
        val header = requireNotNull(PcmAudioGain.parseWavHeader(wav))

        val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(wav, header)
        assertEquals(silent.size * 2, trimmedPcm.size)
        assertEquals(200L, PcmAudioGain.pcmDurationMs(trimmedHeader))
    }

    @Test
    fun `trims stereo silence without misaligning frames and skips fade when unclipped`() {
        // 16 kHz 雙聲道：全段 100ms 皆為有效語音（左右交替值 5000 / -5000），不應裁切也不應誤淡化頭尾。
        val sampleRate = 16_000
        val frames = sampleRate / 10
        val samples = ShortArray(frames * 2) { idx -> if (idx % 2 == 0) 5_000 else -5_000 }
        val wav = buildWav(sampleRate = sampleRate, channels = 2, samples = samples, includeListChunk = false)
        val header = requireNotNull(PcmAudioGain.parseWavHeader(wav))

        val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(wav, header)
        assertEquals(samples.size * 2, trimmedPcm.size)
        assertEquals(100L, PcmAudioGain.pcmDurationMs(trimmedHeader))
        val out = toShorts(trimmedPcm)
        assertEquals(5_000, out[0].toInt())
        assertEquals(-5_000, out[1].toInt())
        assertEquals(5_000, out[out.size - 2].toInt())
        assertEquals(-5_000, out[out.size - 1].toInt())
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
