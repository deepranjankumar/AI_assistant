package com.deepranjan.ai.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.deepranjan.ai.data.MemoryMode
import com.deepranjan.ai.data.TtsEngineChoice
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.ConfirmDialog
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.ReportBlock
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.StatusLine
import com.deepranjan.ai.ui.TimeField
import com.deepranjan.ai.ui.theme.Accent
import java.time.LocalDate
import kotlin.system.exitProcess

@Composable
private fun Toggle(title: String, hint: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.bodyLarge); if (hint != null) Muted(hint) }
        Switch(value, onChange)
    }
}

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(vm: AppViewModel, nav: NavHostController) {
    val s by vm.settings.collectAsState()
    val working by vm.working.collectAsState()
    val isolation by vm.isolation.collectAsState()
    val benchmark by vm.benchmark.collectAsState()
    val tts by vm.ttsStatus.collectAsState()
    val restart by vm.restartNeeded.collectAsState()
    val ctx = LocalContext.current
    var name by remember(s.planner.userName) { mutableStateOf(s.planner.userName) }
    var nameHi by remember(s.planner.userNameHi) { mutableStateOf(s.planner.userNameHi) }
    var backupMode by remember { mutableStateOf<String?>(null) }           // "export" or "import"
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var wipeModels by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }                              // re-reads system state after returning from a settings page

    val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> if (uri != null) { pendingUri = uri; backupMode = "export" } }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { pendingUri = uri; backupMode = "import" } }
    LaunchedEffect(Unit) { vm.refreshTts() }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        working?.let { SectionCard { Text(it); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) } }

        SectionCard("You") {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(nameHi, { nameHi = it }, label = { Text("Name in Hindi (for speech)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (name != s.planner.userName || nameHi != s.planner.userNameHi) TextButton(onClick = { vm.updateSettings { it.copy(planner = it.planner.copy(userName = name.trim(), userNameHi = nameHi.trim())) } }) { Text("Save name") }
        }

        SectionCard("Daily schedule") {
            TimeField("Morning briefing", s.planner.morningBriefingTime, { t -> if (t != null) vm.updateSettings { it.copy(planner = it.planner.copy(morningBriefingTime = t)) } }, allowClear = false)
            TimeField("Evening review", s.planner.eveningReviewTime, { t -> if (t != null) vm.updateSettings { it.copy(planner = it.planner.copy(eveningReviewTime = t)) } }, allowClear = false)
            TimeField("Work starts", s.planner.workStart, { t -> if (t != null) vm.updateSettings { it.copy(planner = it.planner.copy(workStart = t)) } }, allowClear = false)
            TimeField("Work ends", s.planner.workEnd, { t -> if (t != null) vm.updateSettings { it.copy(planner = it.planner.copy(workEnd = t)) } }, allowClear = false)
            Muted("Tasks are planned inside working hours, around meetings and routines.")
        }

        SectionCard("Voice") {
            Toggle("Speak replies in Hindi", null, s.speakReplies) { v -> vm.updateSettings { it.copy(speakReplies = v) } }
            Toggle("Speak the morning briefing", "At the briefing time, aloud, without opening the app.", s.speakBriefing) { v -> vm.updateSettings { it.copy(speakBriefing = v) } }
            Toggle("Speak reminders", null, s.speakReminders) { v -> vm.updateSettings { it.copy(speakReminders = v) } }
            Picker("Hindi voice", s.ttsEngine.label, TtsEngineChoice.entries.toList(), { it.label }) { c -> vm.updateSettings { it.copy(ttsEngine = c) }; vm.refreshTts() }
            tts?.let { t ->
                StatusLine(t.systemHindiOffline, if (t.systemHindiOffline) "The phone has an offline Hindi voice" else "The phone has no offline Hindi voice installed")
                StatusLine(t.bundledVoice != null, if (t.bundledVoice != null) "Built-in Hindi voice is installed" else "Built-in Hindi voice is not installed", "Models") { nav.navigate("models") }
                Muted("Using now: ${t.using}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { vm.testVoice() }) { Text("Test voice") }
                OutlinedButton(onClick = { runCatching { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Phone voice settings") }
            }
            Spacer(Modifier.height(6.dp))
            Picker("I speak", when (s.sttLanguage) { "hi" -> "Hindi / Hinglish"; "en" -> "English"; else -> "Hindi or English (automatic)" },
                listOf("auto", "hi", "en"), { when (it) { "hi" -> "Hindi / Hinglish"; "en" -> "English"; else -> "Hindi or English (automatic)" } }) { l -> vm.updateSettings { it.copy(sttLanguage = l) } }
        }

        SectionCard("AI") {
            FilledTonalButton(onClick = { nav.navigate("models") }) { Text("AI models: install, replace, remove") }
            Spacer(Modifier.height(6.dp))
            Toggle("Model advice in the briefing", "Adds up to three AI-written recommendations to the day's plan. The plan itself never depends on the model.", s.aiRecommendations) { v -> vm.updateSettings { it.copy(aiRecommendations = v) } }
            Toggle("Speaker labels in meetings", "Needs the optional speaker separation models. Labels can be wrong.", s.speakerLabels) { v -> vm.updateSettings { it.copy(speakerLabels = v) } }
            Picker("Processor threads", if (s.threads == 0) "Automatic" else s.threads.toString(), listOf(0, 2, 3, 4, 6, 8), { if (it == 0) "Automatic" else it.toString() }) { n -> vm.updateSettings { it.copy(threads = n) } }
            Picker("Context size", "${s.contextSize} tokens", listOf(2048, 4096, 8192), { "$it tokens" }) { n -> vm.updateSettings { it.copy(contextSize = n) } }
            Picker("Memory use", s.memoryMode.label, MemoryMode.entries.toList(), { it.label }) { m -> vm.updateSettings { it.copy(memoryMode = m) } }
            Picker("Unload model after", "${s.idleUnloadSeconds} s idle", listOf(30, 90, 300, 900), { "$it s idle" }) { n -> vm.updateSettings { it.copy(idleUnloadSeconds = n) } }
            Muted("More threads are not always faster on a phone and use more battery. Tuning measures each option on this phone and keeps the best one.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { vm.tune() }) { Text("Tune for this phone") }
                OutlinedButton(onClick = { vm.runBenchmark() }) { Text("Measure speed") }
            }
            benchmark?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
        }

        SectionCard("Reliability of briefings and reminders") {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val notifOk = remember(tick) { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }
            val micOk = remember(tick) { ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
            val batteryOk = remember(tick) { pm.isIgnoringBatteryOptimizations(ctx.packageName) }
            val exactOk = remember(tick) { vm.g.scheduler.canUseExactAlarms() }
            StatusLine(notifOk, if (notifOk) "Notifications are allowed" else "Notifications are blocked", if (notifOk) null else "Allow") { notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }
            StatusLine(exactOk, if (exactOk) "Exact alarms are allowed" else "Exact alarms are not allowed: briefings may be some minutes late")
            StatusLine(batteryOk, if (batteryOk) "Battery use is unrestricted" else "Battery optimisation may delay background work", if (batteryOk) null else "Fix") {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
            }
            StatusLine(micOk, if (micOk) "Microphone is allowed" else "Microphone not yet allowed (needed for voice and meetings)", if (micOk) null else "Allow") { micPerm.launch(Manifest.permission.RECORD_AUDIO) }
            Muted("Android decides when background work runs. This app uses alarms, restart recovery and a periodic check to be as dependable as the system allows, but a phone that is switched off, or an app that was force-stopped, cannot run anything. Missed briefings and reminders are delivered when the phone is next on.")
            TextButton(onClick = { tick++ }) { Text("Check again") }
        }

        SectionCard("Privacy") {
            Toggle("Offline lock", "While on, the app refuses every network connection. Turn off only to download models, then turn it back on.", s.offlineLock) { v -> vm.updateSettings { it.copy(offlineLock = v) } }
            Toggle("Download on Wi-Fi only", null, s.wifiOnlyDownloads) { v -> vm.updateSettings { it.copy(wifiOnlyDownloads = v) } }
            Toggle("Keep meeting recordings", "When off, the audio is deleted as soon as its report is ready. Recordings are always encrypted.", s.keepRecordings) { v -> vm.updateSettings { it.copy(keepRecordings = v) } }
            OutlinedButton(onClick = { vm.runIsolationTest() }) { Text("Run network isolation test") }
            isolation?.let { Spacer(Modifier.height(8.dp)); ReportBlock(it.text()) }
        }

        SectionCard("Backup") {
            Muted("A backup is one file, encrypted with a password you choose. It contains your records but not meeting audio or models. Without the password it cannot be opened by anyone, including you.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                FilledTonalButton(onClick = { createDoc.launch("deepranjan-backup-${LocalDate.now()}.drbk") }) { Text("Create backup") }
                OutlinedButton(onClick = { openDoc.launch(arrayOf("*/*")) }) { Text("Restore") }
            }
        }

        SectionCard("Appearance") {
            Picker("Theme", s.darkTheme.replaceFirstChar { it.uppercase() }, listOf("system", "dark", "light"), { it.replaceFirstChar { c -> c.uppercase() } }) { m -> vm.updateSettings { it.copy(darkTheme = m) } }
        }

        SectionCard("Delete my data") {
            Muted("Removes every task, meeting, recording, memory, report, conversation and setting from this phone. This cannot be undone.")
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(wipeModels, { wipeModels = it }); Text("Also delete downloaded AI models") }
            TextButton(onClick = { confirmWipe = true }) { Text("Delete everything", color = Accent) }
        }
        Muted("Deepranjan AI 1.0.0 · runs entirely on this device · see the About and licences document in the project for the models and libraries used.")
        Spacer(Modifier.height(16.dp))
    }

    if (confirmWipe) ConfirmDialog("Delete all personal data?", "Everything you have saved will be removed from this phone permanently.", "Delete everything", { confirmWipe = false }) { vm.deleteAllData(wipeModels) }
    backupMode?.let { mode ->
        var pw by remember { mutableStateOf("") }
        var pw2 by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { backupMode = null }, title = { Text(if (mode == "export") "Backup password" else "Restore backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (mode == "export") "Choose a password of at least 8 characters." else "Restoring replaces everything currently saved in the app with the contents of the backup.")
                    OutlinedTextField(pw, { pw = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (mode == "export") OutlinedTextField(pw2, { pw2 = it }, label = { Text("Repeat password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(enabled = pw.length >= 8 && (mode == "import" || pw == pw2), onClick = {
                pendingUri?.let { if (mode == "export") vm.exportBackup(it, pw) else vm.importBackup(it, pw) }
                backupMode = null; pendingUri = null
            }) { Text(if (mode == "export") "Create" else "Restore") } },
            dismissButton = { TextButton(onClick = { backupMode = null; pendingUri = null }) { Text("Cancel") } })
    }
    if (restart) AlertDialog(onDismissRequest = {}, title = { Text("Backup restored") }, text = { Text("The app needs to close. Open it again to see your restored data.") },
        confirmButton = { TextButton(onClick = { exitProcess(0) }) { Text("Close app") } })
}
