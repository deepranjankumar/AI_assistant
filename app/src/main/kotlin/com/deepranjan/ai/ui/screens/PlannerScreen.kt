package com.deepranjan.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.deepranjan.ai.core.automation.ReminderPlanner
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.ui.DateField
import com.deepranjan.ai.ui.TimeField
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.core.planning.BlockKind
import com.deepranjan.ai.core.planning.RankedTask
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.Dot
import com.deepranjan.ai.ui.LongDayFmt
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.TimeFmt
import com.deepranjan.ai.ui.priorityColor
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Good
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun PlannerScreen(vm: AppViewModel) {
    val date by vm.planDate.collectAsState()
    val plan by vm.plan.collectAsState()
    val speaking by vm.speaking.collectAsState()
    val today = LocalDate.now()

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.planDate.value = date.minusDays(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous day") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(when (date) { today -> "Today"; today.plusDays(1) -> "Tomorrow"; today.minusDays(1) -> "Yesterday"; else -> date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() } },
                    style = MaterialTheme.typography.headlineSmall)
                Muted(date.format(LongDayFmt))
            }
            IconButton(onClick = { vm.planDate.value = date.plusDays(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next day") }
        }
        val b = plan ?: return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { if (speaking) vm.stopSpeaking() else vm.speakPlan(b) }) { Text(if (speaking) "Stop" else "Hear in Hindi") }
            OutlinedButton(onClick = { vm.saveBriefing(date) }) { Text("Save to Reports") }
            if (date != today) TextButton(onClick = { vm.planDate.value = today }) { Text("Today") }
        }

        if (b.plan.conflicts.isNotEmpty()) SectionCard("Conflicts to resolve") {
            b.plan.conflicts.forEach { Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) { Dot(Accent); Spacer(Modifier.width(8.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) } }
        }

        SectionCard("Priorities") {
            if (b.top.isEmpty()) Muted("No open tasks need attention on this day.")
            b.top.forEachIndexed { i, r -> TaskDetail(i + 1, r) }
        }

        SectionCard("Schedule") {
            if (b.plan.blocks.isEmpty()) Muted("Nothing is scheduled. Free working time: ${b.plan.freeMinutes / 60} h ${b.plan.freeMinutes % 60} min.")
            b.plan.blocks.forEach { blk ->
                val color = when (blk.kind) { BlockKind.MEETING -> Accent; BlockKind.ROUTINE -> Good; BlockKind.TASK -> MaterialTheme.colorScheme.primary }
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(60.dp)) { Text(blk.start.format(TimeFmt), style = MaterialTheme.typography.titleSmall); Muted(blk.end.format(TimeFmt)) }
                    Dot(color, 10); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(blk.title + if (blk.part.isNotEmpty()) "  (part ${blk.part})" else "")
                        Muted(when (blk.kind) { BlockKind.MEETING -> "Meeting"; BlockKind.ROUTINE -> "Routine"; BlockKind.TASK -> "Task" } + " · ${blk.minutes} min")
                    }
                }
            }
            if (b.plan.blocks.isNotEmpty()) { Spacer(Modifier.height(6.dp)); Muted("Planned work ${b.plan.taskMinutes} min of ${b.plan.capacityMinutes} min available (load ${b.plan.loadPercent}%).") }
        }

        if (b.plan.unplaced.isNotEmpty() || b.plan.blocked.isNotEmpty()) SectionCard("Did not fit or cannot start") {
            b.plan.unplaced.forEach { Text(it.ranked.task.title); Muted(it.why); Spacer(Modifier.height(6.dp)) }
            b.plan.blocked.forEach { Text(it.ranked.task.title); Muted(it.why); Spacer(Modifier.height(6.dp)) }
        }

        if (b.others.isNotEmpty()) SectionCard("Also on the list") {
            b.others.take(12).forEach { r ->
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(priorityColor(r.priority)); Spacer(Modifier.width(10.dp))
                    Column { Text(r.task.title); Muted(r.reason) }
                }
            }
        }

        if (b.focus.isNotEmpty()) SectionCard("Focus") { b.focus.forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp)) } }
        RemindersAndRoutines(vm)
        Spacer(Modifier.height(8.dp))
    }
}

/** Reminders (one-off or repeating) and the fixed daily routines the plan is built around. */
@Composable
private fun RemindersAndRoutines(vm: AppViewModel) {
    val reminders by vm.reminders.collectAsState()
    val routines by vm.routines.collectAsState()
    var addReminder by remember { mutableStateOf(false) }
    var addRoutine by remember { mutableStateOf(false) }
    val now = LocalDateTime.now()

    SectionCard("Reminders", action = { TextButton(onClick = { addReminder = true }) { Text("Add") } }) {
        val upcoming = reminders.mapNotNull { r -> ReminderPlanner.nextFire(r, now)?.let { r to it } }.sortedBy { it.second }
        if (upcoming.isEmpty()) Muted("No reminders set. Say \"Remind me to call the bank at 4 pm\" to the assistant, or press Add.")
        upcoming.forEach { (r, at) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.title)
                    Muted(at.toLocalDate().format(com.deepranjan.ai.ui.DayFmt) + " at " + at.format(TimeFmt) + if (r.repeat != Repeat.NONE) " · ${r.repeat.label}" else "")
                }
                TextButton(onClick = { vm.deleteReminder(r) }) { Text("Remove") }
            }
        }
    }
    SectionCard("Daily routines", action = { TextButton(onClick = { addRoutine = true }) { Text("Add") } }) {
        if (routines.isEmpty()) Muted("Fixed blocks that repeat, such as a morning walk or a stock check. Tasks are planned around them.")
        routines.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.title)
                    Muted(r.time.format(TimeFmt) + " · ${r.durationMinutes} min · " + if (r.days.size == 7) "every day" else r.days.sorted().joinToString(" ") { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } })
                }
                TextButton(onClick = { vm.deleteRoutine(r) }) { Text("Remove") }
            }
        }
    }

    if (addReminder) {
        var title by remember { mutableStateOf("") }
        var date by remember { mutableStateOf<LocalDate?>(LocalDate.now()) }
        var time by remember { mutableStateOf<LocalTime?>(null) }
        var repeat by remember { mutableStateOf(Repeat.NONE) }
        AlertDialog(onDismissRequest = { addReminder = false }, title = { Text("New reminder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text("Remind me to") }, modifier = Modifier.fillMaxWidth())
                    DateField("Date", date, { date = it }, allowClear = false)
                    TimeField("Time", time, { time = it }, allowClear = false)
                    Picker("Repeat", repeat.label, Repeat.entries.toList(), { it.label }) { repeat = it }
                }
            },
            confirmButton = { TextButton(enabled = title.isNotBlank() && date != null && time != null && (repeat != Repeat.NONE || date!!.atTime(time!!).isAfter(LocalDateTime.now())), onClick = {
                vm.saveReminder(Reminder(title = title.trim(), at = date!!.atTime(time!!), repeat = repeat)); addReminder = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { addReminder = false }) { Text("Cancel") } })
    }
    if (addRoutine) {
        var title by remember { mutableStateOf("") }
        var time by remember { mutableStateOf<LocalTime?>(LocalTime.of(7, 0)) }
        var minutes by remember { mutableStateOf("30") }
        var days by remember { mutableStateOf(DayOfWeek.entries.toSet()) }
        AlertDialog(onDismissRequest = { addRoutine = false }, title = { Text("New routine") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text("Routine") }, modifier = Modifier.fillMaxWidth())
                    TimeField("Starts", time, { time = it }, allowClear = false)
                    OutlinedTextField(minutes, { v -> minutes = v.filter { it.isDigit() }.take(3) }, label = { Text("Minutes") }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        DayOfWeek.entries.forEach { d -> FilterChip(d in days, { days = if (d in days) days - d else days + d }, { Text(d.name.take(2)) }) }
                    }
                }
            },
            confirmButton = { TextButton(enabled = title.isNotBlank() && time != null && days.isNotEmpty(), onClick = {
                vm.saveRoutine(Routine(title = title.trim(), time = time!!, durationMinutes = minutes.toIntOrNull()?.coerceIn(5, 600) ?: 30, days = days)); addRoutine = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { addRoutine = false }) { Text("Cancel") } })
    }
}

private val dueFmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private val dueTimeFmt = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH)

/** Every field the plan must show for a task: name, priority, deadline, duration, dependencies, reason, status. */
@Composable
private fun TaskDetail(n: Int, r: RankedTask) {
    val t = r.task
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$n", style = MaterialTheme.typography.headlineSmall, color = priorityColor(r.priority), modifier = Modifier.width(32.dp))
            Text(t.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Pill(r.priority.label, priorityColor(r.priority))
        }
        Column(Modifier.padding(start = 32.dp, top = 4.dp)) {
            Field("Deadline", t.due?.let { if (t.dueHasTime) it.format(dueTimeFmt) else it.format(dueFmt) } ?: "None set")
            Field("Estimated duration", t.estimatedMinutes?.let { "$it min" } ?: "Not estimated")
            Field("Dependencies", if (r.blockedBy.isEmpty()) "None" else r.blockedBy.joinToString(", ") { it.title })
            Field("Reason", r.reason)
            Field("Status", "${t.status.label} · ${r.quadrant.label}")
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row(Modifier.padding(vertical = 1.dp)) {
        Muted(label, Modifier.width(128.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}
