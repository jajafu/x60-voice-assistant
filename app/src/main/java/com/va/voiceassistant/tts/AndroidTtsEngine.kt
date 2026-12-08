package com.va.voiceassistant.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.va.voiceassistant.data.AssistantSettings
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AndroidTtsEngine(
    context: Context,
    private val settings: AssistantSettings,
) : SpeechOutputEngine {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val cacheDirectory = File(appContext.cacheDir, CACHE_DIR_NAME)
    private val speechAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private data class ActiveUtterance(val id: String, val continuation: CancellableContinuation<Unit>)
    private data class PhraseCacheKey(
        val text: String,
        val engine: String,
        val voice: String,
        val speechRate: Float,
        val pitch: Float,
    )
    private class CachedPhrase(
        val key: PhraseCacheKey,
        val header: WavPcmHeader,
        val wavBytes: ByteArray,
    )
    private enum class FocusAcquisition { SESSION_HELD, ACQUIRED, DENIED }

    private val activeUtterance = AtomicReference<ActiveUtterance?>(null)
    /** 專門釘住 `prewarmPhrase` 預熱的喚醒語音（如「我在」），避免被一般短句回覆洗掉。 */
    private val prewarmedPhrase = AtomicReference<CachedPhrase?>(null)
    private val cacheLock = Any()
    private val shortPhraseCache = object : LinkedHashMap<PhraseCacheKey, CachedPhrase>(MAX_SHORT_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PhraseCacheKey, CachedPhrase>?): Boolean =
            size > MAX_SHORT_CACHE_ENTRIES
    }
    /** 串行保護所有對單一 `TextToSpeech` 實例與 `activeUtterance` 的操作（含預熱、合成與直接播放）。 */
    private val ttsMutex = Mutex()
    private val trackLock = Any()
    private var activeTrack: AudioTrack? = null
    private val playbackCancelled = AtomicBoolean(false)
    private val focusLock = Any()
    private val focusSessionDepth = AtomicInteger(0)
    private var focusRequest: AudioFocusRequest? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
    }
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var status = TtsStatus(false, message = "尚未初始化")

    override suspend fun initialize(): TtsStatus = withContext(Dispatchers.Main.immediate) {
        shutdownTtsOnly()
        withContext(Dispatchers.IO) { clearStaleTempFiles() }
        val requestedEngine = settings.ttsEngine.trim().ifBlank { null }
        val requestedInstance = createTts(requestedEngine)

        if (requestedInstance != null) {
            val requestedStatus = activate(requestedInstance, requestedEngine)
            if (requestedStatus.available || requestedEngine == null ||
                requestedEngine.equals(requestedInstance.defaultEngine, ignoreCase = true)
            ) {
                return@withContext requestedStatus
            }

            requestedInstance.shutdown()
            tts = null
        }

        val defaultInstance = createTts(null)
        if (defaultInstance == null) {
            status = TtsStatus(false, message = "系統預設 TTS Engine 初始化失敗")
            return@withContext status
        }

        val defaultStatus = activate(defaultInstance, null)
        status = if (requestedEngine != null && defaultStatus.available) {
            defaultStatus.copy(message = "已自動改用系統預設 TTS；${defaultStatus.message}")
        } else {
            defaultStatus
        }
        status
    }

    private suspend fun createTts(enginePackage: String?): TextToSpeech? =
        suspendCancellableCoroutine { continuation ->
            var instance: TextToSpeech? = null
            val listener = TextToSpeech.OnInitListener { result ->
                // Android may report an immediate failure before the constructor assignment completes.
                Handler(Looper.getMainLooper()).post {
                    val created = instance
                    if (!continuation.isActive) {
                        created?.shutdown()
                        return@post
                    }
                    if (result == TextToSpeech.SUCCESS && created != null) {
                        continuation.resume(created)
                    } else {
                        created?.shutdown()
                        continuation.resume(null)
                    }
                }
            }

            try {
                instance = if (enginePackage == null) {
                    TextToSpeech(appContext, listener)
                } else {
                    TextToSpeech(appContext, listener, enginePackage)
                }
            } catch (_: RuntimeException) {
                if (continuation.isActive) continuation.resume(null)
            }
            continuation.invokeOnCancellation { instance?.shutdown() }
        }

    private fun activate(engine: TextToSpeech, requestedEngine: String?): TtsStatus {
        tts = engine
        configureListener(engine)
        engine.setAudioAttributes(speechAudioAttributes)
        status = selectVoice(engine, requestedEngine)
        return status
    }

    override fun beginSpeakingSession() {
        synchronized(focusLock) {
            val depth = focusSessionDepth.incrementAndGet()
            if (depth == 1) {
                requestAudioFocusLocked()
            }
        }
    }

    override fun endSpeakingSession() {
        synchronized(focusLock) {
            val remaining = focusSessionDepth.decrementAndGet().coerceAtLeast(0)
            focusSessionDepth.set(remaining)
            if (remaining == 0) {
                abandonAudioFocusLocked()
            }
        }
    }

    override suspend fun prewarmPhrase(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_CACHED_PHRASE_LENGTH) return
        val engine = tts ?: return
        if (!status.available) return
        val key = phraseCacheKey(trimmed)
        if (prewarmedPhrase.get()?.key == key) return
        ttsMutex.withLock {
            if (tts !== engine || !status.available || prewarmedPhrase.get()?.key == key) return
            val synthesized = runCatching {
                synthesizeAndParseWav(engine, trimmed, checkCancelled = false)
            }.getOrNull() ?: return
            if (tts === engine && status.available && synthesized.first.size <= MAX_CACHED_WAV_BYTES) {
                val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(synthesized.first, synthesized.second)
                prewarmedPhrase.set(CachedPhrase(key, trimmedHeader, trimmedPcm))
            }
        }
    }

    override suspend fun speak(text: String) {
        if (text.isBlank()) return
        val engine = tts ?: throw TtsException("TTS 尚未初始化")
        if (!status.available) throw TtsException(status.message)

        val acquisition = acquireFocusForUtterance()
        if (acquisition == FocusAcquisition.DENIED) throw TtsException("無法取得 Audio Focus")

        playbackCancelled.set(false)
        try {
            val volume = outputVolume()
            // 優先合成 WAV 並以自有 AudioTrack + LoudnessEnhancer / PcmAudioGain 播放：
            // 1. 讓 > 1.0 的音量真正放大（原生 KEY_PARAM_VOLUME 上限僅 1.0）。
            // 2. 讓忽略 KEY_PARAM_VOLUME 的廠商引擎（如 vivo）也能正確調整音量。
            // 引擎不支援 synthesizeToFile 或建立 AudioTrack 失敗時，無縫回退至原生 speak()。
            val playedViaTrack = trySpeakViaAudioTrack(engine, text, volume)
            if (!playedViaTrack && !playbackCancelled.get()) {
                speakDirect(engine, text, volume)
            }
        } finally {
            if (acquisition == FocusAcquisition.ACQUIRED) {
                synchronized(focusLock) {
                    if (focusSessionDepth.get() == 0) abandonAudioFocusLocked()
                }
            }
        }
    }

    private suspend fun trySpeakViaAudioTrack(
        engine: TextToSpeech,
        text: String,
        volume: Float,
    ): Boolean {
        val trimmed = text.trim()
        val key = phraseCacheKey(trimmed)
        lookupCachedPhrase(key)?.let { cached ->
            return playPcmWithGain(cached.wavBytes.copyOf(), cached.header, volume)
        }

        val synthesized = ttsMutex.withLock {
            val hitAfterLock = lookupCachedPhrase(key)
            if (hitAfterLock != null) {
                hitAfterLock.wavBytes.copyOf() to hitAfterLock.header
            } else {
                val created = synthesizeAndParseWav(engine, text, checkCancelled = true) ?: return false
                if (tts === engine && trimmed.length <= MAX_CACHED_PHRASE_LENGTH && created.first.size <= MAX_CACHED_WAV_BYTES) {
                    val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(created.first, created.second)
                    val entry = CachedPhrase(key, trimmedHeader, trimmedPcm.copyOf())
                    synchronized(cacheLock) { shortPhraseCache[key] = entry }
                    trimmedPcm to trimmedHeader
                } else {
                    created
                }
            }
        }
        return playPcmWithGain(synthesized.first, synthesized.second, volume)
    }

    private fun lookupCachedPhrase(key: PhraseCacheKey): CachedPhrase? {
        prewarmedPhrase.get()?.takeIf { it.key == key }?.let { return it }
        return synchronized(cacheLock) { shortPhraseCache[key] }
    }

    private fun phraseCacheKey(trimmedText: String): PhraseCacheKey = PhraseCacheKey(
        text = trimmedText,
        engine = status.engine,
        voice = status.voice,
        speechRate = settings.speechRate,
        pitch = settings.pitch,
    )

    private suspend fun synthesizeAndParseWav(
        engine: TextToSpeech,
        text: String,
        checkCancelled: Boolean,
    ): Pair<ByteArray, WavPcmHeader>? {
        val tempFile = withContext(Dispatchers.IO) {
            runCatching {
                cacheDirectory.mkdirs()
                File(cacheDirectory, "utt-${UUID.randomUUID()}.wav")
            }.getOrNull()
        } ?: return null

        try {
            val utteranceId = "synth-${UUID.randomUUID()}"
            val synthesized = try {
                withTimeout(SYNTHESIS_TIMEOUT_MS) {
                    synthesizeToFile(engine, text, tempFile, utteranceId)
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!synthesized || (checkCancelled && playbackCancelled.get())) return null

            val wavBytes = withContext(Dispatchers.IO) {
                if (tempFile.isFile && tempFile.length() in 44L..MAX_WAV_BYTES) {
                    runCatching { tempFile.readBytes() }.getOrNull()
                } else {
                    null
                }
            } ?: return null

            val header = PcmAudioGain.parseWavHeader(wavBytes) ?: return null
            return wavBytes to header
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private suspend fun synthesizeToFile(
        engine: TextToSpeech,
        text: String,
        outputFile: File,
        utteranceId: String,
    ) {
        suspendCancellableCoroutine { continuation ->
            val active = ActiveUtterance(utteranceId, continuation)
            activeUtterance.set(active)
            continuation.invokeOnCancellation {
                if (activeUtterance.compareAndSet(active, null)) engine.stop()
            }
            val params = Bundle()
            val result = engine.synthesizeToFile(text, params, outputFile, utteranceId)
            if (result != TextToSpeech.SUCCESS && activeUtterance.compareAndSet(active, null)) {
                continuation.resumeWithException(TtsException("TTS 合成要求失敗"))
            }
        }
    }

    /**
     * 以自有 `AudioTrack` 播放 PCM；尚未開播前初始化失敗回傳 `false` 以允許上層無縫回退 `speakDirect()`。
     * 極短語句（如喚醒回覆「我在」）優先走 `MODE_STATIC` 精準播完即返，避免 `MODE_STREAM` 的排空延遲。
     */
    private suspend fun playPcmWithGain(
        wavBytes: ByteArray,
        header: WavPcmHeader,
        volume: Float,
    ): Boolean = withContext(Dispatchers.IO) {
        if (playbackCancelled.get() || !isActive) return@withContext true
        val channelOut = if (header.channelCount == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val bytesPerFrame = header.channelCount * 2
        val pcmDurationMs = PcmAudioGain.pcmDurationMs(header)
        if (pcmDurationMs in 1L..SHORT_STATIC_MAX_MS && header.dataSize <= MAX_STATIC_TRACK_BYTES) {
            val staticPlayed = playShortPcmStatic(wavBytes, header, channelOut, bytesPerFrame, volume)
            if (staticPlayed != null) return@withContext staticPlayed
        }

        val minBuffer = AudioTrack.getMinBufferSize(
            header.sampleRateHz,
            channelOut,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return@withContext false

        val bufferSize = maxOf(minBuffer * 2, WRITE_CHUNK_BYTES)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(speechAudioAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(header.sampleRateHz)
                        .setChannelMask(channelOut)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return@withContext false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return@withContext false
        }

        var enhancer: LoudnessEnhancer? = null
        var enhancerActive = false
        val targetGainMb = PcmAudioGain.loudnessEnhancerGainMb(volume)
        if (targetGainMb > 0) {
            var createdEnhancer: LoudnessEnhancer? = null
            enhancer = runCatching {
                LoudnessEnhancer(track.audioSessionId).also { createdEnhancer = it }.apply {
                    setTargetGain(targetGainMb)
                    enabled = true
                }
            }.onFailure {
                runCatching { createdEnhancer?.enabled = false }
                runCatching { createdEnhancer?.release() }
            }.getOrNull()
            enhancerActive = enhancer?.enabled == true
        }

        val softwareGain = PcmAudioGain.softwareGain(volume, enhancerActive)
        PcmAudioGain.applyPcm16GainInPlace(
            pcmBytes = wavBytes,
            offset = header.dataOffset,
            length = header.dataSize,
            gain = softwareGain,
        )

        val playStartedNanos = System.nanoTime()
        val started = synchronized(trackLock) {
            if (playbackCancelled.get() || !isActive) {
                false
            } else {
                activeTrack = track
                runCatching { track.play(); true }.getOrDefault(false)
            }
        }
        if (!started) {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
                runCatching { enhancer?.enabled = false }
                runCatching { enhancer?.release() }
                runCatching { track.release() }
            }
            return@withContext playbackCancelled.get() || !isActive
        }

        try {
            var offset = header.dataOffset
            val end = header.dataOffset + header.dataSize
            var totalWrittenBytes = 0L
            while (offset < end && isActive && !playbackCancelled.get()) {
                val toWrite = minOf(WRITE_CHUNK_BYTES, end - offset)
                val written = track.write(wavBytes, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                totalWrittenBytes += written
            }
            // 補短尾靜音避免部分裝置 HAL 截尾；極短喚醒回覆（<= 1 秒）只需 20ms，減少交棒等待。
            if (!playbackCancelled.get() && isActive && totalWrittenBytes > 0L) {
                val tailSilenceMs = if (pcmDurationMs <= SHORT_UTTERANCE_THRESHOLD_MS) {
                    SHORT_TAIL_SILENCE_MS
                } else {
                    TAIL_SILENCE_MS
                }
                val tailBytes = ((header.sampleRateHz * tailSilenceMs / 1_000L) * bytesPerFrame).toInt()
                if (tailBytes > 0) {
                    val silence = ByteArray(tailBytes)
                    val written = track.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
                    if (written > 0) totalWrittenBytes += written
                }
            }
            // MODE_STREAM 的 AudioTrack.stop() 是非阻塞的：等播放頭排空已寫入的 frames 後才 release()，
            // 並以 AudioTrackDrainPolicy 避免部分 HAL 尾端少報幾幀時卡滿逾時。
            if (!playbackCancelled.get() && isActive && totalWrittenBytes > 0L) {
                runCatching { track.stop() }
                val totalFrames = totalWrittenBytes / bytesPerFrame
                val totalDurationMs = (totalFrames * 1_000L) / header.sampleRateHz.toLong()
                val elapsedWriteMs = (System.nanoTime() - playStartedNanos) / 1_000_000L
                val expectedRemainingMs = (totalDurationMs - elapsedWriteMs).coerceAtLeast(0L)
                val bufferDurationMs = (bufferSize.toLong() * 1_000L) / (header.sampleRateHz.toLong() * bytesPerFrame)
                val maxDrainMs = if (pcmDurationMs <= SHORT_UTTERANCE_THRESHOLD_MS) {
                    (expectedRemainingMs + SHORT_DRAIN_SLACK_MS).coerceAtLeast(MIN_SHORT_DRAIN_TIMEOUT_MS)
                } else {
                    (bufferDurationMs + DRAIN_EXTRA_TIMEOUT_MS).coerceAtLeast(MIN_DRAIN_TIMEOUT_MS)
                }
                awaitTrackDrain(
                    track = track,
                    totalFrames = totalFrames,
                    sampleRateHz = header.sampleRateHz,
                    maxDrainMs = maxDrainMs,
                )
            }
            true
        } finally {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
                runCatching {
                    if (playbackCancelled.get()) {
                        track.pause()
                        track.flush()
                    }
                    track.stop()
                }
                runCatching { enhancer?.enabled = false }
                runCatching { enhancer?.release() }
                runCatching { track.release() }
            }
        }
    }

    /**
     * 以 `MODE_STATIC` 一次寫入並播放極短語句（如「我在」），避免 `MODE_STREAM` 緩衝區大於語句長度時
     * 觸發 HAL 尾端排空延遲。建立或寫入失敗回傳 `null` 退回 `MODE_STREAM`。
     */
    private suspend fun playShortPcmStatic(
        wavBytes: ByteArray,
        header: WavPcmHeader,
        channelOut: Int,
        bytesPerFrame: Int,
        volume: Float,
    ): Boolean? {
        val tailBytes = ((header.sampleRateHz * SHORT_TAIL_SILENCE_MS / 1_000L) * bytesPerFrame).toInt().coerceAtLeast(0)
        val totalBytes = header.dataSize + tailBytes
        if (totalBytes <= 0) return null

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(speechAudioAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(header.sampleRateHz)
                        .setChannelMask(channelOut)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(totalBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return null

        if (track.state == AudioTrack.STATE_UNINITIALIZED) {
            runCatching { track.release() }
            return null
        }

        var enhancer: LoudnessEnhancer? = null
        var enhancerActive = false
        val targetGainMb = PcmAudioGain.loudnessEnhancerGainMb(volume)
        if (targetGainMb > 0) {
            var createdEnhancer: LoudnessEnhancer? = null
            enhancer = runCatching {
                LoudnessEnhancer(track.audioSessionId).also { createdEnhancer = it }.apply {
                    setTargetGain(targetGainMb)
                    enabled = true
                }
            }.onFailure {
                runCatching { createdEnhancer?.enabled = false }
                runCatching { createdEnhancer?.release() }
            }.getOrNull()
            enhancerActive = enhancer?.enabled == true
        }

        val buffer = ByteArray(totalBytes)
        System.arraycopy(wavBytes, header.dataOffset, buffer, 0, header.dataSize)
        val softwareGain = PcmAudioGain.softwareGain(volume, enhancerActive)
        PcmAudioGain.applyPcm16GainInPlace(
            pcmBytes = buffer,
            offset = 0,
            length = header.dataSize,
            gain = softwareGain,
        )

        val written = runCatching { track.write(buffer, 0, buffer.size) }.getOrDefault(-1)
        if (written < buffer.size || track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { enhancer?.enabled = false }
            runCatching { enhancer?.release() }
            runCatching { track.release() }
            return null
        }

        val coroutineActive = currentCoroutineContext().isActive
        val started = synchronized(trackLock) {
            if (playbackCancelled.get() || !coroutineActive) {
                false
            } else {
                activeTrack = track
                runCatching { track.play(); true }.getOrDefault(false)
            }
        }
        if (!started) {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
                runCatching { enhancer?.enabled = false }
                runCatching { enhancer?.release() }
                runCatching { track.release() }
            }
            return if (playbackCancelled.get() || !coroutineActive) true else null
        }

        try {
            val totalFrames = (buffer.size / bytesPerFrame).toLong()
            val expectedDurationMs = (totalFrames * 1_000L) / header.sampleRateHz.toLong()
            val maxDrainMs = (expectedDurationMs + STATIC_DRAIN_SLACK_MS).coerceAtLeast(MIN_SHORT_DRAIN_TIMEOUT_MS)
            awaitTrackDrain(
                track = track,
                totalFrames = totalFrames,
                sampleRateHz = header.sampleRateHz,
                maxDrainMs = maxDrainMs,
                stopWhenNotPlaying = true,
            )
            return true
        } finally {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
                runCatching {
                    if (playbackCancelled.get()) {
                        track.pause()
                        track.flush()
                    }
                    track.stop()
                }
                runCatching { enhancer?.enabled = false }
                runCatching { enhancer?.release() }
                runCatching { track.release() }
            }
        }
    }

    private suspend fun awaitTrackDrain(
        track: AudioTrack,
        totalFrames: Long,
        sampleRateHz: Int,
        maxDrainMs: Long,
        stopWhenNotPlaying: Boolean = false,
    ) {
        val startNanos = System.nanoTime()
        var lastFrames = -1L
        var lastAdvanceNanos = startNanos
        while (currentCoroutineContext().isActive && !playbackCancelled.get()) {
            val nowNanos = System.nanoTime()
            val (playedFrames, stoppedEarly) = synchronized(trackLock) {
                if (activeTrack !== track) {
                    totalFrames to true
                } else {
                    val pos = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val notPlaying = stopWhenNotPlaying && track.playState == AudioTrack.PLAYSTATE_STOPPED
                    pos to notPlaying
                }
            }
            if (stoppedEarly) break
            if (playedFrames != lastFrames) {
                lastFrames = playedFrames
                lastAdvanceNanos = nowNanos
            }
            val elapsedMs = (nowNanos - startNanos) / 1_000_000L
            val stalledMs = (nowNanos - lastAdvanceNanos) / 1_000_000L
            val decision = AudioTrackDrainPolicy.evaluate(
                playedFrames = playedFrames,
                totalFrames = totalFrames,
                sampleRateHz = sampleRateHz,
                elapsedMs = elapsedMs,
                stalledMs = stalledMs,
                maxDrainMs = maxDrainMs,
                stallGraceMs = DRAIN_STALL_GRACE_MS,
            )
            if (decision != AudioTrackDrainPolicy.Decision.CONTINUE) break
            delay(DRAIN_POLL_INTERVAL_MS)
        }
    }

    private suspend fun speakDirect(engine: TextToSpeech, text: String, volume: Float) {
        ttsMutex.withLock {
            if (playbackCancelled.get()) return
            val utteranceId = "answer-${UUID.randomUUID()}"
            suspendCancellableCoroutine { continuation ->
                val active = ActiveUtterance(utteranceId, continuation)
                activeUtterance.set(active)
                continuation.invokeOnCancellation {
                    if (activeUtterance.compareAndSet(active, null)) engine.stop()
                }
                val params = Bundle().apply {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0.0f, 1.0f))
                }
                val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                if (result != TextToSpeech.SUCCESS && activeUtterance.compareAndSet(active, null)) {
                    continuation.resumeWithException(TtsException("TTS 播放要求失敗"))
                }
            }
        }
    }

    /** 輸出增益；0.0–1.0 線性衰減，1.0–2.0 透過 AudioTrack + LoudnessEnhancer／軟限幅放大。 */
    private fun outputVolume(): Float = settings.ttsVolume.coerceIn(MIN_OUTPUT_VOLUME, MAX_OUTPUT_VOLUME)

    private fun configureListener(engine: TextToSpeech) {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finishActive(null, utteranceId)
            @Deprecated("Deprecated by Android")
            override fun onError(utteranceId: String?) = finishActive(TtsException("TTS 播放失敗"), utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) =
                finishActive(TtsException("TTS 播放失敗：$errorCode"), utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) =
                finishActive(if (interrupted) TtsException("TTS 已中止") else null, utteranceId)
        })
    }

    private fun finishActive(error: Throwable?, utteranceId: String? = null) {
        val active = activeUtterance.get() ?: return
        if (utteranceId != null && utteranceId != active.id) return
        if (!activeUtterance.compareAndSet(active, null)) return
        val continuation = active.continuation
        if (!continuation.isActive) return
        if (error == null) continuation.resume(Unit) else continuation.resumeWithException(error)
    }

    private fun selectVoice(engine: TextToSpeech, requestedEngine: String?): TtsStatus {
        engine.setSpeechRate(settings.speechRate)
        engine.setPitch(settings.pitch)
        val activeEngine = requestedEngine
            ?.takeIf { requested -> engine.engines.any { it.name == requested } }
            ?: engine.defaultEngine.orEmpty()
        val voices = engine.voices.orEmpty()
        val requested = voices.firstOrNull { it.name == settings.ttsVoice }
        val chinese = TtsEngineCatalog.chineseVoices(voices)
        val selected = requested
            ?: chinese.firstOrNull { !it.isNetworkConnectionRequired }
            ?: chinese.firstOrNull()
        if (selected == null || engine.setVoice(selected) != TextToSpeech.SUCCESS) {
            return TtsStatus(false, activeEngine, message = "沒有可用的中文 Voice")
        }
        return TtsStatus(
            available = true,
            engine = activeEngine,
            voice = selected.name,
            locale = selected.locale.toLanguageTag(),
            message = if (selected.isNetworkConnectionRequired) "使用網路 Voice" else "使用離線 Voice",
        )
    }

    private fun acquireFocusForUtterance(): FocusAcquisition = synchronized(focusLock) {
        if (focusSessionDepth.get() > 0 && focusRequest != null) {
            FocusAcquisition.SESSION_HELD
        } else if (requestAudioFocusLocked()) {
            FocusAcquisition.ACQUIRED
        } else {
            FocusAcquisition.DENIED
        }
    }

    private fun requestAudioFocusLocked(): Boolean {
        if (focusRequest != null) return true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAudioAttributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        val granted = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) focusRequest = request
        return granted
    }

    private fun abandonAudioFocusLocked() {
        focusRequest?.let(audioManager::abandonAudioFocusRequest)
        focusRequest = null
    }

    private fun clearStaleTempFiles() {
        runCatching {
            cacheDirectory.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".wav")) file.delete()
            }
        }
    }

    override fun stop() {
        playbackCancelled.set(true)
        synchronized(trackLock) {
            activeTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
        }
        tts?.stop()
        finishActive(TtsException("TTS 已取消"))
        synchronized(focusLock) {
            focusSessionDepth.set(0)
            abandonAudioFocusLocked()
        }
    }

    private fun shutdownTtsOnly() {
        stop()
        prewarmedPhrase.set(null)
        synchronized(cacheLock) { shortPhraseCache.clear() }
        tts?.shutdown()
        tts = null
    }

    override fun close() {
        shutdownTtsOnly()
        clearStaleTempFiles()
    }

    private companion object {
        const val MIN_OUTPUT_VOLUME = 0.0f
        const val MAX_OUTPUT_VOLUME = 2.0f
        const val CACHE_DIR_NAME = "tts_tmp"
        const val WRITE_CHUNK_BYTES = 4_096
        const val SHORT_UTTERANCE_THRESHOLD_MS = 1_000L
        const val SHORT_STATIC_MAX_MS = 1_500L
        const val MAX_STATIC_TRACK_BYTES = 256 * 1024
        const val SHORT_TAIL_SILENCE_MS = 20L
        const val TAIL_SILENCE_MS = 50L
        const val DRAIN_POLL_INTERVAL_MS = 10L
        const val DRAIN_STALL_GRACE_MS = AudioTrackDrainPolicy.DEFAULT_STALL_GRACE_MS
        const val STATIC_DRAIN_SLACK_MS = 400L
        const val SHORT_DRAIN_SLACK_MS = 350L
        const val MIN_SHORT_DRAIN_TIMEOUT_MS = 350L
        const val DRAIN_EXTRA_TIMEOUT_MS = 500L
        const val MIN_DRAIN_TIMEOUT_MS = 800L
        const val SYNTHESIS_TIMEOUT_MS = 10_000L
        /** 僅快取短喚醒語句（如「我在」）與少量常見短回覆，避免長答案佔用記憶體。 */
        const val MAX_CACHED_PHRASE_LENGTH = 20
        const val MAX_SHORT_CACHE_ENTRIES = 4
        const val MAX_CACHED_WAV_BYTES = 512 * 1024
        /** 單句合成 WAV 上限（約 30 秒 48kHz stereo PCM），避免異常引擎產出過大暫存檔導致 OOM。 */
        const val MAX_WAV_BYTES = 8 * 1024 * 1024L
    }
}
