package com.deepranjan.ai.ui.screens

import androidx.compose.ui.platform.testTag
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.ai.InstallState
import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.Pill
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.bytesText
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.ui.theme.Good

@Composable
fun ModelsScreen(vm: AppViewModel) {
    val states by vm.modelStates.collectAsState()
    val custom by vm.customModels.collectAsState()
    val s by vm.settings.collectAsState()
    val status by vm.aiStatus.collectAsState()
    var deleting by remember { mutableStateOf<String?>(null) }
    var importKind by remember { mutableStateOf(ModelKind.LLM) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importModel(uri, importKind) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) vm.importFolder(uri) }
    val importing by vm.importing.collectAsState()
    val importResults by vm.importResults.collectAsState()
    // Recomputed whenever install states change.
    val free = remember(states, custom) { vm.freeBytes() }
    val used = remember(states, custom) { vm.usedBytes() }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionCard("Storage") {
            Text("${bytesText(free)} free on this phone · models use ${bytesText(used)}", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Muted("Models are downloaded once, checked against a published SHA-256, and then work with no internet. Nothing is ever downloaded unless you press Download.")
            if (s.offlineLock) { Spacer(Modifier.height(6.dp)); Text("Offline lock is on: downloads are disabled.", color = Accent, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { vm.updateSettings { it.copy(offlineLock = false) } }) { Text("Turn off offline lock to download") } }
            else TextButton(onClick = { vm.updateSettings { it.copy(offlineLock = true) } }) { Text("Finished downloading? Turn offline lock back on") }
            status.llmLoaded?.let { Muted("In memory now: ${ModelCatalog.byId(it)?.title ?: it}" + if (status.lastTokensPerSecond > 0) " · last run ${"%.1f".format(status.lastTokensPerSecond)} tokens/s" else "") }
        }

        ModelKind.entries.forEach { kind ->
            val specs = ModelCatalog.all.filter { it.kind == kind }
            val active = when (kind) { ModelKind.LLM -> s.llmId; ModelKind.EMBEDDING -> s.embedId; ModelKind.STT -> s.sttId; ModelKind.TTS -> s.ttsVoiceId; ModelKind.SPEAKER, ModelKind.WAKE -> "" }
            SectionCard(kind.label) {
                Muted(kind.purpose)
                specs.forEach { spec ->
                    val st = states[spec.id] ?: InstallState.NotInstalled
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(spec.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (spec.recommended) Pill("Recommended", Good)
                    }
                    Muted(spec.summary)
                    Muted("${bytesText(spec.totalBytes)} · ${spec.license}")
                    Muted("SHA-256 ${spec.files.first().sha256.take(16)}…")
                    when (st) {
                        is InstallState.Working -> {
                            LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            Row { Muted("${st.what} ${st.percent}%", Modifier.weight(1f)); TextButton(onClick = { vm.cancelDownload(spec) }) { Text("Cancel") } }
                        }
                        is InstallState.Installed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill("Installed and verified", Good)
                            if (kind != ModelKind.SPEAKER && kind != ModelKind.WAKE && specs.count { (states[it.id] is InstallState.Installed) } + custom.count { it.kind == kind } > 1) {
                                if (active == spec.id) Pill("In use") else TextButton(onClick = { vm.updateSettings { x -> when (kind) {
                                    ModelKind.LLM -> x.copy(llmId = spec.id); ModelKind.EMBEDDING -> x.copy(embedId = spec.id); ModelKind.STT -> x.copy(sttId = spec.id)
                                    ModelKind.TTS -> x.copy(ttsVoiceId = spec.id); ModelKind.SPEAKER, ModelKind.WAKE -> x } } }) { Text("Use this") }
                            }
                            TextButton(onClick = { deleting = spec.id }) { Text("Remove") }
                        }
                        is InstallState.Failed -> { Text(st.reason, color = Accent, style = MaterialTheme.typography.bodySmall); FilledTonalButton(onClick = { vm.download(spec) }) { Text("Try again") } }
                        InstallState.NotInstalled -> FilledTonalButton(onClick = { vm.download(spec) }, modifier = Modifier.padding(top = 6.dp)) { Text("Download ${bytesText(spec.totalBytes)}") }
                    }
                }
                custom.filter { it.kind == kind }.forEach { c ->
                    Spacer(Modifier.height(12.dp))
                    Text(c.file.name, style = MaterialTheme.typography.titleMedium)
                    Muted("Imported by you · ${bytesText(c.file.length())} · no published checksum to compare with")
                    Muted("SHA-256 ${c.sha256.take(16)}…")
                    Row { if (kind == ModelKind.LLM || kind == ModelKind.EMBEDDING || kind == ModelKind.STT) {
                        if (active == c.id) Pill("In use") else TextButton(onClick = { vm.updateSettings { x -> when (kind) {
                            ModelKind.LLM -> x.copy(llmId = c.id); ModelKind.EMBEDDING -> x.copy(embedId = c.id); else -> x.copy(sttId = c.id) } } }) { Text("Use this") } }
                        TextButton(onClick = { deleting = c.id }) { Text("Remove") } }
                }
                if (kind == ModelKind.LLM || kind == ModelKind.EMBEDDING || kind == ModelKind.STT) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { importKind = kind; picker.launch(arrayOf("*/*")) }) { Text("Import from file") }
                }
            }
        }

        SectionCard("Install from files already on this phone") {
            Muted("If the models were downloaded on the phone itself (scripts/phone.sh in Termux puts them in Download/DeepranjanAI), choose that folder. " +
                "Every file is checked against its published SHA-256 before it is used. The folder is not changed.")
            if (importing) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Muted("Copying and verifying. The large model takes a few minutes; keep the app open.", Modifier.padding(top = 6.dp))
            } else FilledTonalButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.padding(top = 6.dp).testTag("import-folder")) { Text("Install from a folder") }
            importResults.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(10.dp))
            Muted("Copied from a computer over USB with the install-models script instead? Then:")
            OutlinedButton(onClick = { vm.importPushed() }, modifier = Modifier.padding(top = 6.dp)) { Text("Install copied files") }
        }
        Spacer(Modifier.height(16.dp))
    }
    deleting?.let { id -> ConfirmDialog("Remove this model?", "The file is deleted from the phone. You can install it again later.", "Remove", { deleting = null }) { vm.deleteModel(id) } }
}
