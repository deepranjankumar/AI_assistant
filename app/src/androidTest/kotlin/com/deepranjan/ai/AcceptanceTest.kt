package com.deepranjan.ai

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.StatFs
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.meeting.MeetingReport
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.engine.LlamaRuntime
import com.deepranjan.ai.meeting.MeetingProcessor
import com.deepranjan.ai.meeting.MeetingRecordingService
import com.deepranjan.ai.security.KeystoreCrypto
import com.deepranjan.ai.security.NetworkIsolation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The acceptance run: every feature driven through the same code the app uses in daily life,
 * on the device itself, with measurements. Run by scripts/acceptance; results go to AcceptanceReport.
 *
 * With `-e profile phone` it expects the production models to be on the phone and judges both
 * correctness and speed. Without it (emulator), it uses tiny stand-in models and only checks that
 * each path runs, because a tiny model cannot understand commands and an emulator has no real speed.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AcceptanceTest {
    private val app: App get() = ApplicationProvider.getApplicationContext()
    private val graph get() = app.graph
    private val R get() = AcceptanceReport
    private val phone get() = AcceptanceReport.onPhone
    private val devanagari = Regex("[\\u0900-\\u097F]")
    @get:Rule val compose = createEmptyComposeRule()

    private fun fixture(name: String): File? = app.getExternalFilesDir("fixtures")?.let { File(it, name) }?.takeIf { it.isFile }
    private fun pushed(name: String): File? = app.getExternalFilesDir("import")?.let { File(it, name) }?.takeIf { it.isFile }
    private fun grant(permission: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, permission)
    private fun seconds(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e9 }
    private fun r1(x: Double) = Math.round(x * 10) / 10.0

    @Test fun a_deviceAndStartingState() = R.step("device", "Device") {
        R.reset()
        runBlocking { graph.settings.update { it.copy(onboarded = true, speakReplies = false, speakBriefing = false, speakReminders = false) } }
        val am = app.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val free = StatFs(app.filesDir.path).availableBytes
        val pm = app.getSystemService(PowerManager::class.java)
        val battery = app.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        LlamaRuntime.ensureInit()
        val cpu = LlamaRuntime.systemInfo().trim()
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        if (phone) assertEquals("the phone must run the arm64 build", "arm64-v8a", abi)
        R.record("device", "Device", "info",
            "${Build.MANUFACTURER} ${Build.MODEL} (${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}), Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), $abi, " +
                "${Runtime.getRuntime().availableProcessors()} cores, RAM ${mi.totalMem / 1_000_000} MB (${mi.availMem / 1_000_000} MB free), storage free ${free / 1_000_000_000} GB, battery $battery%, thermal status ${pm.currentThermalStatus}",
            mapOf("model" to Build.MODEL, "soc" to Build.SOC_MODEL, "android" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT, "abi" to abi,
                "ram_total_mb" to mi.totalMem / 1_000_000, "ram_free_mb" to mi.availMem / 1_000_000, "storage_free_gb" to free / 1_000_000_000,
                "battery" to battery, "thermal" to pm.currentThermalStatus, "profile" to R.profile))
        R.record("cpu", "Processor features used by the AI engine", "info", cpu, mapOf("system_info" to cpu))
    }

    @Test fun b_modelsAreInstalledAndVerified() = R.step("models", "Models installed and verified") {
        runBlocking {
            val imported = graph.models.importPushedFiles()
            if (!phone) {
                // Stand-ins so every code path can run on an emulator.
                if (graph.models.installed(ModelKind.LLM).isEmpty()) pushed("test-llm.gguf")?.let { graph.models.importFromUri(Uri.fromFile(it), ModelKind.LLM) }
                if (graph.models.installed(ModelKind.STT).isEmpty()) pushed("test-stt.bin")?.let { graph.models.importFromUri(Uri.fromFile(it), ModelKind.STT) }
                graph.settings.update { it.copy(sttLanguage = "en") }
            }
            val have = ModelKind.entries.associateWith { k -> graph.models.installed(k).map { it.second } }
            assertTrue("a language model must be installed", have.getValue(ModelKind.LLM).isNotEmpty())
            assertTrue("a speech recognition model must be installed", have.getValue(ModelKind.STT).isNotEmpty())
            if (phone) assertTrue("the memory search model must be installed", have.getValue(ModelKind.EMBEDDING).isNotEmpty())
            R.record("models", "Models installed and verified", "pass",
                have.entries.joinToString("; ") { "${it.key.label}: ${it.value.ifEmpty { listOf("none") }.joinToString(", ")}" } +
                    ". Storage used by models ${graph.models.usedBytes() / 1_000_000} MB.",
                mapOf("imported" to imported.joinToString(" | "), "models_mb" to graph.models.usedBytes() / 1_000_000))
        }
    }

    @Test fun c_tunedForThisDevice() = R.step("tune", "Language model speed, tuned for this device") {
        runBlocking {
            val t = graph.ai.tune()
            val verdict = when { !phone -> "info"; t.tokensPerSecond >= 4.0 -> "pass"; t.tokensPerSecond >= 2.0 -> "slow"; else -> "fail" }
            R.record("tune", "Language model speed, tuned for this device", verdict, t.text().replace("\n", " "),
                mapOf("threads" to t.threads, "tokens_per_second" to r1(t.tokensPerSecond), "prompt_tokens_per_second" to r1(t.promptTokensPerSecond),
                    "by_threads" to t.byThreads.entries.joinToString(", ") { "${it.key}:${r1(it.value)}" }, "memory_saver" to t.memorySaver, "free_mb_with_model" to t.freeMemoryMb))
            if (phone) assertTrue("the language model is too slow to use on this phone: ${t.text()}", t.tokensPerSecond >= 2.0)
        }
    }

    @Test fun d_assistantUnderstandsAndActs() = R.step("assistant", "Assistant: commands and questions") {
        runBlocking {
            val a = graph.assistant
            val today = LocalDate.now()
            val times = ArrayList<Double>()
            val problems = ArrayList<String>()
            fun timed(text: String): com.deepranjan.ai.ai.AssistantReply {
                var reply: com.deepranjan.ai.ai.AssistantReply? = null
                times += seconds { reply = runBlocking { a.handle(text, viaVoice = false) } }
                return reply!!
            }
            val tasksBefore = graph.repo.allTasks().map { it.id }.toSet()
            val meetingsBefore = graph.repo.allMeetings().map { it.id }.toSet()
            val remindersBefore = graph.repo.allReminders().map { it.id }.toSet()
            val memoriesBefore = graph.repo.allMemories().map { it.item.id }.toSet()

            // On an emulator a tiny stand-in model takes minutes per request, so one request proves the path.
            val r3 = timed("Remind me to call the bank at 4 pm tomorrow.")
            val r1 = if (phone) timed("कल मुझे distributor से मिलना है।") else r3
            val r2 = if (phone) timed("Kal shaam 6 baje Sharma ji ke saath meeting rakh do.") else r3
            val r4 = if (phone) timed("याद रखना कि Verma Traders को 45 दिन का credit मिलता है।") else r3
            val r5 = if (phone) timed("Verma Traders ko kitne din ka credit milta hai?") else r3

            val newTasks = graph.repo.allTasks().filter { it.id !in tasksBefore }
            val newMeetings = graph.repo.allMeetings().filter { it.id !in meetingsBefore }
            val newReminders = graph.repo.allReminders().filter { it.id !in remindersBefore }
            val newMemories = graph.repo.allMemories().filter { it.item.id !in memoriesBefore }
            if (phone) {
                if (newTasks.none { it.plannedFor == today.plusDays(1) }) problems += "\"कल ... मिलना है\" did not become a task for tomorrow (reply: ${r1.text})"
                if (newMeetings.none { it.start == today.plusDays(1).atTime(18, 0) }) problems += "meeting not scheduled for tomorrow 18:00 (reply: ${r2.text})"
                if (newReminders.none { it.at == today.plusDays(1).atTime(16, 0) }) problems += "reminder not set for tomorrow 16:00 (reply: ${r3.text})"
                if (newMemories.none { it.item.text.contains("45") }) problems += "the fact was not saved to memory (reply: ${r4.text})"
                if (!r5.text.contains("45")) problems += "the question was not answered from memory (reply: ${r5.text})"
                if (!devanagari.containsMatchIn(r5.speechHi)) problems += "the spoken reply is not Hindi (${r5.speechHi})"
                if (listOf(r1, r2, r3, r4).any { !devanagari.containsMatchIn(it.speechHi) }) problems += "a confirmation was not in Hindi"
            } else {
                if (listOf(r1, r2, r3, r4, r5).any { it.text.isBlank() }) problems += "an empty reply"
            }
            // Leave the user's data as it was.
            newTasks.forEach { graph.repo.deleteTask(it) }; newMeetings.forEach { graph.repo.deleteMeeting(it) }
            newReminders.forEach { graph.repo.deleteReminder(it) }; newMemories.forEach { graph.repo.deleteMemory(it.item.id) }
            graph.scheduler.scheduleReminders()

            val median = times.sorted()[times.size / 2]
            val verdict = when { problems.isNotEmpty() -> "fail"; !phone -> "info"; median <= 20 -> "pass"; else -> "slow" }
            R.record("assistant", "Assistant: commands and questions", verdict,
                if (problems.isEmpty()) "${times.size} of ${times.size} handled correctly; median ${r1(median)} s per request (slowest ${r1(times.max())} s). Answer to the question: \"${r5.text.take(120)}\""
                else problems.joinToString(" | "),
                mapOf("median_seconds" to r1(median), "max_seconds" to r1(times.max()), "seconds" to times.joinToString(", ") { r1(it).toString() }, "spoken_reply" to r5.speechHi))
            assertTrue(problems.joinToString(" | "), problems.isEmpty())
        }
    }

    @Test fun e_speechRecognition() = R.step("speech", "Speech recognition") {
        runBlocking {
            data class Clip(val file: String, val words: List<String>)
            val clips = if (phone) listOf(
                Clip("cmd_meet_distributor_pratham.wav", listOf("कल", "डिस्ट्रीब्यूटर", "मिलना")),
                Clip("cmd_remind_bank_priyamvada.wav", listOf("चार बजे", "बैंक")),
                Clip("cmd_doctor_pratham.wav", listOf("परसों", "दस बजे", "डॉक्टर")))
            else listOf(Clip("jfk.wav", listOf("country")))
            assumeTrue("speech fixtures were not copied to the device", clips.all { fixture(it.file) != null })
            val problems = ArrayList<String>(); val heard = ArrayList<String>()
            var audioSeconds = 0.0; var spent = 0.0
            for (c in clips) {
                val pcm = Audio.readWav(fixture(c.file)!!)
                audioSeconds += pcm.size / Audio.SAMPLE_RATE.toDouble()
                var text = ""
                spent += seconds { text = runBlocking { graph.ai.transcribeCommand(pcm).text } }
                heard += text
                if (c.words.any { !text.contains(it, ignoreCase = true) }) problems += "${c.file}: heard \"$text\", expected ${c.words}"
            }
            val rtf = spent / audioSeconds
            val verdict = when { problems.isNotEmpty() -> "fail"; !phone -> "info"; rtf <= 1.0 -> "pass"; else -> "slow" }
            R.record("speech", "Speech recognition", verdict,
                if (problems.isEmpty()) "${clips.size} of ${clips.size} clips correct; ${r1(spent)} s for ${r1(audioSeconds)} s of speech (${r1(rtf)}x real time, first clip includes loading the model). Heard: ${heard.joinToString(" / ")}"
                else problems.joinToString(" | "),
                mapOf("real_time_factor" to r1(rtf), "seconds" to r1(spent), "audio_seconds" to r1(audioSeconds)))
            assertTrue(problems.joinToString(" | "), problems.isEmpty())
        }
    }

    /** A recording goes in exactly as the recorder writes it (encrypted), and the background processor turns it into a report. */
    @Test fun f_meetingRecordingBecomesAReport() = R.step("meeting", "Meeting: recording to report") {
        runBlocking {
            val wav = fixture(if (phone) "meeting.wav" else "jfk.wav")
            assumeTrue("meeting fixture was not copied to the device", wav != null)
            val pcm = Audio.readWav(wav!!)
            val now = LocalDateTime.now()
            val audioSeconds = pcm.size / Audio.SAMPLE_RATE.toDouble()
            val id = graph.repo.saveMeeting(Meeting(title = "Acceptance run meeting", start = now, durationMinutes = 1, status = MeetingStatus.RECORDED, createdAt = now))
            val file = File(File(app.filesDir, "recordings").apply { mkdirs() }, "meeting-$id.pcm.enc")
            KeystoreCrypto.recordingOutput(file.outputStream().buffered()).use { it.write(Audio.floatToPcm16(pcm)) }
            graph.repo.saveMeeting(graph.repo.meeting(id)!!.copy(audioPath = file.path))
            try {
                val worker = TestListenableWorkerBuilder<MeetingProcessor>(app).setInputData(workDataOf("id" to id)).build()
                // On the phone the worker runs to completion. On an emulator the stand-in model may take
                // very long to write a report, so it is given 20 minutes and then stopped.
                val took = seconds { runBlocking {
                    if (phone) worker.doWork()
                    else kotlinx.coroutines.withTimeoutOrNull(20 * 60_000L) { worker.doWork() } ?: run { graph.ai.cancelGeneration() }
                } }
                val m = graph.repo.meeting(id)!!
                val note = graph.repo.meetingProgress(id)
                val report = MeetingReport.fromJson(m.reportJson)
                assertTrue("no transcript was produced (status ${m.status})", m.transcript.isNotBlank())
                val problems = ArrayList<String>()
                if (phone) {
                    if (m.status != MeetingStatus.COMPLETED || report == null) problems += "no report (status ${m.status})"
                    if (!m.transcript.contains("सोमवार")) problems += "transcript misses what was said: ${m.transcript.take(160)}"
                    val text = report?.english(m.title, m.start, 1, "").orEmpty()
                    if (!(text.contains("Monday", true) && text.contains("Thursday", true))) problems += "report misses the dispatch decision"
                    if (devanagari.containsMatchIn(report?.summary.orEmpty())) problems += "report is not in English"
                }
                val ratio = took / audioSeconds
                val verdict = when { problems.isNotEmpty() -> "fail"; !phone -> "info"; ratio <= 4.0 -> "pass"; else -> "slow" }
                R.record("meeting", "Meeting: recording to report", verdict,
                    if (problems.isEmpty()) "${r1(audioSeconds)} s recording processed in ${r1(took)} s (${r1(ratio)}x its length), status ${m.status.label}, ${report?.decisions?.size ?: 0} decision(s), ${report?.actionItems?.size ?: 0} action item(s). Transcript starts: \"${m.transcript.take(100)}\""
                    else problems.joinToString(" | "),
                    mapOf("processing_ratio" to r1(ratio), "seconds" to r1(took), "audio_seconds" to r1(audioSeconds), "windows_done_samples" to note.first))
                assertTrue(problems.joinToString(" | "), problems.isEmpty())
            } finally {
                graph.repo.meeting(id)?.let { graph.repo.deleteMeeting(it) }; file.delete()
                graph.repo.reports.let { }       // reports of the run are removed below
                graph.repo.latestReport(ReportType.MEETING, now.toLocalDate())?.takeIf { it.refId == id }?.let { graph.repo.deleteReport(it.id) }
            }
        }
    }

    @Test fun g_microphoneAndRecordingService() = R.step("microphone", "Microphone and meeting recorder") {
        grant(Manifest.permission.RECORD_AUDIO); grant(Manifest.permission.POST_NOTIFICATIONS)
        runBlocking {
            val now = LocalDateTime.now()
            val id = graph.repo.saveMeeting(Meeting(title = "Acceptance run recording", start = now, createdAt = now))
            // The recorder may only start while the app is on screen, as in real use.
            ActivityScenario.launch(MainActivity::class.java).use {
                delay(1500)
                MeetingRecordingService.start(app, id)
                var waited = 0
                while (!MeetingRecordingService.state.value.recording && MeetingRecordingService.state.value.error == null && waited < 100) { delay(100); waited++ }
                val started = MeetingRecordingService.state.value
                if (!started.recording) {
                    graph.repo.meeting(id)?.let { graph.repo.deleteMeeting(it) }
                    assumeTrue("the microphone could not be opened here: ${started.error}", !phone)
                    R.record("microphone", "Microphone and meeting recorder", "info", "No microphone available: ${started.error}")
                    return@runBlocking
                }
                val shown = app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == Notifications.ID_RECORDING }
                delay(5000)
                MeetingRecordingService.stop(app)
                waited = 0
                while (MeetingRecordingService.state.value.recording && waited < 150) { delay(100); waited++ }
                delay(500)
                WorkManager.getInstance(app).cancelUniqueWork("meeting-$id")
                val m = graph.repo.meeting(id)!!
                val file = File(m.audioPath ?: "")
                assertTrue("the recording file was not written", file.isFile && file.length() > 1024)
                val raw = file.readBytes()
                val pcm = Audio.pcm16ToFloat(KeystoreCrypto.recordingInput(file.inputStream().buffered()).use { it.readBytes() })
                val secs = pcm.size / Audio.SAMPLE_RATE.toDouble()
                val level = Audio.rms(pcm, 0, pcm.size)
                assertTrue("about 5 s should have been captured, got ${r1(secs)} s", secs in 3.0..9.0)
                assertTrue("the visible recording notification was not shown", shown)
                if (phone) assertTrue("the microphone delivered only silence", level > 0.00002f)
                R.record("microphone", "Microphone and meeting recorder", "pass",
                    "Recorded ${r1(secs)} s through the recording service with its notification visible; the file on disk is encrypted (${raw.size / 1024} KB) and decrypts to audio at level ${"%.5f".format(level)}.",
                    mapOf("seconds" to r1(secs), "rms" to level.toDouble(), "notification" to shown))
                graph.repo.deleteMeeting(m); file.delete()
            }
        }
    }

    @Test fun h_hindiVoice() = R.step("voice", "Hindi voice") {
        runBlocking {
            val status = graph.speaker.status()
            val available = status.systemHindiOffline || status.bundledVoice != null
            var spoke = false; var took = 0.0
            if (available) took = seconds { spoke = runBlocking { graph.speaker.speak("नमस्ते। यह आवाज़ की जाँच है।") } }
            if (phone) { assertTrue("no offline Hindi voice: install the built-in voice or add one in the phone's settings", available); assertTrue("speaking failed", spoke) }
            R.record("voice", "Hindi voice", if (available && spoke) "pass" else if (phone) "fail" else "info",
                "In use: ${status.using}. Phone's own offline Hindi voice: ${if (status.systemHindiOffline) "yes" else "no"}; built-in voice installed: ${if (status.bundledVoice != null) "yes" else "no"}." +
                    if (spoke) " A test sentence was spoken in ${r1(took)} s (listen for it)." else "",
                mapOf("system_hindi" to status.systemHindiOffline, "bundled" to (status.bundledVoice != null), "seconds" to r1(took)))
        }
    }

    /** The real path: system alarm -> broadcast receiver -> briefing built, saved and notified; and a reminder. */
    @Test fun i_briefingAndReminderArriveOnTime() = R.step("alarms", "Briefing and reminder delivered by system alarm") {
        grant(Manifest.permission.POST_NOTIFICATIONS)
        runBlocking {
            val before = graph.settings.get()
            var target = LocalDateTime.now().plusSeconds(75).withSecond(0).withNano(0)
            if (Duration.between(LocalDateTime.now(), target).seconds < 40) target = target.plusMinutes(1)
            val reminderId = graph.repo.saveReminder(Reminder(title = "Acceptance run reminder", at = target))
            graph.settings.update { it.copy(aiRecommendations = false, speakBriefing = false, speakReminders = false,
                planner = it.planner.copy(morningBriefingTime = target.toLocalTime(), eveningReviewTime = LocalTime.of(23, 59)),
                automation = it.automation.copy(lastBriefingDate = null)) }
            graph.scheduler.scheduleAll()
            try {
                var briefingAt: LocalDateTime? = null; var reminderAt: LocalDateTime? = null
                val deadline = target.plusSeconds(150)
                while (LocalDateTime.now().isBefore(deadline) && (briefingAt == null || reminderAt == null)) {
                    delay(1000)
                    if (briefingAt == null && graph.settings.get().automation.lastBriefingDate == LocalDate.now()) briefingAt = LocalDateTime.now()
                    if (reminderAt == null && graph.repo.allReminders().firstOrNull { it.id == reminderId }?.lastFired != null) reminderAt = LocalDateTime.now()
                }
                val notified = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id }
                assertNotNull("the briefing alarm did not fire within 150 s of its time", briefingAt)
                assertNotNull("the reminder alarm did not fire within 150 s of its time", reminderAt)
                assertTrue("the briefing was not saved", graph.repo.latestReport(ReportType.BRIEFING, LocalDate.now()) != null)
                assertTrue("no briefing notification is showing", Notifications.ID_BRIEFING in notified)
                val lateB = Duration.between(target, briefingAt).seconds; val lateR = Duration.between(target, reminderAt).seconds
                R.record("alarms", "Briefing and reminder delivered by system alarm", if (maxOf(lateB, lateR) <= 20 || !phone) "pass" else "slow",
                    "Set for ${target.toLocalTime()}: briefing arrived ${lateB} s after, reminder ${lateR} s after; both notifications shown. Exact alarms allowed: ${graph.scheduler.canUseExactAlarms()}.",
                    mapOf("briefing_delay_s" to lateB, "reminder_delay_s" to lateR, "exact_alarms" to graph.scheduler.canUseExactAlarms()))
            } finally {
                graph.repo.allReminders().firstOrNull { it.id == reminderId }?.let { graph.repo.deleteReminder(it) }
                graph.settings.update { it.copy(aiRecommendations = before.aiRecommendations, planner = it.planner.copy(morningBriefingTime = before.planner.morningBriefingTime,
                    eveningReviewTime = before.planner.eveningReviewTime), automation = it.automation.copy(lastBriefingDate = before.automation.lastBriefingDate)) }
                graph.scheduler.scheduleAll()
                app.getSystemService(NotificationManager::class.java).cancelAll()
            }
        }
    }

    @Test fun j_everyScreenOpens() = R.step("screens", "Every screen opens") {
        grant(Manifest.permission.POST_NOTIFICATIONS)
        val shots = File(R.dir, "screens").apply { mkdirs() }
        // A text that only that screen shows.
        val screens = listOf("dashboard" to "TODAY'S PRIORITIES", "assistant" to "Message", "planner" to "SCHEDULE", "tasks" to "Commitments",
            "meetings" to "MEETING MODE", "memory" to "Remember", "projects" to "Project", "reports" to "LAST 7 DAYS", "goals" to "Goal", "settings" to "DAILY SCHEDULE")
        val opened = ArrayList<String>()
        fun shot(name: String) = runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bmp ->
                FileOutputStream(File(shots, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(120_000) { compose.onAllNodesWithText("TODAY'S PRIORITIES").fetchSemanticsNodes().isNotEmpty() }
            screens.forEachIndexed { i, (route, marker) ->
                compose.onNodeWithTag("menu").performClick()
                compose.waitUntil(30_000) { runCatching { compose.onNodeWithTag("drawer-$route").fetchSemanticsNode(); true }.getOrDefault(false) }
                compose.onNodeWithTag("drawer-$route").performClick()
                compose.waitUntil(60_000) { compose.onAllNodesWithText(marker).fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                shot("%02d-%s".format(i + 1, route)); opened += route
            }
            // From Settings into the model manager, and the evening review from the dashboard.
            compose.onAllNodesWithText("AI models: install, replace, remove")[0].performClick()
            compose.waitUntil(60_000) { compose.onAllNodesWithText("STORAGE").fetchSemanticsNodes().isNotEmpty() }
            shot("11-models"); opened += "models"
        }
        assertEquals(11, opened.size)
        R.record("screens", "Every screen opens", "pass", "Opened ${opened.joinToString(", ")}; a screenshot of each is in the report folder.", mapOf("count" to opened.size))
    }

    @Test fun k_nothingLeavesTheDevice() = R.step("isolation", "Network isolation with all models installed") {
        runBlocking {
            graph.settings.update { it.copy(offlineLock = true) }
            val result = NetworkIsolation.run(graph)
            R.record("isolation", "Network isolation with all models installed", if (result.passed) "pass" else "fail",
                "Bytes sent ${result.bytesSent}, received ${result.bytesReceived}. " + result.steps.joinToString("; ") { "${it.name}: ${if (it.ok) "ok" else "FAILED " + it.detail}" },
                mapOf("bytes_sent" to result.bytesSent, "bytes_received" to result.bytesReceived))
            assertTrue(result.text(), result.passed)
        }
    }

    @Test fun l_memoryIsGivenBack() = R.step("memory", "Memory use and release") {
        runBlocking {
            fun pssMb(): Long { val mi = Debug.MemoryInfo(); Debug.getMemoryInfo(mi); return mi.totalPss / 1024L }
            graph.ai.withLlm("Acceptance") { it.countTokens("warm") }
            val loaded = pssMb()
            graph.ai.release(); System.gc(); delay(1500)
            val released = pssMb()
            val pm = app.getSystemService(PowerManager::class.java)
            val ok = released < loaded || released < 600
            R.record("memory", "Memory use and release", when { !ok -> "fail"; !phone -> "info"; loaded <= 5500 -> "pass"; else -> "slow" },
                "With the language model loaded the app uses $loaded MB; after release $released MB. Thermal status at the end of the run: ${pm.currentThermalStatus} (0 = none, 3 = severe).",
                mapOf("pss_loaded_mb" to loaded, "pss_released_mb" to released, "thermal_end" to pm.currentThermalStatus))
            assertTrue("models were not released: $loaded MB -> $released MB", ok)
        }
    }
}
