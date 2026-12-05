package com.va.voiceassistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.data.SettingsRepository
import com.va.voiceassistant.diagnostics.DeviceDiagnostics
import com.va.voiceassistant.diagnostics.DeviceDiagnosticsCollector
import com.va.voiceassistant.diagnostics.DiagnosticsExporter
import com.va.voiceassistant.diagnostics.M1DiagnosticsRepository
import com.va.voiceassistant.kws.WakePhraseCompiler
import com.va.voiceassistant.llm.OpenAiCompatibleLlmProvider
import com.va.voiceassistant.music.AssistantUiVisibility
import com.va.voiceassistant.music.MusicAppCatalog
import com.va.voiceassistant.music.MusicAppOption
import com.va.voiceassistant.music.MusicCabinFavoriteAccess
import com.va.voiceassistant.navigation.NavigationAppCatalog
import com.va.voiceassistant.navigation.NavigationAppOption
import com.va.voiceassistant.orchestration.VoiceState
import com.va.voiceassistant.reminder.AndroidAlarmActionExecutor
import com.va.voiceassistant.reminder.ExactAlarmOnboardingPolicy
import com.va.voiceassistant.reminder.ReminderAlarmState
import com.va.voiceassistant.reminder.ReminderManager
import com.va.voiceassistant.reminder.ReminderPreferences
import com.va.voiceassistant.reminder.ReminderRecurrence
import com.va.voiceassistant.reminder.ReminderScheduler
import com.va.voiceassistant.reminder.ReminderStore
import com.va.voiceassistant.reminder.ScheduledReminder
import com.va.voiceassistant.schedule.VoiceScheduleScheduler
import com.va.voiceassistant.schedule.VoiceScheduleTimes
import com.va.voiceassistant.security.AndroidKeystoreSecretStore
import com.va.voiceassistant.service.ServiceStartPolicy
import com.va.voiceassistant.service.ServiceStateRepository
import com.va.voiceassistant.service.VoiceForegroundService
import com.va.voiceassistant.tts.AndroidTtsEngine
import com.va.voiceassistant.tts.TtsEngineCatalog
import com.va.voiceassistant.tts.TtsEngineOption
import com.va.voiceassistant.tts.TtsVoiceOption
import com.va.voiceassistant.ui.DeviceUiMode
import com.va.voiceassistant.ui.diagnostics.DeviceDiagnosticsScreen
import com.va.voiceassistant.ui.diagnostics.UiFeedbackMessage
import com.va.voiceassistant.ui.theme.VoiceAssistantTheme
import com.va.voiceassistant.update.AppUpdateChecker
import com.va.voiceassistant.update.AppUpdateDownloader
import com.va.voiceassistant.update.AppUpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class MainActivity : ComponentActivity() {
    private lateinit var diagnosticsCollector: DeviceDiagnosticsCollector
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var secretStore: AndroidKeystoreSecretStore
    private lateinit var reminderManager: ReminderManager

    private val feedbackId = AtomicLong(0)
    private var diagnostics by mutableStateOf(emptyDiagnostics())
    private var settingsSyncVersion by mutableStateOf(0L)
    private var maskedLlmApiKey by mutableStateOf("未設定")
    private var errorMessage by mutableStateOf<String?>(null)
    private var feedbackMessage by mutableStateOf<UiFeedbackMessage?>(null)
    private var startAfterPermissionGrant = false
    private var skipAutoStartOnNextStart = false
    private var pendingOnboardingCheck = false
    private var testingConnection by mutableStateOf(false)
    private var pendingDiagnosticsExport: String? = null
    private var showExactAlarmOnboarding by mutableStateOf(false)
    private var compatibleMusicApps by mutableStateOf<List<MusicAppOption>>(emptyList())
    private var compatibleNavApps by mutableStateOf<List<NavigationAppOption>>(emptyList())
    private var musicCabinFavoriteAccessGranted by mutableStateOf(false)
    private var overlayPermissionGranted by mutableStateOf(false)
    private var scheduledReminders by mutableStateOf<List<ScheduledReminder>>(emptyList())
    private var reminderSoundName by mutableStateOf("系統預設鬧鐘")
    private var ttsEngines by mutableStateOf<List<TtsEngineOption>>(emptyList())
    private var ttsVoices by mutableStateOf<List<TtsVoiceOption>>(emptyList())
    private var ttsVoicesLoading by mutableStateOf(false)
    private var ttsCatalog: TtsEngineCatalog? = null
    private var ttsVoicesJob: Job? = null
    private var alarmRinging by mutableStateOf(false)
    private var appUpdate by mutableStateOf<AppUpdateInfo?>(null)
    private var updateDownloading by mutableStateOf(false)
    private var updateProgress by mutableStateOf(0)
    private var updateDownloaded by mutableStateOf(false)
    private var updateHasPartialDownload by mutableStateOf(false)
    private var updateCanInstall by mutableStateOf(false)
    private var updateIgnoredVersion by mutableStateOf<String?>(null)
    private var updateCheckJob: Job? = null
    private var updateChecking by mutableStateOf(false)
    private var updateCheckMessage by mutableStateOf("尚未檢查")
    private var refreshJob: Job? = null

    private val diagnosticsExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingDiagnosticsExport
        pendingDiagnosticsExport = null
        if (uri != null && content != null) {
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(content.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                result.onSuccess {
                    showFeedback("診斷已匯出；內容不含 API Key、完整 URL、逐字稿或回答。")
                }.onFailure {
                    showFeedback("診斷匯出失敗：${it.javaClass.simpleName}")
                }
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        refreshAsync(rescheduleReminders = false)
        if (granted && startAfterPermissionGrant) {
            startAfterPermissionGrant = false
            startM1Service()
        } else if (!granted) {
            startAfterPermissionGrant = false
            errorMessage = getString(R.string.notification_permission_denied)
        }
    }

    private val microphonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        refreshDiagnosticsAsync()
        if (!granted) {
            startAfterPermissionGrant = false
            errorMessage = getString(R.string.microphone_permission_denied)
            return@registerForActivityResult
        }

        if (ServiceStartPolicy.requiresNotificationPermission(Build.VERSION.SDK_INT) &&
            !hasPermission(POST_NOTIFICATIONS_PERMISSION)
        ) {
            notificationPermissionLauncher.launch(POST_NOTIFICATIONS_PERMISSION)
        } else if (startAfterPermissionGrant) {
            startAfterPermissionGrant = false
            startM1Service()
        }
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("DEPRECATION")
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                ReminderPreferences(applicationContext).setSoundUri(
                    uri ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                )
            }
            refreshReminderSoundAsync()
            showFeedback("提醒鈴聲已更新。")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!DeviceUiMode.isTv(this)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        super.onCreate(savedInstanceState)
        skipAutoStartOnNextStart = savedInstanceState != null
        diagnosticsCollector = DeviceDiagnosticsCollector(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)
        secretStore = AndroidKeystoreSecretStore(applicationContext)
        reminderManager = ReminderManager(applicationContext)

        refreshMaskedLlmApiKeyAsync()
        // 首次精準鬧鐘引導檢查交由緊接著執行的 onResume 統一承接，避免 onCreate 剛開的 job 立刻被 onResume 取消。
        pendingOnboardingCheck = true

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ReminderStore.changes.collect { refreshRemindersAsync() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ReminderAlarmState.ringing.collect { alarmRinging = it }
            }
        }

        setContent {
            val serviceRunning by ServiceStateRepository.running.collectAsStateWithLifecycle()
            val m1Diagnostics by M1DiagnosticsRepository.snapshot.collectAsStateWithLifecycle()
            val assistantSettings by settingsRepository.settings.collectAsStateWithLifecycle(AssistantSettings())
            VoiceAssistantTheme(themeMode = assistantSettings.themeMode) {
                DeviceDiagnosticsScreen(
                    diagnostics = diagnostics,
                    m1Diagnostics = m1Diagnostics,
                    serviceRunning = serviceRunning,
                    errorMessage = errorMessage,
                    assistantSettings = assistantSettings,
                    settingsSyncVersion = settingsSyncVersion,
                    maskedLlmApiKey = maskedLlmApiKey,
                    feedbackMessage = feedbackMessage,
                    testingConnection = testingConnection,
                    onPrimaryAction = {
                        if (serviceRunning) stopM1Service() else requestPermissionsAndStart()
                    },
                    onPauseOrResume = {
                        sendServiceAction(
                            if (m1Diagnostics.phase == VoiceState.PAUSED) {
                                VoiceForegroundService.ACTION_RESUME
                            } else {
                                VoiceForegroundService.ACTION_PAUSE
                            },
                        )
                    },
                    onCancelOrSilenceSession = {
                        sendServiceAction(
                            if (m1Diagnostics.phase == VoiceState.SPEAKING) {
                                VoiceForegroundService.ACTION_SILENCE
                            } else {
                                VoiceForegroundService.ACTION_CANCEL
                            },
                        )
                    },
                    onChangeThemeMode = ::changeThemeMode,
                    onSaveSchedule = ::saveSchedule,
                    onOpenAppSettings = ::openAppSettings,
                    onOpenExactAlarmSettings = ::openExactAlarmSettings,
                    onOpenBatterySettings = ::openBatteryOptimizationSettings,
                    onOpenSystemTtsSettings = ::openSystemTtsSettings,
                    onOpenAgnesConsole = ::openAgnesConsole,
                    onApplyAgnesPreset = ::applyAgnesPreset,
                    onRefresh = { refreshDiagnosticsAsync() },
                    onSaveSettings = ::saveSettings,
                    onTestConnection = ::testConnection,
                    onDeleteLlmApiKey = ::deleteLlmApiKey,
                    onTestTts = ::testTts,
                    onExportDiagnostics = { exportDiagnostics(m1Diagnostics, assistantSettings) },
                    onClearPrivateData = ::clearPrivateData,
                    onShowFeedback = ::showFeedback,
                    showExactAlarmOnboarding = showExactAlarmOnboarding,
                    onOpenExactAlarmFromOnboarding = {
                        finishExactAlarmOnboarding()
                        openExactAlarmSettings()
                    },
                    onDismissExactAlarmOnboarding = ::finishExactAlarmOnboarding,
                    compatibleMusicApps = compatibleMusicApps,
                    onOpenMusicApp = ::openMusicAppForSetup,
                    compatibleNavApps = compatibleNavApps,
                    onOpenNavApp = ::openNavAppForSetup,
                    overlayPermissionGranted = overlayPermissionGranted,
                    onOpenOverlaySettings = ::openOverlayPermissionSettings,
                    musicCabinFavoriteAccessGranted = musicCabinFavoriteAccessGranted,
                    onOpenMusicCabinFavoriteAccess = ::openMusicCabinFavoriteAccessSettings,
                    ttsEngines = ttsEngines,
                    ttsVoices = ttsVoices,
                    ttsVoicesLoading = ttsVoicesLoading,
                    onLoadTtsVoices = ::loadTtsVoices,
                    scheduledReminders = scheduledReminders,
                    reminderSoundName = reminderSoundName,
                    onSaveReminder = ::saveReminder,
                    onDeleteReminder = ::deleteReminder,
                    onChooseReminderSound = ::openRingtonePicker,
                    alarmRinging = alarmRinging,
                    onStopAlarm = ::stopAlarmRinging,
                    updateVersion = appUpdate?.versionTag?.takeIf { it != updateIgnoredVersion },
                    updateFileSize = appUpdate?.let { formatBytes(it.sizeBytes) },
                    updateNotes = appUpdate?.notes?.take(100),
                    updateDownloading = updateDownloading,
                    updateProgress = updateProgress,
                    updateDownloaded = updateDownloaded,
                    updateHasPartialDownload = updateHasPartialDownload,
                    updateCanInstall = updateCanInstall,
                    updateChecking = updateChecking,
                    updateCheckMessage = updateCheckMessage,
                    onCheckForUpdate = { checkAppUpdate(forceRefresh = true) },
                    onDownloadUpdate = ::downloadAndInstallUpdate,
                    onInstallUpdate = ::installDownloadedUpdate,
                    onOpenUpdateInstallPermission = ::openUpdateInstallPermission,
                    onIgnoreUpdate = ::ignoreUpdate,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::diagnosticsCollector.isInitialized) {
            refreshAsync(rescheduleReminders = true)
        }
    }

    override fun onStart() {
        super.onStart()
        AssistantUiVisibility.onStart()
        checkAppUpdate()
        if (skipAutoStartOnNextStart) {
            skipAutoStartOnNextStart = false
            return
        }
        lifecycleScope.launch {
            runCatching { settingsRepository.current() }
                .onSuccess { settings ->
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        settings.autoStartListening && !ServiceStateRepository.running.value &&
                        !startAfterPermissionGrant
                    ) {
                        requestPermissionsAndStart()
                    }
                }
                .onFailure { errorMessage = "無法讀取自動聆聽設定。" }
        }
    }

    override fun onStop() {
        AssistantUiVisibility.onStop()
        super.onStop()
    }

    private fun showFeedback(text: String) {
        feedbackMessage = UiFeedbackMessage(feedbackId.incrementAndGet(), text)
    }

    /** 集中將所有檔案／PackageManager／RingtoneManager／Reminder I/O 移出主執行緒，避免前景切換卡頓。 */
    private fun refreshAsync(
        rescheduleReminders: Boolean,
    ) {
        val checkOnboarding = pendingOnboardingCheck
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                if (rescheduleReminders) {
                    runCatching { ReminderScheduler(applicationContext).rescheduleAll() }
                }
                val collectedDiagnostics = diagnosticsCollector.collect()
                val musicApps = MusicAppCatalog(applicationContext).compatibleApps()
                val navApps = NavigationAppCatalog(applicationContext).availableApps()
                val catalog = ttsCatalog ?: TtsEngineCatalog(applicationContext).also { ttsCatalog = it }
                val defaultTts = runCatching {
                    Settings.Secure.getString(contentResolver, "tts_default_synth")
                }.getOrNull()
                val engines = catalog.engines(defaultTts)
                val reminders = reminderManager.pending()
                val soundUri = ReminderPreferences(applicationContext).soundUri()
                val soundTitle = runCatching {
                    RingtoneManager.getRingtone(applicationContext, soundUri)?.getTitle(applicationContext)
                }.getOrNull().takeUnless { it.isNullOrBlank() } ?: "系統預設鬧鐘"
                val favoriteGranted = MusicCabinFavoriteAccess.isGranted(this@MainActivity)
                val overlayGranted = Settings.canDrawOverlays(this@MainActivity)
                val showOnboarding = if (checkOnboarding) {
                    ExactAlarmOnboardingPolicy.shouldShow(
                        apiLevel = Build.VERSION.SDK_INT,
                        permissionGranted = collectedDiagnostics.exactAlarmPermissionGranted,
                        promptAlreadyShown = getSharedPreferences(ONBOARDING_PREFERENCES, MODE_PRIVATE)
                            .getBoolean(KEY_EXACT_ALARM_PROMPT_SHOWN, false),
                    )
                } else {
                    null
                }
                LoadedScreenData(
                    diagnostics = collectedDiagnostics,
                    musicApps = musicApps,
                    navApps = navApps,
                    ttsEngines = engines,
                    reminders = reminders,
                    soundTitle = soundTitle,
                    favoriteGranted = favoriteGranted,
                    overlayGranted = overlayGranted,
                    showOnboarding = showOnboarding,
                )
            }
            diagnostics = loaded.diagnostics
            compatibleMusicApps = loaded.musicApps
            compatibleNavApps = loaded.navApps
            ttsEngines = loaded.ttsEngines
            scheduledReminders = loaded.reminders
            reminderSoundName = loaded.soundTitle
            musicCabinFavoriteAccessGranted = loaded.favoriteGranted
            overlayPermissionGranted = loaded.overlayGranted
            loaded.showOnboarding?.let {
                pendingOnboardingCheck = false
                showExactAlarmOnboarding = it
            }
            refreshUpdateDownloadStateAsync()
        }
    }

    private fun refreshDiagnosticsAsync() {
        lifecycleScope.launch {
            diagnostics = withContext(Dispatchers.IO) { diagnosticsCollector.collect() }
        }
    }

    private fun refreshMaskedLlmApiKeyAsync() {
        lifecycleScope.launch {
            maskedLlmApiKey = withContext(Dispatchers.IO) { secretStore.maskedApiKey() }
        }
    }

    private fun refreshRemindersAsync() {
        if (!::reminderManager.isInitialized) return
        lifecycleScope.launch {
            scheduledReminders = withContext(Dispatchers.IO) { reminderManager.pending() }
        }
    }

    private fun refreshReminderSoundAsync() {
        lifecycleScope.launch {
            reminderSoundName = withContext(Dispatchers.IO) {
                val uri = ReminderPreferences(applicationContext).soundUri()
                runCatching {
                    RingtoneManager.getRingtone(applicationContext, uri)?.getTitle(applicationContext)
                }.getOrNull().takeUnless { it.isNullOrBlank() } ?: "系統預設鬧鐘"
            }
        }
    }

    private fun requestPermissionsAndStart() {
        errorMessage = null
        startAfterPermissionGrant = true
        when {
            !hasPermission(Manifest.permission.RECORD_AUDIO) ->
                microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)

            ServiceStartPolicy.requiresNotificationPermission(Build.VERSION.SDK_INT) &&
                !hasPermission(POST_NOTIFICATIONS_PERMISSION) ->
                notificationPermissionLauncher.launch(POST_NOTIFICATIONS_PERMISSION)

            else -> {
                startAfterPermissionGrant = false
                startM1Service()
            }
        }
    }

    private fun startM1Service() {
        val micGranted = hasPermission(Manifest.permission.RECORD_AUDIO)
        val notifyGranted = !ServiceStartPolicy.requiresNotificationPermission(Build.VERSION.SDK_INT) ||
            hasPermission(POST_NOTIFICATIONS_PERMISSION)
        if (!ServiceStartPolicy.canStart(micGranted, notifyGranted)) {
            errorMessage = getString(R.string.permissions_required)
            return
        }

        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, VoiceForegroundService::class.java),
            )
        } catch (_: SecurityException) {
            errorMessage = getString(R.string.service_start_security_error)
        } catch (_: IllegalStateException) {
            errorMessage = getString(R.string.service_start_background_error)
        }
    }

    private fun stopM1Service() {
        stopService(Intent(this, VoiceForegroundService::class.java))
    }

    private fun changeThemeMode(themeMode: String) {
        lifecycleScope.launch {
            val current = settingsRepository.current()
            if (current.themeMode != themeMode) {
                settingsRepository.save(current.copy(themeMode = themeMode))
            }
        }
    }

    /** 儲存每日定時啟停並整組重排鬧鐘；關閉時排程器會取消既有鬧鐘。 */
    private fun saveSchedule(settings: AssistantSettings) {
        lifecycleScope.launch {
            settingsRepository.save(settings)
            val saved = settingsRepository.current()
            withContext(Dispatchers.IO) {
                VoiceScheduleScheduler(applicationContext).reschedule(saved)
            }
            showFeedback(
                if (saved.scheduleEnabled) {
                    "定時啟停已儲存：每天 ${VoiceScheduleTimes.format(saved.scheduleStartMinutes)} 啟動、" +
                        "${VoiceScheduleTimes.format(saved.scheduleStopMinutes)} 停止。"
                } else {
                    "定時啟停已關閉。"
                },
            )
        }
    }

    private fun sendServiceAction(action: String) {
        startService(Intent(this, VoiceForegroundService::class.java).apply { this.action = action })
    }

    private fun loadTtsVoices(enginePackage: String?) {
        val catalog = ttsCatalog ?: TtsEngineCatalog(applicationContext).also { ttsCatalog = it }
        ttsVoicesJob?.cancel()
        ttsVoicesLoading = true
        ttsVoices = emptyList()
        ttsVoicesJob = lifecycleScope.launch {
            ttsVoices = TtsEngineCatalog.preferredOrder(catalog.voices(enginePackage))
            ttsVoicesLoading = false
        }
    }

    private fun openMusicAppForSetup(packageName: String, appName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            showFeedback("找不到${appName.ifBlank { "音樂 App" }}，請重新選擇。")
            refreshAsync(rescheduleReminders = false)
            return
        }
        runCatching {
            startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        }.onSuccess {
            showFeedback("請依音樂 App 畫面完成必要授權，並先手動播放一首歌。")
        }.onFailure {
            showFeedback("無法開啟${appName.ifBlank { "音樂 App" }}：${it.javaClass.simpleName}")
        }
    }

    private fun openNavAppForSetup(packageName: String, appName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            showFeedback("找不到${appName.ifBlank { "導航 App" }}，請重新選擇。")
            refreshAsync(rescheduleReminders = false)
            return
        }
        runCatching {
            startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        }.onSuccess {
            showFeedback("請依地圖 App 畫面完成歡迎畫面與位置授權，之後語音才能直接帶入路線。")
        }.onFailure {
            showFeedback("無法開啟${appName.ifBlank { "導航 App" }}：${it.javaClass.simpleName}")
        }
    }

    private fun saveReminder(
        id: String?,
        message: String,
        triggerAtEpochMillis: Long,
        recurrence: ReminderRecurrence?,
    ) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (id == null) {
                        reminderManager.create(message, triggerAtEpochMillis, recurrence)
                    } else {
                        reminderManager.update(id, message, triggerAtEpochMillis, recurrence)
                    }
                }
            }
            result.onSuccess {
                showFeedback(if (id == null) "提醒已新增。" else "提醒已更新。")
                refreshRemindersAsync()
                refreshDiagnosticsAsync()
            }.onFailure {
                showFeedback("提醒儲存失敗：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun deleteReminder(id: String) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { reminderManager.delete(id) } }
            result.onSuccess {
                showFeedback("提醒已刪除。")
                refreshRemindersAsync()
            }.onFailure {
                showFeedback("提醒刪除失敗：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun openRingtonePicker() {
        lifecycleScope.launch {
            val currentUri = withContext(Dispatchers.IO) { ReminderPreferences(applicationContext).soundUri() }
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "選擇提醒鈴聲")
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, currentUri)
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            }
            runCatching { ringtonePickerLauncher.launch(intent) }
                .onFailure { showFeedback("此裝置無法開啟鈴聲選擇器。") }
        }
    }

    private fun saveSettings(settings: AssistantSettings, llmApiKey: String, restartIfRunning: Boolean) {
        lifecycleScope.launch {
            var connectionStillVerified = false
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    WakePhraseCompiler.compile(assets, settings.wakePhrase)
                }
                val current = settingsRepository.current()
                val providerUnchanged = settings.baseUrl.trim() == current.baseUrl &&
                    settings.model.trim() == current.model &&
                    settings.endpoint.trim() == current.endpoint &&
                    llmApiKey.isBlank()
                connectionStillVerified = current.connectionVerified && providerUnchanged
                settingsRepository.save(
                    settings.copy(
                        themeMode = current.themeMode,
                        scheduleEnabled = current.scheduleEnabled,
                        scheduleStartMinutes = current.scheduleStartMinutes,
                        scheduleStopMinutes = current.scheduleStopMinutes,
                        connectionVerified = connectionStillVerified,
                    ),
                )
                if (llmApiKey.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        secretStore.saveApiKey(llmApiKey.toCharArray())
                    }
                    refreshMaskedLlmApiKeyAsync()
                }
            }
            result.onSuccess {
                settingsSyncVersion++
                if (restartIfRunning && ServiceStateRepository.running.value) {
                    stopM1Service()
                    val stopped = withTimeoutOrNull(3_000L) {
                        ServiceStateRepository.running.first { !it }
                    } != null
                    VoiceForegroundService.awaitResourcesReleased()
                    if (stopped) {
                        startM1Service()
                        showFeedback(
                            if (connectionStillVerified) {
                                "設定已儲存並重新啟動語音助理套用。"
                            } else {
                                "設定已儲存並重啟服務；若修改了模型端點請記得按「測試 LLM 連線」。"
                            },
                        )
                    } else {
                        showFeedback("設定已儲存；請手動重新啟動語音助理套用。")
                    }
                } else {
                    showFeedback(
                        if (connectionStillVerified) {
                            "設定已儲存。"
                        } else {
                            "設定已儲存；請按「測試 LLM 連線」後再啟動服務。"
                        },
                    )
                }
            }.onFailure {
                showFeedback("設定儲存失敗：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun testConnection(settings: AssistantSettings, apiKey: String) {
        if (testingConnection) return
        testingConnection = true
        showFeedback("正在測試 DNS、TLS、認證、Model 與 Endpoint…")
        lifecycleScope.launch {
            var provider: OpenAiCompatibleLlmProvider? = null
            runCatching {
                withContext(Dispatchers.IO) {
                    WakePhraseCompiler.compile(assets, settings.wakePhrase)
                }
                val current = settingsRepository.current()
                val merged = settings.copy(
                    themeMode = current.themeMode,
                    scheduleEnabled = current.scheduleEnabled,
                    scheduleStartMinutes = current.scheduleStartMinutes,
                    scheduleStopMinutes = current.scheduleStopMinutes,
                    connectionVerified = false,
                )
                settingsRepository.save(merged)
                if (apiKey.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        secretStore.saveApiKey(apiKey.toCharArray())
                    }
                    refreshMaskedLlmApiKeyAsync()
                }
                settingsSyncVersion++
                provider = OpenAiCompatibleLlmProvider(
                    settings = merged,
                    apiKeyProvider = secretStore::readApiKey,
                    allowHttp = BuildConfig.DEBUG,
                )
                provider.healthCheck()
            }.onSuccess { result ->
                settingsRepository.markConnectionVerified(result.success)
                showFeedback(
                    if (result.success) {
                        "連線成功（${result.latencyMs} ms）：${result.message}"
                    } else {
                        "連線失敗於 ${result.stage}${result.httpStatus?.let { "（HTTP $it）" }.orEmpty()}：${result.message}"
                    },
                )
            }.onFailure {
                settingsRepository.markConnectionVerified(false)
                showFeedback("連線設定無效：${it.message ?: it.javaClass.simpleName}")
            }
            provider?.close()
            testingConnection = false
        }
    }

    private fun deleteLlmApiKey() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { secretStore.deleteApiKey() }
            settingsRepository.markConnectionVerified(false)
            maskedLlmApiKey = "未設定"
            showFeedback("LLM API Key 已刪除。")
        }
    }

    private fun testTts(settings: AssistantSettings) {
        lifecycleScope.launch {
            val engine = AndroidTtsEngine(applicationContext, settings)
            try {
                val status = engine.initialize()
                check(status.available) { status.message }
                engine.speak("${settings.primaryWakePhrase}語音測試完成。")
                showFeedback("TTS 測試完成：${status.engine}，${status.voice}")
            } catch (error: Exception) {
                showFeedback("TTS 測試失敗：${error.message ?: error.javaClass.simpleName}")
            } finally {
                engine.close()
            }
        }
    }

    /** 1.0.11 移除雲端 TTS 後的一次性清理：刪除不再讀取的舊 Audio Key 加密檔。 */
    private fun deleteLegacyAudioApiKey() {
        val secrets = File(applicationContext.filesDir, "secrets")
        File(secrets, "audio_api_key.v1.json").delete()
        File(secrets, "audio_api_key.tmp").delete()
    }

    private fun exportDiagnostics(
        runtime: com.va.voiceassistant.diagnostics.M1DiagnosticsSnapshot,
        settings: AssistantSettings,
    ) {
        pendingDiagnosticsExport = DiagnosticsExporter.build(
            runtime,
            diagnostics,
            settings,
            M1DiagnosticsRepository.ringLog.snapshot(),
        )
        diagnosticsExportLauncher.launch("voiceassistant-diagnostics.txt")
    }

    private fun clearPrivateData() {
        lifecycleScope.launch {
            settingsRepository.clear()
            withContext(Dispatchers.IO) {
                ReminderScheduler(applicationContext).cancelAll()
                VoiceScheduleScheduler(applicationContext).reschedule(AssistantSettings())
                ReminderPreferences(applicationContext).clear()
                secretStore.deleteApiKey()
                deleteLegacyAudioApiKey()
                getSharedPreferences(ONBOARDING_PREFERENCES, MODE_PRIVATE).edit { clear() }
            }
            M1DiagnosticsRepository.clearDiagnostics()
            maskedLlmApiKey = "未設定"
            settingsSyncVersion++
            showFeedback("設定、API Key、排程提醒、記憶體內逐字稿／回答與診斷已清除。")
            refreshRemindersAsync()
            refreshReminderSoundAsync()
        }
    }

    private fun stopAlarmRinging() {
        AndroidAlarmActionExecutor(applicationContext).stop()
    }

    private fun ignoreUpdate() {
        val tag = appUpdate?.versionTag ?: return
        updateIgnoredVersion = tag
        updateCheckMessage = "已按「稍後」忽略 $tag，出現更新版本才會再提示"
    }

    private fun checkAppUpdate(forceRefresh: Boolean = false) {
        updateCheckJob?.cancel()
        updateCheckJob = lifecycleScope.launch {
            updateChecking = true
            updateCheckMessage = "正在檢查更新…"
            try {
                val info = AppUpdateChecker.checkForUpdate(
                    localVersionName = BuildConfig.VERSION_NAME,
                    forceRefresh = forceRefresh,
                )
                appUpdate = info
                when {
                    info == null -> Unit
                    forceRefresh || info.versionTag != updateIgnoredVersion -> updateIgnoredVersion = null
                }
                withContext(Dispatchers.IO) {
                    AppUpdateDownloader.removeStaleStagedApks(applicationContext, BuildConfig.VERSION_NAME)
                }
                refreshUpdateDownloadStateAsync(info)
                updateCheckMessage = when {
                    info == null -> "目前已是最新版本"
                    info.versionTag == updateIgnoredVersion ->
                        "已按「稍後」忽略 ${info.versionTag}，出現更新版本才會再提示"
                    else -> "發現新版本 ${info.versionTag}"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateCheckMessage = "檢查失敗：${error.message ?: error.javaClass.simpleName}"
            } finally {
                if (currentCoroutineContext().isActive) updateChecking = false
            }
        }
    }

    private fun refreshUpdateDownloadStateAsync(info: AppUpdateInfo? = appUpdate) {
        lifecycleScope.launch {
            val state = withContext(Dispatchers.IO) {
                val canInstall = !AppUpdateDownloader.needsInstallPermission(this@MainActivity)
                if (info == null) {
                    UpdateDownloadState(canInstall = canInstall)
                } else {
                    val staged = AppUpdateDownloader.updateApkFile(this@MainActivity, info.versionTag)
                    AppUpdateDownloader.removeOtherStagedApks(staged)
                    val expected = info.sizeBytes.takeIf { it > 0L }
                    val downloaded = staged.isFile && staged.length() > 0L &&
                        (expected == null || staged.length() == expected)
                    val partialLength = AppUpdateDownloader.partialDownloadLength(staged)
                    val hasPartial = !downloaded && partialLength > 0L
                    val progress = when {
                        downloaded -> 100
                        expected != null -> ((partialLength * 100L) / expected).toInt().coerceIn(0, 99)
                        else -> 0
                    }
                    UpdateDownloadState(
                        canInstall = canInstall,
                        downloaded = downloaded,
                        hasPartial = hasPartial,
                        progress = progress,
                    )
                }
            }
            updateCanInstall = state.canInstall
            updateDownloaded = state.downloaded
            updateHasPartialDownload = state.hasPartial
            if (!updateDownloading) updateProgress = state.progress
        }
    }

    private fun downloadAndInstallUpdate() {
        val info = appUpdate ?: return
        if (updateDownloading) return
        updateDownloading = true
        refreshUpdateDownloadStateAsync(info)
        showFeedback("正在 App 內下載更新…")
        lifecycleScope.launch {
            try {
                AppUpdateDownloader.downloadApk(
                    applicationContext,
                    info.apkUrl,
                    info.versionTag,
                    onProgress = { downloaded, total ->
                        val expected = total ?: info.sizeBytes.takeIf { it > 0L }
                        val progress = if (expected != null) {
                            ((downloaded * 100L) / expected).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        lifecycleScope.launch(Dispatchers.Main.immediate) {
                            updateProgress = progress
                            updateHasPartialDownload = downloaded > 0L && progress < 100
                        }
                    },
                    expectedSizeBytes = info.sizeBytes,
                )
                updateDownloading = false
                updateDownloaded = true
                updateHasPartialDownload = false
                updateProgress = 100
                updateCanInstall = !AppUpdateDownloader.needsInstallPermission(this@MainActivity)
                showFeedback(
                    if (updateCanInstall) {
                        "更新已下載完成，請按「安裝更新」。"
                    } else {
                        "更新已下載完成，請允許安裝未知應用後再按「安裝更新」。"
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateDownloading = false
                refreshUpdateDownloadStateAsync(info)
                showFeedback("更新下載失敗，可稍後繼續下載：${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun installDownloadedUpdate() {
        val info = appUpdate ?: return
        val apk = AppUpdateDownloader.updateApkFile(this, info.versionTag)
        if (!apk.isFile || apk.length() == 0L) {
            refreshUpdateDownloadStateAsync(info)
            showFeedback("更新檔尚未下載完成，請先按下載更新。")
            return
        }
        if (AppUpdateDownloader.needsInstallPermission(this)) {
            openUpdateInstallPermission()
            return
        }
        runCatching {
            startActivity(AppUpdateDownloader.installIntent(this, apk))
        }.onFailure {
            showFeedback("無法開啟安裝：${it.message ?: it.javaClass.simpleName}")
        }
    }

    private fun openUpdateInstallPermission() {
        showFeedback("請允許「安裝未知應用」，再回來按「安裝更新」。")
        runCatching {
            startActivity(AppUpdateDownloader.installPermissionIntent(this))
        }.onFailure {
            showFeedback("無法開啟安裝權限設定：${it.message ?: it.javaClass.simpleName}")
        }
    }

    private fun openSystemTtsSettings() {
        runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            .onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .onFailure { showFeedback("此裝置無法開啟文字轉語音設定。") }
            }
    }

    private fun openAgnesConsole() {
        val intent = Intent(Intent.ACTION_VIEW, AssistantSettings.AGNES_CONSOLE_URL.toUri())
        runCatching { startActivity(intent) }
            .onFailure { showFeedback("無法開啟瀏覽器，請手動前往 ${AssistantSettings.AGNES_CONSOLE_URL}") }
    }

    private fun applyAgnesPreset() {
        lifecycleScope.launch {
            var alreadyVerified = false
            runCatching {
                val current = settingsRepository.current()
                val unchanged = current.baseUrl == AssistantSettings.DEFAULT_LLM_BASE_URL &&
                    current.model == AssistantSettings.DEFAULT_LLM_MODEL &&
                    current.endpoint == AssistantSettings.DEFAULT_LLM_ENDPOINT
                alreadyVerified = current.connectionVerified && unchanged
                settingsRepository.save(
                    current.copy(
                        baseUrl = AssistantSettings.DEFAULT_LLM_BASE_URL,
                        model = AssistantSettings.DEFAULT_LLM_MODEL,
                        endpoint = AssistantSettings.DEFAULT_LLM_ENDPOINT,
                        connectionVerified = alreadyVerified,
                    ),
                )
            }.onSuccess {
                settingsSyncVersion++
                showFeedback(
                    if (alreadyVerified) {
                        "目前已套用 Agnes 預設且連線已驗證。"
                    } else {
                        "已套用 Agnes 預設網址與模型，請貼上 API Key 並按「測試 LLM 連線」。"
                    },
                )
            }.onFailure {
                showFeedback("套用 Agnes 預設失敗：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return ""
        val mb = bytes / 1_048_576.0
        return if (mb >= 1) "約 ${"%.0f".format(mb)} MB" else "約 ${bytes / 1024} KB"
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:$packageName".toUri(),
        )
        runCatching { startActivity(intent) }
            .onFailure { openAppSettings() }
    }

    private fun openMusicCabinFavoriteAccessSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            .onFailure { openAppSettings() }
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:$packageName".toUri(),
        )
        startActivity(intent)
    }

    private fun openBatteryOptimizationSettings() {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val intent = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            "package:$packageName".toUri(),
        )
        runCatching { startActivity(intent) }
            .onFailure { openAppSettings() }
    }

    private fun finishExactAlarmOnboarding() {
        getSharedPreferences(ONBOARDING_PREFERENCES, MODE_PRIVATE).edit {
            putBoolean(KEY_EXACT_ALARM_PROMPT_SHOWN, true)
        }
        showExactAlarmOnboarding = false
    }

    private data class LoadedScreenData(
        val diagnostics: DeviceDiagnostics,
        val musicApps: List<MusicAppOption>,
        val navApps: List<NavigationAppOption>,
        val ttsEngines: List<TtsEngineOption>,
        val reminders: List<ScheduledReminder>,
        val soundTitle: String,
        val favoriteGranted: Boolean,
        val overlayGranted: Boolean,
        val showOnboarding: Boolean?,
    )

    private data class UpdateDownloadState(
        val canInstall: Boolean,
        val downloaded: Boolean = false,
        val hasPartial: Boolean = false,
        val progress: Int = 0,
    )

    companion object {
        private const val POST_NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"
        private const val ONBOARDING_PREFERENCES = "assistant_onboarding"
        private const val KEY_EXACT_ALARM_PROMPT_SHOWN = "exact_alarm_prompt_shown"

        private fun emptyDiagnostics() = DeviceDiagnostics(
            androidVersion = "—",
            apiLevel = Build.VERSION.SDK_INT,
            buildDisplay = "—",
            manufacturerAndModel = "—",
            supportedAbis = "—",
            totalMemory = "—",
            availableMemory = "—",
            ttsEngines = emptyList(),
            microphonePermissionGranted = false,
            notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU,
            ignoringBatteryOptimizations = false,
            batteryPercent = -1,
            temperatureCelsius = null,
            thermalStatus = null,
            exactAlarmPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
        )
    }
}
