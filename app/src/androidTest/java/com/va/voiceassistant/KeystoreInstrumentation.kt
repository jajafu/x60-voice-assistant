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
import com.va.voiceassistant.audio.AudioFrame
import com.va.voiceassistant.audio.AudioInputEngine
import com.va.voiceassistant.audio.BoundedAudioFrameQueue
import com.va.voiceassistant.audio.WakeAcknowledgement
import com.va.voiceassistant.data.AssistantSettings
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
import com.va.voiceassistant.tts.SpeechOutputEngine
import com.va.voiceassistant.tts.TtsStatus
import com.va.voiceassistant.vad.SpeechEndpointConfig
import com.va.voiceassistant.vad.SpeechEndpointDetector
import com.va.voiceassistant.vad.VadEngine
import com.va.voiceassistant.vad.VadObservation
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
}
