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
        if (change <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) synchronized(toneLock) { toneGenerator?.stopTone() }
    }
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var released = false
    private val toneLock = Any()

    // 僅在 TTS 不可用而需要退回提示音時才建立 ToneGenerator 與執行緒，避免平常閒置佔用資源。
    private var executor: ExecutorService? = null
    private var toneGenerator: ToneGenerator? = null

    fun play() {
        synchronized(toneLock) {
            if (released) return
            val worker = executor ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voiceassistant-wake-ack")
            }.also { executor = it }
            runCatching {
                worker.execute {
                    synchronized(toneLock) {
                        if (released) return@execute
                        val generator = toneGenerator
                            ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME_PERCENT) }
                                .getOrNull()
                                ?.also { toneGenerator = it }
                        generator?.startTone(ToneGenerator.TONE_PROP_ACK, TONE_DURATION_MS)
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
            delay(TONE_DURATION_MS.toLong() + 30L)
        } finally {
            abandonFocus()
        }
    }

    override fun release() {
        released = true
        synchronized(toneLock) {
            executor?.shutdownNow()
            executor = null
            runCatching { toneGenerator?.release() }
            toneGenerator = null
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
        private const val TONE_VOLUME_PERCENT = 100
        private const val TONE_DURATION_MS = 200
    }
}
