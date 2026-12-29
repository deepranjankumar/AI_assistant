package com.deepranjan.ai.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ClickRow
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.DayFmt
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.ReportBlock
import com.deepranjan.ai.ui.SectionCard
import java.time.LocalDate

@Composable
fun ReportsScreen(vm: AppViewModel, nav: NavHostController) {
    val reports by vm.reports.collectAsState()
    val tasks by vm.tasks.collectAsState()
    var filter by remember { mutableStateOf<ReportType?>(null) }
    val shown = reports.filter { filter == null || it.type == filter }
    val today = LocalDate.now()

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            // Last seven days at a glance, counted from the task records.
            SectionCard("Last 7 days") {
                val week = (0..6).map { today.minusDays(it.toLong()) }
                val done = tasks.filter { it.status == TaskStatus.DONE && it.completedAt?.toLocalDate() in week }
                val created = tasks.count { it.createdAt.toLocalDate() in week }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("${done.size} tasks completed"); Pill("$created added"); Pill("${tasks.count { it.isOpen }} open now") }
                Spacer(Modifier.height(8.dp))
                week.reversed().forEach { d ->
                    val n = done.count { it.completedAt?.toLocalDate() == d }
                    Row { Text(d.format(DayFmt), Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall); Text("■".repeat(n.coerceAtMost(24)) + if (n == 0) "·" else "  $n", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(filter == null, { filter = null }, { Text("All") })
                ReportType.entries.forEach { t -> FilterChip(filter == t, { filter = t }, { Text(t.label) }) }
            }
        }
        if (shown.isEmpty()) item { EmptyState("No reports yet", "Daily briefings, evening performance reports, meeting reports and decision analyses are kept here.") }
        items(shown, key = { it.id }) { r ->
            ClickRow({ nav.navigate("report/${r.id}") }) {
                Column(Modifier.width(86.dp)) { Text(r.date.format(DayFmt), style = MaterialTheme.typography.labelMedium) }
                Column(Modifier.weight(1f)) { Text(r.title, maxLines = 2); Pill(r.type.label) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun ReportDetailScreen(vm: AppViewModel, id: Long) {
    val reports by vm.reports.collectAsState()
    val speaking by vm.speaking.collectAsState()
    val r = reports.firstOrNull { it.id == id }
    var confirmDelete by remember { mutableStateOf(false) }
    if (r == null) { EmptyState("Report not found", "It may have been deleted."); return }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(r.title, style = MaterialTheme.typography.headlineSmall)
        Muted("${r.type.label} · ${r.date.format(DayFmt)}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (r.speechHi.isNotBlank()) FilledTonalButton(onClick = { if (speaking) vm.stopSpeaking() else vm.speak(r.speechHi) }) { Text(if (speaking) "Stop" else "Hear in Hindi") }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
        SectionCard { ReportBlock(r.body) }
    }
    if (confirmDelete) ConfirmDialog("Delete this report?", "It will be removed permanently.", "Delete", { confirmDelete = false }) { vm.deleteReport(r.id) }
}
