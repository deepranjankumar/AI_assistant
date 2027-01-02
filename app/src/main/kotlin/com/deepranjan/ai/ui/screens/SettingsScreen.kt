package com.deepranjan.ai.ui.screens

import com.deepranjan.ai.data.peopleMap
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
import androidx.compose.runtime.produceState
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
import com.deepranjan.ai.core.device.HeatPolicy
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
import kotlinx.coroutines.delay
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
    val contactsPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val callPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val placePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    var personSpoken by remember { mutableStateOf("") }
    var personContact by remember { mutableStateOf("") }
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
            Picker("Unload model after", "${s.idleUnloadSeconds} s idle", listOf(60, 300, 900), { "$it s idle" }) { n -> vm.updateSettings { it.copy(idleUnloadSeconds = n) } }
            Muted("More threads are not always faster on a phone and use more battery. Tuning measures each option on this phone and keeps the best one.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { vm.tune() }) { Text("Tune for this phone") }
                OutlinedButton(onClick = { vm.runBenchmark() }) { Text("Measure speed") }
            }
            benchmark?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
        }

        SectionCard("Heat protection") {
            val heat by produceState(vm.heatNow(), s.heatLimitC) { while (true) { value = vm.heatNow(); delay(5_000) } }
            Picker("Stop the AI at", if (s.heatLimitC == HeatPolicy.OFF) "Off" else "${s.heatLimitC} °C", HeatPolicy.CHOICES,
                { if (it == HeatPolicy.OFF) "Off (only Android's own heat warning)" else "$it °C" }) { n -> vm.updateSettings { it.copy(heatLimitC = n) } }
            Muted(heat)
            Muted("This is the battery temperature, the one every phone reports. When it reaches the limit, whatever the AI is doing is stopped at once and the models are " +
                "unloaded, and you get a notification. The AI works again when the battery is ${HeatPolicy.COOL_DOWN_C} °C below the limit. If the work does not stop within " +
                "ten seconds the app closes itself; reminders and briefings still arrive. A meeting being recorded is never cut off: its report is prepared after the phone has cooled. " +
                "Whatever is chosen here, the AI also stops when Android itself reports severe heat.")
        }

        SectionCard("Keep an eye on my area") {
            Muted("Every half hour the assistant reads the latest news of your area and your business (Google News, over the internet) " +
                "and tells you what matters now: a traffic jam, a protest or road closure, heavy rain, an event nearby, news for your business. " +
                "The AI model on the phone decides what is worth telling; usually nothing is. Only the search words below leave the phone.")
            Toggle("Keep an eye on my area", null, s.watchAround) { v -> vm.updateSettings { it.copy(watchAround = v) } }
            if (s.watchAround) {
                var area by remember(s.watchArea) { mutableStateOf(s.watchArea) }
                var about by remember(s.watchAbout) { mutableStateOf(s.watchAbout) }
                OutlinedTextField(area, { area = it }, label = { Text("My area (empty: the phone's location)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(about, { about = it }, label = { Text("What matters to me (my business)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                TextButton(onClick = { vm.updateSettings { it.copy(watchArea = area.trim(), watchAbout = about.trim()) } }, enabled = area != s.watchArea || about != s.watchAbout) { Text("Save") }
                val placeOk = remember(tick) { ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED }
                StatusLine(placeOk, if (placeOk) "Location: allowed (your area is found by itself)" else "Location: not allowed (write your area above, or allow it)", if (placeOk) null else "Allow") {
                    placePerm.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
        }

        SectionCard("Phone actions") {
            val wake by vm.wake.collectAsState()
            val contactsOk = remember(tick) { vm.contactsAllowed() }
            val callsOk = remember(tick) { vm.callsAllowed() }
            val messagesOk = remember(tick) { vm.messagesAllowed() }
            val micOk = remember(tick) { ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
            Muted("Lets the assistant act on the phone when you tell it to: \"call papa\", \"read my last message\", \"reply him that I will come at five\", " +
                "\"analyse my last message\", \"mail Verma ji that the quotation comes on Friday\". A reply is read back and sent only after you say yes. " +
                "Email is opened filled in, for you to send. The app itself still sends nothing over the internet: WhatsApp, the phone and your mail app do the sending.")
            Toggle("Allow phone actions", null, s.phoneActions) { v -> vm.updateSettings { it.copy(phoneActions = v) } }
            if (s.phoneActions) {
                StatusLine(contactsOk, if (contactsOk) "Contacts: allowed (to find people by name)" else "Contacts: not allowed yet", if (contactsOk) null else "Allow") { contactsPerm.launch(Manifest.permission.READ_CONTACTS) }
                StatusLine(callsOk, if (callsOk) "Phone calls: allowed" else "Phone calls: not allowed yet", if (callsOk) null else "Allow") { callPerm.launch(Manifest.permission.CALL_PHONE) }
                StatusLine(messagesOk, if (messagesOk) "Messages: notification access is on" else "Messages: notification access is off (needed to read and answer WhatsApp messages)", if (messagesOk) "Change" else "Open") {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                }
                Muted("Notification access is granted on a system screen: find Deepranjan AI in the list and switch it on. Only messages from WhatsApp and WhatsApp Business are looked at, and only in memory.")
                val pressOk = remember(tick) { com.deepranjan.ai.agent.PlayTapper.instance != null }
                StatusLine(pressOk, if (pressOk) "Press play: on (songs start by themselves)" else "Press play: off (music apps only open, the song does not start)", if (pressOk) "Change" else "Open") {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
                Muted("YouTube and other music apps cannot be told by another app to play a song, only to search for it. With Press play on, the assistant presses the matching result " +
                    "for you. It is switched on in Accessibility (Installed apps > Deepranjan AI: press play). If Android greys it out, open App info for Deepranjan AI, " +
                    "menu (⋮) > Allow restricted settings, then try again. It works only inside music apps, for ten seconds after you ask.")
                Toggle("Ask before every call", "Off: the contact that best matches the name is called at once, and its name is said. When several contacts match equally you are asked which one.", s.askBeforeCalling) { v -> vm.updateSettings { it.copy(askBeforeCalling = v) } }

                Spacer(Modifier.height(8.dp))
                Text("What you call people", style = MaterialTheme.typography.titleSmall)
                Muted("If you say \"papa\" but the contact is saved under another name, add it here. The assistant also learns this when it asks you.")
                s.peopleMap().forEach { (spoken, contact) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("\"$spoken\" is $contact", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { vm.removePerson(spoken) }) { Text("Remove") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(personSpoken, { personSpoken = it }, label = { Text("I say") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(personContact, { personContact = it }, label = { Text("Contact name") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                TextButton(onClick = { vm.addPerson(personSpoken, personContact); personSpoken = ""; personContact = "" }, enabled = personSpoken.isNotBlank() && personContact.isNotBlank()) { Text("Add") }
            }

            Spacer(Modifier.height(8.dp))
            Text("Talk to it like the phone's assistant", style = MaterialTheme.typography.titleSmall)
            val isAssistant = remember(tick) { vm.isDefaultAssistant() }
            Muted("Make Deepranjan AI the phone's assistant app. Then the phone's assistant gesture, usually press and hold the power button or a swipe from a bottom corner " +
                "(the phone's gesture settings say which), opens it listening. You speak, it acts and answers, and it closes. The microphone is on only for those seconds.")
            // Seen once in testing, after the device lost power without shutting down: chosen as assistant, but not started by Android.
            if (isAssistant && com.deepranjan.ai.assist.AssistBridge.connected.not()) Muted("Android has not started the assistant service. If the assistant button does nothing, restart the phone once.")
            StatusLine(isAssistant, if (isAssistant) "Deepranjan AI is the phone's assistant app" else "Another app is the phone's assistant", if (isAssistant) "Change" else "Choose") {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }
            }
            Muted("On the system screen choose \"Digital assistant app\" and pick Deepranjan AI. There is also an \"Ask Deep\" tile you can add to the quick settings, and a headset's voice button opens it too.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { ctx.startActivity(com.deepranjan.ai.assist.AssistActivity.intent(ctx)) }) { Text("Try it now") }
            }
            Toggle("Use the phone's own speech recognition", "Writes Hindi, English and the mix of both best, and shows the words while you speak. It runs on the phone without the internet, in the phone's speech service (Google's on most phones), not in this app's own models. Off: only this app's models listen.", s.phoneSpeech) { v -> vm.updateSettings { it.copy(phoneSpeech = v) } }
            if (s.phoneSpeech) {
                val g = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.deepranjan.ai.App).graph
                val has = g.phoneSpeech.known
                Muted(when {
                    !g.phoneSpeech.available() -> "This phone has no on-device speech recognition; the app's own models are used."
                    has == com.deepranjan.ai.voice.PhoneSpeech.Has.INSTALLED -> "Hindi is installed in the phone's speech recognition: that is what listens to you."
                    has == com.deepranjan.ai.voice.PhoneSpeech.Has.COMING -> "The phone is fetching Hindi for its speech recognition. Until it is there, the app's own small model listens, which mishears more."
                    has == com.deepranjan.ai.voice.PhoneSpeech.Has.NOT_OFFERED -> "This phone's speech recognition does not offer Hindi on the device; the app's own models listen."
                    has == com.deepranjan.ai.voice.PhoneSpeech.Has.CAN_BE_FETCHED || g.phoneSpeech.missing != null -> "The phone has not fetched Hindi for its speech recognition yet, so the app's own small model listens, which mishears more. Press the button below once, with the internet on."
                    else -> "The phone offers on-device speech recognition. If Hindi is not recognised, get the language below (needs the internet once)."
                })
                if (has != com.deepranjan.ai.voice.PhoneSpeech.Has.INSTALLED) {
                    TextButton(onClick = { g.phoneSpeech.download("hi-IN") { g.note("the phone's own recognition, fetching hi-IN: $it") } }) { Text("Get Hindi for the phone's speech recognition") }
                    // The way that always works: the speech service's own screen, where a language is added by hand.
                    g.phoneSpeech.settingsScreen()?.let { screen ->
                        TextButton(onClick = { runCatching { ctx.startActivity(screen) } }) { Text("Or add it yourself: open the phone's speech languages") }
                        Muted("On that screen: Add a language (or Offline speech recognition), then Hindi (India).")
                    }
                }
            }
            run {
                val g = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.deepranjan.ai.App).graph
                val lines = g.trace.toList()
                if (lines.isNotEmpty()) {
                    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
                    Text("What happened in the last requests", style = MaterialTheme.typography.titleSmall)
                    lines.take(9).forEach { Muted(it) }
                    TextButton(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(lines.joinToString("\n"))) }) { Text("Copy this") }
                }
            }
            Toggle("Save what I dictate at once", "A spoken task, meeting or \"remember that...\" is saved immediately in your own words. Off: the AI model reads every sentence first and writes an English title, which takes several seconds each time.", s.instantDictation) { v -> vm.updateSettings { it.copy(instantDictation = v) } }
            Toggle("Keep listening after an answer", "After answering, it listens five more seconds, so you can ask the next thing without pressing anything.", s.followUps) { v -> vm.updateSettings { it.copy(followUps = v) } }
            Toggle("Allow on the lock screen", "Off: on a locked phone the assistant button asks you to unlock first, and \"Hey Jeno\" does not read or send messages. On: anyone holding the phone can give it commands.", s.assistWhenLocked) { v -> vm.updateSettings { it.copy(assistWhenLocked = v) } }

            Spacer(Modifier.height(8.dp))
            Text("Hands-free (optional)", style = MaterialTheme.typography.titleSmall)
            Toggle("Listen for \"Hey Jeno\"", "Keeps the microphone open in the background, with a notification that stays visible. Sound is checked in memory and not recorded. " +
                "It uses noticeably more battery, and Android pauses it after a restart until you open the app.", s.wakeWord) { v ->
                if (v && !micOk) micPerm.launch(Manifest.permission.RECORD_AUDIO) else vm.setWakeWord(v)
            }
            if (s.wakeWord || wake.running) {
                StatusLine(wake.running, if (wake.running) "Listening: ${wake.status}" else "Not listening: ${wake.status}", if (wake.running) null else "Start") { vm.setWakeWord(true) }
                if (wake.lastHeard.isNotBlank()) Muted("Last heard: ${wake.lastHeard}")
                Muted("Since it started: ${wake.wakes} wake-up(s) out of ${wake.checks} sounds checked.")
            }
            TextButton(onClick = { tick++ }) { Text("Check permissions again") }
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
        Muted("Deepranjan AI ${com.deepranjan.ai.BuildConfig.VERSION_NAME} · runs entirely on this device · see the About and licences document in the project for the models and libraries used.")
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
