package com.va.voiceassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import com.va.voiceassistant.tts.SpeechOutputEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class WakeAcknowledgementPlayer(context: Context) : WakeAcknowledgement {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            synchronized(toneLock) {
                ackToneGenerator?.stopTone()
                cueToneGenerator?.stopTone()
            }
        }
    }
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var released = false

    // 分離執行緒提交鎖與 ToneGenerator 鎖，避免主執行緒（onReadyForSpeech）等待背景 Binder IPC。
    private val executorLock = Any()
    private val toneLock = Any()
    private var executor: ExecutorService? = null
    private var ackToneGenerator: ToneGenerator? = null
    private var cueToneGenerator: ToneGenerator? = null

    fun play() {
        enqueueTone(isListeningCue = false)
    }

    /**
     * 系統語音辨識真正就緒（`onReadyForSpeech`）時播放短促輕柔提示音，提醒使用者現在即可開口，
     * 避免說完「我在」後立刻開口卻因辨識服務仍在冷啟動而漏掉開頭字詞。不搶佔 AudioFocus。
     */
    fun playListeningReadyCue() {
        enqueueTone(isListeningCue = true)
    }

    private fun enqueueTone(isListeningCue: Boolean) {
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
                    if (isListeningCue) {
                        val generator = cueToneGenerator
                            ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, LISTENING_CUE_VOLUME_PERCENT) }
                                .getOrNull()
                                ?.also { cueToneGenerator = it }
                        generator?.startTone(ToneGenerator.TONE_PROP_BEEP, LISTENING_CUE_DURATION_MS)
                    } else {
                        val generator = ackToneGenerator
                            ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, ACK_TONE_VOLUME_PERCENT) }
                                .getOrNull()
                                ?.also { ackToneGenerator = it }
                        generator?.startTone(ToneGenerator.TONE_PROP_ACK, ACK_TONE_DURATION_MS)
                    }
                }
            }
        }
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
        }
        abandonFocus()
    }

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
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
        private const val LISTENING_CUE_VOLUME_PERCENT = 60
        private const val LISTENING_CUE_DURATION_MS = 80
    }
}
