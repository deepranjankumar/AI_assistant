package com.deepranjan.ai.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.deepranjan.ai.core.meeting.MeetingReport
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ClickRow
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.DateField
import com.deepranjan.ai.ui.DayFmt
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.ReportBlock
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.TimeField
import com.deepranjan.ai.ui.TimeFmt
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Good
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@Composable
fun MeetingsScreen(vm: AppViewModel, nav: NavHostController) {
    val meetings by vm.meetings.collectAsState()
    val rec by vm.recording.collectAsState()
    var consentFor by remember { mutableStateOf<Meeting?>(null) }      // id 0 = a new, unscheduled meeting
    var scheduling by remember { mutableStateOf(false) }
    val now = LocalDateTime.now()
    val upcoming = meetings.filter { it.status == MeetingStatus.SCHEDULED && it.end.isAfter(now) }.sortedBy { it.start }
    val past = meetings.filter { it !in upcoming }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionCard("Meeting mode") {
            if (rec.recording) {
                Text("Recording in progress  %d:%02d".format(rec.seconds / 60, rec.seconds % 60), style = MaterialTheme.typography.titleMedium, color = Accent)
                LinearProgressIndicator(progress = { rec.level }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), color = Accent)
                Muted("Audio is encrypted as it is recorded and stays on this phone.")
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.stopRecording() }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White)) { Text("Stop and prepare report") }
            } else {
                Muted("Record a meeting to get a transcript and an English report with decisions, action items, owners and deadlines. Recording starts only when you press the button.")
                rec.error?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Accent, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { consentFor = Meeting(title = "", start = now, createdAt = now) }) { Text("Record a meeting") }
                    OutlinedButton(onClick = { scheduling = true }) { Text("Schedule") }
                }
            }
        }
        SectionCard("Upcoming") {
            if (upcoming.isEmpty()) Muted("No meetings scheduled. Say \"Kal shaam 6 baje Sharma ji ke saath meeting rakh do\" to the assistant, or use Schedule.")
            upcoming.forEach { m -> MeetingRow(m) { nav.navigate("meeting/${m.id}") } }
        }
        SectionCard("Recorded and past") {
            if (past.isEmpty()) Muted("Nothing recorded yet.")
            past.forEach { m -> MeetingRow(m) { nav.navigate("meeting/${m.id}") } }
        }
    }
    consentFor?.let { m -> ConsentDialog(m, onDismiss = { consentFor = null }) { title, attendees ->
        if (m.id == 0L) vm.startRecording(title, attendees, null) else vm.recordExisting(m)
        consentFor = null
    } }
    if (scheduling) ScheduleDialog(onDismiss = { scheduling = false }) { vm.saveMeeting(it); scheduling = false }
}

@Composable
private fun MeetingRow(m: Meeting, onClick: () -> Unit) {
    ClickRow(onClick) {
        Column(Modifier.width(76.dp)) { Text(m.start.toLocalDate().format(DayFmt), style = MaterialTheme.typography.labelMedium); Muted(m.start.format(TimeFmt)) }
        Column(Modifier.weight(1f)) {
            Text(m.title)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(m.status.label, when (m.status) { MeetingStatus.COMPLETED -> Good; MeetingStatus.FAILED -> Accent; MeetingStatus.RECORDING -> Accent; else -> MaterialTheme.colorScheme.onSurfaceVariant })
                if (m.attendees.isNotBlank()) Pill(m.attendees.take(24))
            }
        }
    }
}

/** Recording never starts without this step: the user states that the people present know and agree. */
@Composable
private fun ConsentDialog(m: Meeting, onDismiss: () -> Unit, onStart: (String, String) -> Unit) {
    var title by remember { mutableStateOf(m.title) }
    var attendees by remember { mutableStateOf(m.attendees) }
    var informed by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) onStart(title, attendees) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Before you record") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Tell everyone present that the meeting is being recorded and make sure they agree. Recording people without their knowledge may be illegal and is never what this app is for.")
                if (m.id == 0L) {
                    OutlinedTextField(title, { title = it }, label = { Text("Meeting title") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(attendees, { attendees = it }, label = { Text("Who is attending (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(informed, { informed = it })
                    Text("Everyone present knows and agrees", style = MaterialTheme.typography.bodyMedium)
                }
                Muted("A red bar and a notification stay visible for as long as recording is on.")
            }
        },
        confirmButton = { TextButton(enabled = informed, onClick = { mic.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Start recording") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun ScheduleDialog(onDismiss: () -> Unit, onSave: (Meeting) -> Unit) {
    var title by remember { mutableStateOf("") }
    var attendees by remember { mutableStateOf("") }
    var date by remember { mutableStateOf<LocalDate?>(LocalDate.now()) }
    var time by remember { mutableStateOf<LocalTime?>(LocalTime.of(10, 0)) }
    var minutes by remember { mutableStateOf("30") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Schedule a meeting") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(attendees, { attendees = it }, label = { Text("With") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                DateField("Date", date, { date = it }, allowClear = false)
                TimeField("Time", time, { time = it }, allowClear = false)
                OutlinedTextField(minutes, { v -> minutes = v.filter { it.isDigit() }.take(3) }, label = { Text("Minutes") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank() && date != null && time != null, onClick = {
            onSave(Meeting(title = title.trim(), start = date!!.atTime(time!!), durationMinutes = minutes.toIntOrNull()?.coerceIn(5, 600) ?: 30, attendees = attendees.trim(), createdAt = LocalDateTime.now()))
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun MeetingDetailScreen(vm: AppViewModel, id: Long) {
    val entity by remember(id) { vm.meetingEntity(id) }.collectAsState(initial = null)
    val meetings by vm.meetings.collectAsState()
    val m = meetings.firstOrNull { it.id == id }
    var confirmDelete by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    if (m == null) { EmptyState("Meeting not found", "It may have been deleted."); return }
    val report = remember(m.reportJson) { MeetingReport.fromJson(m.reportJson) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text(m.title, style = MaterialTheme.typography.headlineSmall)
            Muted("${m.start.toLocalDate().format(DayFmt)} at ${m.start.format(TimeFmt)} · ${m.durationMinutes} min" + if (m.attendees.isNotBlank()) " · with ${m.attendees}" else "")
            Spacer(Modifier.height(6.dp))
            Pill(m.status.label, when (m.status) { MeetingStatus.COMPLETED -> Good; MeetingStatus.FAILED -> Accent; else -> MaterialTheme.colorScheme.onSurfaceVariant })
        }
        val note = entity?.progressNote.orEmpty()
        if (note.isNotBlank()) SectionCard("Status") {
            Text(note, style = MaterialTheme.typography.bodyMedium)
            if (m.status == MeetingStatus.PROCESSING) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (m.status == MeetingStatus.SCHEDULED) FilledTonalButton(onClick = { consent = true }) { Text("Record this meeting") }
            if (m.status == MeetingStatus.RECORDED || (m.status == MeetingStatus.FAILED && (m.audioPath != null || m.transcript.isNotBlank())))
                FilledTonalButton(onClick = { vm.processMeeting(m.id) }) { Text(if (m.transcript.isBlank()) "Transcribe and report" else "Write the report") }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }

        if (report != null) {
            SectionCard("Report") { ReportBlock(report.english(m.title, m.start, m.durationMinutes, m.attendees)) }
            if (report.actionItems.isNotEmpty()) SectionCard("Action items: add the ones you accept") {
                Muted("Nothing from a meeting becomes a task until you add it.")
                report.actionItems.forEach { a ->
                    Spacer(Modifier.height(8.dp))
                    Text(a.task)
                    Muted("Owner: ${a.owner} · Deadline: ${a.deadline}")
                    Row { TextButton(onClick = { vm.acceptActionItem(m, a, mine = true) }) { Text("Add as my task") }
                        TextButton(onClick = { vm.acceptActionItem(m, a, mine = false) }) { Text("Track only") } }
                }
            }
            if (report.decisions.isNotEmpty()) SectionCard("Decisions: save the ones that are right") {
                report.decisions.forEach { d -> Text(d, Modifier.padding(top = 6.dp)); TextButton(onClick = { vm.acceptDecision(m, d) }) { Text("Save decision") } }
            }
        }
        if (m.transcript.isNotBlank()) SectionCard("Transcript") {
            Muted("Automatic transcript, kept in the language spoken. It can contain mistakes.")
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.text.selection.SelectionContainer { Text(m.transcript, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    if (confirmDelete) ConfirmDialog("Delete this meeting?", "The recording, transcript and report will be removed permanently.", "Delete", { confirmDelete = false }) { vm.deleteMeeting(m) }
    if (consent) ConsentDialog(m, onDismiss = { consent = false }) { _, _ -> vm.recordExisting(m); consent = false }
}
