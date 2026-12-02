package com.va.voiceassistant.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.diagnostics.DeviceDiagnostics
import com.va.voiceassistant.diagnostics.M1DiagnosticsSnapshot
import java.util.Locale

@Composable
internal fun DiagnosticsPage(
    modifier: Modifier,
    device: DeviceDiagnostics,
    runtime: M1DiagnosticsSnapshot,
    serviceRunning: Boolean,
    settings: AssistantSettings,
    onBack: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onRefresh: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onClearPrivateData: () -> Unit,
) {
    var confirmClearPrivateData by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            TextButton(onClick = onBack, modifier = Modifier.height(48.dp)) {
                Text("← 返回設定")
            }
            Text("診斷", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text("權限、裝置與執行狀態集中在這裡。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            SectionCard("執行狀態") {
                InfoRow("狀態", runtime.phase.name)
                InfoRow("喚醒次數", runtime.wakeCount.toString())
                InfoRow("服務時間", formatDuration(runtime.serviceUptimeMs))
                InfoRow("Audio Error / Dropped", "${runtime.audioErrorCount} / ${runtime.droppedFrameCount}")
                InfoRow("最後錯誤", runtime.lastError?.name ?: "—")
                InfoRow("LLM HTTP", runtime.llmHttpStatus?.toString() ?: "—")
                InfoRow("LLM 延遲", runtime.llmTotalLatencyMs?.let { "$it ms" } ?: "—")
            }
        }
        item {
            SectionCard("必要權限") {
                StatusRow("麥克風", device.microphonePermissionGranted)
                HorizontalDivider()
                StatusRow("通知", device.notificationPermissionGranted)
                HorizontalDivider()
                StatusRow("精準鬧鐘", device.exactAlarmPermissionGranted)
                if (!device.microphonePermissionGranted || !device.notificationPermissionGranted) {
                    OutlinedButton(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                    ) {
                        Text("開啟 App 權限設定")
                    }
                }
                if (!device.exactAlarmPermissionGranted) {
                    OutlinedButton(
                        onClick = onOpenExactAlarmSettings,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                    ) {
                        Text("允許精準鬧鐘")
                    }
                }
            }
        }
        item {
            SectionCard("背景與電源") {
                StatusRow("Android 電池最佳化", device.ignoringBatteryOptimizations, "已忽略", "最佳化中")
                Text(
                    "自啟動、後台高耗電與最近任務加鎖仍需手動確認（部分廠牌另有自啟動管理）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                OutlinedButton(
                    onClick = onOpenBatterySettings,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                ) {
                    Text("開啟電池設定")
                }
            }
        }
        item {
            SectionCard("語音模型") {
                InfoRow("喚醒詞", settings.wakePhrase)
                InfoRow("KWS", runtime.modelId)
                InfoRow("ASR", runtime.asrModelId.ifBlank { "—" })
                InfoRow("ASR RTF", runtime.asrRtf?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "—")
                InfoRow("TTS", "${runtime.ttsEngine} / ${runtime.ttsVoice}")
            }
        }
        item {
            SectionCard("裝置") {
                InfoRow("型號", device.manufacturerAndModel)
                InfoRow("Android", "${device.androidVersion}（API ${device.apiLevel}）")
                InfoRow("記憶體", "${device.availableMemory} 可用 / ${device.totalMemory}")
                InfoRow("電池 / 溫度", "${device.batteryPercent}% / ${device.temperatureCelsius?.let { "$it °C" } ?: "—"}")
                InfoRow("ABI", device.supportedAbis)
            }
        }
        item {
            SectionCard("隱私與資料") {
                Text("原始 PCM 永不落盤或上傳；逐字稿與回答只留在目前 process 記憶體。")
                OutlinedButton(
                    onClick = onExportDiagnostics,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                ) {
                    Text("匯出安全診斷")
                }
                TextButton(
                    onClick = { confirmClearPrivateData = true },
                    enabled = !serviceRunning,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(48.dp),
                ) {
                    Text(
                        "清除設定、Key 與診斷",
                        color = if (!serviceRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            OutlinedButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("重新整理診斷")
            }
        }
    }

    if (confirmClearPrivateData) {
        AlertDialog(
            onDismissRequest = { confirmClearPrivateData = false },
            title = { Text("清除所有設定與資料？") },
            text = { Text("這會刪除所有設定、LLM API Key、排程提醒、記憶體對話與診斷紀錄，且無法復原。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearPrivateData = false
                        onClearPrivateData()
                    },
                ) { Text("確認清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPrivateData = false }) { Text("取消") }
            },
        )
    }
}
