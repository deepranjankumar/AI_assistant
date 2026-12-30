package com.deepranjan.ai

import com.deepranjan.ai.assist.AssistActivity
import org.junit.Assert.assertNull
import com.deepranjan.ai.agent.AndroidContacts
import com.deepranjan.ai.agent.MessageInbox
import com.deepranjan.ai.agent.MessageListener
import com.deepranjan.ai.agent.PhoneDialer
import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.NameMatcher
import com.deepranjan.ai.core.agent.WakeCapture
import com.deepranjan.ai.core.agent.WakeDecision
import com.deepranjan.ai.core.agent.WakeGate
import com.deepranjan.ai.engine.WhisperModel
import com.deepranjan.ai.voice.WakeWordService
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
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
import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.core.device.HeatPolicy
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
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
        val routes = listOf("dashboard", "assistant", "planner", "tasks", "meetings", "memory", "projects", "reports", "goals", "settings")
        val opened = ArrayList<String>()
        var blank = 0
        fun shot(name: String) = runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bmp ->
                // A display that cannot be captured (an emulator without a graphics card) gives an all-black picture.
                val probe = (1..9).map { bmp.getPixel(bmp.width * it / 10, bmp.height * it / 10) }
                if (probe.all { it == probe[0] }) blank++
                FileOutputStream(File(shots, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }
        }
        /** What is on the screen right now, for the report when a screen does not appear. */
        fun visibleText() = runCatching {
            compose.onAllNodes(SemanticsMatcher("has text") { it.config.contains(SemanticsProperties.Text) })
                .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text].map { t -> t.text } }.filter { it.isNotBlank() }.take(12).joinToString(" | ")
        }.getOrDefault("")
        fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
            try { compose.waitUntil(timeoutMs) { runCatching(condition).getOrDefault(false) } }
            catch (e: Throwable) { throw AssertionError("$what did not appear within ${timeoutMs / 1000} s. Opened so far: $opened. On screen: ${visibleText()}") }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("The dashboard", 120_000) { compose.onAllNodesWithTag("screen-dashboard").fetchSemanticsNodes().isNotEmpty() }
            routes.forEachIndexed { i, route ->
                compose.onNodeWithTag("menu").performClick()
                waitFor("The menu entry for '$route'", 30_000) { compose.onNodeWithTag("drawer-$route").assertIsDisplayed(); true }
                compose.onNodeWithTag("drawer-$route").performClick()
                waitFor("The '$route' screen", 60_000) { compose.onAllNodesWithTag("screen-$route").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                shot("%02d-%s".format(i + 1, route)); opened += route
            }
            // From Settings into the model manager.
            compose.onAllNodesWithText("AI models: install, replace, remove")[0].performScrollTo().performClick()
            waitFor("The 'models' screen", 60_000) { compose.onAllNodesWithTag("screen-models").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            shot("11-models"); opened += "models"
        }
        assertEquals(11, opened.size)
        R.record("screens", "Every screen opens", "pass", "Opened ${opened.joinToString(", ")}. " +
            (if (blank >= opened.size) "Screenshots are blank: this device's display cannot be captured (normal on an emulator without a graphics card)."
            else "A screenshot of each is in the report folder."), mapOf("count" to opened.size, "blank_screenshots" to blank))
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

    // ------------------------------------------------------------------ phone actions and "Hey Deep"

    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)).use { it.readBytes().toString(Charsets.UTF_8) }

    /** A dialler that only writes down what would have been called. The acceptance run never places a real call. */
    private class RecordingDialer : PhoneDialer {
        val dialled = ArrayList<String>()
        override fun allowed() = true
        override fun call(number: String): Boolean { dialled += number; return true }
    }

    @Test fun m_callingByName() = R.step("calls", "Calling a contact by name (dry run, nothing is dialled)") {
        grant(Manifest.permission.READ_CONTACTS)
        runBlocking {
            val agent = graph.deviceAgent
            val realDialer = agent.dialer
            val before = graph.settings.get()
            val recorder = RecordingDialer()
            var added: String? = null
            try {
                var contacts = agent.contacts.all().filter { it.phones.isNotEmpty() }
                if (contacts.isEmpty() && !phone) {
                    // An emulator has no contacts: add one for the duration of the check.
                    shell("content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:")
                    val id = Regex("_id=(\\d+)").findAll(shell("content query --uri content://com.android.contacts/raw_contacts --projection _id")).lastOrNull()?.groupValues?.get(1)
                    assertNotNull("could not create a test contact", id)
                    shell("content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:Papa")
                    shell("content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:5550100")
                    added = id
                    delay(1500)
                    agent.contacts = AndroidContacts(app)          // a fresh reader, without the 30-second cache
                    contacts = agent.contacts.all().filter { it.phones.isNotEmpty() }
                }
                if (contacts.isEmpty()) {
                    R.record("calls", "Calling a contact by name (dry run, nothing is dialled)", "info", "There are no contacts with a phone number on this device, so there was nothing to look up.")
                    return@runBlocking
                }
                // A contact whose name no other contact resembles, so the answer is unambiguous.
                val target = contacts.firstOrNull { c -> NameMatcher.unique(NameMatcher.rank(c.name, contacts))?.contact == c } ?: contacts.first()
                agent.dialer = recorder
                graph.settings.update { it.copy(phoneActions = true, askBeforeCalling = false) }
                val t = seconds { runBlocking { graph.assistant.handle("call ${target.name}", viaVoice = false) } }
                val ok = recorder.dialled == listOf(target.phones.first())
                val canCall = app.checkSelfPermission(Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val telephony = app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY)
                R.record("calls", "Calling a contact by name (dry run, nothing is dialled)", if (ok) "pass" else "fail",
                    "${contacts.size} contact(s) with a number can be found by name. \"call <a contact>\" resolved to the right number in ${r1(t)} s; the call itself was not placed. " +
                        "Permission to place calls: ${if (canCall) "granted" else "not granted yet (Settings > Phone actions)"}. This device can make calls: $telephony.",
                    mapOf("contacts" to contacts.size, "resolved" to ok, "call_permission" to canCall, "telephony" to telephony))
                assertTrue("the spoken name did not lead to that contact's number", ok)
            } finally {
                agent.dialer = realDialer
                graph.settings.update { it.copy(phoneActions = before.phoneActions, askBeforeCalling = before.askBeforeCalling) }
                agent.cancelPending()
                added?.let { shell("content delete --uri content://com.android.contacts/raw_contacts --where _id=$it"); agent.contacts = AndroidContacts(app) }
            }
        }
    }

    @Test fun n_messageIsReadAndAnsweredOnlyAfterYes() = R.step("messages", "Messages: read, draft a reply, send only after yes") {
        grant(Manifest.permission.POST_NOTIFICATIONS)
        val component = "${app.packageName}/${MessageListener::class.java.name}"
        val hadAccess = MessageInbox.allowed()
        val before = runBlocking { graph.settings.get() }
        val nm = app.getSystemService(NotificationManager::class.java)
        var received: String? = null
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { received = android.app.RemoteInput.getResultsFromIntent(i)?.getCharSequence("reply_text")?.toString() }
        }
        try {
            // Notification access is what the user grants on a system screen; here it is switched on for the check and put back.
            if (!hadAccess) shell("cmd notification allow_listener $component")
            runBlocking {
                var waited = 0
                while (!MessageInbox.allowed() && waited < 50) { delay(200); waited++ }
                assertTrue("notification access could not be switched on", MessageInbox.allowed())
                // A stand-in chat message, posted by this app and built exactly like a messenger's: a conversation with a reply box.
                graph.settings.update { it.copy(phoneActions = true, messageApps = it.messageApps + "," + app.packageName) }
                delay(500)
                androidx.core.content.ContextCompat.registerReceiver(app, receiver, android.content.IntentFilter("com.deepranjan.ai.ACCEPTANCE_REPLY"), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
                val reply = android.app.PendingIntent.getBroadcast(app, 7200, android.content.Intent("com.deepranjan.ai.ACCEPTANCE_REPLY").setPackage(app.packageName),
                    android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
                val sender = android.app.Person.Builder().setName("Acceptance Sharma").build()
                val style = android.app.Notification.MessagingStyle(android.app.Person.Builder().setName("Me").build())
                    .addMessage("Kal ki meeting kitne baje rakhni hai?", System.currentTimeMillis(), sender)
                val note = android.app.Notification.Builder(app, Notifications.CH_REMINDER).setSmallIcon(android.R.drawable.stat_notify_chat).setStyle(style)
                    .addAction(android.app.Notification.Action.Builder(null, "Reply", reply).addRemoteInput(android.app.RemoteInput.Builder("reply_text").build()).build()).build()
                nm.notify(7200, note)
                waited = 0
                while (graph.deviceAgent.messages.recent().none { it.sender == "Acceptance Sharma" } && waited < 50) { delay(200); waited++ }
                val seen = graph.deviceAgent.messages.recent().firstOrNull { it.sender == "Acceptance Sharma" }
                assertNotNull("the message notification was not seen by the app", seen)

                val read = graph.assistant.handle("read my last message", viaVoice = false)
                assertTrue(read.text, read.text.contains("Acceptance Sharma") && read.text.contains("kitne baje"))

                var draftSeconds = 0.0
                lateinit var asked: com.deepranjan.ai.ai.AssistantReply
                draftSeconds = seconds { asked = runBlocking { graph.assistant.handle("reply him that kal shaam 5 baje", viaVoice = false) } }
                assertTrue("it must ask before sending: ${asked.text}", asked.needsConfirmation)
                delay(1500)
                assertNull("nothing may be sent before the yes", received)
                val draft = Regex("My reply on [^:]*:\\s*\"(.*?)\"\\s*Send it", RegexOption.DOT_MATCHES_ALL).find(asked.text)?.groupValues?.get(1).orEmpty()

                val sent = graph.assistant.handle("yes", viaVoice = false)
                waited = 0
                while (received == null && waited < 50) { delay(200); waited++ }
                assertTrue("the approved reply did not arrive: ${sent.text}", received != null && received == draft && draft.isNotBlank())
                val sensible = draft.contains("5") || draft.contains("paanch", true) || draft.contains("पाँच")
                R.record("messages", "Messages: read, draft a reply, send only after yes",
                    when { !phone -> "info"; !sensible -> "fail"; draftSeconds <= 20 -> "pass"; else -> "slow" },
                    "A chat notification was read, a reply was drafted in ${r1(draftSeconds)} s (\"${draft.take(80)}\"), nothing was sent until \"yes\", " +
                        "and after it exactly that text went out through the notification's reply box. " + (if (hadAccess) "Notification access was already on." else "Notification access was switched on for this check and off again."),
                    mapOf("draft_s" to r1(draftSeconds), "draft" to draft, "delivered" to received.orEmpty(), "had_access" to hadAccess))
                if (phone) assertTrue("the reply does not say what was asked: $draft", sensible)
            }
        } finally {
            nm.cancel(7200)
            runCatching { app.unregisterReceiver(receiver) }
            runBlocking { graph.settings.update { it.copy(phoneActions = before.phoneActions, messageApps = before.messageApps) } }
            graph.deviceAgent.cancelPending()
            if (!hadAccess) shell("cmd notification disallow_listener $component")
        }
    }

    @Test fun o_heyDeep() = R.step("wake", "\"Hey Deep\": heard, other speech ignored, listener runs") {
        grant(Manifest.permission.RECORD_AUDIO); grant(Manifest.permission.POST_NOTIFICATIONS)
        runBlocking {
            val file = graph.models.primaryFile(WakeWordService.WAKE_MODEL_ID)
            if (file == null) {
                // Hands-free listening is optional; without its model there is nothing to check.
                R.record("wake", "\"Hey Deep\": heard, other speech ignored, listener runs", "info",
                    "Not checked: the optional \"Wake words\" model is not installed. It is needed only for hands-free \"Hey Deep\"; the assistant button works without it. " +
                        "To include it: scripts/install-models.sh --only wake-tiny --push (or in the app, Settings > AI models), then run again.")
                return@runBlocking
            }
            val tiny = WhisperModel.load(file)
            var checkMs = 0L; var checks = 0
            suspend fun listen(pcm: FloatArray): List<FloatArray> {
                val capture = WakeCapture { head ->
                    val t0 = System.nanoTime()
                    val heard = tiny.transcribe(head, language = "en", threads = 2, shortAudio = true, prompt = WakeGate.PROMPT, maxTokens = 12).text
                    checkMs += (System.nanoTime() - t0) / 1_000_000; checks++
                    WakeGate.matches(heard)
                }
                val out = ArrayList<FloatArray>(); var i = 0
                while (i + 320 <= pcm.size) { capture.feed(pcm.copyOfRange(i, i + 320))?.let { out += it }; i += 320 }
                return out
            }
            val wake = fixture("wake_call_papa_pratham.wav")
            val other = listOfNotNull(fixture("cmd_meet_distributor_pratham.wav"), fixture("cmd_doctor_pratham.wav"), fixture("meeting.wav"))
            assumeTrue("speech samples were not copied to the device", wake != null && other.isNotEmpty())
            val caught: List<FloatArray>; var falseAlarms = 0
            try {
                caught = listen(Audio.readWav(wake!!))
                for (f in other) falseAlarms += listen(Audio.readWav(f)).size
            } finally { tiny.close() }
            val perCheck = checkMs / checks.coerceAtLeast(1)
            // With the production speech model the whole chain is checked: the request after the wake words must be understood.
            var understood = "not checked on an emulator (the stand-in speech model does not know Hindi)"
            var chainOk = true
            if (phone && caught.isNotEmpty()) {
                val heard = graph.ai.transcribeCommand(caught.first()).text
                val d = WakeDecision.decide(heard, caught.first().size / 16000f)
                val cmd = (d as? WakeDecision.Result.Request)?.let { DeviceCommandParser.parse(it.text) }
                chainOk = cmd is DeviceCommand.Call
                understood = "heard \"$heard\" -> ${if (chainOk) "call " + (cmd as DeviceCommand.Call).who else "not understood as the call it was"}"
            }
            // The listening service itself: starts from the open app, shows its notification, holds the microphone, stops.
            var serviceOk = false; var serviceNote = ""
            ActivityScenario.launch(MainActivity::class.java).use {
                delay(1500)
                WakeWordService.start(app)
                var waited = 0
                while (!WakeWordService.state.value.running && waited < 150) { delay(200); waited++ }
                val running = WakeWordService.state.value.running
                val shown = app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == Notifications.ID_LISTENING }
                delay(4000)
                serviceNote = WakeWordService.state.value.status
                WakeWordService.stop(app)
                waited = 0
                while (WakeWordService.state.value.running && waited < 50) { delay(200); waited++ }
                serviceOk = running && shown && !WakeWordService.state.value.running
            }
            val ok = caught.size == 1 && falseAlarms == 0 && serviceOk && chainOk
            R.record("wake", "\"Hey Deep\": heard, other speech ignored, listener runs",
                when { !ok -> "fail"; !phone -> "info"; perCheck <= 700 -> "pass"; else -> "slow" },
                "A recorded \"Hey Deep, call papa\" was ${if (caught.size == 1) "noticed" else "NOT noticed"}; ${other.size} recordings of other speech caused $falseAlarms false wake-up(s); " +
                    "each check of an utterance start took $perCheck ms. Request after the wake words: $understood. " +
                    "Listening service: ${if (serviceOk) "started with its notification visible and stopped cleanly" else "did NOT run correctly ($serviceNote)"}. " +
                    "A live voice through the microphone is not part of this check: say \"Hey Deep\" yourself to try it.",
                mapOf("noticed" to (caught.size == 1), "false_alarms" to falseAlarms, "check_ms" to perCheck, "service" to serviceOk, "chain" to chainOk))
            assertTrue("wake words: noticed ${caught.size}, false alarms $falseAlarms, service $serviceOk ($serviceNote), chain $chainOk", ok)
        }
    }

    @Test fun p_assistantButton() = R.step("assistant-button", "Opens as the phone's assistant (button or gesture)") {
        grant(Manifest.permission.RECORD_AUDIO)
        val role = "android.app.role.ASSISTANT"
        val holders = shell("cmd role get-role-holders $role").trim()
        val wasOurs = holders.split(';', '\n', ' ').any { it.trim() == app.packageName }
        val title = "Opens as the phone's assistant (button or gesture)"
        try {
            runBlocking {
                if (!wasOurs) shell("cmd role add-role-holder $role ${app.packageName}")
                var waited = 0
                while (!shell("cmd role get-role-holders $role").contains(app.packageName) && waited < 30) { delay(500); waited++ }
                val holds = shell("cmd role get-role-holders $role").contains(app.packageName)
                val pm = app.packageManager
                val handlesAssist = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_ASSIST), 0).any { it.activityInfo.packageName == app.packageName }
                val handlesHeadset = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_VOICE_COMMAND), 0).any { it.activityInfo.packageName == app.packageName }
                if (!holds) {
                    R.record("assistant-button", title, if (phone) "fail" else "info", "The app could not be made the phone's assistant app from here (${holders.ifBlank { "no holder" }}). Choose it by hand: Settings > Phone actions > Choose.")
                    assertTrue("the assistant role could not be given to the app", !phone); return@runBlocking
                }
                delay(1500)
                suspend fun opened(since: Long, seconds: Int): Boolean { var w = 0; while (AssistActivity.lastStarted < since && w < seconds * 5) { delay(200); w++ }; return AssistActivity.lastStarted >= since }
                // 1. The assistant key, which is what a long press or the gesture sends on most phones.
                var t0 = System.currentTimeMillis()
                shell("input keyevent KEYCODE_ASSIST")
                var how = "the assistant key"
                var ok = opened(t0, if (phone) 10 else 40)
                if (!ok) {
                    // 2. Asking the system directly to show the assistant, which is what the gesture ends up doing.
                    t0 = System.currentTimeMillis()
                    shell("cmd voiceinteraction show")
                    how = "the system's \"show assistant\" request (the assistant key itself did nothing on this device)"
                    ok = opened(t0, if (phone) 10 else 40)
                }
                val ms = AssistActivity.lastStarted - t0
                // It must stay up and listen (not flash and vanish when the system's session steps back), and then,
                // with nobody speaking, close by itself.
                var stayed = false; var closedAfter = -1
                if (ok) {
                    var w = 0
                    while (!AssistActivity.showing && w < (if (phone) 25 else 300)) { delay(200); w++ }
                    delay(2500)
                    stayed = AssistActivity.showing
                    w = 0
                    while (AssistActivity.showing && w < (if (phone) 45 else 240)) { delay(1000); w++ }
                    if (!AssistActivity.showing) closedAfter = w + 3
                    ok = stayed && closedAfter >= 0
                }
                R.record("assistant-button", title, when { !ok -> "fail"; !phone -> "info"; ms <= 1500 -> "pass"; else -> "slow" },
                    if (ok) "With the app set as the digital assistant, $how opened the listening sheet in $ms ms; it stayed up listening and, with nobody speaking, closed by itself after about $closedAfter s. Also registered for the assist action: $handlesAssist; for a headset's voice button: $handlesHeadset. " +
                        (if (wasOurs) "The app already was the phone's assistant." else "The previous assistant (${holders.ifBlank { "none" }}) was put back afterwards: choose Deepranjan AI yourself in Settings > Phone actions.")
                    else if (AssistActivity.lastStarted >= t0) "The listening sheet opened but ${if (!stayed) "did not stay on screen" else "did not close by itself"}."
                    else "The app was set as the digital assistant, but neither the assistant key nor the system's request opened it.",
                    mapOf("opened" to ok, "open_ms" to ms, "assist_action" to handlesAssist, "voice_command" to handlesHeadset, "was_default" to wasOurs))
                assertTrue("the assistant sheet did not open, stay and close as it should", ok)
            }
        } finally {
            if (!wasOurs) {
                shell("cmd role remove-role-holder $role ${app.packageName}")
                holders.split(';', '\n', ' ').map { it.trim() }.filter { it.isNotEmpty() && it != app.packageName }.forEach { shell("cmd role add-role-holder $role $it") }
            }
        }
    }

    // ------------------------------------------------------------------ heat protection

    /**
     * The phone is told to report a battery temperature above the limit while the language model is
     * writing. Only the reported number changes (the same switch Android's own battery tests use);
     * nothing is heated, and the real reading is put back at the end.
     */
    @Test fun q_heatStopsTheAi() = R.step("heat", "Heat protection: the AI stops at the temperature limit") {
        val title = "Heat protection: the AI stops at the temperature limit"
        assumeTrue("no language model is installed", runBlocking { graph.ai.llmAvailable() })
        grant(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        fun notice(): String? = nm.activeNotifications.firstOrNull { it.id == Notifications.ID_HEAT }?.notification?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        val before = runBlocking { graph.settings.get().heatLimitC }
        val limit = if (before > 0) before else HeatPolicy.DEFAULT_LIMIT_C
        val realC = graph.heat.read().batteryC
        suspend fun report(celsius: Int): Boolean {
            shell("dumpsys battery set temp ${celsius * 10}")
            var w = 0
            while (graph.heat.read().batteryC != celsius.toFloat() && w < 50) { delay(200); w++ }
            return graph.heat.read().batteryC == celsius.toFloat()
        }
        suspend fun refusedForHeat(): Boolean = runCatching { graph.ai.withLlm("Acceptance") { it.countTokens("warm") } }.exceptionOrNull() is DeviceTooHotException
        try {
            runBlocking {
                graph.settings.update { it.copy(heatLimitC = limit) }
                Notifications.cancel(app, Notifications.ID_HEAT)
                if (!report(limit - 10)) {
                    R.record("heat", title, "info", "Skipped: this device does not let a test change the battery temperature it reports (it shows ${graph.heat.read().batteryC} °C). The limit in force is $limit °C.")
                    return@runBlocking
                }
                graph.heat.isHot()                                        // a cool phone: nothing is held back
                // 1. The model is writing a long answer when the phone reaches the limit.
                val tokens = java.util.concurrent.atomic.AtomicInteger(0)
                val work = async(Dispatchers.Default) {
                    runCatching {
                        graph.ai.withLlm("Acceptance: heat") { llm ->
                            llm.generate(LlmRequest(listOf(LlmMessage.user("Count from one to four hundred in words, one number on each line.")), maxTokens = 700, temperature = 0.7f)) { tokens.incrementAndGet() }
                        }
                    }
                }
                var w = 0
                while (tokens.get() < 3 && !work.isCompleted && w < (if (phone) 120 else 1800)) { delay(500); w++ }
                assertTrue("the language model did not start writing (${tokens.get()} tokens)", tokens.get() >= 3 && !work.isCompleted)
                val hotAt = System.currentTimeMillis()
                assertTrue("the reported temperature did not change", report(limit + 1))
                val outcome = withTimeoutOrNull(if (phone) 30_000L else 240_000L) { work.await() }
                val stopMs = System.currentTimeMillis() - hotAt
                val written = tokens.get()
                val cut = outcome?.exceptionOrNull()
                val stoppedForHeat = cut is DeviceTooHotException
                delay(500)
                val unloaded = graph.ai.status.value.llmLoaded == null
                val told = notice()
                // 2. Still hot: nothing new starts, and the assistant says why.
                val refused = refusedForHeat()
                val reply = graph.assistant.handle("What should I do first today, and why?", viaVoice = false)
                val assistantSays = reply.text.contains("too hot") && devanagari.containsMatchIn(reply.speechHi)
                // 3. Two degrees cooler is not enough; four degrees cooler, it works again and says so.
                report(limit - 2)
                val stillRefused = refusedForHeat()
                report(limit - 4)
                val worksAgain = runCatching { graph.ai.withLlm("Acceptance") { it.countTokens("cool") } }.isSuccess
                w = 0
                while (notice() != "The phone has cooled down" && w < 45) { delay(1000); w++ }
                val toldCooled = notice() == "The phone has cooled down"

                val ok = stoppedForHeat && unloaded && told == "AI stopped: the phone is too hot" && refused && assistantSays && stillRefused && worksAgain && toldCooled
                val fast = stopMs <= 6_000
                R.record("heat", title, when { !ok -> "fail"; !phone -> "info"; fast -> "pass"; else -> "slow" },
                    "Limit $limit °C (real battery temperature before the test: ${realC ?: "not reported"} °C). While the model was writing (${written} tokens so far) the reported temperature was raised to ${limit + 1} °C: " +
                        (if (stoppedForHeat) "the work stopped after $stopMs ms" else if (outcome == null) "the work did NOT stop" else "the work ended, but not as a heat stop (${cut?.javaClass?.simpleName ?: "it finished normally"})") +
                        "; model unloaded: $unloaded; notification: ${told ?: "none"}. Still hot: new work refused: $refused, the assistant explains it in English and Hindi: $assistantSays. " +
                        "At ${limit - 2} °C still refused: $stillRefused; at ${limit - 4} °C works again: $worksAgain; \"cooled down\" notification: $toldCooled.",
                    mapOf("limit_c" to limit, "stop_ms" to stopMs, "stopped" to stoppedForHeat, "unloaded" to unloaded, "refused_while_hot" to refused, "works_again" to worksAgain, "tokens_before_stop" to written))
                assertTrue("heat protection did not behave as it should (see the report line)", ok)
            }
        } finally {
            shell("dumpsys battery reset")
            runBlocking { graph.settings.update { it.copy(heatLimitC = before) }; graph.ai.cancelGeneration(); delay(300); graph.heat.isHot() }
            Notifications.cancel(app, Notifications.ID_HEAT)
        }
    }
}
