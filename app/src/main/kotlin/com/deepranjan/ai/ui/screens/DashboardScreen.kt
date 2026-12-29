package com.deepranjan.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.planning.RankedTask
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.Dot
import com.deepranjan.ai.ui.LongDayFmt
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.TimeFmt
import com.deepranjan.ai.ui.go
import com.deepranjan.ai.ui.priorityColor
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Good
import java.time.LocalDate
import java.time.LocalTime

@Composable
fun DashboardScreen(vm: AppViewModel, nav: NavHostController) {
    val b by vm.today.collectAsState()
    val tasks by vm.tasks.collectAsState()
    val settings by vm.settings.collectAsState()
    val speaking by vm.speaking.collectAsState()
    val reports by vm.reports.collectAsState()
    val today = LocalDate.now()
    val name = settings.planner.userName

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text(today.format(LongDayFmt).uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            val hour = LocalTime.now().hour
            Text(when (hour) { in 4..11 -> "Good morning, $name."; in 12..16 -> "Good afternoon, $name."; else -> "Good evening, $name." },
                style = MaterialTheme.typography.displaySmall)
        }

        val brief = b
        if (brief == null) { CircularProgressIndicator(Modifier.size(24.dp)); return@Column }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { if (speaking) vm.stopSpeaking() else vm.speakPlan(brief) }) {
                Icon(if (speaking) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.VolumeUp, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp)); Text(if (speaking) "Stop" else "Hear today's plan")
            }
            FilledTonalButton(onClick = { nav.navigate("review") }) { Text("Evening review") }
        }

        // Progress: what was due or planned for today, and how much of it is done.
        val doneToday = tasks.count { it.status == TaskStatus.DONE && it.completedAt?.toLocalDate() == today }
        val openToday = brief.top.size + brief.others.count { r -> r.task.due?.toLocalDate()?.let { !it.isAfter(today) } == true || r.task.plannedFor?.let { !it.isAfter(today) } == true }
        val total = doneToday + openToday
        SectionCard("Progress") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (total == 0) "0" else "${doneToday * 100 / total}%", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Light)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.LinearProgressIndicator(progress = { if (total == 0) 0f else doneToday.toFloat() / total }, modifier = Modifier.fillMaxWidth(),
                        color = Good, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                    Spacer(Modifier.height(6.dp))
                    Muted(if (total == 0) "Nothing is planned for today yet." else "$doneToday of $total done today · ${brief.overdue.size} overdue · day load ${brief.plan.loadPercent}%")
                }
            }
        }

        SectionCard("Today's priorities", action = { TextButton(onClick = { nav.go("planner") }) { Text("Full plan") } }) {
            if (brief.top.isEmpty()) Muted("No open tasks need attention today. Tell the assistant your objectives and it will plan them.")
            brief.top.forEachIndexed { i, r -> PriorityRow(i + 1, r) { vm.toggleTask(r.task) } }
        }

        SectionCard("Upcoming meetings", action = { TextButton(onClick = { nav.go("meetings") }) { Text("All") } }) {
            if (brief.meetings.isEmpty()) Muted("No meetings today.")
            brief.meetings.forEach { m ->
                Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(m.start.format(TimeFmt), style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(64.dp))
                    Column { Text(m.title); if (m.attendees.isNotBlank()) Muted("with ${m.attendees}") }
                }
            }
        }

        SectionCard("Pending tasks", action = { TextButton(onClick = { nav.go("tasks") }) { Text("All") } }) {
            val open = tasks.count { it.isOpen }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("$open open"); Pill("${brief.overdue.size} overdue", if (brief.overdue.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else Accent)
                Pill("${brief.commitments.size} commitments")
            }
            brief.commitments.take(3).forEach { c ->
                Spacer(Modifier.height(8.dp))
                Text(c.task.title)
                Muted("Promised" + (if (c.task.committedTo.isNotBlank()) " to ${c.task.committedTo}" else "") + (c.task.due?.let { " · due ${it.toLocalDate()}" } ?: ""))
            }
        }

        if (brief.reminders.isNotEmpty() || brief.plan.conflicts.isNotEmpty()) SectionCard("Important reminders") {
            brief.plan.conflicts.forEach { Row(verticalAlignment = Alignment.Top) { Dot(Accent); Spacer(Modifier.width(8.dp)); Text("Schedule clash: $it", style = MaterialTheme.typography.bodyMedium) } }
            brief.reminders.forEach { r -> Row(Modifier.padding(vertical = 4.dp)) { Text(r.at.format(TimeFmt), Modifier.width(64.dp), style = MaterialTheme.typography.titleMedium); Text(r.title) } }
        }

        SectionCard("AI recommendations") {
            // Rule-based observations come from the saved data. Model-written advice, when present, is labelled as such.
            brief.focus.forEach { Row(Modifier.padding(vertical = 3.dp)) { Text("•  "); Text(it, style = MaterialTheme.typography.bodyMedium) } }
            val saved = reports.firstOrNull { it.type == com.deepranjan.ai.data.ReportType.BRIEFING && it.date == today }
            val ai = saved?.body?.substringAfter(com.deepranjan.ai.ai.PlannerService.AI_HEADING, "")?.trim().orEmpty()
            if (ai.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Muted("Written by the on-device model from today's plan:")
                ai.lines().filter { it.isNotBlank() }.forEach { Text(it.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp)) }
            } else {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { vm.addRecommendations(today) }) { Text("Ask the model for advice on today") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PriorityRow(n: Int, r: RankedTask, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Text("$n", style = MaterialTheme.typography.headlineSmall, color = priorityColor(r.priority), modifier = Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            Text(r.task.title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(r.priority.label, priorityColor(r.priority))
                r.task.estimatedMinutes?.let { Pill("$it min") }
                Pill(r.task.status.label)
            }
            Spacer(Modifier.height(4.dp))
            Muted(r.reason)
        }
        TextButton(onClick = onDone) { Text("Done") }
    }
}
