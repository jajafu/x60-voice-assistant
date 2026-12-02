package com.va.voiceassistant.ui.diagnostics

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.diagnostics.M1DiagnosticsSnapshot
import com.va.voiceassistant.orchestration.VoiceState
import com.va.voiceassistant.schedule.VoiceScheduleTimes
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun VoicePage(
    modifier: Modifier,
    diagnostics: M1DiagnosticsSnapshot,
    serviceRunning: Boolean,
    wakePhrase: String,
    errorMessage: String?,
    onPrimaryAction: () -> Unit,
    onPauseOrResume: () -> Unit,
    onCancelOrSilenceSession: () -> Unit,
    assistantSettings: AssistantSettings,
    onCopiedMessage: (String) -> Unit,
    updateVersion: String? = null,
    updateFileSize: String? = null,
    updateNotes: String? = null,
    updateDownloading: Boolean = false,
    updateProgress: Int = 0,
    updateDownloaded: Boolean = false,
    updateHasPartialDownload: Boolean = false,
    updateCanInstall: Boolean = false,
    onDownloadUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onOpenUpdateInstallPermission: () -> Unit = {},
    onIgnoreUpdate: () -> Unit = {},
) {
    val phase = diagnostics.phase
    val transcript = diagnostics.partialTranscript.ifBlank { diagnostics.finalTranscript }
    val clipboard = LocalClipboardManager.current
    val activeInterruptible = serviceRunning && phase in setOf(
        VoiceState.WAKE_ACK,
        VoiceState.LISTENING,
        VoiceState.TRANSCRIBING,
        VoiceState.ROUTING,
        VoiceState.EXECUTING_ACTION,
        VoiceState.THINKING,
        VoiceState.SPEAKING,
    )
    // 進行中的這一輪還沒寫進 recentTurns（或正在串流中）才顯示即時氣泡，避免和歷史最新一筆重複。
    val trimmedTranscript = transcript.trim()
    val trimmedPreview = diagnostics.answerPreview.trim()
    val lastTurn = diagnostics.recentTurns.lastOrNull()
    val showLiveTurn = (trimmedTranscript.isNotBlank() || trimmedPreview.isNotBlank()) &&
        (lastTurn == null || lastTurn.userText != trimmedTranscript || lastTurn.assistantText != trimmedPreview)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "$wakePhrase 語音助理",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (serviceRunning) "隨時可以說「$wakePhrase」" else "本機喚醒，雲端回答",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(if (serviceRunning) "運作中" else "未啟動", serviceRunning)
            }
            if (assistantSettings.scheduleEnabled) {
                val scheduleText = "每日定時 ${VoiceScheduleTimes.format(assistantSettings.scheduleStartMinutes)}" +
                    "–${VoiceScheduleTimes.format(assistantSettings.scheduleStopMinutes)}"
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text(
                        scheduleText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
        }

        if (errorMessage != null) item { MessageCard(errorMessage, error = true) }

        if (updateVersion != null) {
            item {
                UpdateBannerCard(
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
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (serviceRunning) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VoiceOrb(phase, serviceRunning)
                        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(
                                text = stateTitle(phase, serviceRunning),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stateHint(phase, serviceRunning, wakePhrase),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    if (!serviceRunning) {
                        Button(
                            onClick = onPrimaryAction,
                            modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(52.dp),
                        ) {
                            Text("啟動語音助理")
                        }
                    } else {
                        if (activeInterruptible) {
                            Button(
                                onClick = onCancelOrSilenceSession,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(52.dp),
                            ) {
                                Text(if (phase == VoiceState.SPEAKING) "閉嘴" else "取消本輪")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(
                                onClick = onPauseOrResume,
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) {
                                Text(if (phase == VoiceState.PAUSED) "恢復聆聽" else "暫停聆聽")
                            }
                            OutlinedButton(
                                onClick = onPrimaryAction,
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) {
                                Text("停止服務")
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("對話", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (diagnostics.recentTurns.isNotEmpty()) {
                    Text(
                        "近期 ${diagnostics.recentTurns.size} 則（僅存記憶體）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (diagnostics.recentTurns.isEmpty() && !showLiveTurn) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (serviceRunning) {
                                "喚醒後，你說的話與回答會即時顯示在這裡。"
                            } else {
                                "啟動後，說「$wakePhrase」即可開始語音互動。"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            if (showLiveTurn) {
                if (transcript.isNotBlank()) {
                    item(key = "live-user") {
                        ConversationBubble(
                            label = "你${if (diagnostics.partialTranscript.isNotBlank()) " · 辨識中" else ""}",
                            text = transcript,
                            user = true,
                        )
                    }
                }
                if (diagnostics.answerPreview.isNotBlank()) {
                    item(key = "live-assistant") {
                        ConversationBubble(
                            label = "$wakePhrase · 回答中",
                            text = diagnostics.answerPreview,
                            user = false,
                            onCopy = {
                                clipboard.setText(AnnotatedString(diagnostics.answerPreview))
                                onCopiedMessage("已複製回答內容。")
                            },
                        )
                    }
                }
            }
            // 最新對話排在最上方，讓手機與電視不必滑到底才能看到剛問完的內容。
            items(diagnostics.recentTurns.asReversed(), key = { "turn-${it.id}" }) { turn ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (turn.userText.isNotBlank()) {
                        ConversationBubble(label = "你", text = turn.userText, user = true)
                    }
                    if (turn.assistantText.isNotBlank()) {
                        ConversationBubble(
                            label = wakePhrase,
                            text = turn.assistantText,
                            user = false,
                            onCopy = {
                                clipboard.setText(AnnotatedString(turn.assistantText))
                                onCopiedMessage("已複製回答內容。")
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerCard(
    updateVersion: String,
    updateFileSize: String?,
    updateNotes: String?,
    updateDownloading: Boolean,
    updateProgress: Int,
    updateDownloaded: Boolean,
    updateHasPartialDownload: Boolean,
    updateCanInstall: Boolean,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenUpdateInstallPermission: () -> Unit,
    onIgnoreUpdate: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                "發現新版本 $updateVersion ${updateFileSize.orEmpty()}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "在 App 內下載完成後會直接開啟安裝，不會跳到瀏覽器。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (!updateNotes.isNullOrBlank()) {
                Text(
                    updateNotes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (updateDownloaded) {
                Text(
                    "更新已下載完成，可在 App 內開啟系統安裝。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (updateCanInstall) {
                    Button(
                        onClick = onInstallUpdate,
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("安裝更新") }
                } else {
                    Text(
                        "需要先允許此 App 安裝未知應用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(
                        onClick = onOpenUpdateInstallPermission,
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("允許安裝") }
                }
            } else if (updateDownloading) {
                Text(
                    "下載中 $updateProgress%",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                LinearProgressIndicator(
                    progress = { updateProgress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            } else {
                Row(modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = onDownloadUpdate) {
                        Text(if (updateHasPartialDownload) "繼續下載" else "下載更新")
                    }
                    TextButton(onClick = onIgnoreUpdate) { Text("稍後") }
                }
                if (updateHasPartialDownload) {
                    LinearProgressIndicator(
                        progress = { updateProgress / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceOrb(phase: VoiceState, running: Boolean) {
    val color = when {
        !running -> MaterialTheme.colorScheme.onSurfaceVariant
        phase == VoiceState.ERROR -> MaterialTheme.colorScheme.error
        phase == VoiceState.SPEAKING -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.primary
    }
    val animated = running && phase in setOf(
        VoiceState.WAKE_ACK,
        VoiceState.LISTENING,
        VoiceState.TRANSCRIBING,
        VoiceState.ROUTING,
        VoiceState.EXECUTING_ACTION,
        VoiceState.THINKING,
        VoiceState.SPEAKING,
        VoiceState.FOLLOW_UP,
    )
    val wavePhase = if (animated) {
        val transition = rememberInfiniteTransition(label = "voice-orb")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "orb-wave",
        )
        value
    } else {
        0f
    }

    Box(modifier = Modifier.size(76.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize().semantics { contentDescription = stateTitle(phase, running) }) {
            val pulse = if (animated) 0.36f + 0.04f * sin(wavePhase) else 0.36f
            drawCircle(color.copy(alpha = .14f))
            drawCircle(color.copy(alpha = .18f), radius = size.minDimension * pulse)
            val baseHeights = when (phase) {
                VoiceState.LISTENING, VoiceState.FOLLOW_UP -> listOf(.34f, .58f, .76f, .52f, .66f, .38f)
                VoiceState.THINKING, VoiceState.ROUTING, VoiceState.TRANSCRIBING, VoiceState.EXECUTING_ACTION ->
                    listOf(.34f, .46f, .58f, .58f, .46f, .34f)
                VoiceState.SPEAKING -> listOf(.52f, .40f, .74f, .56f, .68f, .44f)
                else -> listOf(.20f, .28f, .36f, .36f, .28f, .20f)
            }
            val barWidth = size.minDimension * .055f
            val gap = size.minDimension * .07f
            val total = baseHeights.size * barWidth + (baseHeights.size - 1) * gap
            baseHeights.forEachIndexed { index, base ->
                val dynamicFraction = if (animated) {
                    val delta = 0.22f * sin(wavePhase + index * 0.85f)
                    (base + delta).coerceIn(0.18f, 0.88f)
                } else {
                    base
                }
                val x = (size.width - total) / 2 + index * (barWidth + gap) + barWidth / 2
                val half = size.height * dynamicFraction * .26f
                drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), barWidth, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun ConversationBubble(
    label: String,
    text: String,
    user: Boolean,
    onCopy: (() -> Unit)? = null,
) {
    Surface(
        color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
                if (onCopy != null) {
                    TextButton(
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("複製", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
