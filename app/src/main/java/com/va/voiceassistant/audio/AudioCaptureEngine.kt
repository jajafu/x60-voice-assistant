package com.va.voiceassistant.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.va.voiceassistant.diagnostics.VoiceErrorCode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AudioCaptureEngine(
    private val context: Context,
    private val preferredAudioSource: String = SOURCE_MIC,
    override val frameQueue: BoundedAudioFrameQueue = BoundedAudioFrameQueue(FRAME_QUEUE_CAPACITY),
    private val onFrame: () -> Unit,
    private val onDroppedFrame: () -> Unit,
    private val onReadError: (VoiceErrorCode, String) -> Unit,
    private val onFatalError: (VoiceErrorCode, String) -> Unit,
) : AudioInputEngine {
    private val running = AtomicBoolean(false)
    private val resourceLock = Any()
    private val lastFrameElapsedMs = AtomicLong(0)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var hardwareAgc: AutomaticGainControl? = null

    @Volatile
    private var readThread: Thread? = null

    override fun start(): String {
        check(!running.get()) { "AudioCaptureEngine is already running" }
        check(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "RECORD_AUDIO permission is not granted" }

        val (record, agc, sourceName) = createAndStartWithFallback()
        synchronized(resourceLock) {
            check(audioRecord == null) { "Only one AudioRecord may be owned" }
            audioRecord = record
            hardwareAgc = agc
        }
        running.set(true)
        lastFrameElapsedMs.set(SystemClock.elapsedRealtime())
        readThread = Thread(::readLoop, "voiceassistant-audio-read").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return sourceName
    }

    override fun stop() {
        if (!running.getAndSet(false) && audioRecord == null) {
            frameQueue.clear()
            return
        }

        val record = synchronized(resourceLock) { audioRecord }
        runCatching {
            if (record?.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        }
        readThread?.interrupt()
        if (Thread.currentThread() !== readThread) {
            runCatching { readThread?.join(THREAD_JOIN_TIMEOUT_MS) }
        }
        readThread = null

        synchronized(resourceLock) {
            runCatching { hardwareAgc?.release() }
            hardwareAgc = null
            runCatching { audioRecord?.release() }
            audioRecord = null
        }
        frameQueue.clear()
    }

    private fun createAndStartWithFallback(): Triple<AudioRecord, AutomaticGainControl?, String> {
        val candidates = resolveCandidateSourceNames(preferredAudioSource)
        val failures = mutableListOf<String>()
        var lastError: Throwable? = null

        for (sourceName in candidates) {
            val source = toMediaRecorderSource(sourceName)
            var record: AudioRecord? = null
            var agc: AutomaticGainControl? = null
            try {
                record = createRecord(source)
                if (sourceName == SOURCE_MIC) {
                    agc = attachHardwareAgc(record.audioSessionId)
                }
                startRecord(record)
                val reportedSource = if (agc != null) "$sourceName+HW_AGC" else sourceName
                return Triple(record, agc, reportedSource)
            } catch (error: Throwable) {
                runCatching { agc?.release() }
                runCatching { record?.release() }
                failures += "$sourceName=${error.javaClass.simpleName}"
                lastError = error
            }
        }

        throw AudioInitializationException(failures.joinToString("; "), lastError)
    }

    private fun attachHardwareAgc(audioSessionId: Int): AutomaticGainControl? = runCatching {
        if (!AutomaticGainControl.isAvailable()) return null
        AutomaticGainControl.create(audioSessionId)?.let { agc ->
            val status = agc.setEnabled(true)
            if (status == AudioEffect.SUCCESS && agc.enabled) {
                agc
            } else {
                runCatching { agc.release() }
                null
            }
        }
    }.getOrNull()

    private fun createRecord(source: Int): AudioRecord {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission was revoked")
        }
        val minBufferBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferBytes <= 0) {
            throw AudioInitializationException("getMinBufferSize=$minBufferBytes")
        }
        val bufferBytes = max(minBufferBytes, FRAME_BYTES * 2)
        val record = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(bufferBytes)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            val invalidState = record.state
            record.release()
            throw AudioInitializationException("AudioRecord state=$invalidState")
        }
        return record
    }

    private fun startRecord(record: AudioRecord) {
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw AudioInitializationException("recordingState=${record.recordingState}")
            }
        } catch (error: Throwable) {
            runCatching { record.release() }
            throw error
        }
    }

    private fun readLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val readBuffer = ShortArray(FRAME_SAMPLES)
        while (running.get()) {
            val record = synchronized(resourceLock) { audioRecord } ?: break
            val read = try {
                record.read(
                    readBuffer,
                    0,
                    readBuffer.size,
                    AudioRecord.READ_BLOCKING,
                )
            } catch (securityError: SecurityException) {
                reportFatal(VoiceErrorCode.PERMISSION_MIC_DENIED, securityError.javaClass.simpleName)
                break
            } catch (runtimeError: RuntimeException) {
                reportFatal(VoiceErrorCode.AUDIO_READ_FAILED, runtimeError.javaClass.simpleName)
                break
            }

            if (!running.get()) break

            when {
                read > 0 -> {
                    val frame = AudioFrame(
                        samples = readBuffer.copyOf(read),
                        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
                    )
                    if (frameQueue.offerDroppingOldest(frame)) onDroppedFrame()
                    lastFrameElapsedMs.set(SystemClock.elapsedRealtime())
                    onFrame()
                }

                read == AudioRecord.ERROR_DEAD_OBJECT -> {
                    reportFatal(VoiceErrorCode.AUDIO_READ_DEAD_OBJECT, "read=$read")
                    break
                }

                read < 0 -> {
                    onReadError(VoiceErrorCode.AUDIO_READ_FAILED, "read=$read")
                    reportFatal(VoiceErrorCode.AUDIO_READ_FAILED, "read=$read")
                    break
                }
            }
        }
    }

    private fun reportFatal(code: VoiceErrorCode, detail: String) {
        running.set(false)
        onReadError(code, detail)
        onFatalError(code, detail)
    }

    override fun isRunning(): Boolean = running.get()

    override suspend fun nextFrame(timeoutMs: Long): AudioFrame? {
        frameQueue.pollNow()?.let { return it }
        return withContext(Dispatchers.IO) { frameQueue.poll(timeoutMs) }
    }

    fun isStalled(nowElapsedMs: Long, thresholdMs: Long = 3_000): Boolean =
        running.get() && nowElapsedMs - lastFrameElapsedMs.get() >= thresholdMs

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_DURATION_MS = 20
        const val FRAME_SAMPLES = SAMPLE_RATE_HZ * FRAME_DURATION_MS / 1_000
        private const val FRAME_BYTES = FRAME_SAMPLES * 2
        private const val FRAME_QUEUE_CAPACITY = 50
        private const val THREAD_JOIN_TIMEOUT_MS = 1_500L
        const val SOURCE_VOICE_RECOGNITION = "VOICE_RECOGNITION"
        const val SOURCE_MIC = "MIC"
        const val SOURCE_UNPROCESSED = "UNPROCESSED"

        internal fun resolveCandidateSourceNames(preferred: String): List<String> = when (preferred) {
            SOURCE_VOICE_RECOGNITION -> listOf(SOURCE_VOICE_RECOGNITION, SOURCE_MIC)
            SOURCE_UNPROCESSED -> listOf(SOURCE_UNPROCESSED, SOURCE_MIC, SOURCE_VOICE_RECOGNITION)
            else -> listOf(SOURCE_MIC, SOURCE_VOICE_RECOGNITION)
        }

        private fun toMediaRecorderSource(sourceName: String): Int = when (sourceName) {
            SOURCE_VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            SOURCE_UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            else -> MediaRecorder.AudioSource.MIC
        }
    }
}

class AudioInitializationException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
