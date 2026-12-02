package com.va.voiceassistant.vad

import android.content.res.AssetManager
import com.va.voiceassistant.audio.AudioFrame
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

class SherpaVadEngine(
    assetManager: AssetManager,
    modelPath: String = MODEL_ASSET_PATH,
    private val threshold: Float = DEFAULT_THRESHOLD,
) : VadEngine {
    private val vad = Vad(
        assetManager = assetManager,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelPath,
                threshold = threshold,
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.25f,
                windowSize = WINDOW_SAMPLES,
                maxSpeechDuration = 60f,
            ),
            sampleRate = 16_000,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        ),
    )

    /** 固定大小原始型別視窗緩衝區，避免舊版 ArrayDeque<Short> 每秒 16,000 次裝箱與重複配置 FloatArray。 */
    private val windowBuffer = FloatArray(WINDOW_SAMPLES)
    private var bufferedCount = 0
    private var lastObservation = VadObservation(false, null)

    override fun reset() {
        bufferedCount = 0
        vad.reset()
        lastObservation = VadObservation(false, null)
    }

    override fun accept(frame: AudioFrame): VadObservation {
        val samples = frame.samples
        var index = 0
        while (index < samples.size) {
            val copyCount = minOf(WINDOW_SAMPLES - bufferedCount, samples.size - index)
            for (i in 0 until copyCount) {
                windowBuffer[bufferedCount + i] = samples[index + i] / 32768f
            }
            bufferedCount += copyCount
            index += copyCount
            if (bufferedCount == WINDOW_SAMPLES) {
                val probability = vad.compute(windowBuffer)
                lastObservation = VadObservation(probability >= threshold, probability)
                bufferedCount = 0
            }
        }
        return lastObservation
    }

    override fun close() {
        bufferedCount = 0
        vad.release()
    }

    companion object {
        const val MODEL_ASSET_PATH = "models/vad/silero_vad.onnx"
        const val MODEL_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
        const val WINDOW_SAMPLES = 512
        const val DEFAULT_THRESHOLD = 0.5f
    }
}
