package com.va.voiceassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.audiofx.LoudnessEnhancer
import com.va.voiceassistant.tts.SpeechOutputEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class WakeAcknowledgementPlayer(context: Context) : WakeAcknowledgement {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val cueAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            synchronized(toneLock) {
                ackToneGenerator?.stopTone()
                cueToneGenerator?.stopTone()
                runCatching { cueTrack?.stop() }
            }
        }
    }
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var released = false

    // 分離執行緒提交鎖與音訊播放鎖，避免主執行緒（onReadyForSpeech）等待背景 Binder IPC。
    private val executorLock = Any()
    private val toneLock = Any()
    private var executor: ExecutorService? = null
    private var ackToneGenerator: ToneGenerator? = null
    private var cueToneGenerator: ToneGenerator? = null
    private var cuePcmBytes: ByteArray? = null
    private var cueTrack: AudioTrack? = null
    private var cueEnhancer: LoudnessEnhancer? = null
    private var cueTrackPlayedOnce = false

    fun play() {
        enqueueWork { playAckToneLocked() }
    }

    /**
     * 預先在背景建立開始聆聽提示音的靜態 AudioTrack 與 LoudnessEnhancer，
     * 讓 `onReadyForSpeech` 觸發當下可於 1 ms 內即時響起。
     */
    fun prewarmListeningReadyCue() {
        enqueueWork { ensureCueTrackLocked() }
    }

    /**
     * 系統語音辨識真正就緒（`onReadyForSpeech`）時播放清晰提示音，提醒使用者現在即可開口，
     * 避免說完「我在」後立刻開口卻因辨識服務仍在冷啟動而漏掉開頭字詞。不搶佔 AudioFocus。
     */
    fun playListeningReadyCue() {
        enqueueWork {
            if (!playCueViaAudioTrackLocked()) {
                val generator = cueToneGenerator
                    ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, LISTENING_CUE_FALLBACK_VOLUME_PERCENT) }
                        .getOrNull()
                        ?.also { cueToneGenerator = it }
                generator?.startTone(ToneGenerator.TONE_PROP_BEEP, LISTENING_CUE_FALLBACK_DURATION_MS)
            }
        }
    }

    private fun enqueueWork(task: () -> Unit) {
        val worker = synchronized(executorLock) {
            if (released) return
            executor ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voiceassistant-wake-ack")
            }.also { executor = it }
        }
        runCatching {
            worker.execute {
                synchronized(toneLock) {
                    if (released) return@execute
                    task()
                }
            }
        }
    }

    private fun playAckToneLocked() {
        val generator = ackToneGenerator
            ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, ACK_TONE_VOLUME_PERCENT) }
                .getOrNull()
                ?.also { ackToneGenerator = it }
        generator?.startTone(ToneGenerator.TONE_PROP_ACK, ACK_TONE_DURATION_MS)
    }

    private fun ensureCueTrackLocked(): AudioTrack? {
        cueTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.let { return it }
        releaseCueTrackLocked()
        val pcm = cuePcmBytes ?: ListeningCueSynth.generatePcm16Le().also { cuePcmBytes = it }
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(cueAudioAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(ListeningCueSynth.SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return null

        if (track.state == AudioTrack.STATE_UNINITIALIZED) {
            runCatching { track.release() }
            return null
        }

        val written = runCatching { track.write(pcm, 0, pcm.size) }.getOrDefault(-1)
        if (written < pcm.size || track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return null
        }

        var createdEnhancer: LoudnessEnhancer? = null
        cueEnhancer = runCatching {
            LoudnessEnhancer(track.audioSessionId).also { createdEnhancer = it }.apply {
                setTargetGain(LISTENING_CUE_ENHANCER_GAIN_MB)
                enabled = true
            }
        }.onFailure {
            runCatching { createdEnhancer?.enabled = false }
            runCatching { createdEnhancer?.release() }
        }.getOrNull()
        cueTrack = track
        cueTrackPlayedOnce = false
        return track
    }

    private fun playCueViaAudioTrackLocked(): Boolean {
        val track = ensureCueTrackLocked() ?: return false
        val started = runCatching {
            if (cueTrackPlayedOnce) {
                track.stop()
                check(track.reloadStaticData() == AudioTrack.SUCCESS) { "reloadStaticData failed" }
            }
            track.play()
            check(track.playState == AudioTrack.PLAYSTATE_PLAYING) { "AudioTrack not playing" }
            cueTrackPlayedOnce = true
            true
        }.getOrDefault(false)
        if (!started) {
            releaseCueTrackLocked()
        }
        return started
    }

    private fun releaseCueTrackLocked() {
        runCatching { cueEnhancer?.enabled = false }
        runCatching { cueEnhancer?.release() }
        cueEnhancer = null
        runCatching { cueTrack?.stop() }
        runCatching { cueTrack?.release() }
        cueTrack = null
        cueTrackPlayedOnce = false
    }

    override suspend fun playAndAwait(speechOutput: SpeechOutputEngine?, response: String) {
        if (speechOutput != null && response.isNotBlank()) {
            try {
                speechOutput.speak(response)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the tone as a reliable fallback if TTS becomes unavailable at runtime.
            }
        }
        requestFocus()
        try {
            play()
            delay(ACK_TONE_DURATION_MS.toLong() + 30L)
        } finally {
            abandonFocus()
        }
    }

    override fun release() {
        released = true
        synchronized(executorLock) {
            executor?.shutdownNow()
            executor = null
        }
        synchronized(toneLock) {
            runCatching { ackToneGenerator?.release() }
            ackToneGenerator = null
            runCatching { cueToneGenerator?.release() }
            cueToneGenerator = null
            releaseCueTrackLocked()
        }
        abandonFocus()
    }

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(cueAudioAttributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)
    }

    private fun abandonFocus() {
        focusRequest?.let(audioManager::abandonAudioFocusRequest)
        focusRequest = null
    }

    companion object {
        private const val ACK_TONE_VOLUME_PERCENT = 100
        private const val ACK_TONE_DURATION_MS = 200
        /** +9 dB（約 2.8 倍響度增益），讓開始聆聽提示音明顯大聲清晰且不爆音。 */
        private const val LISTENING_CUE_ENHANCER_GAIN_MB = 900
        private const val LISTENING_CUE_FALLBACK_VOLUME_PERCENT = 100
        private const val LISTENING_CUE_FALLBACK_DURATION_MS = 110
    }
}
