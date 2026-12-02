package com.va.voiceassistant.ui.diagnostics

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.reminder.ReminderFrequency
import com.va.voiceassistant.reminder.ReminderRecurrence
import com.va.voiceassistant.reminder.ScheduledReminder
import com.va.voiceassistant.reminder.label
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun RemindersPage(
    modifier: Modifier,
    reminders: List<ScheduledReminder>,
    exactAlarmPermissionGranted: Boolean,
    soundName: String,
    alarmRinging: Boolean,
    onStopAlarm: () -> Unit,
    onSave: (String?, String, Long, ReminderRecurrence?) -> Unit,
    onDelete: (String) -> Unit,
    onChooseSound: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
) {
    var addingReminder by rememberSaveable { mutableStateOf(false) }
    var editingReminder by remember { mutableStateOf<ScheduledReminder?>(null) }
    var deleteCandidate by remember { mutableStateOf<ScheduledReminder?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text("提醒", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "語音與手動新增的提醒都會集中顯示在這裡。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (alarmRinging) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                        Text("提醒鈴聲響鈴中", fontWeight = FontWeight.SemiBold)
                        Text(
                            "按下方按鈕立即停止鈴聲與語音播報；不理會的話最多響 10 分鐘。",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Button(
                            onClick = onStopAlarm,
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                        ) { Text("停止鈴聲") }
                    }
                }
            }
        }

        if (!exactAlarmPermissionGranted) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                        Text("尚未允許精準鬧鐘", fontWeight = FontWeight.SemiBold)
                        Text(
                            "提醒可能無法在鎖屏或省電時準時響起。",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        OutlinedButton(
                            onClick = onOpenExactAlarmSettings,
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                        ) { Text("前往授權") }
                    }
                }
            }
        }

        item {
            SectionCard("鬧鐘鈴聲") {
                Text(soundName, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "所有提醒會播放這個鬧鐘鈴聲，並搭配語音播報提醒內容。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                OutlinedButton(
                    onClick = onChooseSound,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp),
                ) { Text("選擇鬧鐘鈴聲") }
            }
        }

        item {
            Button(
                onClick = { addingReminder = true },
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) { Text("新增提醒") }
        }

        item {
            Text(
                "待執行提醒（${reminders.size}）",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (reminders.isEmpty()) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("目前沒有待執行提醒", fontWeight = FontWeight.Medium)
                        Text(
                            "你可以按上方新增，或對小助手說「50 分鐘後提醒我吃藥」。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        } else {
            items(reminders, key = { it.id }) { reminder ->
                Card {
                    Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(reminder.message, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            formatReminderTime(reminder.triggerAtEpochMillis),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        reminder.recurrence?.let { recurrence ->
                            Text(
                                recurrence.label(),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { editingReminder = reminder },
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) { Text("修改") }
                            TextButton(
                                onClick = { deleteCandidate = reminder },
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) { Text("刪除", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    if (addingReminder || editingReminder != null) {
        ReminderEditorDialog(
            reminder = editingReminder,
            onDismiss = {
                addingReminder = false
                editingReminder = null
            },
            onSave = { id, reminderText, triggerAt, recurrence ->
                onSave(id, reminderText, triggerAt, recurrence)
                addingReminder = false
                editingReminder = null
            },
        )
    }

    deleteCandidate?.let { reminder ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("刪除提醒？") },
            text = { Text("「${reminder.message}」將不會再響起。") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(reminder.id)
                    deleteCandidate = null
                }) { Text("刪除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ReminderEditorDialog(
    reminder: ScheduledReminder?,
    onDismiss: () -> Unit,
    onSave: (String?, String, Long, ReminderRecurrence?) -> Unit,
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val initialTime = remember(reminder?.id) {
        reminder?.let { Instant.ofEpochMilli(it.triggerAtEpochMillis).atZone(zone) }
            ?: ZonedDateTime.now(zone).plusHours(1).withSecond(0).withNano(0)
    }
    var reminderText by remember(reminder?.id) { mutableStateOf(reminder?.message.orEmpty()) }
    var triggerTime by remember(reminder?.id) { mutableStateOf(initialTime) }
    var repeatOption by remember(reminder?.id) {
        mutableStateOf(
            when (reminder?.recurrence?.frequency) {
                ReminderFrequency.DAILY -> ReminderRepeatOption.DAILY
                ReminderFrequency.WEEKLY -> ReminderRepeatOption.WEEKLY
                null -> ReminderRepeatOption.ONCE
            },
        )
    }
    var selectedWeekdays by remember(reminder?.id) {
        mutableStateOf(reminder?.recurrence?.daysOfWeek.orEmpty().toSet())
    }
    val validTime = repeatOption != ReminderRepeatOption.ONCE ||
        triggerTime.toInstant().toEpochMilli() > System.currentTimeMillis()
    val validWeekdays = repeatOption != ReminderRepeatOption.WEEKLY || selectedWeekdays.isNotEmpty()
    val canSave = reminderText.isNotBlank() && validTime && validWeekdays

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (reminder == null) "新增提醒" else "修改提醒") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = reminderText,
                    onValueChange = { reminderText = it },
                    label = { Text("提醒內容") },
                    placeholder = { Text("例如：倒垃圾") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "重複",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReminderRepeatOption.entries.forEach { option ->
                        FilterChip(
                            selected = repeatOption == option,
                            onClick = { repeatOption = option },
                            label = { Text(option.label) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        )
                    }
                }
                if (repeatOption == ReminderRepeatOption.WEEKLY) {
                    Text(
                        "星期",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    WeekdayPicker(
                        selectedDays = selectedWeekdays,
                        onToggle = { day ->
                            selectedWeekdays = if (day in selectedWeekdays) {
                                selectedWeekdays - day
                            } else {
                                selectedWeekdays + day
                            }
                        },
                    )
                    if (!validWeekdays) {
                        Text(
                            "每週提醒至少要選擇一天。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (repeatOption == ReminderRepeatOption.ONCE) {
                        OutlinedButton(
                            onClick = {
                                DatePickerDialog(
                                    context,
                                    { _, year, month, day ->
                                        triggerTime = triggerTime.with(LocalDate.of(year, month + 1, day))
                                    },
                                    triggerTime.year,
                                    triggerTime.monthValue - 1,
                                    triggerTime.dayOfMonth,
                                ).show()
                            },
                            modifier = Modifier.weight(1f).height(52.dp),
                        ) { Text(triggerTime.format(DateTimeFormatter.ofPattern("MM/dd"))) }
                    }
                    OutlinedButton(
                        onClick = {
                            TimePickerDialog(
                                context,
                                { _, hour, minute ->
                                    triggerTime = triggerTime.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
                                },
                                triggerTime.hour,
                                triggerTime.minute,
                                DateFormat.is24HourFormat(context),
                            ).show()
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text(triggerTime.format(DateTimeFormatter.ofPattern("HH:mm"))) }
                }
                if (!validTime) {
                    Text(
                        "提醒時間必須晚於現在。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val recurrence = when (repeatOption) {
                        ReminderRepeatOption.ONCE -> null
                        ReminderRepeatOption.DAILY -> ReminderRecurrence(
                            frequency = ReminderFrequency.DAILY,
                            hour = triggerTime.hour,
                            minute = triggerTime.minute,
                        )
                        ReminderRepeatOption.WEEKLY -> ReminderRecurrence(
                            frequency = ReminderFrequency.WEEKLY,
                            daysOfWeek = selectedWeekdays.sorted(),
                            hour = triggerTime.hour,
                            minute = triggerTime.minute,
                        )
                    }
                    onSave(
                        reminder?.id,
                        reminderText.trim(),
                        triggerTime.toInstant().toEpochMilli(),
                        recurrence,
                    )
                },
                enabled = canSave,
            ) { Text("儲存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private enum class ReminderRepeatOption(val label: String) {
    ONCE("單次"),
    DAILY("每天"),
    WEEKLY("每週"),
}

@Composable
private fun WeekdayPicker(
    selectedDays: Set<Int>,
    onToggle: (Int) -> Unit,
) {
    listOf((1..4).toList(), (5..7).toList()).forEach { rowDays ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rowDays.forEach { day ->
                FilterChip(
                    selected = day in selectedDays,
                    onClick = { onToggle(day) },
                    label = {
                        Text(
                            when (day) {
                                1 -> "一"
                                2 -> "二"
                                3 -> "三"
                                4 -> "四"
                                5 -> "五"
                                6 -> "六"
                                else -> "日"
                            },
                        )
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                )
            }
            repeat(4 - rowDays.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

private fun formatReminderTime(epochMillis: Long): String = Instant.ofEpochMilli(epochMillis)
    .atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy/MM/dd（E）HH:mm", Locale.TAIWAN))
