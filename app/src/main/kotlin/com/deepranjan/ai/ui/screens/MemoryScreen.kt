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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.DayFmt
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Warn
import java.time.LocalDateTime

@Composable
fun MemoryScreen(vm: AppViewModel) {
    val all by vm.memories.collectAsState()
    val hits by vm.memoryHits.collectAsState()
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    val shown: List<Pair<MemoryItem, Double?>> = hits?.map { it.item to it.score } ?: all.map { it to null }

    Box(Modifier.fillMaxSize()) {
        Column {
            OutlinedTextField(
                query, { query = it; if (it.isBlank()) vm.searchMemory("") }, modifier = Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                placeholder = { Text("Search what I remember (Hindi or English)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { vm.searchMemory(query) }),
                trailingIcon = { if (query.isNotBlank()) TextButton(onClick = { vm.searchMemory(query) }) { Text("Search") } }
            )
            if (hits != null) Muted(if (shown.isEmpty()) "Nothing saved matches that. I will not guess." else "${shown.size} match(es), best first", Modifier.padding(horizontal = 16.dp))
            if (shown.isEmpty() && hits == null) EmptyState("Nothing remembered yet",
                "Say \"याद रखना कि ...\" or \"Remember that ...\" to the assistant, or add a fact here. Only what you tell me is stored.")
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                items(shown, key = { it.first.id }) { (m, score) ->
                    Column(Modifier.fillMaxWidth().clickable { editing = m }.padding(vertical = 10.dp)) {
                        Text(m.text, style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pill(m.kind.label)
                            if (!m.confirmed) Pill("Unconfirmed", Warn)
                            Muted(m.source.label + " · " + m.updatedAt.toLocalDate().format(DayFmt) + (score?.let { " · match ${(it * 100).toInt()}%" } ?: ""))
                        }
                    }
                }
                item { Spacer(Modifier.height(88.dp)) }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { editing = MemoryItem(kind = MemoryKind.OTHER, text = "", source = Source.USER, createdAt = LocalDateTime.now()) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp), icon = { Icon(Icons.Outlined.Add, "Remember something") }, text = { Text("Remember") })
    }
    editing?.let { m -> MemoryEditor(m, onDismiss = { editing = null },
        onSave = { if (it.id == 0L) vm.addMemory(it.kind, it.text) else vm.updateMemory(it); editing = null; if (query.isNotBlank()) vm.searchMemory(query) },
        onDelete = { vm.deleteMemory(m.id); editing = null; if (query.isNotBlank()) vm.searchMemory(query) }) }
}

@Composable
private fun MemoryEditor(m: MemoryItem, onDismiss: () -> Unit, onSave: (MemoryItem) -> Unit, onDelete: () -> Unit) {
    var text by remember { mutableStateOf(m.text) }
    var kind by remember { mutableStateOf(m.kind) }
    var confirmed by remember { mutableStateOf(m.confirmed) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (m.id == 0L) "Remember something" else "Review this memory") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text("What should I remember?") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                Picker("Type", kind.label, MemoryKind.entries.toList(), { it.label }) { kind = it }
                if (m.id != 0L) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Text("This is correct", Modifier.weight(1f)); Switch(confirmed, { confirmed = it }) }
                    Muted("${m.source.label} · first saved ${m.createdAt.toLocalDate().format(DayFmt)}. Correct the text if it is wrong, or delete it.")
                    TextButton(onClick = { confirmDelete = true }) { Text("Forget this", color = Accent) }
                }
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSave(m.copy(text = text.trim(), kind = kind, confirmed = if (m.id == 0L) true else confirmed)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
    if (confirmDelete) ConfirmDialog("Forget this?", "It will be deleted permanently.", "Forget", { confirmDelete = false }, onDelete)
}
