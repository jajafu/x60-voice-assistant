package com.va.voiceassistant.ui.diagnostics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.orchestration.VoiceState
import java.util.Locale

internal enum class AppSection(val label: String) {
    VOICE("對話"),
    REMINDERS("提醒"),
    SETTINGS("設定"),
}

@Composable
internal fun SectionIcon(section: AppSection, selected: Boolean) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(
        modifier = Modifier
            .size(24.dp)
            .semantics { contentDescription = section.label },
    ) {
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        when (section) {
            AppSection.VOICE -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(size.width * .36f, size.height * .12f),
                    size = Size(size.width * .28f, size.height * .50f),
                    cornerRadius = CornerRadius(size.width * .14f),
                    style = stroke,
                )
                drawLine(color, Offset(size.width * .24f, size.height * .50f), Offset(size.width * .76f, size.height * .50f), stroke.width)
                drawLine(color, Offset(size.width * .50f, size.height * .62f), Offset(size.width * .50f, size.height * .82f), stroke.width)
                drawLine(color, Offset(size.width * .34f, size.height * .82f), Offset(size.width * .66f, size.height * .82f), stroke.width)
            }

            AppSection.SETTINGS -> {
                listOf(.28f, .50f, .72f).forEachIndexed { index, y ->
                    drawLine(color, Offset(size.width * .16f, size.height * y), Offset(size.width * .84f, size.height * y), stroke.width)
                    val x = if (index == 1) .62f else .38f
                    drawCircle(color, radius = 3.dp.toPx(), center = Offset(size.width * x, size.height * y))
                }
            }

            AppSection.REMINDERS -> {
                drawCircle(
                    color = color,
                    radius = size.minDimension * .34f,
                    center = center,
                    style = stroke,
                )
                drawLine(color, center, Offset(size.width * .50f, size.height * .30f), stroke.width, StrokeCap.Round)
                drawLine(color, center, Offset(size.width * .70f, size.height * .58f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(size.width * .25f, size.height * .17f), Offset(size.width * .13f, size.height * .29f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(size.width * .75f, size.height * .17f), Offset(size.width * .87f, size.height * .29f), stroke.width, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun SectionCard(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Card {
        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
internal fun MessageCard(message: String, error: Boolean = false) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Text(
            message,
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
    }
}

@Composable
internal fun StatusPill(text: String, positive: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = if (positive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = CircleShape,
        modifier = modifier,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (positive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
internal fun SettingsField(
    label: String,
    value: String,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

@Composable
internal fun NumberSetting(
    label: String,
    state: NumberFieldState,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Number,
    hint: String? = null,
) {
    OutlinedTextField(
        value = state.text,
        onValueChange = state::update,
        enabled = enabled,
        label = { Text(label) },
        supportingText = {
            val message = state.error ?: hint
            if (message != null) Text(message)
        },
        isError = state.error != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
internal fun StatusRow(
    label: String,
    ready: Boolean,
    readyText: String = "已允許",
    notReadyText: String = "未允許",
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(
            if (ready) readyText else notReadyText,
            color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
internal fun InfoRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp))
    }
}

internal fun wakePhraseError(value: String): String? {
    val phrases = AssistantSettings.parseWakePhrases(value)
    if (phrases.isEmpty()) {
        return "請輸入 2–${AssistantSettings.MAX_WAKE_PHRASE_LENGTH} 個中文字（可設多個，用頓號或逗號分隔）"
    }
    if (phrases.size > AssistantSettings.MAX_WAKE_PHRASE_COUNT) {
        return "最多可設定 ${AssistantSettings.MAX_WAKE_PHRASE_COUNT} 組喚醒詞"
    }
    for (phrase in phrases) {
        val count = phrase.codePointCount(0, phrase.length)
        if (count !in 2..AssistantSettings.MAX_WAKE_PHRASE_LENGTH) {
            return "每個喚醒詞請輸入 2–${AssistantSettings.MAX_WAKE_PHRASE_LENGTH} 個中文字"
        }
        if (phrase.codePoints().anyMatch { Character.UnicodeScript.of(it) != Character.UnicodeScript.HAN }) {
            return "目前只支援中文喚醒詞（可用頓號或逗號分隔多個）"
        }
    }
    return null
}

internal fun wakeAcknowledgementError(value: String): String? {
    val response = value.trim()
    val count = response.codePointCount(0, response.length)
    return when {
        count == 0 -> "請輸入喚醒後要回覆的話"
        count > AssistantSettings.MAX_WAKE_ACKNOWLEDGEMENT_LENGTH ->
            "請勿超過 ${AssistantSettings.MAX_WAKE_ACKNOWLEDGEMENT_LENGTH} 個字"
        else -> null
    }
}

internal fun stateTitle(phase: VoiceState, running: Boolean): String = when {
    !running -> "準備好開始"
    phase == VoiceState.STARTING -> "正在準備"
    phase == VoiceState.IDLE_KWS -> "等待喚醒"
    phase == VoiceState.WAKE_ACK -> "已喚醒"
    phase == VoiceState.LISTENING -> "正在聆聽"
    phase == VoiceState.TRANSCRIBING -> "正在辨識"
    phase == VoiceState.EXECUTING_ACTION -> "正在執行操作"
    phase in setOf(VoiceState.ROUTING, VoiceState.THINKING) -> "正在思考"
    phase == VoiceState.SPEAKING -> "正在回答"
    phase == VoiceState.FOLLOW_UP -> "等待追問"
    phase == VoiceState.PAUSED -> "已暫停"
    phase == VoiceState.RECOVERING -> "正在恢復"
    phase == VoiceState.ERROR -> "需要處理"
    else -> "語音助理"
}

internal fun stateHint(phase: VoiceState, running: Boolean, wakePhrase: String): String = when {
    !running -> "啟動後，畫面會即時顯示你說的話與回答。"
    phase == VoiceState.IDLE_KWS -> "說「$wakePhrase」開始對話"
    phase == VoiceState.LISTENING -> "請直接說出你的問題"
    phase == VoiceState.THINKING || phase == VoiceState.ROUTING -> "回答會即時顯示在下方，也可隨時取消"
    phase == VoiceState.EXECUTING_ACTION -> "正在等待 App 回應"
    phase == VoiceState.SPEAKING -> "不需要時可點下方「閉嘴」或直接說喚醒詞打斷"
    phase == VoiceState.FOLLOW_UP -> "現在可直接追問，不必再說喚醒詞"
    phase == VoiceState.PAUSED -> "麥克風目前沒有聆聽"
    phase == VoiceState.ERROR -> "請到「設定」中的診斷頁查看最後錯誤"
    else -> "請稍候"
}

internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1_000
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
}

internal fun formatMillisecondsAsSeconds(milliseconds: Long): String =
    if (milliseconds % 1_000L == 0L) {
        (milliseconds / 1_000L).toString()
    } else {
        String.format(Locale.ROOT, "%.3f", milliseconds / 1_000.0).trimEnd('0').trimEnd('.')
    }
