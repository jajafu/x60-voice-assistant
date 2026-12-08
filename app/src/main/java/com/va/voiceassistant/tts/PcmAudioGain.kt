package com.va.voiceassistant.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

/**
 * 標準 PCM WAV 檔頭解析結果。
 */
data class WavPcmHeader(
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val dataOffset: Int,
    val dataSize: Int,
)

/**
 * 純 Kotlin PCM 音訊增益、軟限幅與 WAV 解析工具。
 *
 * Android 系統的 `TextToSpeech.Engine.KEY_PARAM_VOLUME` 上限為 1.0（超過會被 AudioTrack 夾限），
 * 且部分廠商 TTS 引擎甚至忽略該參數。透過攔截合成後的 WAV PCM 並以自有 `AudioTrack` 播放，
 * 搭配此處的軟體增益／軟限幅與 Android `LoudnessEnhancer`，可讓 0.0–2.0 音量在全裝置穩定生效。
 */
object PcmAudioGain {
    private const val RIFF_MAGIC = 0x46464952 // "RIFF" (little-endian)
    private const val WAVE_MAGIC = 0x45564157 // "WAVE"
    private const val FMT_CHUNK = 0x20746D66  // "fmt "
    private const val DATA_CHUNK = 0x61746164 // "data"
    private const val PCM_FORMAT = 1

    /** 軟限幅起點（滿幅度的 72%）；超過後以 tanh 平滑壓縮避免硬削波破音。 */
    private const val SOFT_CLIP_KNEE = 0.72f
    private const val MAX_ENHANCER_GAIN_MB = 900
    /** 短語靜音裁切的振幅門檻（約 -42 dBFS）：低於正常語音尾音、高於量化雜訊。 */
    const val DEFAULT_SILENCE_THRESHOLD = 250
    const val DEFAULT_TRIM_LEADING_KEEP_MS = 10
    const val DEFAULT_TRIM_TRAILING_KEEP_MS = 25
    private const val EDGE_FADE_IN_MS = 3
    private const val EDGE_FADE_OUT_MS = 5

    fun pcmDurationMs(header: WavPcmHeader): Long {
        val bytesPerFrame = header.channelCount * (header.bitsPerSample / 8)
        if (header.sampleRateHz <= 0 || bytesPerFrame <= 0 || header.dataSize <= 0) return 0L
        return (header.dataSize.toLong() * 1_000L) / (header.sampleRateHz.toLong() * bytesPerFrame)
    }

    /**
     * 裁切短語（如喚醒回覆「我在」）16-bit LE PCM 頭尾過長的空白靜音，
     * 回傳僅含有效 PCM 的精簡位元組與對應 [WavPcmHeader]（`dataOffset = 0`）。
     *
     * TTS 引擎合成短句時常在句尾附帶 200–500 ms 無聲尾段，會拖慢喚醒後進入聆聽的節奏。
     * 若整段皆低於門檻則保留原 PCM 不裁切；若有裁到頭／尾，自動加上極短餘弦淡入／淡出防爆音。
     */
    fun trimPcm16Silence(
        wavBytes: ByteArray,
        header: WavPcmHeader,
        threshold: Int = DEFAULT_SILENCE_THRESHOLD,
        leadingKeepMs: Int = DEFAULT_TRIM_LEADING_KEEP_MS,
        trailingKeepMs: Int = DEFAULT_TRIM_TRAILING_KEEP_MS,
    ): Pair<ByteArray, WavPcmHeader> {
        val bytesPerFrame = header.channelCount * 2
        if (bytesPerFrame <= 0 || header.bitsPerSample != 16 || header.sampleRateHz <= 0) {
            val raw = wavBytes.copyOfRange(header.dataOffset, header.dataOffset + header.dataSize)
            return raw to header.copy(dataOffset = 0, dataSize = raw.size)
        }
        val safeEnd = (header.dataOffset + header.dataSize).coerceAtMost(wavBytes.size)
        val totalFrames = ((safeEnd - header.dataOffset).coerceAtLeast(0)) / bytesPerFrame
        if (totalFrames <= 0) {
            return ByteArray(0) to header.copy(dataOffset = 0, dataSize = 0)
        }

        var firstActive = -1
        var lastActive = -1
        for (frame in 0 until totalFrames) {
            val frameBase = header.dataOffset + frame * bytesPerFrame
            var peak = 0
            for (ch in 0 until header.channelCount) {
                val idx = frameBase + ch * 2
                val lo = wavBytes[idx].toInt() and 0xFF
                val hi = wavBytes[idx + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toInt()
                val amp = abs(sample)
                if (amp > peak) peak = amp
            }
            if (peak >= threshold) {
                if (firstActive < 0) firstActive = frame
                lastActive = frame
            }
        }

        if (firstActive < 0 || lastActive < firstActive) {
            val raw = wavBytes.copyOfRange(header.dataOffset, header.dataOffset + totalFrames * bytesPerFrame)
            return raw to header.copy(dataOffset = 0, dataSize = raw.size)
        }

        val leadingFrames = (header.sampleRateHz.toLong() * leadingKeepMs.coerceAtLeast(0) / 1_000L).toInt()
        val trailingFrames = (header.sampleRateHz.toLong() * trailingKeepMs.coerceAtLeast(0) / 1_000L).toInt()
        val startFrame = (firstActive - leadingFrames).coerceAtLeast(0)
        val endFrame = (lastActive + 1 + trailingFrames).coerceAtMost(totalFrames)
        val outFrames = (endFrame - startFrame).coerceAtLeast(1)

        val outBytes = wavBytes.copyOfRange(
            header.dataOffset + startFrame * bytesPerFrame,
            header.dataOffset + (startFrame + outFrames) * bytesPerFrame,
        )

        if (startFrame > 0) {
            val fadeInFrames = ((header.sampleRateHz.toLong() * EDGE_FADE_IN_MS) / 1_000L)
                .toInt()
                .coerceAtMost(outFrames / 2)
            applyEdgeFadeInPlace(outBytes, header.channelCount, outFrames, fadeInFrames, fadeIn = true)
        }
        if (endFrame < totalFrames) {
            val fadeOutFrames = ((header.sampleRateHz.toLong() * EDGE_FADE_OUT_MS) / 1_000L)
                .toInt()
                .coerceAtMost(outFrames / 2)
            applyEdgeFadeInPlace(outBytes, header.channelCount, outFrames, fadeOutFrames, fadeIn = false)
        }

        return outBytes to header.copy(dataOffset = 0, dataSize = outBytes.size)
    }

    private fun applyEdgeFadeInPlace(
        pcmBytes: ByteArray,
        channelCount: Int,
        totalFrames: Int,
        fadeFrames: Int,
        fadeIn: Boolean,
    ) {
        if (fadeFrames <= 0) return
        val bytesPerFrame = channelCount * 2
        for (i in 0 until fadeFrames) {
            val frame = if (fadeIn) i else totalFrames - 1 - i
            val envelope = 0.5 * (1.0 - cos(PI * i / fadeFrames))
            val frameBase = frame * bytesPerFrame
            for (ch in 0 until channelCount) {
                val idx = frameBase + ch * 2
                val lo = pcmBytes[idx].toInt() and 0xFF
                val hi = pcmBytes[idx + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                val out = (sample * envelope).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                pcmBytes[idx] = (out and 0xFF).toByte()
                pcmBytes[idx + 1] = ((out ushr 8) and 0xFF).toByte()
            }
        }
    }

    /**
     * 解析標準 RIFF/WAVE PCM 檔頭，自動跳過 `fmt ` 與 `data` 之間的其他 chunk（如 `LIST`/`fact`）。
     * 非標準 WAV、非 PCM 或缺少必要區塊時回傳 null。
     */
    fun parseWavHeader(bytes: ByteArray, length: Int = bytes.size): WavPcmHeader? {
        if (length < 44 || length > bytes.size) return null
        val buffer = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.getInt(0) != RIFF_MAGIC || buffer.getInt(8) != WAVE_MAGIC) return null

        var audioFormat = -1
        var channelCount = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0

        var cursor = 12
        while (cursor + 8 <= length) {
            val chunkId = buffer.getInt(cursor)
            val chunkSize = buffer.getInt(cursor + 4)
            if (chunkSize < 0) return null
            val bodyStart = cursor + 8
            if (chunkId == FMT_CHUNK) {
                if (chunkSize < 16 || bodyStart + 16 > length) return null
                audioFormat = buffer.getShort(bodyStart).toInt() and 0xFFFF
                channelCount = buffer.getShort(bodyStart + 2).toInt() and 0xFFFF
                sampleRate = buffer.getInt(bodyStart + 4)
                bitsPerSample = buffer.getShort(bodyStart + 14).toInt() and 0xFFFF
            } else if (chunkId == DATA_CHUNK) {
                dataOffset = bodyStart
                dataSize = minOf(chunkSize, length - bodyStart).coerceAtLeast(0)
                break
            }
            // WAV chunk 以偶數位元組對齊。
            val paddedSize = chunkSize + (chunkSize and 1)
            val next = bodyStart.toLong() + paddedSize.toLong()
            if (next > length || next <= cursor) break
            cursor = next.toInt()
        }

        if (audioFormat != PCM_FORMAT || dataOffset < 0 || dataSize <= 0) return null
        if (sampleRate !in 8_000..96_000 || channelCount !in 1..2 || bitsPerSample != 16) return null
        return WavPcmHeader(
            sampleRateHz = sampleRate,
            channelCount = channelCount,
            bitsPerSample = bitsPerSample,
            dataOffset = dataOffset,
            dataSize = dataSize,
        )
    }

    /**
     * 就地對 16-bit little-endian PCM 套用增益：
     * - `gain <= 0f`：靜音清零
     * - `0f < gain <= 1f`：精確線性衰減
     * - `gain > 1f`：線性放大搭配平滑軟限幅（Soft Limiter），防止削波爆音
     */
    fun applyPcm16GainInPlace(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size - offset,
        gain: Float,
    ) {
        if (length <= 0 || offset < 0 || offset + length > pcmBytes.size) return
        val alignedLength = length and 1.inv()
        if (gain <= 0.0001f) {
            pcmBytes.fill(0, offset, offset + alignedLength)
            return
        }
        if (abs(gain - 1.0f) < 0.0001f) return

        val end = offset + alignedLength
        var index = offset
        while (index < end) {
            val lo = pcmBytes[index].toInt() and 0xFF
            val hi = pcmBytes[index + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            val normalized = sample / 32768.0f
            val amplified = normalized * gain
            val limited = if (gain > 1.0f) softLimit(amplified) else amplified.coerceIn(-1.0f, 1.0f)
            val out = (limited * 32767.0f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcmBytes[index] = (out and 0xFF).toByte()
            pcmBytes[index + 1] = ((out ushr 8) and 0xFF).toByte()
            index += 2
        }
    }

    /**
     * 計算掛載於 `AudioTrack` 的 `LoudnessEnhancer` 目標增益（單位：millibel，100 mB = 1 dB）。
     * `volume <= 1.0` 時回傳 0；`1.0..2.0` 映射至 `0..900 mB`。
     */
    fun loudnessEnhancerGainMb(volume: Float): Int {
        val clamped = volume.coerceIn(0.0f, 2.0f)
        if (clamped <= 1.0f) return 0
        return ((clamped - 1.0f) * MAX_ENHANCER_GAIN_MB).roundToInt().coerceIn(0, MAX_ENHANCER_GAIN_MB)
    }

    /**
     * 依是否成功掛載硬體／DSP `LoudnessEnhancer` 決定軟體 PCM 增益倍率：
     * - `volume <= 1.0`：一律以軟體精準縮放（繞過系統或廠商忽略 `KEY_PARAM_VOLUME`）。
     * - `volume > 1.0` 且 `enhancerActive = true`：軟體做溫和前級提升（最高 1.5x），其餘交給 DSP 動態壓縮。
     * - `volume > 1.0` 且 `enhancerActive = false`：由軟體承擔完整倍率（最高 2.0x + Soft Limiter）。
     */
    fun softwareGain(volume: Float, enhancerActive: Boolean): Float {
        val clamped = volume.coerceIn(0.0f, 2.0f)
        if (clamped <= 1.0f) return clamped
        return if (enhancerActive) {
            1.0f + (clamped - 1.0f) * 0.5f
        } else {
            clamped
        }
    }

    internal fun softLimit(value: Float): Float {
        val magnitude = abs(value)
        if (magnitude <= SOFT_CLIP_KNEE) return value
        val headroom = 1.0f - SOFT_CLIP_KNEE
        val excess = (magnitude - SOFT_CLIP_KNEE) / headroom
        val compressed = SOFT_CLIP_KNEE + headroom * tanh(excess.toDouble()).toFloat()
        return value.sign * compressed.coerceAtMost(0.9999f)
    }
}
