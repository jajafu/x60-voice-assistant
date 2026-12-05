package com.va.voiceassistant.ui.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.diagnostics.DeviceDiagnostics
import com.va.voiceassistant.diagnostics.M1DiagnosticsSnapshot
import com.va.voiceassistant.music.MusicAppOption
import com.va.voiceassistant.navigation.NavigationAppOption
import com.va.voiceassistant.reminder.ReminderRecurrence
import com.va.voiceassistant.reminder.ScheduledReminder
import com.va.voiceassistant.tts.TtsEngineOption
import com.va.voiceassistant.tts.TtsVoiceOption
import com.va.voiceassistant.ui.DeviceUiMode

/** 單次 UI 提示事件（帶唯一序號，避免重複或跨頁串台）。 */
data class UiFeedbackMessage(
    val id: Long,
    val text: String,
)

@Composable
fun DeviceDiagnosticsScreen(
    diagnostics: DeviceDiagnostics,
    m1Diagnostics: M1DiagnosticsSnapshot,
    serviceRunning: Boolean,
    errorMessage: String?,
    assistantSettings: AssistantSettings,
    settingsSyncVersion: Long,
    maskedLlmApiKey: String,
    feedbackMessage: UiFeedbackMessage?,
    testingConnection: Boolean,
    onPrimaryAction: () -> Unit,
    onPauseOrResume: () -> Unit,
    onCancelOrSilenceSession: () -> Unit,
    onChangeThemeMode: (String) -> Unit,
    onSaveSchedule: (AssistantSettings) -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
    onOpenAgnesConsole: () -> Unit,
    onApplyAgnesPreset: () -> Unit,
    onRefresh: () -> Unit,
    onSaveSettings: (AssistantSettings, String, Boolean) -> Unit,
    onTestConnection: (AssistantSettings, String) -> Unit,
    onDeleteLlmApiKey: () -> Unit,
    onTestTts: (AssistantSettings) -> Unit,
    onExportDiagnostics: () -> Unit,
    onClearPrivateData: () -> Unit,
    onShowFeedback: (String) -> Unit,
    showExactAlarmOnboarding: Boolean,
    onOpenExactAlarmFromOnboarding: () -> Unit,
    onDismissExactAlarmOnboarding: () -> Unit,
    compatibleMusicApps: List<MusicAppOption>,
    onOpenMusicApp: (String, String) -> Unit,
    compatibleNavApps: List<NavigationAppOption>,
    onOpenNavApp: (String, String) -> Unit,
    overlayPermissionGranted: Boolean,
    onOpenOverlaySettings: () -> Unit,
    musicCabinFavoriteAccessGranted: Boolean,
    onOpenMusicCabinFavoriteAccess: () -> Unit,
    ttsEngines: List<TtsEngineOption>,
    ttsVoices: List<TtsVoiceOption>,
    ttsVoicesLoading: Boolean,
    onLoadTtsVoices: (String?) -> Unit,
    scheduledReminders: List<ScheduledReminder>,
    reminderSoundName: String,
    onSaveReminder: (String?, String, Long, ReminderRecurrence?) -> Unit,
    onDeleteReminder: (String) -> Unit,
    onChooseReminderSound: () -> Unit,
    alarmRinging: Boolean = false,
    onStopAlarm: () -> Unit = {},
    updateVersion: String? = null,
    updateFileSize: String? = null,
    updateNotes: String? = null,
    updateDownloading: Boolean = false,
    updateProgress: Int = 0,
    updateDownloaded: Boolean = false,
    updateHasPartialDownload: Boolean = false,
    updateCanInstall: Boolean = false,
    updateChecking: Boolean = false,
    updateCheckMessage: String = "尚未檢查",
    onCheckForUpdate: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onOpenUpdateInstallPermission: () -> Unit = {},
    onIgnoreUpdate: () -> Unit = {},
) {
    val context = LocalContext.current
    val isTv = remember(context) { DeviceUiMode.isTv(context) }
    var section by rememberSaveable { mutableStateOf(AppSection.VOICE) }
    var settingsSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.MAIN) }
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = section == AppSection.SETTINGS && settingsSubPage != SettingsSubPage.MAIN) {
        settingsSubPage = SettingsSubPage.MAIN
    }

    LaunchedEffect(feedbackMessage?.id) {
        feedbackMessage?.text?.takeIf { it.isNotBlank() }?.let { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val pageContent: @Composable (Modifier) -> Unit = { contentModifier ->
        Box(
            modifier = contentModifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val constrained = if (isTv) Modifier.widthIn(max = 840.dp).fillMaxHeight() else Modifier.fillMaxSize()
            when (section) {
                AppSection.VOICE -> VoicePage(
                    modifier = constrained,
                    diagnostics = m1Diagnostics,
                    serviceRunning = serviceRunning,
                    wakePhrase = assistantSettings.primaryWakePhrase,
                    errorMessage = errorMessage,
                    onPrimaryAction = onPrimaryAction,
                    onPauseOrResume = onPauseOrResume,
                    onCancelOrSilenceSession = onCancelOrSilenceSession,
                    assistantSettings = assistantSettings,
                    onCopiedMessage = onShowFeedback,
                    updateVersion = updateVersion,
                    updateFileSize = updateFileSize,
                    updateNotes = updateNotes,
                    updateDownloading = updateDownloading,
                    updateProgress = updateProgress,
                    updateDownloaded = updateDownloaded,
                    updateHasPartialDownload = updateHasPartialDownload,
                    updateCanInstall = updateCanInstall,
                    onDownloadUpdate = onDownloadUpdate,
                    onInstallUpdate = onInstallUpdate,
                    onOpenUpdateInstallPermission = onOpenUpdateInstallPermission,
                    onIgnoreUpdate = onIgnoreUpdate,
                )

                AppSection.REMINDERS -> RemindersPage(
                    modifier = constrained,
                    reminders = scheduledReminders,
                    exactAlarmPermissionGranted = diagnostics.exactAlarmPermissionGranted,
                    soundName = reminderSoundName,
                    alarmRinging = alarmRinging,
                    onStopAlarm = onStopAlarm,
                    onSave = onSaveReminder,
                    onDelete = onDeleteReminder,
                    onChooseSound = onChooseReminderSound,
                    onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                )

                AppSection.SETTINGS -> when (settingsSubPage) {
                    SettingsSubPage.DIAGNOSTICS -> DiagnosticsPage(
                        modifier = constrained,
                        device = diagnostics,
                        runtime = m1Diagnostics,
                        serviceRunning = serviceRunning,
                        settings = assistantSettings,
                        onBack = { settingsSubPage = SettingsSubPage.MAIN },
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                        onRefresh = onRefresh,
                        onExportDiagnostics = onExportDiagnostics,
                        onClearPrivateData = onClearPrivateData,
                    )

                    SettingsSubPage.AGNES_GUIDE -> AgnesApiGuidePage(
                        modifier = constrained,
                        onBack = { settingsSubPage = SettingsSubPage.MAIN },
                        onOpenAgnesConsole = onOpenAgnesConsole,
                        onApplyAgnesPreset = {
                            onApplyAgnesPreset()
                            settingsSubPage = SettingsSubPage.MAIN
                        },
                        onCopiedMessage = onShowFeedback,
                    )

                    SettingsSubPage.MAIN -> SettingsPage(
                        modifier = constrained,
                        saved = assistantSettings,
                        settingsSyncVersion = settingsSyncVersion,
                        maskedLlmApiKey = maskedLlmApiKey,
                        testingConnection = testingConnection,
                        serviceRunning = serviceRunning,
                        onChangeThemeMode = onChangeThemeMode,
                        onSave = onSaveSettings,
                        onSaveSchedule = onSaveSchedule,
                        onTestConnection = onTestConnection,
                        onDeleteLlmApiKey = onDeleteLlmApiKey,
                        onTestTts = onTestTts,
                        onOpenSystemTtsSettings = onOpenSystemTtsSettings,
                        compatibleMusicApps = compatibleMusicApps,
                        onOpenMusicApp = onOpenMusicApp,
                        compatibleNavApps = compatibleNavApps,
                        onOpenNavApp = onOpenNavApp,
                        overlayPermissionGranted = overlayPermissionGranted,
                        onOpenOverlaySettings = onOpenOverlaySettings,
                        musicCabinFavoriteAccessGranted = musicCabinFavoriteAccessGranted,
                        onOpenMusicCabinFavoriteAccess = onOpenMusicCabinFavoriteAccess,
                        onOpenDiagnostics = { settingsSubPage = SettingsSubPage.DIAGNOSTICS },
                        onOpenAgnesGuide = { settingsSubPage = SettingsSubPage.AGNES_GUIDE },
                        onShowFeedback = onShowFeedback,
                        ttsEngines = ttsEngines,
                        ttsVoices = ttsVoices,
                        ttsVoicesLoading = ttsVoicesLoading,
                        onLoadTtsVoices = onLoadTtsVoices,
                        updateVersion = updateVersion,
                        updateFileSize = updateFileSize,
                        updateNotes = updateNotes,
                        updateDownloading = updateDownloading,
                        updateProgress = updateProgress,
                        updateDownloaded = updateDownloaded,
                        updateHasPartialDownload = updateHasPartialDownload,
                        updateCanInstall = updateCanInstall,
                        updateChecking = updateChecking,
                        updateCheckMessage = updateCheckMessage,
                        onCheckForUpdate = onCheckForUpdate,
                        onDownloadUpdate = onDownloadUpdate,
                        onInstallUpdate = onInstallUpdate,
                        onOpenUpdateInstallPermission = onOpenUpdateInstallPermission,
                    )
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!isTv) {
                NavigationBar {
                    AppSection.entries.forEach { item ->
                        NavigationBarItem(
                            selected = section == item,
                            onClick = {
                                section = item
                                settingsSubPage = SettingsSubPage.MAIN
                            },
                            icon = { SectionIcon(item, section == item) },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { scaffoldPadding ->
        if (isTv) {
            Row(modifier = Modifier.fillMaxSize().padding(scaffoldPadding)) {
                NavigationRail {
                    AppSection.entries.forEach { item ->
                        NavigationRailItem(
                            selected = section == item,
                            onClick = {
                                section = item
                                settingsSubPage = SettingsSubPage.MAIN
                            },
                            icon = { SectionIcon(item, section == item) },
                            label = { Text(item.label) },
                        )
                    }
                }
                pageContent(Modifier.weight(1f))
            }
        } else {
            pageContent(Modifier.padding(scaffoldPadding))
        }
    }

    if (showExactAlarmOnboarding) {
        AlertDialog(
            onDismissRequest = onDismissExactAlarmOnboarding,
            title = { Text("讓提醒準時響起") },
            text = {
                Text("小助手需要 Android 的「鬧鐘與提醒」權限，才能在省電或鎖屏時準時播放鈴聲與語音。你也可以稍後到「設定」中的診斷頁開啟。")
            },
            confirmButton = {
                Button(onClick = onOpenExactAlarmFromOnboarding) {
                    Text("前往授權")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissExactAlarmOnboarding) {
                    Text("稍後再說")
                }
            },
        )
    }
}

private enum class SettingsSubPage {
    MAIN,
    DIAGNOSTICS,
    AGNES_GUIDE,
}
