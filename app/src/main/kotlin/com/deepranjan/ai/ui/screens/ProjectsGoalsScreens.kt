package com.deepranjan.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.GoalHorizon
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.DateField
import com.deepranjan.ai.ui.DayFmt
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Good
import java.time.LocalDateTime

@Composable
fun ProjectsScreen(vm: AppViewModel) {
    val projects by vm.projects.collectAsState()
    val tasks by vm.tasks.collectAsState()
    val goals by vm.goals.collectAsState()
    val meetings by vm.meetings.collectAsState()
    var editing by remember { mutableStateOf<Project?>(null) }
    var open by remember { mutableStateOf<Long?>(null) }

    Box(Modifier.fillMaxSize()) {
        if (projects.isEmpty()) EmptyState("No projects yet", "Create a project for any area of life or work: a business, distributors, health, family, learning, travel. There is no limit.")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(projects, key = { it.id }) { p ->
                val mine = tasks.filter { it.projectId == p.id }
                val openTasks = mine.filter { it.isOpen }
                val done = mine.count { it.status == TaskStatus.DONE }
                Column(Modifier.fillMaxWidth().clickable { open = if (open == p.id) null else p.id }.padding(vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editing = p }) { Text("Edit") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(p.category); if (!p.active) Pill("Closed")
                        Pill("${openTasks.size} open"); Pill("$done done")
                    }
                    if (p.description.isNotBlank()) Muted(p.description, Modifier.padding(top = 4.dp))
                    if (mine.isNotEmpty()) LinearProgressIndicator(progress = { done.toFloat() / mine.size }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Good,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                    if (open == p.id) {
                        Spacer(Modifier.height(8.dp))
                        // How this project connects to everything else.
                        goals.filter { it.projectId == p.id }.forEach { Text("Goal: ${it.title} (${it.progressPercent}%)", style = MaterialTheme.typography.bodyMedium) }
                        meetings.filter { it.projectId == p.id }.take(5).forEach { Text("Meeting: ${it.title} · ${it.start.toLocalDate().format(DayFmt)}", style = MaterialTheme.typography.bodyMedium) }
                        if (openTasks.isEmpty()) Muted("No open tasks in this project.")
                        openTasks.take(20).forEach { t ->
                            val waits = t.dependsOn.mapNotNull { d -> tasks.firstOrNull { it.id == d && it.isOpen }?.title }
                            Text("• ${t.title}" + (t.due?.let { "  (due ${it.toLocalDate().format(DayFmt)})" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                            if (waits.isNotEmpty()) Muted("   waits for: ${waits.joinToString(", ")}")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        ExtendedFloatingActionButton(onClick = { editing = Project(name = "", createdAt = LocalDateTime.now()) }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Outlined.Add, "Add a project") }, text = { Text("Project") })
    }
    editing?.let { p ->
        var name by remember(p) { mutableStateOf(p.name) }
        var category by remember(p) { mutableStateOf(p.category) }
        var description by remember(p) { mutableStateOf(p.description) }
        var active by remember(p) { mutableStateOf(p.active) }
        var confirmDelete by remember(p) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (p.id == 0L) "New project" else "Edit project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(category, { category = it }, label = { Text("Category (anything you like)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(description, { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Row(verticalAlignment = Alignment.CenterVertically) { Text("Active", Modifier.weight(1f)); Switch(active, { active = it }) }
                    if (p.id != 0L) TextButton(onClick = { confirmDelete = true }) { Text("Delete project", color = Accent) }
                }
            },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                vm.saveProject(p.copy(name = name.trim(), category = category.trim().ifBlank { "General" }, description = description.trim(), active = active)); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
        if (confirmDelete) ConfirmDialog("Delete this project?", "Its tasks and goals are kept but no longer belong to a project.", "Delete", { confirmDelete = false }) { vm.deleteProject(p); editing = null }
    }
}

@Composable
fun GoalsScreen(vm: AppViewModel) {
    val goals by vm.goals.collectAsState()
    val tasks by vm.tasks.collectAsState()
    val projects by vm.projects.collectAsState()
    var editing by remember { mutableStateOf<Goal?>(null) }

    Box(Modifier.fillMaxSize()) {
        if (goals.isEmpty()) EmptyState("No goals yet", "Add short-term and long-term goals. Tasks linked to a goal are given weight in every daily plan, so long-term aims do not get crowded out by urgent ones.")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(goals, key = { it.id }) { g ->
                val linked = tasks.filter { it.goalId == g.id }
                Column(Modifier.fillMaxWidth().clickable { editing = g }.padding(vertical = 10.dp)) {
                    Text(g.title, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(g.horizon.label); if (!g.active) Pill("Closed")
                        g.targetDate?.let { Pill("Target ${it.format(DayFmt)}") }
                        Pill("${linked.count { it.isOpen }} open task(s)")
                        projects.firstOrNull { it.id == g.projectId }?.let { Pill(it.name) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        LinearProgressIndicator(progress = { g.progressPercent / 100f }, modifier = Modifier.weight(1f), color = Good, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                        Text("  ${g.progressPercent}%", style = MaterialTheme.typography.labelMedium)
                    }
                    if (g.active && linked.none { it.isOpen }) Muted("No open task moves this goal forward. Add one, or link an existing task.", Modifier.padding(top = 4.dp))
                }
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        ExtendedFloatingActionButton(onClick = { editing = Goal(title = "", createdAt = LocalDateTime.now()) }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Outlined.Add, "Add a goal") }, text = { Text("Goal") })
    }
    editing?.let { g ->
        var title by remember(g) { mutableStateOf(g.title) }
        var description by remember(g) { mutableStateOf(g.description) }
        var horizon by remember(g) { mutableStateOf(g.horizon) }
        var target by remember(g) { mutableStateOf(g.targetDate) }
        var progress by remember(g) { mutableStateOf(g.progressPercent.toFloat()) }
        var active by remember(g) { mutableStateOf(g.active) }
        var projectId by remember(g) { mutableStateOf(g.projectId) }
        var confirmDelete by remember(g) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (g.id == 0L) "New goal" else "Edit goal") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text("Goal") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(description, { description = it }, label = { Text("Why it matters") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Picker("Horizon", horizon.label, GoalHorizon.entries.toList(), { it.label }) { horizon = it }
                    DateField("Target date", target, { target = it })
                    Picker("Project", projects.firstOrNull { it.id == projectId }?.name ?: "None", listOf<com.deepranjan.ai.core.model.Project?>(null) + projects, { it?.name ?: "None" }) { projectId = it?.id }
                    Column { Text("Progress: ${progress.toInt()}%", style = MaterialTheme.typography.bodyMedium); Slider(progress, { progress = it }, valueRange = 0f..100f) }
                    Row(verticalAlignment = Alignment.CenterVertically) { Text("Active", Modifier.weight(1f)); Switch(active, { active = it }) }
                    if (g.id != 0L) TextButton(onClick = { confirmDelete = true }) { Text("Delete goal", color = Accent) }
                }
            },
            confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = {
                vm.saveGoal(g.copy(title = title.trim(), description = description.trim(), horizon = horizon, targetDate = target, progressPercent = progress.toInt(), active = active, projectId = projectId)); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
        if (confirmDelete) ConfirmDialog("Delete this goal?", "Tasks linked to it are kept.", "Delete", { confirmDelete = false }) { vm.deleteGoal(g); editing = null }
    }
}
