package com.va.voiceassistant.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.va.voiceassistant.MainActivity
import com.va.voiceassistant.R
import com.va.voiceassistant.BuildConfig
import com.va.voiceassistant.asr.SystemSpeechRecognizerEngine
import com.va.voiceassistant.asr.SystemSpeechRecognizerSupport
import com.va.voiceassistant.asr.TraditionalChineseConverter
import com.va.voiceassistant.audio.AudioCaptureEngine
import com.va.voiceassistant.audio.WakeAcknowledgementPlayer
import com.va.voiceassistant.diagnostics.M1DiagnosticsRepository
import com.va.voiceassistant.diagnostics.VoiceErrorCode
import com.va.voiceassistant.data.SettingsRepository
import com.va.voiceassistant.liveinfo.LiveInfoToolExecutor
import com.va.voiceassistant.llm.OpenAiCompatibleLlmProvider
import com.va.voiceassistant.llm.LlmTranscriptCorrector
import com.va.voiceassistant.music.MusicCabinController
import com.va.voiceassistant.navigation.NavigationActionExecutor
import com.va.voiceassistant.navigation.NavigationAppCatalog
import com.va.voiceassistant.reminder.AndroidReminderActionExecutor
import com.va.voiceassistant.reminder.AndroidAlarmActionExecutor
import com.va.voiceassistant.kws.KwsModelPack
import com.va.voiceassistant.kws.SherpaWakeWordEngine
import com.va.voiceassistant.model.ModelPackManager
import com.va.voiceassistant.orchestration.VoiceOrchestrator
import com.va.voiceassistant.security.AndroidKeystoreSecretStore
import com.va.voiceassistant.tts.AndroidTtsEngine
import com.va.voiceassistant.tts.SpeechOutputEngine
import com.va.voiceassistant.ui.DeviceUiMode
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.orchestration.VoiceState
import com.va.voiceassistant.vad.SherpaVadEngine
import com.va.voiceassistant.vad.SpeechEndpointConfig
import com.va.voiceassistant.vad.SpeechEndpointDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class VoiceForegroundService : Service() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private val active = AtomicBoolean(false)
    private val cleanupStarted = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private var orchestrator: VoiceOrchestrator? = null
    private var audioCapture: AudioCaptureEngine? = null
    private var healthJob: Job? = null
    private var stateNotificationJob: Job? = null
    private var navExecutorForService: NavigationActionExecutor? = null

    /** 背景導航待開啟的路線 Intent；掛在常駐通知的「開啟地圖」按鈕，回到 idle 即清除。 */
    @Volatile private var pendingMapIntent: Intent? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeWakePhrase = AssistantSettings.DEFAULT_WAKE_PHRASE

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopFromUser()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                orchestrator?.pause()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                orchestrator?.resume()
                return START_NOT_STICKY
            }
            ACTION_CANCEL, ACTION_SILENCE -> {
                orchestrator?.cancelSession()
                return START_NOT_STICKY
            }
        }
        startAsForeground()
        if (active.compareAndSet(false, true)) {
            cleanupStarted.set(false)
            ServiceStateRepository.setRunning(true)
            M1DiagnosticsRepository.resetForStart(KwsModelPack.ID, KwsModelPack.ARCHIVE_SHA256)
            serviceScope.launch { initializeResources() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanup(removeNotification = true)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun dump(fd: FileDescriptor, writer: PrintWriter, args: Array<out String>) {
        val snapshot = M1DiagnosticsRepository.snapshot.value
        writer.println("state=${snapshot.phase}")
        writer.println("audio_frames=${snapshot.audioFrameCount}")
        writer.println("wake_count=${snapshot.wakeCount}")
        writer.println("wake_timestamp_epoch_ms=${snapshot.lastWakeTimestampEpochMs ?: "-"}")
        writer.println("service_uptime_ms=${snapshot.serviceUptimeMs}")
        writer.println("audio_errors=${snapshot.audioErrorCount}")
        writer.println("dropped_frames=${snapshot.droppedFrameCount}")
        writer.println("audio_source=${snapshot.audioSource}")
        writer.println("wake_lock_held=${snapshot.wakeLockHeld}")
        writer.println("last_error=${snapshot.lastError ?: "-"}")
        writer.println("kws_model_id=${snapshot.modelId}")
        writer.println("kws_model_archive_sha256=${snapshot.modelSha256}")
        writer.println("asr_model_id=${snapshot.asrModelId}")
        writer.println("asr_rtf=${snapshot.asrRtf ?: "-"}")
        writer.println("asr_final_latency_ms=${snapshot.asrFinalLatencyMs ?: "-"}")
        writer.println("transcript_length=${snapshot.transcriptLength}")
        writer.println("transcript_hash=${snapshot.transcriptHash}")
        writer.println("answer_length=${snapshot.answerLength}")
        writer.println("answer_hash=${snapshot.answerHash}")
        writer.println("llm_http_status=${snapshot.llmHttpStatus ?: "-"}")
        writer.println("llm_first_token_ms=${snapshot.llmFirstTokenLatencyMs ?: "-"}")
        writer.println("llm_total_ms=${snapshot.llmTotalLatencyMs ?: "-"}")
        writer.println("audio_queue=${snapshot.audioQueueDepth}/${snapshot.audioQueueHighWaterMark}")
        writer.println("tts_queue=${snapshot.ttsQueueDepth}/${snapshot.ttsQueueHighWaterMark}")
        writer.println("tts_engine=${snapshot.ttsEngine}")
        writer.println("tts_voice=${snapshot.ttsVoice}")
        writer.println("service_restart_count=${snapshot.serviceRestartCount}")
    }

    private suspend fun initializeResources() {
        val createdKws = AtomicReference<SherpaWakeWordEngine?>(null)
        val createdVad = AtomicReference<SherpaVadEngine?>(null)
        var createdTts: SpeechOutputEngine? = null
        try {
            // 若前一個服務實例仍在背景釋放 AudioRecord／native handle，先短暫等待其收尾，避免重啟搶麥。
            awaitResourcesReleased()
            if (!acquireWakeLock() || !active.get()) return
            val modelManager = ModelPackManager(applicationContext)
            val settings = SettingsRepository(applicationContext).current()
            activeWakePhrase = settings.primaryWakePhrase

            // 並行化（優化 A）：模型驗證、系統辨識探測、TTS 初始化三者互不相依，改為同時
            // 進行，以縮短慢速裝置（如電視）的啟動等待。await 仍依原順序，維持原本的失敗
            // 優先序（KWS→VAD→ASR）與既有診斷行為不變。
            val kwsVerificationDeferred = serviceScope.async(Dispatchers.Default) { KwsModelPack.verify(assets) }
            val vadStatusDeferred = serviceScope.async(Dispatchers.Default) { modelManager.verifyVadAsset() }
            val asrProbeDeferred = serviceScope.async { SystemSpeechRecognizerSupport.probe(applicationContext) }
            val ttsEngine: SpeechOutputEngine = AndroidTtsEngine(applicationContext, settings).also { createdTts = it }
            val ttsStatusDeferred = serviceScope.async { ttsEngine.initialize() }

            // 任一前置失敗時取消其餘並行工作並釋放 TTS，避免資源洩漏。
            suspend fun releaseParallelInit() {
                withContext(NonCancellable) {
                    asrProbeDeferred.cancel()
                    vadStatusDeferred.cancel()
                    kwsVerificationDeferred.cancel()
                    runCatching { ttsStatusDeferred.await() }
                    runCatching { ttsEngine.close() }
                    createdTts = null
                }
            }

            val kwsVerification = kwsVerificationDeferred.await()
            if (!kwsVerification.valid) {
                releaseParallelInit()
                failAndStop(VoiceErrorCode.KWS_MODEL_INVALID, kwsVerification.reason.orEmpty())
                return
            }
            val vadStatus = vadStatusDeferred.await()
            if (!vadStatus.valid) {
                releaseParallelInit()
                failAndStop(VoiceErrorCode.VAD_INIT_FAILED, vadStatus.reason.orEmpty())
                return
            }
            val llmSecretStore = AndroidKeystoreSecretStore(applicationContext)
            val hasLlmApiKey = llmSecretStore.maskedApiKey() != "未設定"
            // 引擎選擇（1.0.16 起）：只使用系統語音辨識。啟動時探測（含中文支援），
            // 探測明說不可用就停止服務；下載式 X-ASR 後備已移除。
            val systemAsrProbe = asrProbeDeferred.await()
            val systemAsrConfirmed = systemAsrProbe as? SystemSpeechRecognizerSupport.SystemRecognitionProbe.Confirmed
            val systemAsrLanguage = systemAsrConfirmed?.language
            // 問不到語言資訊仍會選用系統辨識，把未驗證的原因留在診斷，日後才追得出當時的取捨。
            systemAsrConfirmed?.unverifiedReason?.let(M1DiagnosticsRepository::recordSystemAsrUnverified)
            if (systemAsrLanguage == null) {
                val probeReason = (systemAsrProbe as? SystemSpeechRecognizerSupport.SystemRecognitionProbe.Unavailable)?.reason.orEmpty()
                releaseParallelInit()
                failAndStop(
                    VoiceErrorCode.ASR_INIT_FAILED,
                    "system-asr-unavailable:$probeReason",
                )
                return
            }

            var orchestratorReference: VoiceOrchestrator? = null
            val llmProvider = if (
                settings.connectionVerified && settings.baseUrl.isNotBlank() &&
                settings.model.isNotBlank() && hasLlmApiKey
            ) {
                OpenAiCompatibleLlmProvider(
                    settings = settings,
                    apiKeyProvider = llmSecretStore::readApiKey,
                    allowHttp = BuildConfig.DEBUG,
                )
            } else {
                null
            }
            // 驗證通過後立刻並行載入 KWS 與 VAD ONNX 模型，縮短冷啟動等待。
            val kwsEngineDeferred = serviceScope.async(Dispatchers.Default) {
                val engine = SherpaWakeWordEngine(
                    assetManager = assets,
                    wakePhrase = settings.wakePhrase,
                    softwareAgcEnabled = settings.wakeSoftwareAgcEnabled,
                )
                if (!isActive || !active.get()) {
                    runCatching { engine.close() }
                    throw CancellationException("Service stopped during KWS load")
                }
                createdKws.set(engine)
                engine
            }
            val vadEngineDeferred = serviceScope.async(Dispatchers.Default) {
                val engine = SherpaVadEngine(assets)
                if (!isActive || !active.get()) {
                    runCatching { engine.close() }
                    throw CancellationException("Service stopped during VAD load")
                }
                createdVad.set(engine)
                engine
            }
            val ttsStatus: com.va.voiceassistant.tts.TtsStatus
            val kwsEngine: SherpaWakeWordEngine
            val vadEngine: SherpaVadEngine
            try {
                ttsStatus = ttsStatusDeferred.await()
                M1DiagnosticsRepository.setTtsStatus(ttsStatus.engine, ttsStatus.voice)
                if (!ttsStatus.available) {
                    M1DiagnosticsRepository.recordSessionError(VoiceErrorCode.TTS_ENGINE_MISSING, ttsStatus.message)
                }
                kwsEngine = kwsEngineDeferred.await()
                vadEngine = vadEngineDeferred.await()
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    kwsEngineDeferred.cancel()
                    vadEngineDeferred.cancel()
                    runCatching { kwsEngineDeferred.join() }
                    runCatching { vadEngineDeferred.join() }
                    runCatching { createdKws.getAndSet(null)?.close() }
                    runCatching { createdVad.getAndSet(null)?.close() }
                    runCatching { ttsStatusDeferred.cancel() }
                    runCatching { createdTts?.close() }
                    createdTts = null
                }
                throw error
            }
            val audio = AudioCaptureEngine(
                context = applicationContext,
                preferredAudioSource = settings.wakeAudioSource,
                onFrame = M1DiagnosticsRepository::onAudioFrame,
                onDroppedFrame = M1DiagnosticsRepository::onDroppedFrame,
                onReadError = M1DiagnosticsRepository::onAudioError,
                onFatalError = { code, detail -> orchestratorReference?.onAudioFailure(code, detail) },
            )
            // 資源所有權交棒給 VoiceOrchestrator，清空區域追蹤避免重複釋放。
            createdKws.set(null)
            createdVad.set(null)
            createdTts = null
            val ackPlayer = WakeAcknowledgementPlayer(applicationContext)
            val created = VoiceOrchestrator(
                scope = serviceScope,
                audio = audio,
                kws = kwsEngine,
                vad = vadEngine,
                asr = SystemSpeechRecognizerEngine(
                    applicationContext,
                    waitForSpeechMs = settings.waitForSpeechMs,
                    maxUtteranceMs = settings.maxUtteranceMs,
                    language = systemAsrLanguage,
                    onReadyForSpeech = ackPlayer::playListeningReadyCue,
                ),
                acknowledgementPlayer = ackPlayer,
                convertText = TraditionalChineseConverter()::convert,
                settings = settings,
                llm = llmProvider,
                llmToolExecutor = if (llmProvider != null) LiveInfoToolExecutor() else null,
                musicExecutor = if (
                    settings.musicPackageName.isNotBlank() && settings.musicServiceName.isNotBlank()
                ) {
                    MusicCabinController(
                        context = applicationContext,
                        musicPackageName = settings.musicPackageName,
                        musicServiceName = settings.musicServiceName,
                        musicAppName = settings.musicAppName.ifBlank { "音樂 App" },
                        isTv = DeviceUiMode.isTv(applicationContext),
                    )
                } else {
                    null
                },
                reminderExecutor = AndroidReminderActionExecutor(applicationContext),
                navigationExecutor = if (settings.navPackageName.isNotBlank()) {
                    NavigationActionExecutor(
                        context = applicationContext,
                        catalog = NavigationAppCatalog(applicationContext),
                        selectedPackageName = settings.navPackageName,
                        selectedAppName = settings.navAppName.ifBlank { "地圖 App" },
                    ).also { navExecutorForService = it }
                } else {
                    null
                },
                onBackgroundNavigation = ::offerMapDestination,
                alarmExecutor = AndroidAlarmActionExecutor(applicationContext),
                transcriptCorrector = if (llmProvider != null && settings.llmCorrectionEnabled) {
                    LlmTranscriptCorrector(llmProvider)
                } else {
                    null
                },
                speechOutput = if (ttsStatus.available) ttsEngine else null,
                speechOutputFactory = { createTtsEngine(settings) },
                audioResumeDelayMs = settings.audioResumeDelayMs,
                endpointDetector = SpeechEndpointDetector(
                    SpeechEndpointConfig(
                        waitForSpeechMs = settings.waitForSpeechMs,
                        minSpeechMs = settings.minSpeechMs,
                        trailingSilenceMs = settings.trailingSilenceMs,
                        maxUtteranceMs = settings.maxUtteranceMs,
                    ),
                ),
            )
            if (!ttsStatus.available) ttsEngine.close()
            orchestratorReference = created
            val accepted = synchronized(lifecycleLock) {
                if (active.get()) {
                    orchestrator = created
                    audioCapture = audio
                    true
                } else {
                    false
                }
            }
            if (!accepted) {
                created.close()
                return
            }
            M1DiagnosticsRepository.setAsrModel(SystemSpeechRecognizerSupport.MODEL_ID)
            startHealthPublishing()
            created.start()
            // 背景預熱開始聆聽提示音與喚醒回覆語音（「我在」），讓首次喚醒即可零合成延遲回應。
            ackPlayer.prewarmListeningReadyCue()
            if (ttsStatus.available) {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { ttsEngine.prewarmPhrase(settings.wakeAcknowledgement) }
                }
            }
        } catch (cancelled: CancellationException) {
            runCatching { createdKws.getAndSet(null)?.close() }
            runCatching { createdVad.getAndSet(null)?.close() }
            runCatching { createdTts?.close() }
            throw cancelled
        } catch (error: OutOfMemoryError) {
            runCatching { createdKws.getAndSet(null)?.close() }
            runCatching { createdVad.getAndSet(null)?.close() }
            runCatching { createdTts?.close() }
            failAndStop(VoiceErrorCode.ASR_MODEL_OOM, error.javaClass.simpleName)
        } catch (error: SecurityException) {
            runCatching { createdKws.getAndSet(null)?.close() }
            runCatching { createdVad.getAndSet(null)?.close() }
            runCatching { createdTts?.close() }
            failAndStop(VoiceErrorCode.PERMISSION_MIC_DENIED, error.javaClass.simpleName)
        } catch (error: Throwable) {
            runCatching { createdKws.getAndSet(null)?.close() }
            runCatching { createdVad.getAndSet(null)?.close() }
            runCatching { createdTts?.close() }
            failAndStop(VoiceErrorCode.ASR_INIT_FAILED, error.javaClass.simpleName)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock(): Boolean {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:VoiceKws",
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
        val accepted = synchronized(lifecycleLock) {
            if (active.get()) {
                wakeLock = lock
                true
            } else {
                false
            }
        }
        if (!accepted && lock.isHeld) lock.release()
        M1DiagnosticsRepository.setWakeLockHeld(accepted && lock.isHeld)
        return accepted
    }

    private fun startHealthPublishing() {
        val activeOrchestrator = orchestrator
        val notificationManager = getSystemService(NotificationManager::class.java)
        stateNotificationJob?.cancel()
        if (activeOrchestrator != null) {
            stateNotificationJob = serviceScope.launch {
                activeOrchestrator.state.collect { state ->
                    if (!active.get() || state == VoiceState.STOPPED) return@collect
                    if (state == VoiceState.IDLE_KWS && pendingMapIntent != null) {
                        pendingMapIntent = null
                    }
                    notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
        healthJob?.cancel()
        healthJob = serviceScope.launch {
            while (isActive) {
                delay(1_000)
                audioCapture?.frameQueue?.let {
                    M1DiagnosticsRepository.setAudioQueue(it.size(), it.highWaterMark())
                }
                if (M1DiagnosticsRepository.hasObservers()) {
                    M1DiagnosticsRepository.publish()
                }
                if (audioCapture?.isStalled(SystemClock.elapsedRealtime()) == true) {
                    orchestrator?.onAudioFailure(VoiceErrorCode.AUDIO_READ_STALLED, "no-frame-over-3000ms")
                }
            }
        }
    }

    private suspend fun createTtsEngine(settings: AssistantSettings): SpeechOutputEngine? {
        val engine: SpeechOutputEngine = AndroidTtsEngine(applicationContext, settings)
        val status = engine.initialize()
        M1DiagnosticsRepository.setTtsStatus(status.engine, status.voice)
        return if (status.available) engine else null.also { engine.close() }
    }

    private fun failAndStop(code: VoiceErrorCode, detail: String) {
        if (!active.compareAndSet(true, false)) return
        M1DiagnosticsRepository.recordError(code, detail)
        stopSelf()
    }

    private fun stopFromUser() {
        active.set(false)
        orchestrator?.stop()
        cleanup(removeNotification = true)
        stopSelf()
    }

    private fun cleanup(removeNotification: Boolean) {
        if (!cleanupStarted.compareAndSet(false, true)) return
        active.set(false)
        val resources = synchronized(lifecycleLock) {
            val result = orchestrator to wakeLock
            orchestrator = null
            audioCapture = null
            wakeLock = null
            navExecutorForService = null
            pendingMapIntent = null
            result
        }
        stateNotificationJob?.cancel()
        stateNotificationJob = null
        healthJob?.cancel()
        healthJob = null
        val closingOrchestrator = resources.first
        if (closingOrchestrator != null) {
            val doneSignal = CompletableDeferred<Unit>()
            pendingCloseSignal.set(doneSignal)
            runCatching { closingOrchestrator.close() }
            CoroutineScope(Dispatchers.Default).launch {
                try {
                    runCatching { closingOrchestrator.awaitClosed() }
                } finally {
                    doneSignal.complete(Unit)
                    pendingCloseSignal.compareAndSet(doneSignal, null)
                }
            }
        }
        runCatching { resources.second?.let { if (it.isHeld) it.release() } }
        M1DiagnosticsRepository.setWakeLockHeld(false)
        M1DiagnosticsRepository.setStopped()
        ServiceStateRepository.setRunning(false)
        if (removeNotification) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun startAsForeground() {
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(VoiceState.STARTING), foregroundType)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * 背景導航的接線：把路線 Intent 掛到常駐通知的「開啟地圖」按鈕。
     *
     * 點按鈕屬於使用者操作，系統允許開地圖；車機前景是 car launcher 時，
     * 這比另發一則通知可靠（常駐通知本來就在）。
     */
    private fun offerMapDestination(destination: String) {
        val intent = navExecutorForService?.routeIntent(destination) ?: return
        pendingMapIntent = intent
        runCatching {
            val state = orchestrator?.state?.value ?: VoiceState.EXECUTING_ACTION
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(state))
        }
    }

    private fun buildNotification(state: VoiceState): Notification {
        val openPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, VoiceForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val primaryAction = when (state) {
            VoiceState.PAUSED -> notificationAction(ACTION_RESUME, REQUEST_RESUME, "恢復")
            VoiceState.THINKING, VoiceState.EXECUTING_ACTION, VoiceState.LISTENING,
            VoiceState.TRANSCRIBING, VoiceState.ROUTING ->
                notificationAction(ACTION_CANCEL, REQUEST_CANCEL, "取消")
            VoiceState.SPEAKING -> notificationAction(ACTION_SILENCE, REQUEST_SILENCE, "閉嘴")
            else -> notificationAction(ACTION_PAUSE, REQUEST_PAUSE, "暫停")
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title_m1))
            .setContentText(notificationText(state))
            .setContentIntent(openPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(R.drawable.ic_notification, primaryAction.first, primaryAction.second)
            .addAction(R.drawable.ic_stop, getString(R.string.stop_service), stopPendingIntent)
        pendingMapIntent?.let { mapIntent ->
            builder.addAction(
                R.drawable.ic_notification,
                "開啟地圖",
                PendingIntent.getActivity(
                    this,
                    REQUEST_MAP,
                    mapIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        return builder.build()
    }

    private fun notificationAction(action: String, requestCode: Int, label: String): Pair<String, PendingIntent> =
        label to PendingIntent.getService(
            this,
            requestCode,
            Intent(this, VoiceForegroundService::class.java).apply { this.action = action },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notificationText(state: VoiceState): String = when (state) {
        VoiceState.IDLE_KWS -> "等待喚醒詞「$activeWakePhrase」"
        VoiceState.LISTENING -> "正在聆聽"
        VoiceState.EXECUTING_ACTION -> "正在執行本機操作"
        VoiceState.THINKING, VoiceState.ROUTING, VoiceState.TRANSCRIBING -> "正在取得回答"
        VoiceState.SPEAKING -> "正在回答"
        VoiceState.FOLLOW_UP -> "等待追問"
        VoiceState.PAUSED -> "已暫停"
        VoiceState.ERROR -> "需要處理；請開啟 App"
        else -> "正在準備語音助理"
    }

    companion object {
        const val ACTION_STOP = "com.va.voiceassistant.action.STOP_SERVICE"
        const val ACTION_PAUSE = "com.va.voiceassistant.action.PAUSE_SERVICE"
        const val ACTION_RESUME = "com.va.voiceassistant.action.RESUME_SERVICE"
        const val ACTION_CANCEL = "com.va.voiceassistant.action.CANCEL_SESSION"
        const val ACTION_SILENCE = "com.va.voiceassistant.action.SILENCE_SESSION"
        private const val RESOURCE_RELEASE_TIMEOUT_MS = 3_000L
        private val pendingCloseSignal = AtomicReference<CompletableDeferred<Unit>?>(null)

        /** 等待前一個服務實例釋放 AudioRecord 與 native 模型，避免快速重啟時資源競態。 */
        suspend fun awaitResourcesReleased() {
            val signal = pendingCloseSignal.get() ?: return
            withTimeoutOrNull(RESOURCE_RELEASE_TIMEOUT_MS) { signal.await() }
        }
        private const val CHANNEL_ID = "voice_service_status"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_OPEN = 10
        private const val REQUEST_STOP = 11
        private const val REQUEST_PAUSE = 12
        private const val REQUEST_RESUME = 13
        private const val REQUEST_CANCEL = 14
        private const val REQUEST_SILENCE = 15
        private const val REQUEST_MAP = 16
    }
}
