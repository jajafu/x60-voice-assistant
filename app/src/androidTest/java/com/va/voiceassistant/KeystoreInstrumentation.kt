package com.va.voiceassistant

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import com.va.voiceassistant.asr.AsrResult
import com.va.voiceassistant.asr.SpeechRecognizerEngine
import com.va.voiceassistant.asr.SystemSpeechRecognizerEngine
import com.va.voiceassistant.asr.SystemSpeechRecognizerSupport
import com.va.voiceassistant.audio.AudioCaptureEngine
import com.va.voiceassistant.audio.AudioFrame
import com.va.voiceassistant.audio.AudioInputEngine
import com.va.voiceassistant.audio.BoundedAudioFrameQueue
import com.va.voiceassistant.audio.WakeAcknowledgement
import com.va.voiceassistant.audio.WakeAcknowledgementPlayer
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.diagnostics.M1DiagnosticsRepository
import com.va.voiceassistant.kws.SherpaWakeWordEngine
import com.va.voiceassistant.kws.WakeWordEngine
import com.va.voiceassistant.music.MusicCabinController
import com.va.voiceassistant.music.MusicCabinFavoriteAccess
import com.va.voiceassistant.music.MusicCabinFavoriteListenerService
import com.va.voiceassistant.music.MusicCommand
import com.va.voiceassistant.music.MusicCommandRouter
import com.va.voiceassistant.orchestration.VoiceOrchestrator
import com.va.voiceassistant.orchestration.VoiceState
import com.va.voiceassistant.security.AndroidKeystoreSecretStore
import com.va.voiceassistant.tts.AndroidTtsEngine
import com.va.voiceassistant.tts.PcmAudioGain
import com.va.voiceassistant.tts.SpeechOutputEngine
import com.va.voiceassistant.tts.TtsStatus
import com.va.voiceassistant.vad.SpeechEndpointConfig
import com.va.voiceassistant.vad.SpeechEndpointDetector
import com.va.voiceassistant.vad.VadEngine
import com.va.voiceassistant.vad.VadObservation
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Device-only round trip; uses a synthetic value and deletes it before finishing. */
class KeystoreInstrumentation : Instrumentation() {
    private var mode: String = "keystore"
    private var musicQuery: String = ""
    private var simTranscript: String = ""
    private var simMusicPkg: String = MusicCabinController.DEFAULT_PACKAGE_NAME
    private var simMusicService: String = MusicCabinController.DEFAULT_SERVICE_NAME
    private var simMusicAppName: String = "MusicCabin"
    private var simFollowUpSeconds: Int = AssistantSettings.DEFAULT_FOLLOW_UP_SECONDS

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        mode = arguments?.getString("mode").orEmpty().ifBlank { "keystore" }
        musicQuery = arguments?.getString("query").orEmpty()
        simTranscript = arguments?.getString("transcript").orEmpty()
        if (arguments?.containsKey("music_pkg") == true) {
            val raw = arguments.getString("music_pkg").orEmpty()
            simMusicPkg = if (raw.equals("NONE", ignoreCase = true)) "" else raw
        }
        if (arguments?.containsKey("music_service") == true) {
            val raw = arguments.getString("music_service").orEmpty()
            simMusicService = if (raw.equals("NONE", ignoreCase = true)) "" else raw
        }
        if (arguments?.containsKey("music_app_name") == true) {
            simMusicAppName = arguments.getString("music_app_name").orEmpty()
        }
        arguments?.getString("follow_up")?.toIntOrNull()?.let { simFollowUpSeconds = it }
        start()
    }

    override fun onStart() {
        if (mode == "measure_wake_latency") {
            testMeasureWakeLatency()
            return
        }
        if (mode == "simulate_voice_command") {
            testSimulatedVoiceCommand()
            return
        }
        if (mode == "wake_phrase") {
            testWakePhrase()
            return
        }
        if (mode == "musiccabin_connection") {
            testMusicCabinConnection()
            return
        }
        if (mode == "musiccabin_search") {
            testMusicCabinSearch()
            return
        }
        if (mode == "musiccabin_controls") {
            testMusicCabinControls()
            return
        }
        if (mode == "musiccabin_voice_interruption") {
            testMusicCabinVoiceInterruption()
            return
        }
        val results = Bundle()
        val store = AndroidKeystoreSecretStore(targetContext)
        val expected = "sk-device-instrumentation-only-1234".toCharArray()
        try {
            store.deleteApiKey()
            store.saveApiKey(expected.copyOf())
            val actual = checkNotNull(store.readApiKey())
            try {
                check(actual.contentEquals(expected))
                check(store.maskedApiKey() == "••••1234")
                store.deleteApiKey()
                check(store.readApiKey() == null)
                results.putString("keystore_round_trip", "PASS")
            } finally {
                actual.fill('\u0000')
            }
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("keystore_round_trip", "FAIL:${error.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, results)
        } finally {
            expected.fill('\u0000')
            store.deleteApiKey()
        }
    }

    /**
     * 模擬語音辨識送出文字指令，完整跑真實 VoiceOrchestrator → MusicCommandRouter → MusicCabinController
     * （含喚醒暫停、指令執行與對話結束恢復），供 MuMu／真機對 YouTube 與 MusicCabin 進行端到端驗收。
     */
    private fun testSimulatedVoiceCommand() {
        val results = Bundle()
        val audioManager = targetContext.getSystemService(AudioManager::class.java)
        val notificationGranted = MusicCabinFavoriteAccess.isGranted(targetContext)
        results.putString("transcript", simTranscript)
        results.putString("music_pkg", simMusicPkg)
        results.putBoolean("notification_access", notificationGranted)
        results.putString(
            "parsed_command",
            MusicCommandRouter.parse(simTranscript, simMusicAppName)?.toString() ?: "null",
        )
        results.putBoolean("audio_active_before", audioManager?.isMusicActive == true)
        results.putString("sessions_before", dumpActiveSessions())

        val spoken = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var orchestrator: VoiceOrchestrator? = null
        try {
            runBlocking {
                val wakeFrames = Channel<AudioFrame>(Channel.UNLIMITED)
                val wakeDelivered = AtomicBoolean(false)
                val fakeAudio = object : AudioInputEngine {
                    override val frameQueue = BoundedAudioFrameQueue(16)
                    @Volatile private var running = false
                    override fun isRunning(): Boolean = running
                    override fun start(): String {
                        running = true
                        return "SIMULATED"
                    }
                    override suspend fun nextFrame(timeoutMs: Long): AudioFrame? {
                        return wakeFrames.tryReceive().getOrNull() ?: run {
                            delay(25)
                            null
                        }
                    }
                    override fun stop() { running = false }
                }
                val fakeKws = object : WakeWordEngine {
                    override fun accept(frame: AudioFrame): Boolean = frame.samples.firstOrNull() == 9.toShort()
                    override fun reset() = Unit
                    override fun close() = Unit
                }
                val fakeVad = object : VadEngine {
                    override fun accept(frame: AudioFrame) = VadObservation(false)
                    override fun reset() = Unit
                    override fun close() = Unit
                }
                val asrSubmitted = AtomicBoolean(false)
                val fakeAsr = object : SpeechRecognizerEngine {
                    override val modelId: String = "simulated-asr"
                    override val takesOverMicrophone: Boolean = true
                    override fun beginSession() = Unit
                    override fun accept(frame: AudioFrame): String? = null
                    override fun finish(): AsrResult {
                        return if (asrSubmitted.compareAndSet(false, true)) {
                            AsrResult(
                                text = simTranscript,
                                audioDurationMs = 500,
                                recognitionDurationMs = 10,
                                realTimeFactor = 0.02,
                                finalLatencyMs = 10,
                            )
                        } else {
                            // 若進入 Follow Up，回傳空白表示無追問。
                            AsrResult(
                                text = "",
                                audioDurationMs = 0,
                                recognitionDurationMs = 0,
                                realTimeFactor = 0.0,
                                finalLatencyMs = 0,
                            )
                        }
                    }
                    override fun cancel() = Unit
                    override fun close() = Unit
                }
                val fakeAck = object : WakeAcknowledgement {
                    override suspend fun playAndAwait(speechOutput: SpeechOutputEngine?, response: String) {
                        // 模擬短暫「我在」播報，讓並行 holdJob 有真實視窗執行。
                        delay(150)
                    }
                    override fun release() = Unit
                }
                val speechDone = CompletableDeferred<Unit>()
                val fakeTts = object : SpeechOutputEngine {
                    override suspend fun initialize() = TtsStatus(true, "sim", "sim", "ok")
                    override suspend fun speak(text: String) {
                        spoken += text
                        delay(150)
                        speechDone.complete(Unit)
                    }
                    override fun stop() = Unit
                    override fun close() = Unit
                }
                val musicController = MusicCabinController(
                    context = targetContext,
                    musicPackageName = simMusicPkg,
                    musicServiceName = simMusicService,
                    musicAppName = simMusicAppName.ifBlank { "音樂 App" },
                )
                val settings = AssistantSettings(
                    musicAppName = simMusicAppName,
                    musicPackageName = simMusicPkg,
                    musicServiceName = simMusicService,
                    followUpSeconds = simFollowUpSeconds,
                    bargeInEnabled = false,
                    llmCorrectionEnabled = false,
                )
                val created = VoiceOrchestrator(
                    scope = scope,
                    audio = fakeAudio,
                    kws = fakeKws,
                    vad = fakeVad,
                    asr = fakeAsr,
                    acknowledgementPlayer = fakeAck,
                    endpointDetector = SpeechEndpointDetector(SpeechEndpointConfig()),
                    convertText = { it },
                    settings = settings,
                    musicExecutor = musicController,
                    speechOutput = fakeTts,
                    audioResumeDelayMs = 200,
                )
                orchestrator = created
                val enteredFollowUp = AtomicBoolean(false)
                val stateWatcher = launch {
                    created.state.collect { st ->
                        if (st == VoiceState.FOLLOW_UP) enteredFollowUp.set(true)
                    }
                }
                created.start()
                withTimeout(5_000) {
                    created.state.first { it == VoiceState.IDLE_KWS }
                }
                if (wakeDelivered.compareAndSet(false, true)) {
                    wakeFrames.trySend(AudioFrame(shortArrayOf(9), 1L))
                }
                // 等待進入處理並回到 IDLE_KWS（或進入 ERROR）。
                withTimeout(20_000) {
                    created.state.first { it == VoiceState.WAKE_ACK }
                    created.state.first { it == VoiceState.IDLE_KWS || it == VoiceState.ERROR }
                }
                stateWatcher.cancel()
                // 給目標媒體 App 1.5 秒穩定狀態（例如 resumeAfterVoice 送出 play 後切換到 PLAYING）。
                delay(1_500)
                results.putString("final_state", created.state.value.name)
                results.putBoolean("entered_follow_up", enteredFollowUp.get())
                results.putString("spoken", spoken.joinToString(" | "))
                results.putBoolean("audio_active_after", audioManager?.isMusicActive == true)
                results.putString("sessions_after", dumpActiveSessions())
            }
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("spoken", spoken.joinToString(" | "))
            results.putString("sessions_after", dumpActiveSessions())
            results.putString("error", "${error.javaClass.simpleName}:${error.message}")
            finish(Activity.RESULT_CANCELED, results)
        } finally {
            runBlocking {
                orchestrator?.close()
                runCatching { withTimeout(5_000) { orchestrator?.awaitClosed() } }
            }
            scope.cancel()
        }
    }

    private fun dumpActiveSessions(): String {
        if (!MusicCabinFavoriteAccess.isGranted(targetContext)) return "NO_NOTIFICATION_ACCESS"
        return runCatching {
            val manager = targetContext.getSystemService(MediaSessionManager::class.java)
                ?: return "NO_MANAGER"
            val component = ComponentName(targetContext, MusicCabinFavoriteListenerService::class.java)
            val sessions = manager.getActiveSessions(component)
            if (sessions.isEmpty()) return "EMPTY"
            sessions.mapIndexed { idx, controller ->
                val state = controller.playbackState
                val stateName = when (state?.state) {
                    PlaybackState.STATE_PLAYING -> "PLAYING"
                    PlaybackState.STATE_PAUSED -> "PAUSED"
                    PlaybackState.STATE_BUFFERING -> "BUFFERING"
                    PlaybackState.STATE_STOPPED -> "STOPPED"
                    PlaybackState.STATE_NONE -> "NONE"
                    else -> "OTHER(${state?.state})"
                }
                val title = controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                val pos = state?.position ?: -1L
                val actions = state?.actions ?: 0L
                val flags = buildList {
                    if (actions and PlaybackState.ACTION_PLAY != 0L) add("PLAY")
                    if (actions and PlaybackState.ACTION_PAUSE != 0L) add("PAUSE")
                    if (actions and PlaybackState.ACTION_PLAY_PAUSE != 0L) add("PP")
                    if (actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L) add("NEXT")
                    if (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L) add("PREV")
                }.joinToString(",")
                "#$idx:${controller.packageName}[$stateName,pos=$pos,act=$flags,title=$title]"
            }.joinToString(" ; ")
        }.getOrElse { "ERR:${it.javaClass.simpleName}:${it.message}" }
    }

    private fun testWakePhrase() {
        val results = Bundle()
        try {
            SherpaWakeWordEngine(targetContext.assets, "小幫手").use { it.reset() }
            results.putString("wake_phrase", "PASS")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("wake_phrase", "FAIL:${error.javaClass.simpleName}:${error.message}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun testMusicCabinConnection() {
        val results = Bundle()
        try {
            val result = runBlocking {
                MusicCabinController(targetContext).execute(MusicCommand.Pause)
            }
            check(!result.message.startsWith("還沒連上 MusicCabin"))
            check(!result.message.startsWith("音樂 App 拒絕"))
            results.putString("musiccabin_connection", "PASS:${result.message}")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("musiccabin_connection", "FAIL:${error.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun testMusicCabinSearch() {
        val results = Bundle()
        try {
            check(musicQuery.isNotBlank())
            val controller = MusicCabinController(targetContext)
            val result = runBlocking {
                val playback = controller.execute(MusicCommand.SearchAndPlay(musicQuery))
                if (playback.deferredMessage != null) {
                    controller.execute(MusicCommand.Pause)
                }
                playback
            }
            results.putString("musiccabin_search", result.message)
            finish(
                if (result.deferredMessage != null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                results,
            )
        } catch (error: Throwable) {
            results.putString("musiccabin_search", "FAIL:${error.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun testMusicCabinControls() {
        val results = Bundle()
        val controller = MusicCabinController(targetContext)
        try {
            val responses = runBlocking {
                try {
                    listOf(
                        controller.execute(MusicCommand.Play),
                        controller.execute(MusicCommand.Next),
                        controller.execute(MusicCommand.Previous),
                    )
                } finally {
                    controller.execute(MusicCommand.Pause)
                }
            }
            check(responses.all { it.deferredMessage != null })
            results.putString("musiccabin_controls", "PASS")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("musiccabin_controls", "FAIL:${error.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun testMusicCabinVoiceInterruption() {
        val results = Bundle()
        val controller = MusicCabinController(targetContext)
        var stage = "start-playback"
        try {
            runBlocking {
                try {
                    val initialPlayback = controller.execute(MusicCommand.Play)
                    check(initialPlayback.deferredMessage != null) { initialPlayback.message }
                    stage = "pause-for-wake"
                    check(controller.pauseForVoice()) { "pauseForVoice returned false" }
                    delay(600)
                    stage = "confirm-paused"
                    val paused = controller.execute(MusicCommand.Pause)
                    check(paused.message == "音樂已經暫停了。") { paused.message }
                    stage = "avoid-pausing-twice"
                    check(!controller.pauseForVoice()) { "paused session was reported as playing" }
                    stage = "next-while-paused"
                    val next = controller.execute(MusicCommand.Next)
                    check(next.deferredMessage != null) { next.message }
                    controller.pauseForVoice()
                    delay(300)
                    val pausedAfterNext = controller.execute(MusicCommand.Pause)
                    check(pausedAfterNext.message == "音樂已經暫停了。") { pausedAfterNext.message }
                    stage = "previous-while-paused"
                    val previous = controller.execute(MusicCommand.Previous)
                    check(previous.deferredMessage != null) { previous.message }
                    controller.pauseForVoice()
                    delay(300)
                    val pausedAfterPrevious = controller.execute(MusicCommand.Pause)
                    check(pausedAfterPrevious.message == "音樂已經暫停了。") { pausedAfterPrevious.message }
                    stage = "resume-after-voice"
                    check(controller.resumeAfterVoice()) { "resumeAfterVoice returned false" }
                    delay(300)
                    stage = "confirm-resumed"
                    val resumed = controller.execute(MusicCommand.Play)
                    check(resumed.deferredMessage != null) { resumed.message }
                } finally {
                    controller.execute(MusicCommand.Pause)
                }
            }
            results.putString("musiccabin_voice_interruption", "PASS:playing-paused-resumed-paused")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("musiccabin_voice_interruption", "FAIL:$stage:${error.javaClass.simpleName}:${error.message}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    /**
     * 辦公室靜音真機量測：不發出外放聲音、無需開口說話，透過觸發模擬喚醒詞事件，
     * 完整執行真實 AudioCaptureEngine + AndroidTtsEngine(volume=0) + SystemSpeechRecognizerEngine + VoiceOrchestrator，
     * 對照「無預啟動（1.1.8 基準）」與「1.1.9 方案 1+2 連續多輪」之『我在』播完到提示音（onReadyForSpeech）實測毫秒數。
     */
    private fun testMeasureWakeLatency() {
        val results = Bundle()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            runBlocking {
                val probe = SystemSpeechRecognizerSupport.probe(targetContext)
                val confirmed = probe as? SystemSpeechRecognizerSupport.SystemRecognitionProbe.Confirmed
                check(confirmed != null) { "system ASR probe failed: $probe" }
                results.putString("asr_language", confirmed.language)

                // 1) 量測本機系統 TTS 合成「我在」的原始 WAV 長度 vs 方案 1 靜音裁切後長度（完全靜音，不播音），
                //    並順便直接探測 vivo V2458A 上 AudioTrack MODE_STATIC 的 playbackHeadPosition 真實行為！
                val silentSettings = AssistantSettings(ttsVolume = 0.0f)
                val (rawWavMs, trimmedWavMs, trackProbeInfo) = probeRawWavAndStaticTrack(silentSettings.wakeAcknowledgement)
                results.putLong("raw_wav_ms", rawWavMs)
                results.putLong("trimmed_wav_ms", trimmedWavMs)
                results.putLong("silence_trimmed_ms", (rawWavMs - trimmedWavMs).coerceAtLeast(0L))
                results.putString("static_track_probe", trackProbeInfo)

                // 2) 實測跑 A 組（基準：無預啟動，模擬 1.1.8 等「我在」播完才 startListening）2 輪，
                //    再跑 B 組（1.1.9 方案 1+2：含裁切靜音、MODE_STATIC 與自適應重疊預啟動）3 輪。
                //    每組使用獨立 AndroidTtsEngine（因為 VoiceOrchestrator.close() 會關閉傳入的 speechOutput）。
                suspend fun runBatch(label: String, enablePrestart: Boolean, rounds: Int) {
                    val ttsEngine = AndroidTtsEngine(targetContext, silentSettings)
                    val ttsStatus = ttsEngine.initialize()
                    results.putString("${label}_tts_status", "${ttsStatus.available}/${ttsStatus.engine}/${ttsStatus.voice}")
                    if (ttsStatus.available) {
                        ttsEngine.prewarmPhrase(silentSettings.wakeAcknowledgement)
                    }

                    val wakeTrigger = AtomicBoolean(false)
                    val readyAtMs = AtomicLong(-1L)
                    var readyLatch = CountDownLatch(1)
                    val realSystemAsr = SystemSpeechRecognizerEngine(
                        context = targetContext,
                        waitForSpeechMs = 5_000L,
                        maxUtteranceMs = 20_000L,
                        language = confirmed.language,
                        onReadyForSpeech = {
                            readyAtMs.set(SystemClock.elapsedRealtime())
                            readyLatch.countDown()
                        },
                    )
                    val asrForRun: SpeechRecognizerEngine = if (enablePrestart) {
                        realSystemAsr
                    } else {
                        object : SpeechRecognizerEngine by realSystemAsr {
                            override fun recommendedPrestartDelayMs(): Long? = null
                            override fun prestartListening(playReadyCue: Boolean, waitForSpeechTimeoutMs: Long?): Boolean = false
                            override fun onAcknowledgementCompleted() = Unit
                        }
                    }
                    val audio = AudioCaptureEngine(
                        context = targetContext,
                        preferredAudioSource = silentSettings.wakeAudioSource,
                        onFrame = {},
                        onDroppedFrame = {},
                        onReadError = { _, _ -> },
                        onFatalError = { _, _ -> },
                    )
                    val ackDoneAtMs = AtomicLong(-1L)
                    val silentAck = object : WakeAcknowledgement {
                        override suspend fun playAndAwait(speechOutput: SpeechOutputEngine?, response: String) {
                            if (speechOutput != null) {
                                speechOutput.speak(response)
                            }
                            ackDoneAtMs.set(SystemClock.elapsedRealtime())
                        }
                        override fun release() = Unit
                    }
                    val orchestrator = VoiceOrchestrator(
                        scope = scope,
                        audio = audio,
                        kws = object : WakeWordEngine {
                            override fun accept(frame: AudioFrame): Boolean = wakeTrigger.compareAndSet(true, false)
                            override fun reset() = Unit
                            override fun close() = Unit
                        },
                        vad = object : VadEngine {
                            override fun accept(frame: AudioFrame) = VadObservation(false)
                            override fun reset() = Unit
                            override fun close() = Unit
                        },
                        asr = asrForRun,
                        acknowledgementPlayer = silentAck,
                        endpointDetector = SpeechEndpointDetector(SpeechEndpointConfig()),
                        settings = silentSettings,
                        speechOutput = if (ttsStatus.available) ttsEngine else null,
                        audioResumeDelayMs = 300L,
                    )
                    try {
                        M1DiagnosticsRepository.clearDiagnostics()
                        orchestrator.start()
                        withTimeout(5_000L) { orchestrator.state.first { it == VoiceState.IDLE_KWS } }
                        delay(300L)

                        for (round in 1..rounds) {
                            readyAtMs.set(-1L)
                            ackDoneAtMs.set(-1L)
                            readyLatch = CountDownLatch(1)
                            val wakeStartedMs = SystemClock.elapsedRealtime()
                            wakeTrigger.set(true)

                            val gotReady = readyLatch.await(8, TimeUnit.SECONDS)
                            val readyTime = readyAtMs.get()
                            val ackTime = ackDoneAtMs.get()
                            val wakeToReady = if (gotReady && readyTime > 0) readyTime - wakeStartedMs else -1L
                            val ackToReady = if (gotReady && readyTime > 0 && ackTime > 0) readyTime - ackTime else -1L
                            val ttsTime = if (ackTime > 0) ackTime - wakeStartedMs else -1L
                            results.putString(
                                "${label}_r$round",
                                "gotReady=$gotReady,ttsMs=$ttsTime,ackToReadyMs=$ackToReady,wakeToReadyMs=$wakeToReady,state=${orchestrator.state.value}",
                            )
                            orchestrator.cancelSession()
                            withTimeout(5_000L) { orchestrator.state.first { it == VoiceState.IDLE_KWS } }
                            delay(800L)
                        }
                    } finally {
                        val timingLogs = M1DiagnosticsRepository.ringLog.snapshot()
                            .filter {
                                it.event in setOf(
                                    "WAKE_ACK_TIMING",
                                    "ASR_READY_TIMING",
                                    "ASR_PRESTART_RESTART",
                                    "ERROR",
                                    "SESSION_ERROR",
                                )
                            }
                            .joinToString(" | ") { "${it.event}(${it.errorCode ?: ""}:${it.detail})" }
                        results.putString("${label}_ring_log", timingLogs)
                        orchestrator.close()
                        orchestrator.awaitClosed()
                    }
                }

                runBatch("baseline_no_prestart", enablePrestart = false, rounds = 2)
                delay(1_000L)
                runBatch("v119_prestart", enablePrestart = true, rounds = 3)
            }
            results.putString("measure_wake_latency", "PASS")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("measure_wake_latency", "FAIL:${error.javaClass.simpleName}:${error.message}")
            finish(Activity.RESULT_CANCELED, results)
        } finally {
            scope.cancel()
        }
    }

    private fun probeRawWavAndStaticTrack(phrase: String): Triple<Long, Long, String> {
        val initLatch = CountDownLatch(1)
        var initOk = false
        var rawTts: TextToSpeech? = null
        val doneLatch = CountDownLatch(1)
        val uttId = "measure-${UUID.randomUUID()}"
        val outFile = File(targetContext.cacheDir, "$uttId.wav")
        try {
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            mainHandler.post {
                rawTts = TextToSpeech(targetContext) { status ->
                    initOk = status == TextToSpeech.SUCCESS
                    initLatch.countDown()
                }
            }
            if (!initLatch.await(5, TimeUnit.SECONDS) || !initOk) return Triple(-1L, -1L, "tts-init-failed")
            val engine = rawTts ?: return Triple(-1L, -1L, "tts-null")
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == uttId) doneLatch.countDown()
                }
                @Deprecated("Deprecated")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == uttId) doneLatch.countDown()
                }
            })
            val res = engine.synthesizeToFile(phrase, Bundle(), outFile, uttId)
            if (res != TextToSpeech.SUCCESS || !doneLatch.await(8, TimeUnit.SECONDS)) return Triple(-1L, -1L, "synth-failed")
            if (!outFile.isFile || outFile.length() < 44L) return Triple(-1L, -1L, "wav-missing")
            val bytes = outFile.readBytes()
            val header = PcmAudioGain.parseWavHeader(bytes) ?: return Triple(-1L, -1L, "wav-parse-failed")
            val rawMs = PcmAudioGain.pcmDurationMs(header)
            val (trimmedPcm, trimmedHeader) = PcmAudioGain.trimPcm16Silence(bytes, header)
            val trimmedMs = PcmAudioGain.pcmDurationMs(trimmedHeader)

            // 用靜音緩衝區實測 MODE_STATIC 在 V2458A 上的 playbackHeadPosition 推進曲線。
            val silentBuf = ByteArray(trimmedPcm.size)
            val channelOut = if (trimmedHeader.channelCount == 1) {
                android.media.AudioFormat.CHANNEL_OUT_MONO
            } else {
                android.media.AudioFormat.CHANNEL_OUT_STEREO
            }
            val bytesPerFrame = trimmedHeader.channelCount * 2
            val totalFrames = silentBuf.size / bytesPerFrame
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    android.media.AudioFormat.Builder()
                        .setSampleRate(trimmedHeader.sampleRateHz)
                        .setChannelMask(channelOut)
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(silentBuf.size)
                .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                .build()
            val trace = StringBuilder("sr=${trimmedHeader.sampleRateHz},ch=${trimmedHeader.channelCount},totalFrames=$totalFrames,state=${track.state}")
            try {
                val written = track.write(silentBuf, 0, silentBuf.size)
                trace.append(",written=$written")
                val t0 = SystemClock.elapsedRealtime()
                track.play()
                for (step in 1..12) {
                    Thread.sleep(100)
                    val dt = SystemClock.elapsedRealtime() - t0
                    val pos = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    trace.append(" | ${dt}ms:pos=$pos,ps=${track.playState}")
                    if (pos >= totalFrames) break
                }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
            return Triple(rawMs, trimmedMs, trace.toString())
        } finally {
            runCatching { rawTts?.shutdown() }
            runCatching { outFile.delete() }
        }
    }
}
