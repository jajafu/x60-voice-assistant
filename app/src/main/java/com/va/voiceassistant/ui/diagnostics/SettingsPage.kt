package com.va.voiceassistant.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.BuildConfig
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.music.MusicAppOption
import com.va.voiceassistant.navigation.NavigationAppOption
import com.va.voiceassistant.schedule.VoiceScheduleTimes
import com.va.voiceassistant.tts.TtsEngineOption
import com.va.voiceassistant.tts.TtsVoiceOption
import com.va.voiceassistant.tts.displayLabel
import java.util.Locale

@Composable
internal fun SettingsPage(
    modifier: Modifier,
    saved: AssistantSettings,
    settingsSyncVersion: Long,
    maskedLlmApiKey: String,
    testingConnection: Boolean,
    serviceRunning: Boolean,
    onChangeThemeMode: (String) -> Unit,
    onSave: (AssistantSettings, String, Boolean) -> Unit,
    onSaveSchedule: (AssistantSettings) -> Unit,
    onTestConnection: (AssistantSettings, String) -> Unit,
    onDeleteLlmApiKey: () -> Unit,
    onTestTts: (AssistantSettings) -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
    compatibleMusicApps: List<MusicAppOption>,
    onOpenMusicApp: (String, String) -> Unit,
    compatibleNavApps: List<NavigationAppOption>,
    onOpenNavApp: (String, String) -> Unit,
    overlayPermissionGranted: Boolean,
    onOpenOverlaySettings: () -> Unit,
    musicCabinFavoriteAccessGranted: Boolean,
    onOpenMusicCabinFavoriteAccess: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenAgnesGuide: () -> Unit,
    onShowFeedback: (String) -> Unit,
    ttsEngines: List<TtsEngineOption>,
    ttsVoices: List<TtsVoiceOption>,
    ttsVoicesLoading: Boolean,
    onLoadTtsVoices: (String?) -> Unit,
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
) {
    var draft by remember { mutableStateOf(saved) }
    var lastLoaded by remember { mutableStateOf(saved) }
    val numberFields = remember { NumberSettingsFields(saved) }
    var llmApiKey by remember { mutableStateOf("") }
    var revealLlmKey by remember { mutableStateOf(false) }
    var llmAdvancedExpanded by rememberSaveable { mutableStateOf(false) }
    var speechTimingExpanded by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteLlmKey by remember { mutableStateOf(false) }

    val wakeError = wakePhraseError(draft.wakePhrase)
    val wakeAcknowledgementError = wakeAcknowledgementError(draft.wakeAcknowledgement)

    var lastSyncVersion by remember { mutableStateOf(settingsSyncVersion) }
    LaunchedEffect(saved, settingsSyncVersion) {
        if (settingsSyncVersion != lastSyncVersion) {
            // 使用者主動儲存或測試連線寫入成功：強制對齊最新 saved 並清除已落盤的 API Key 輸入框。
            draft = saved
            numberFields.assign(saved)
            llmApiKey = ""
            lastLoaded = saved
            lastSyncVersion = settingsSyncVersion
        } else if (saved != lastLoaded) {
            // 外觀與定時是即時儲存的，不應清掉使用者正在改的其他草稿。
            val draftPristine = draft.copy(
                themeMode = lastLoaded.themeMode,
                scheduleEnabled = lastLoaded.scheduleEnabled,
                scheduleStartMinutes = lastLoaded.scheduleStartMinutes,
                scheduleStopMinutes = lastLoaded.scheduleStopMinutes,
            ) == lastLoaded && numberFields.isPristine(lastLoaded) && llmApiKey.isEmpty()

            if (draftPristine) {
                draft = saved
                numberFields.assign(saved)
            } else {
                draft = draft.copy(
                    themeMode = saved.themeMode,
                    scheduleEnabled = saved.scheduleEnabled,
                    scheduleStartMinutes = saved.scheduleStartMinutes,
                    scheduleStopMinutes = saved.scheduleStopMinutes,
                    connectionVerified = saved.connectionVerified,
                )
            }
            lastLoaded = saved
        }
    }

    val effectiveDraft = numberFields.applyTo(draft).normalized()
    val comparableDraft = effectiveDraft.copy(
        baseUrl = effectiveDraft.baseUrl.trim(),
        model = effectiveDraft.model.trim(),
        endpoint = effectiveDraft.endpoint.trim(),
        themeMode = saved.themeMode,
        scheduleEnabled = saved.scheduleEnabled,
        scheduleStartMinutes = saved.scheduleStartMinutes,
        scheduleStopMinutes = saved.scheduleStopMinutes,
        connectionVerified = saved.connectionVerified,
    )
    val comparableSaved = saved.normalized().copy(
        baseUrl = saved.baseUrl.trim(),
        model = saved.model.trim(),
        endpoint = saved.endpoint.trim(),
        connectionVerified = saved.connectionVerified,
    )
    val hasUnsavedChanges = llmApiKey.isNotBlank() || comparableDraft != comparableSaved
    val canSave = wakeError == null && wakeAcknowledgementError == null && numberFields.allValid

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 20.dp,
                bottom = if (hasUnsavedChanges) 108.dp else 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text("設定", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "外觀與定時會立即生效；其他設定修改後，點下方儲存列即可套用。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            // 1. 外觀：即時切換，不受服務狀態鎖定。
            item {
                SectionCard(
                    title = "外觀",
                    subtitle = "立即生效，不需要停止或重啟語音服務。",
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            AssistantSettings.THEME_MODE_SYSTEM to "跟隨系統",
                            AssistantSettings.THEME_MODE_LIGHT to "日間",
                            AssistantSettings.THEME_MODE_DARK to "夜間",
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = saved.themeMode == mode,
                                onClick = {
                                    draft = draft.copy(themeMode = mode)
                                    onChangeThemeMode(mode)
                                },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }

            // 2. AI 模型與連線（整併原「模型」分頁與進階 LLM 參數）。
            item {
                SectionCard(
                    title = "AI 模型與連線",
                    subtitle = "語音辨識使用手機系統服務；一般問答送至下方 OpenAI 相容端點（預設 Agnes AI）。",
                ) {
                    StatusPill(if (saved.connectionVerified) "連線已驗證" else "尚未驗證", saved.connectionVerified)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onOpenAgnesGuide,
                            modifier = Modifier.weight(1f).height(46.dp),
                        ) {
                            Text("Agnes 申請教學")
                        }
                        OutlinedButton(
                            onClick = {
                                draft = draft.copy(
                                    baseUrl = AssistantSettings.DEFAULT_LLM_BASE_URL,
                                    model = AssistantSettings.DEFAULT_LLM_MODEL,
                                    endpoint = AssistantSettings.DEFAULT_LLM_ENDPOINT,
                                )
                                onShowFeedback("已填入 Agnes 預設網址與模型，請貼上 API Key 並測試連線。")
                            },
                            modifier = Modifier.weight(1f).height(46.dp),
                        ) {
                            Text("套用 Agnes 預設")
                        }
                    }
                    SettingsField("Base URL", draft.baseUrl, enabled = true) { draft = draft.copy(baseUrl = it) }
                    SettingsField("Model", draft.model, enabled = true) { draft = draft.copy(model = it) }
                    SettingsField("Endpoint", draft.endpoint, enabled = true) { draft = draft.copy(endpoint = it) }
                    OutlinedTextField(
                        value = llmApiKey,
                        onValueChange = { llmApiKey = it },
                        label = { Text("LLM API Key（目前：$maskedLlmApiKey）") },
                        singleLine = true,
                        visualTransformation = if (revealLlmKey) VisualTransformation.None else PasswordVisualTransformation(),
                        supportingText = { Text("留白會保留現有 Key；Key 以 Keystore 加密，永不寫入 Log。") },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    ToggleRow("暫時顯示新輸入的 LLM Key", revealLlmKey, enabled = true) { revealLlmKey = it }
                    Button(
                        onClick = { onTestConnection(effectiveDraft.normalized(), llmApiKey) },
                        enabled = !testingConnection && draft.baseUrl.isNotBlank() && draft.model.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(52.dp),
                    ) {
                        if (testingConnection) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        } else {
                            Text("測試 LLM 連線")
                        }
                    }
                    if (maskedLlmApiKey != "未設定") {
                        TextButton(
                            onClick = { confirmDeleteLlmKey = true },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(44.dp),
                        ) {
                            Text("刪除 LLM API Key", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    ToggleRow("ASR 同音校正（LLM）", draft.llmCorrectionEnabled, enabled = true) {
                        draft = draft.copy(llmCorrectionEnabled = it)
                    }
                    Text(
                        "開啟時本機指令沒命中會多打一次 LLM 修正同音錯字（如長根→長庚）；若希望一般問答更快可關閉。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { llmAdvancedExpanded = !llmAdvancedExpanded },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp),
                    ) {
                        Text(if (llmAdvancedExpanded) "收起 LLM 進階參數" else "展開 LLM 進階參數")
                    }
                    if (llmAdvancedExpanded) {
                        ToggleRow("串流輸出（Streaming）", draft.streaming, enabled = true) {
                            draft = draft.copy(streaming = it)
                        }
                        NumberSetting(
                            label = "Temperature（${numberFields.temperature.rangeLabel}）",
                            state = numberFields.temperature,
                            enabled = true,
                            keyboardType = KeyboardType.Decimal,
                        )
                        NumberSetting(
                            label = "Max Output Tokens（${numberFields.maxOutputTokens.rangeLabel}）",
                            state = numberFields.maxOutputTokens,
                            enabled = true,
                        )
                        NumberSetting(
                            label = "Connect Timeout（${numberFields.connectTimeoutSeconds.rangeLabel}）",
                            state = numberFields.connectTimeoutSeconds,
                            enabled = true,
                        )
                        NumberSetting(
                            label = "Read Timeout（${numberFields.readTimeoutSeconds.rangeLabel}）",
                            state = numberFields.readTimeoutSeconds,
                            enabled = true,
                        )
                        NumberSetting(
                            label = "Context Turns（${numberFields.contextTurns.rangeLabel}）",
                            state = numberFields.contextTurns,
                            enabled = true,
                            hint = "設為 0 則每次追問都不帶入先前對話。",
                        )
                        OutlinedTextField(
                            value = draft.systemInstruction,
                            onValueChange = { draft = draft.copy(systemInstruction = it) },
                            label = { Text("System Instruction") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                    }
                }
            }

            // 3. 語音輸出與追問（TTS 放大、聲音、插話與收音逾時）。
            item {
                SectionCard(
                    title = "語音輸出與追問",
                    subtitle = "支援 AudioTrack 軟限幅與系統響度增強，調高超過 1.00 可實際放大音量。",
                ) {
                    TtsPicker(
                        draft = draft,
                        engines = ttsEngines,
                        voices = ttsVoices,
                        voicesLoading = ttsVoicesLoading,
                        enabled = true,
                        onSelectEngine = { engine ->
                            draft = draft.copy(ttsEngine = engine, ttsVoice = "")
                        },
                        onSelectVoice = { voice -> draft = draft.copy(ttsVoice = voice) },
                        onLoadVoices = onLoadTtsVoices,
                        onOpenSystemTtsSettings = onOpenSystemTtsSettings,
                    )
                    Text(
                        "TTS 音量 ${String.format(Locale.ROOT, "%.2f", draft.ttsVolume)}" +
                            if (draft.ttsVolume > 1.0f) "（增益放大）" else "",
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    Slider(
                        value = draft.ttsVolume,
                        onValueChange = { draft = draft.copy(ttsVolume = it) },
                        valueRange = AssistantSettings.TTS_VOLUME_RANGE,
                    )
                    Text(
                        "0.00–1.00 為精準衰減；1.00–2.00 透過軟體軟限幅與系統響度增強放大聲音並防破音。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("語速 ${String.format(Locale.ROOT, "%.1f", draft.speechRate)}", modifier = Modifier.padding(top = 14.dp))
                    Slider(
                        value = draft.speechRate,
                        onValueChange = { draft = draft.copy(speechRate = it) },
                        valueRange = AssistantSettings.SPEECH_RATE_RANGE,
                    )
                    Text("音高 ${String.format(Locale.ROOT, "%.1f", draft.pitch)}")
                    Slider(
                        value = draft.pitch,
                        onValueChange = { draft = draft.copy(pitch = it) },
                        valueRange = AssistantSettings.PITCH_RANGE,
                    )
                    OutlinedButton(
                        onClick = { onTestTts(effectiveDraft.normalized()) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp),
                    ) { Text("測試語音") }
                    ToggleRow(
                        label = "朗讀中持續監聽插話喚醒詞",
                        checked = draft.bargeInEnabled,
                        enabled = true,
                    ) { draft = draft.copy(bargeInEnabled = it) }
                    Text(
                        "開啟可在回答期間直接喊喚醒詞打斷；若手機在開麥時會壓低喇叭音量，可關閉此項。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NumberSetting(
                        label = "Follow Up（${numberFields.followUpSeconds.rangeLabel}）",
                        state = numberFields.followUpSeconds,
                        enabled = true,
                        hint = "設為 0 可關閉回答後的追問等待。",
                    )
                    OutlinedButton(
                        onClick = { speechTimingExpanded = !speechTimingExpanded },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp),
                    ) {
                        Text(if (speechTimingExpanded) "收起收音逾時設定" else "展開收音逾時設定")
                    }
                    if (speechTimingExpanded) {
                        NumberSetting(
                            label = "等待說話（${numberFields.waitForSpeechSeconds.rangeLabel}）",
                            state = numberFields.waitForSpeechSeconds,
                            enabled = true,
                            keyboardType = KeyboardType.Decimal,
                        )
                        NumberSetting(
                            label = "最長單句（${numberFields.maxUtteranceSeconds.rangeLabel}）",
                            state = numberFields.maxUtteranceSeconds,
                            enabled = true,
                            keyboardType = KeyboardType.Decimal,
                        )
                    }
                }
            }

            // 4. 喚醒方式。
            item {
                SectionCard("喚醒方式") {
                    ToggleRow("開啟 App 後自動開始聆聽", draft.autoStartListening, enabled = true) {
                        draft = draft.copy(autoStartListening = it)
                    }
                    Text(
                        "開啟 App 且服務未啟動時自動開始聆聽；首次使用仍需授權麥克風與通知。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    OutlinedTextField(
                        value = draft.wakePhrase,
                        onValueChange = { draft = draft.copy(wakePhrase = it) },
                        label = { Text("喚醒詞（可設多個）") },
                        supportingText = {
                            Text(
                                wakeError ?: "每個 2–${AssistantSettings.MAX_WAKE_PHRASE_LENGTH} 個中文字，最多 ${AssistantSettings.MAX_WAKE_PHRASE_COUNT} 組（以頓號或逗號分隔，如：夥計、火雞），任一命中即喚醒。",
                            )
                        },
                        isError = wakeError != null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.wakeAcknowledgement,
                        onValueChange = { draft = draft.copy(wakeAcknowledgement = it) },
                        label = { Text("喚醒語音回覆") },
                        supportingText = {
                            Text(wakeAcknowledgementError ?: "例如：我在。回覆播完後即可說指令。")
                        },
                        isError = wakeAcknowledgementError != null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                    Text(
                        "喚醒收音來源",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            AssistantSettings.WAKE_AUDIO_SOURCE_MIC to "一般麥克風",
                            AssistantSettings.WAKE_AUDIO_SOURCE_VOICE_RECOGNITION to "語音辨識",
                            AssistantSettings.WAKE_AUDIO_SOURCE_UNPROCESSED to "原始",
                        ).forEach { (source, label) ->
                            FilterChip(
                                selected = draft.wakeAudioSource == source,
                                onClick = { draft = draft.copy(wakeAudioSource = source) },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            )
                        }
                    }
                    Text(
                        "「一般麥克風」通常遠場收音較靈敏（並自動嘗試啟用系統 AGC，診斷頁會標示 +HW_AGC）；「原始」供進階測試用、音量可能偏小。不支援時會自動回退。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    )
                    ToggleRow(
                        label = "喚醒收音自動增益（軟體 AGC）",
                        checked = draft.wakeSoftwareAgcEnabled,
                        enabled = true,
                    ) { draft = draft.copy(wakeSoftwareAgcEnabled = it) }
                    Text(
                        "會自適應追蹤環境底噪，動態放大遠距離微弱語音並避免近距離爆音；若在車內或吵雜環境仍易誤觸發，可關閉此項或改選「語音辨識」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 5. 每日定時啟停（獨立儲存，不鎖定服務狀態）。
            item {
                ScheduleSettingsCard(
                    settings = saved,
                    onSave = onSaveSchedule,
                )
            }

            // 6. 音樂 App。
            item {
                SectionCard("音樂 App") {
                    val selected = compatibleMusicApps.firstOrNull {
                        it.packageName == draft.musicPackageName && it.serviceName == draft.musicServiceName
                    }
                    val selectedLabel = when {
                        draft.musicPackageName.isBlank() -> ""
                        selected != null -> selected.appName
                        else -> draft.musicAppName.ifBlank { draft.musicPackageName }
                    }
                    val musicOptions = compatibleMusicApps.map {
                        AppChoice(appName = it.appName, packageName = it.packageName, detail = it.packageName)
                    }
                    AppPickerField(
                        label = "目前選用",
                        placeholder = "未啟用音樂控制",
                        selectedLabel = selectedLabel,
                        options = musicOptions,
                        enabled = true,
                        supportingText = if (draft.musicPackageName.isNotBlank() && selected == null) {
                            "「${draft.musicAppName.ifBlank { draft.musicPackageName }}」目前未偵測到，請重新選擇。"
                        } else {
                            "列出支援公開媒體控制服務的播放器。"
                        },
                        errorText = if (compatibleMusicApps.isEmpty()) {
                            "目前沒有偵測到相容的音樂 App。"
                        } else {
                            null
                        },
                        onSelect = { choice ->
                            draft = if (choice == null) {
                                draft.copy(musicAppName = "", musicPackageName = "", musicServiceName = "")
                            } else {
                                val app = compatibleMusicApps.first { it.packageName == choice.packageName }
                                draft.copy(
                                    musicAppName = app.appName,
                                    musicPackageName = app.packageName,
                                    musicServiceName = app.serviceName,
                                )
                            }
                        },
                    )
                    if (draft.musicPackageName.isNotBlank()) {
                        AppDetailText("首次使用請先開啟音樂 App 完成授權並播放一首歌。")
                        OutlinedButton(
                            onClick = { onOpenMusicApp(draft.musicPackageName, draft.musicAppName) },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                        ) {
                            Text("開啟${draft.musicAppName.ifBlank { "音樂 App" }}完成首次設定")
                        }
                    }
                    if (!musicCabinFavoriteAccessGranted) {
                        AppDetailText("開啟通知存取權後，除了車機備用暫停，也能用語音控制 YouTube 等目前播放中的媒體 App（暫停、繼續播放、下一個、上一個）。")
                        OutlinedButton(
                            onClick = onOpenMusicCabinFavoriteAccess,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                        ) { Text("開啟媒體控制通知存取權") }
                    } else {
                        AppDetailText("已開啟通知存取權，可控制 YouTube 等目前播放中的媒體 App。")
                    }
                }
            }

            // 7. 導航 App。
            item {
                SectionCard("導航 App") {
                    val selectedNav = compatibleNavApps.firstOrNull { it.packageName == draft.navPackageName }
                    val selectedNavLabel = when {
                        draft.navPackageName.isBlank() -> ""
                        selectedNav != null -> selectedNav.appName
                        else -> draft.navAppName.ifBlank { draft.navPackageName }
                    }
                    val navOptions = compatibleNavApps.map {
                        AppChoice(appName = it.appName, packageName = it.packageName, detail = it.packageName)
                    }
                    AppPickerField(
                        label = "目前選用",
                        placeholder = "未啟用語音導航",
                        selectedLabel = selectedNavLabel,
                        options = navOptions,
                        enabled = true,
                        supportingText = if (draft.navPackageName.isNotBlank() && selectedNav == null) {
                            "「${draft.navAppName.ifBlank { draft.navPackageName }}」目前未偵測到，請重新選擇。"
                        } else {
                            "說「導航到台北101」會直接開啟路線預覽頁。"
                        },
                        errorText = if (compatibleNavApps.isEmpty()) {
                            "目前沒有偵測到可用的導航 App。"
                        } else {
                            null
                        },
                        onSelect = { choice ->
                            draft = if (choice == null) {
                                draft.copy(navAppName = "", navPackageName = "")
                            } else {
                                val app = compatibleNavApps.first { it.packageName == choice.packageName }
                                draft.copy(navAppName = app.appName, navPackageName = app.packageName)
                            }
                        },
                    )
                    if (draft.navPackageName.isNotBlank()) {
                        OutlinedButton(
                            onClick = { onOpenNavApp(draft.navPackageName, draft.navAppName) },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                        ) {
                            Text("開啟${draft.navAppName.ifBlank { "導航 App" }}完成首次設定")
                        }
                        if (!overlayPermissionGranted) {
                            AppDetailText("允許「顯示在其他應用程式上層」後，背景說導航時地圖可直接跳到前景。")
                            OutlinedButton(
                                onClick = onOpenOverlaySettings,
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                            ) {
                                Text("允許顯示在其他應用程式上層")
                            }
                        }
                    }
                }
            }

            // 8. App 更新。
            item {
                SectionCard("App 更新") {
                    Text("目前版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        updateCheckMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (updateCheckMessage.startsWith("檢查失敗")) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    if (updateChecking) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("正在檢查更新…", modifier = Modifier.padding(start = 10.dp))
                        }
                    } else if (updateVersion != null) {
                        Text(
                            "新版本 $updateVersion ${updateFileSize.orEmpty()}",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        if (!updateNotes.isNullOrBlank()) {
                            Text(
                                updateNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        if (updateDownloaded) {
                            if (updateCanInstall) {
                                Button(
                                    onClick = onInstallUpdate,
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                                ) { Text("安裝更新") }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenUpdateInstallPermission,
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                                ) { Text("允許安裝未知應用") }
                            }
                        } else {
                            Button(
                                onClick = onDownloadUpdate,
                                enabled = !updateDownloading,
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                            ) {
                                Text(if (updateHasPartialDownload) "繼續下載更新" else "下載更新")
                            }
                            if (updateDownloading || updateHasPartialDownload) {
                                LinearProgressIndicator(
                                    progress = { updateProgress / 100f },
                                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                )
                                if (updateDownloading) {
                                    Text("下載中 $updateProgress%", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = onCheckForUpdate,
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                        ) { Text("立即檢查更新") }
                    }
                }
            }

            // 9. 診斷與權限。
            item {
                SectionCard("診斷與權限") {
                    Text("檢查服務狀態、裝置權限、匯出診斷與清除資料。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(52.dp),
                    ) { Text("開啟診斷") }
                }
            }
        }

        // 浮動未儲存變更工具列：免滑到底端，服務運作中可一鍵儲存並重啟套用。
        if (hasUnsavedChanges) {
            Surface(
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            draft = saved
                            numberFields.assign(saved)
                            llmApiKey = ""
                        },
                        modifier = Modifier.height(48.dp),
                    ) { Text("還原") }
                    Button(
                        onClick = {
                            onSave(effectiveDraft, llmApiKey, serviceRunning)
                        },
                        enabled = canSave,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Text(if (serviceRunning) "儲存並重啟套用" else "儲存設定")
                    }
                }
            }
        }
    }

    if (confirmDeleteLlmKey) {
        AlertDialog(
            onDismissRequest = { confirmDeleteLlmKey = false },
            title = { Text("刪除 LLM API Key？") },
            text = { Text("刪除後將無法使用一般語音問答，直到重新輸入並驗證連線。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteLlmKey = false
                        onDeleteLlmApiKey()
                    },
                ) { Text("確認刪除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteLlmKey = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ScheduleSettingsCard(
    settings: AssistantSettings,
    onSave: (AssistantSettings) -> Unit,
) {
    var enabled by remember { mutableStateOf(settings.scheduleEnabled) }
    var startText by remember { mutableStateOf(VoiceScheduleTimes.format(settings.scheduleStartMinutes)) }
    var stopText by remember { mutableStateOf(VoiceScheduleTimes.format(settings.scheduleStopMinutes)) }
    var lastLoaded by remember { mutableStateOf(settings) }
    LaunchedEffect(settings.scheduleEnabled, settings.scheduleStartMinutes, settings.scheduleStopMinutes) {
        if (settings.scheduleEnabled != lastLoaded.scheduleEnabled ||
            settings.scheduleStartMinutes != lastLoaded.scheduleStartMinutes ||
            settings.scheduleStopMinutes != lastLoaded.scheduleStopMinutes
        ) {
            enabled = settings.scheduleEnabled
            startText = VoiceScheduleTimes.format(settings.scheduleStartMinutes)
            stopText = VoiceScheduleTimes.format(settings.scheduleStopMinutes)
            lastLoaded = settings
        }
    }
    val startMinutes = VoiceScheduleTimes.parse(startText)
    val stopMinutes = VoiceScheduleTimes.parse(stopText)
    val validTimes = startMinutes != null && stopMinutes != null
    val sameTime = validTimes && startMinutes == stopMinutes
    val canSave = !enabled || (validTimes && !sameTime)

    SectionCard(
        title = "每日定時啟停",
        subtitle = "每天固定時間自動啟動與停止語音助理（獨立儲存，不需停止服務）。",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("啟用每日定時", modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = startText,
                onValueChange = { startText = it },
                label = { Text("每天啟動") },
                placeholder = { Text("08:00") },
                isError = enabled && (startMinutes == null || sameTime),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = stopText,
                onValueChange = { stopText = it },
                label = { Text("每天停止") },
                placeholder = { Text("22:00") },
                isError = enabled && (stopMinutes == null || sameTime),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        val supporting = when {
            enabled && (startMinutes == null || stopMinutes == null) ->
                "格式無效：輸入 HH:MM 或連打數字（如 0800）。"
            enabled && sameTime -> "啟動與停止時間不能相同。"
            enabled && validTimes ->
                "每天 ${VoiceScheduleTimes.format(startMinutes)} 啟動、${VoiceScheduleTimes.format(stopMinutes)} 停止。"
            else -> "目前未啟用定時排程。"
        }
        Text(
            supporting,
            style = MaterialTheme.typography.bodySmall,
            color = if (canSave) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 6.dp),
        )
        OutlinedButton(
            onClick = {
                onSave(
                    settings.copy(
                        scheduleEnabled = enabled,
                        scheduleStartMinutes = startMinutes ?: settings.scheduleStartMinutes,
                        scheduleStopMinutes = stopMinutes ?: settings.scheduleStopMinutes,
                    ),
                )
            },
            enabled = canSave,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(48.dp),
        ) { Text(if (enabled) "套用定時排程" else "關閉定時排程") }
    }
}

@Composable
private fun TtsPicker(
    draft: AssistantSettings,
    engines: List<TtsEngineOption>,
    voices: List<TtsVoiceOption>,
    voicesLoading: Boolean,
    enabled: Boolean,
    onSelectEngine: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onLoadVoices: (String?) -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
) {
    var engineMenuExpanded by remember { mutableStateOf(false) }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(draft.ttsEngine) { onLoadVoices(draft.ttsEngine) }

    val defaultEngineOption = engines.firstOrNull { it.isSystemDefault }
    val selectedEngine = engines.firstOrNull { it.packageName == draft.ttsEngine }
    val engineLabel = when {
        draft.ttsEngine.isBlank() -> "系統預設（${defaultEngineOption?.label ?: "自動選擇"}）"
        selectedEngine != null -> selectedEngine.label
        else -> "${draft.ttsEngine}（目前未偵測到）"
    }
    val selectedVoice = voices.firstOrNull { it.name == draft.ttsVoice }
    val voiceLabel = when {
        voicesLoading -> "讀取中…"
        draft.ttsVoice.isBlank() -> "自動選擇（優先離線繁中）"
        selectedVoice != null -> selectedVoice.displayLabel()
        else -> draft.ttsVoice
    }

    Text("TTS 引擎", style = MaterialTheme.typography.labelLarge)
    Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        OutlinedButton(
            onClick = { engineMenuExpanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(engineLabel) }
        DropdownMenu(
            expanded = engineMenuExpanded,
            onDismissRequest = { engineMenuExpanded = false },
            modifier = Modifier.fillMaxWidth(.9f),
        ) {
            DropdownMenuItem(
                text = { Text("系統預設（${defaultEngineOption?.label ?: "自動選擇"}）") },
                onClick = {
                    onSelectEngine("")
                    engineMenuExpanded = false
                },
            )
            engines.forEach { engine ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(engine.label)
                            Text(
                                engine.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        onSelectEngine(engine.packageName)
                        engineMenuExpanded = false
                    },
                )
            }
        }
    }
    if (engines.size <= 1) {
        Text(
            "此裝置目前僅偵測到 ${engines.size} 個系統 TTS 引擎。安裝其他 Android TTS 引擎（如 Google 語音服務、MultiTTS、SherpaTTS）後會自動出現在此清單。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    Text("語音聲音（Voice）", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 14.dp))
    Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        OutlinedButton(
            onClick = { voiceMenuExpanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(voiceLabel) }
        DropdownMenu(
            expanded = voiceMenuExpanded,
            onDismissRequest = { voiceMenuExpanded = false },
            modifier = Modifier.fillMaxWidth(.9f),
        ) {
            DropdownMenuItem(
                text = { Text("自動選擇（優先離線繁中）") },
                onClick = {
                    onSelectVoice("")
                    voiceMenuExpanded = false
                },
            )
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text(voice.displayLabel()) },
                    onClick = {
                        onSelectVoice(voice.name)
                        voiceMenuExpanded = false
                    },
                )
            }
        }
    }
    if (!voicesLoading && voices.isEmpty()) {
        Text(
            "這個引擎沒有回報可用語音。可到系統「文字轉語音輸出」下載中文語音包。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    TextButton(
        onClick = onOpenSystemTtsSettings,
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text("開啟系統「文字轉語音輸出」設定")
    }
}
