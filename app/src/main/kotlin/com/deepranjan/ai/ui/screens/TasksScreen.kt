package com.deepranjan.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.planning.PriorityEngine
import com.deepranjan.ai.core.planning.RankedTask
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.DateField
import com.deepranjan.ai.ui.DayFmt
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.TimeField
import com.deepranjan.ai.ui.priorityColor
import com.deepranjan.ai.ui.theme.Accent
import java.time.LocalDate
import java.time.LocalDateTime

private enum class TaskFilter(val label: String) { OPEN("Open"), TODAY("Today"), OVERDUE("Overdue"), COMMITMENTS("Commitments"), DONE("Done") }

@Composable
fun TasksScreen(vm: AppViewModel) {
    val tasks by vm.tasks.collectAsState()
    val goals by vm.goals.collectAsState()
    val projects by vm.projects.collectAsState()
    var filter by remember { mutableStateOf(TaskFilter.OPEN) }
    var editing by remember { mutableStateOf<Task?>(null) }
    val now = LocalDateTime.now()
    val today = now.toLocalDate()
    val ranked = remember(tasks, goals) { PriorityEngine().rank(tasks, goals, now) }

    val shown: List<Pair<Task, RankedTask?>> = when (filter) {
        TaskFilter.OPEN -> ranked.map { it.task to it }
        TaskFilter.TODAY -> ranked.filter { r -> r.task.due?.toLocalDate()?.let { !it.isAfter(today) } == true || r.task.plannedFor?.let { !it.isAfter(today) } == true }.map { it.task to it }
        TaskFilter.OVERDUE -> ranked.filter { it.overdueDays > 0 }.map { it.task to it }
        TaskFilter.COMMITMENTS -> ranked.filter { it.task.isCommitment }.map { it.task to it }
        TaskFilter.DONE -> tasks.filter { it.status == TaskStatus.DONE }.sortedByDescending { it.completedAt }.map { it to null }
    }

    Box(Modifier.fillMaxSize()) {
        Column {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TaskFilter.entries.forEach { f -> FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) }) }
            }
            if (shown.isEmpty()) EmptyState("Nothing here", "Add a task with the button below, or tell the assistant: \"Friday ko supplier ka payment karna hai\".")
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                items(shown, key = { it.first.id }) { (t, r) ->
                    Row(Modifier.fillMaxWidth().clickable { editing = t }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = t.status == TaskStatus.DONE, onCheckedChange = { vm.toggleTask(t) })
                        Column(Modifier.weight(1f)) {
                            Text(t.title, style = MaterialTheme.typography.bodyLarge, textDecoration = if (t.status == TaskStatus.DONE) TextDecoration.LineThrough else null)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (r != null) Pill(r.priority.label, priorityColor(r.priority))
                                t.due?.let { Pill(it.toLocalDate().format(DayFmt), if ((r?.overdueDays ?: 0) > 0) Accent else MaterialTheme.colorScheme.onSurfaceVariant) }
                                if (t.isCommitment) Pill("Commitment")
                                projects.firstOrNull { it.id == t.projectId }?.let { Pill(it.name) }
                            }
                            if (r != null) Muted(r.reason) else t.completedAt?.let { Muted("Completed ${it.toLocalDate().format(DayFmt)}") }
                        }
                    }
                }
                item { Spacer(Modifier.height(88.dp)) }
            }
        }
        ExtendedFloatingActionButton(onClick = { editing = Task(title = "", createdAt = now) }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Outlined.Add, "Add a task") }, text = { Text("Task") })
    }
    editing?.let { t ->
        TaskEditor(t, tasks.filter { it.isOpen && it.id != t.id }, projects, goals, onDismiss = { editing = null },
            onSave = { vm.saveTask(it); editing = null }, onDelete = { vm.deleteTask(t); editing = null })
    }
}

@Composable
fun TaskEditor(task: Task, others: List<Task>, projects: List<Project>, goals: List<Goal>, onDismiss: () -> Unit, onSave: (Task) -> Unit, onDelete: () -> Unit) {
    var title by remember { mutableStateOf(task.title) }
    var notes by remember { mutableStateOf(task.notes) }
    var dueDate by remember { mutableStateOf(task.due?.toLocalDate()) }
    var dueTime by remember { mutableStateOf(if (task.dueHasTime) task.due?.toLocalTime() else null) }
    var planned by remember { mutableStateOf(task.plannedFor) }
    var minutes by remember { mutableStateOf(task.estimatedMinutes?.toString() ?: "") }
    var importance by remember { mutableStateOf(task.importance.toFloat()) }
    var priority by remember { mutableStateOf(task.userPriority) }
    var commitment by remember { mutableStateOf(task.isCommitment) }
    var committedTo by remember { mutableStateOf(task.committedTo) }
    var projectId by remember { mutableStateOf(task.projectId) }
    var goalId by remember { mutableStateOf(task.goalId) }
    var dependsOn by remember { mutableStateOf(task.dependsOn) }
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (task.id == 0L) "New task" else "Edit task") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Task name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                DateField("Deadline", dueDate, { dueDate = it; if (it == null) dueTime = null })
                if (dueDate != null) TimeField("At", dueTime, { dueTime = it })
                DateField("Plan for", planned, { planned = it })
                OutlinedTextField(minutes, { v -> minutes = v.filter { it.isDigit() }.take(4) }, label = { Text("Estimated minutes") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Column {
                    Text("Importance: ${importance.toInt()} of 5", style = MaterialTheme.typography.bodyMedium)
                    Slider(importance, { importance = it }, valueRange = 1f..5f, steps = 3)
                }
                Picker("Priority", priority?.label ?: "Decide for me", listOf<Priority?>(null) + Priority.entries, { it?.label ?: "Decide for me" }) { priority = it }
                Picker("Project", projects.firstOrNull { it.id == projectId }?.name ?: "None", listOf<Project?>(null) + projects.filter { it.active }, { it?.name ?: "None" }) { projectId = it?.id }
                Picker("Goal", goals.firstOrNull { it.id == goalId }?.title ?: "None", listOf<Goal?>(null) + goals.filter { it.active }, { it?.title ?: "None" }) { goalId = it?.id }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("This is a commitment to someone", Modifier.weight(1f)); Switch(commitment, { commitment = it })
                }
                if (commitment) OutlinedTextField(committedTo, { committedTo = it }, label = { Text("Promised to") }, modifier = Modifier.fillMaxWidth())
                if (others.isNotEmpty()) {
                    Text("Must wait for", style = MaterialTheme.typography.bodyMedium)
                    others.take(30).forEach { o ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { dependsOn = if (o.id in dependsOn) dependsOn - o.id else dependsOn + o.id }) {
                            Checkbox(o.id in dependsOn, { c -> dependsOn = if (c) dependsOn + o.id else dependsOn - o.id })
                            Text(o.title, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (task.id != 0L) {
                    Muted("${task.source.label} on ${task.createdAt.toLocalDate()}" + if (task.carriedOver > 0) " · postponed ${task.carriedOver} time(s)" else "")
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete task", color = Accent) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = {
                val due = dueDate?.let { d -> dueTime?.let { d.atTime(it) } ?: d.atStartOfDay() }
                onSave(task.copy(title = title.trim(), notes = notes.trim(), due = due, dueHasTime = dueDate != null && dueTime != null, plannedFor = planned,
                    estimatedMinutes = minutes.toIntOrNull(), importance = importance.toInt(), userPriority = priority, isCommitment = commitment,
                    committedTo = if (commitment) committedTo.trim() else "", projectId = projectId, goalId = goalId, dependsOn = dependsOn))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
    if (confirmDelete) ConfirmDialog("Delete this task?", "\"${task.title}\" will be removed permanently.", "Delete", { confirmDelete = false }, onDelete)
}

@Composable
fun <T> Picker(label: String, current: String, options: List<T>, text: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $current", maxLines = 1) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(text(o)) }, onClick = { onPick(o); open = false }) }
        }
    }
}
