package com.deepranjan.ai.ui

import com.deepranjan.ai.voice.WakeWordService
import com.deepranjan.ai.data.withPerson
import com.deepranjan.ai.data.withoutPerson
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.deepranjan.ai.App
import com.deepranjan.ai.ai.InstallState
import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.ai.ModelSpec
import com.deepranjan.ai.ai.ReviewResult
import com.deepranjan.ai.automation.AutomationRunner
import com.deepranjan.ai.core.meeting.ActionItem
import com.deepranjan.ai.core.meeting.deadlineDate
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.planning.BriefingBuilder
import com.deepranjan.ai.core.planning.BriefingRenderer
import com.deepranjan.ai.core.planning.DailyBriefing
import com.deepranjan.ai.core.review.ReviewAnswers
import com.deepranjan.ai.core.memory.Hit
import com.deepranjan.ai.core.security.WrongPasswordException
import com.deepranjan.ai.data.AppSettings
import com.deepranjan.ai.data.Report
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.meeting.MeetingProcessor
import com.deepranjan.ai.meeting.MeetingRecordingService
import com.deepranjan.ai.security.IsolationResult
import com.deepranjan.ai.security.NetworkIsolation
import com.deepranjan.ai.voice.MicrophonePermissionMissing
import com.deepranjan.ai.voice.SpokenReply
import com.deepranjan.ai.voice.TtsStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime

/** Everything the planner needs, gathered so the day's plan can be rebuilt whenever any of it changes. */
data class PlanInputs(
    val tasks: List<Task>, val goals: List<Goal>, val meetings: List<Meeting>, val routines: List<Routine>,
    val reminders: List<Reminder>, val settings: AppSettings
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val g = (app as App).graph
    private fun <T> kotlinx.coroutines.flow.Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    val settings = g.settings.flow.state(AppSettings())
    val tasks = g.repo.tasks.state(emptyList())
    val projects = g.repo.projects.state(emptyList())
    val goals = g.repo.goals.state(emptyList())
    val meetings = g.repo.meetings.state(emptyList())
    val memories = g.repo.memories.state(emptyList())
    val reminders = g.repo.reminders.state(emptyList())
    val routines = g.repo.routines.state(emptyList())
    val reports = g.repo.reports.state(emptyList())
    val decisions = g.repo.decisions.state(emptyList())
    val chat = g.repo.chat.state(emptyList())
    val aiStatus = g.ai.status
    val modelStates: StateFlow<Map<String, InstallState>> = g.models.states
    val customModels = g.models.custom
    val recording = MeetingRecordingService.state
    val micLevel = g.recorder.level

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    fun toast(text: String) { _messages.tryEmit(text) }

    /** Ticks once a minute so "due in..." and the schedule stay current while the app is open. */
    private val minute = flow { while (true) { emit(LocalDateTime.now()); delay(60_000) } }

    private val inputs = combine(
        combine(tasks, goals, meetings) { t, go, m -> Triple(t, go, m) },
        combine(routines, reminders, settings) { r, rem, s -> Triple(r, rem, s) }
    ) { a, b -> PlanInputs(a.first, a.second, a.third, b.first, b.second, b.third) }

    private val builder = BriefingBuilder()
    private fun build(i: PlanInputs, date: LocalDate, now: LocalDateTime): DailyBriefing =
        builder.build(date, now, i.settings.planner, i.tasks, i.goals, i.meetings, i.routines, i.reminders)

    /** Today's plan, recomputed from the saved records whenever they change. */
    val today: StateFlow<DailyBriefing?> = combine(inputs, minute) { i, now -> build(i, now.toLocalDate(), now) }.state(null)

    val planDate = MutableStateFlow(LocalDate.now())
    val plan: StateFlow<DailyBriefing?> = combine(inputs, planDate, minute) { i, d, now -> build(i, d, now) }.state(null)

    // ------------------------------------------------------------------ assistant

    val busy = MutableStateFlow(false)
    val partial = MutableStateFlow("")
    val listening = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    private var speakJob: Job? = null

    fun send(text: String, viaVoice: Boolean = false) {
        if (text.isBlank() || busy.value) return
        viewModelScope.launch {
            busy.value = true; partial.value = ""
            try {
                if (viaVoice && settings.value.speakReplies) answerAloud(text)
                else {
                    val reply = g.assistant.handle(text, viaVoice) { partial.value = it }
                    awaitingAnswer.value = reply.needsConfirmation && !reply.wantsWords
                    if (settings.value.speakReplies) speak(reply.speechHi)
                }
            } catch (e: Exception) {
                toast("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy.value = false; partial.value = ""
            }
        }
    }

    /** A spoken request: the answer is spoken sentence by sentence while it is still being written. Returns when it is written. */
    private suspend fun answerAloud(text: String) {
        val written = CompletableDeferred<Unit>()
        speakJob?.cancel()
        speakJob = viewModelScope.launch {
            try {
                SpokenReply.run(speak = { speaking.value = true; if (!g.speaker.speak(it)) noVoice() },
                    onReply = { awaitingAnswer.value = it.needsConfirmation && !it.wantsWords; written.complete(Unit) }) { sentence ->
                    g.assistant.handle(text, true, onSentence = sentence) { partial.value = it }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { toast("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
            } finally { speaking.value = false; written.complete(Unit) }
        }
        written.await()
    }

    private fun noVoice() = toast("No offline Hindi voice is available. Install one in Settings > AI models, or add a Hindi voice in the phone's text-to-speech settings.")

    fun listen() {
        if (listening.value || busy.value) return
        stopSpeaking()
        viewModelScope.launch {
            listening.value = true
            try {
                if (!g.ai.sttAvailable()) { toast("No speech recognition model is installed. Add one in Settings > AI models."); return@launch }
                // The models and the voice are made ready while the user is still speaking.
                g.scope.launch { g.ai.prepareToHear() }
                g.scope.launch { runCatching { g.speaker.prepare() } }
                val pcm = g.recorder.record(shortAnswer = awaitingAnswer.value)
                listening.value = false
                if (pcm.isEmpty()) { toast("I did not hear anything."); return@launch }
                busy.value = true
                val heard = try { g.ai.transcribeCommand(pcm).text } finally { busy.value = false }
                if (heard.isBlank()) toast("I could not make out the words. Please try again.") else send(heard, viaVoice = true)
            } catch (e: MicrophonePermissionMissing) {
                toast("Microphone permission is needed for voice input.")
            } catch (e: Exception) {
                toast(e.message ?: "Voice input failed")
            } finally {
                listening.value = false
            }
        }
    }

    /** Called when the Assistant screen opens, so the model is loaded before the first request. */
    fun warmUpAssistant() { if (!busy.value) viewModelScope.launch(Dispatchers.Default) { g.assistant.warmUp() } }

    fun stopListening() = g.recorder.stop()

    fun speak(textHi: String) {
        if (textHi.isBlank()) return
        speakJob?.cancel()
        speakJob = viewModelScope.launch {
            speaking.value = true
            try {
                if (!g.speaker.speak(textHi)) noVoice()
            } finally { speaking.value = false }
        }
    }

    /** Stops the voice, and the answer too when it is still being written. */
    fun stopSpeaking() { g.speaker.stop(); speakJob?.cancel(); speaking.value = false }
    fun cancelGeneration() = g.ai.cancelGeneration()
    /** The phone's temperature as the heat protection sees it, for the Settings screen. */
    fun heatNow(): String = com.deepranjan.ai.core.device.HeatPolicy.describe(g.heat.read()) + if (g.heat.stopped) " · the AI is stopped until the phone cools down" else ""
    fun clearChat() = launch { g.repo.clearChat() }

    private fun launch(block: suspend () -> Unit) { viewModelScope.launch { try { block() } catch (e: Exception) { toast(e.message ?: e.javaClass.simpleName) } } }
    private fun changed() = viewModelScope.launch { g.scheduler.scheduleReminders() }

    // ------------------------------------------------------------------ records

    fun saveTask(t: Task) = launch { g.repo.saveTask(t) }
    fun deleteTask(t: Task) = launch { g.repo.deleteTask(t) }
    fun toggleTask(t: Task) = launch { if (t.isOpen) g.repo.completeTask(t, LocalDateTime.now()) else g.repo.reopenTask(t) }
    fun saveProject(p: Project) = launch { g.repo.saveProject(p) }
    fun deleteProject(p: Project) = launch { g.repo.deleteProject(p) }
    fun saveGoal(x: Goal) = launch { g.repo.saveGoal(x) }
    fun deleteGoal(x: Goal) = launch { g.repo.deleteGoal(x) }
    fun saveMeeting(m: Meeting) = launch { g.repo.saveMeeting(m) }
    fun deleteMeeting(m: Meeting) = launch { m.audioPath?.let { java.io.File(it).delete() }; g.repo.deleteMeeting(m) }
    fun saveReminder(r: Reminder) = launch { g.repo.saveReminder(r); changed() }
    fun deleteReminder(r: Reminder) = launch { g.repo.deleteReminder(r); changed() }
    fun saveRoutine(r: Routine) = launch { g.repo.saveRoutine(r) }
    fun deleteRoutine(r: Routine) = launch { g.repo.deleteRoutine(r) }
    fun deleteReport(id: Long) = launch { g.repo.deleteReport(id) }
    fun saveDecision(d: Decision) = launch { g.repo.saveDecision(d) }
    fun deleteDecision(d: Decision) = launch { g.repo.deleteDecision(d) }

    fun addMemory(kind: MemoryKind, text: String) = launch {
        g.repo.addMemory(kind, text, Source.USER, confirmed = true, now = LocalDateTime.now())
        withContext(Dispatchers.Default) { runCatching { g.memory.indexPending() } }
    }
    fun updateMemory(m: MemoryItem) = launch {
        g.repo.updateMemory(m, LocalDateTime.now())
        withContext(Dispatchers.Default) { runCatching { g.memory.indexPending() } }
    }
    fun deleteMemory(id: Long) = launch { g.repo.deleteMemory(id) }

    val memoryHits = MutableStateFlow<List<Hit<MemoryItem>>?>(null)
    fun searchMemory(query: String) {
        if (query.isBlank()) { memoryHits.value = null; return }
        launch { memoryHits.value = g.memory.search(query, k = 20) }
    }

    // ------------------------------------------------------------------ plan

    fun speakPlan(b: DailyBriefing) = speak(BriefingRenderer.hindi(b))
    fun saveBriefing(date: LocalDate) = launch { g.planner.generateAndSave(date); toast("Plan saved to Reports.") }
    fun addRecommendations(date: LocalDate) = launch {
        val r = g.repo.latestReport(ReportType.BRIEFING, date) ?: g.planner.generateAndSave(date)
        val out = g.planner.addRecommendations(r)
        toast(if (out == null) "Recommendations need an installed language model (and the setting switched on)." else "Recommendations added to the plan in Reports.")
    }

    // ------------------------------------------------------------------ meetings

    fun startRecording(title: String, attendees: String, projectId: Long?) = launch {
        val now = LocalDateTime.now()
        val id = g.repo.saveMeeting(Meeting(title = title.ifBlank { "Meeting ${now.toLocalDate()}" }, start = now, attendees = attendees, projectId = projectId, createdAt = now))
        MeetingRecordingService.start(getApplication(), id)
    }
    fun recordExisting(m: Meeting) = MeetingRecordingService.start(getApplication(), m.id)
    fun stopRecording() = MeetingRecordingService.stop(getApplication())
    fun processMeeting(id: Long) { MeetingProcessor.enqueue(getApplication(), id); toast("Processing started. You will be notified when the report is ready.") }
    fun meetingEntity(id: Long) = g.repo.meetingEntity(id)

    /** An action item from a meeting becomes a task only when the user taps to accept it. */
    fun acceptActionItem(meeting: Meeting, item: ActionItem, mine: Boolean) = launch {
        val now = LocalDateTime.now()
        g.repo.saveTask(Task(
            title = item.task, notes = "From meeting \"${meeting.title}\" on ${meeting.start.toLocalDate()}. Owner: ${item.owner}. Deadline as spoken: ${item.deadline}.",
            due = item.deadlineDate(meeting.start)?.atStartOfDay(), projectId = meeting.projectId, isCommitment = mine, source = Source.MEETING, createdAt = now))
        toast("Added to your tasks.")
    }
    fun acceptDecision(meeting: Meeting, text: String) = launch {
        val now = LocalDateTime.now()
        g.repo.saveDecision(Decision(title = text, meetingId = meeting.id, projectId = meeting.projectId, source = Source.MEETING, decidedAt = meeting.start))
        g.repo.addMemory(MemoryKind.DECISION, text, Source.MEETING, confirmed = true, now = now)
        toast("Saved to decisions and memory.")
    }

    // ------------------------------------------------------------------ evening review

    val reviewResult = MutableStateFlow<ReviewResult?>(null)
    val reviewBusy = MutableStateFlow(false)
    fun submitReview(a: ReviewAnswers) = launch {
        reviewBusy.value = true
        try {
            val r = g.review.submit(a)
            reviewResult.value = r
            if (settings.value.speakReplies) speak(r.speechHi)
        } finally { reviewBusy.value = false }
    }
    fun resolveStale(task: Task, keep: Boolean) = launch {
        g.review.resolveStale(task, keep, LocalDate.now())
        reviewResult.value = reviewResult.value?.let { r -> r.copy(outcome = r.outcome.copy(toAsk = r.outcome.toAsk.filter { it.task.id != task.id })) }
    }
    fun confirmCompleted(task: Task, said: String, yes: Boolean) = launch {
        if (yes) g.review.confirmCompleted(task)
        reviewResult.value = reviewResult.value?.let { r -> r.copy(outcome = r.outcome.copy(uncertainCompletions = r.outcome.uncertainCompletions.filter { it.said != said })) }
    }
    fun clearReview() { reviewResult.value = null }

    /** Dictation for a review answer: records, transcribes and hands back the text. */
    fun dictate(onText: (String) -> Unit) {
        if (listening.value) { stopListening(); return }
        viewModelScope.launch {
            listening.value = true
            try {
                if (!g.ai.sttAvailable()) { toast("No speech recognition model is installed."); return@launch }
                val pcm = g.recorder.record(maxSeconds = 60, silenceSeconds = 2.5f)
                listening.value = false
                if (pcm.isNotEmpty()) { busy.value = true; try { onText(g.ai.transcribeCommand(pcm).text) } finally { busy.value = false } }
            } catch (e: Exception) { toast(e.message ?: "Voice input failed") } finally { listening.value = false }
        }
    }

    // ------------------------------------------------------------------ settings, models, privacy

    fun updateSettings(block: (AppSettings) -> AppSettings) = launch { g.settings.update(block); g.scheduler.scheduleAll() }

    // ------------------------------------------------------------------ phone actions and "Hey Jeno"

    val wake: StateFlow<WakeWordService.State> = WakeWordService.state
    /** True while the assistant's last answer was a question ("Send it?"), so the screen can offer Yes and No. */
    val awaitingAnswer = MutableStateFlow(false)

    fun setWakeWord(on: Boolean) = launch {
        val ctx = getApplication<Application>()
        if (on) {
            WakeWordService.blocker(ctx, g)?.let { toast(it); return@launch }
            g.settings.update { it.copy(wakeWord = true) }
            WakeWordService.start(ctx)
        } else {
            g.settings.update { it.copy(wakeWord = false) }
            WakeWordService.stop(ctx)
        }
    }

    /** Called whenever the app comes to the screen: the only moment Android allows the listener to (re)start. */
    fun resumeWakeWord() = launch {
        val ctx = getApplication<Application>()
        val why = when {
            !g.settings.get().wakeWord -> "it is switched off (Settings > Phone actions > \"Hey Jeno\")"
            WakeWordService.state.value.running -> null
            else -> WakeWordService.blocker(ctx, g) ?: if (g.heat.isHot()) "the phone is too hot" else null
        }
        if (why != null) g.note("\"Hey Jeno\" is not listening: $why")
        else if (!WakeWordService.state.value.running) { g.note("\"Hey Jeno\": starting to listen"); WakeWordService.start(ctx) }
    }

    fun addPerson(spoken: String, contact: String) = launch { if (spoken.isNotBlank() && contact.isNotBlank()) g.settings.update { it.withPerson(spoken, contact) } }
    fun removePerson(spoken: String) = launch { g.settings.update { it.withoutPerson(spoken) } }
    /** Whether this app is the one the phone's assistant gesture opens. */
    fun isDefaultAssistant(): Boolean {
        val ctx = getApplication<Application>()
        val rm = ctx.getSystemService(android.app.role.RoleManager::class.java)
        return runCatching { rm.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) }.getOrDefault(false) ||
            android.provider.Settings.Secure.getString(ctx.contentResolver, "assistant").orEmpty().startsWith(ctx.packageName + "/")
    }
    fun contactsAllowed() = g.deviceAgent.contacts.allowed()
    fun callsAllowed() = g.deviceAgent.dialer.allowed()
    fun messagesAllowed() = g.deviceAgent.messages.allowed()

    fun download(spec: ModelSpec) {
        if (settings.value.offlineLock) { toast("Offline lock is on. Turn it off in Settings > Privacy to download."); return }
        g.models.download(spec, settings.value.wifiOnlyDownloads)
    }
    fun cancelDownload(spec: ModelSpec) = g.models.cancelDownload(spec)
    fun deleteModel(id: String) = launch { g.ai.release(); g.models.delete(id) }
    fun importModel(uri: Uri, kind: ModelKind) = launch { toast("Importing..."); toast(g.models.importFromUri(uri, kind)) }
    private val _importing = MutableStateFlow(false)
    /** True while a picked folder is being copied and verified (several minutes for the large models). */
    val importing: StateFlow<Boolean> = _importing
    val importResults = MutableStateFlow<List<String>>(emptyList())
    fun importPushed() {
        if (_importing.value) return
        _importing.value = true; importResults.value = emptyList()
        launch { try { importResults.value = g.models.importPushedFiles() } finally { _importing.value = false } }
    }
    /**
     * Model files copied to the phone over the cable (scripts/install-models --push) are installed when the app is
     * opened, without a visit to Settings. Each is still checked against its published checksum before it is used.
     * The graphics chip's form of Gemma 4 takes the place of the processor's form of the same model at once: it is
     * the same model, two and a half times as fast.
     */
    fun installCopiedFiles() {
        if (_importing.value) return
        val waiting = g.models.importDir?.listFiles().orEmpty().filter { it.isFile && ModelCatalog.byFileName(it.name) != null }
        if (waiting.isEmpty()) return
        _importing.value = true; importResults.value = emptyList()
        g.note("model files copied to the phone are being installed: ${waiting.joinToString { it.name }}")
        g.scope.launch {
            try {
                importResults.value = g.models.importPushedFiles().onEach(g::note)
                val chosen = g.settings.get().llmId
                if (g.models.isInstalled(ModelCatalog.LITERT_LLM_ID) && (chosen.isEmpty() || chosen == "llm-gemma4-e2b")) {
                    g.settings.update { it.copy(llmId = ModelCatalog.LITERT_LLM_ID) }
                    g.ai.release()
                    g.note("model: the graphics chip's form of Gemma 4 is installed and is the one in use from now on")
                    // Its first load prepares it for this phone's chip, about a minute. Done now, while nobody waits for an answer.
                    runCatching { g.assistant.getReadyToAnswer() }
                }
            } catch (e: Exception) { g.note("FAILED to install the copied files: ${e.javaClass.simpleName}: ${e.message}") } finally { _importing.value = false }
        }
    }
    fun importFolder(uri: Uri) {
        if (_importing.value) return
        _importing.value = true; importResults.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            try { importResults.value = g.models.importFromFolder(uri) } catch (e: Exception) { importResults.value = listOf("Import failed: ${e.message}") } finally { _importing.value = false }
        }
    }
    fun freeBytes() = g.models.freeBytes()
    fun usedBytes() = g.models.usedBytes()

    val isolation = MutableStateFlow<IsolationResult?>(null)
    val working = MutableStateFlow<String?>(null)
    fun runIsolationTest() = launch { working.value = "Running the isolation test"; try { isolation.value = NetworkIsolation.run(g) } finally { working.value = null } }

    val benchmark = MutableStateFlow<String?>(null)
    fun runBenchmark() = launch { working.value = "Measuring speed"; try { benchmark.value = g.ai.benchmark() } finally { working.value = null } }

    fun tune() = launch {
        working.value = "Tuning for this phone"
        try { benchmark.value = g.ai.tune { working.value = it }.text() } finally { working.value = null }
    }

    val ttsStatus = MutableStateFlow<TtsStatus?>(null)
    fun refreshTts() = launch { ttsStatus.value = g.speaker.status() }
    fun testVoice() = speak("नमस्ते ${settings.value.planner.userNameHi}। मैं आपका निजी सहायक हूँ और बिना इंटरनेट के हिंदी में बोल सकता हूँ।")

    fun exportBackup(uri: Uri, password: String) = launch {
        working.value = "Creating encrypted backup"
        try { g.backup.export(g.db, g.databasePassphrase(), uri, password.toCharArray()); toast("Backup saved. Keep the password safe; it cannot be recovered.") }
        finally { working.value = null }
    }
    val restartNeeded = MutableStateFlow(false)
    fun importBackup(uri: Uri, password: String) = launch {
        working.value = "Restoring backup"
        try { g.backup.import(g.db, uri, password.toCharArray()); restartNeeded.value = true }
        catch (e: WrongPasswordException) { toast("Wrong password, or the backup file is damaged. Nothing was changed.") }
        finally { working.value = null }
    }

    /** Deletes every personal record, recording and setting. Model files are kept unless asked otherwise. */
    fun deleteAllData(alsoModels: Boolean) = launch {
        working.value = "Deleting"
        try {
            withContext(Dispatchers.IO) {
                g.ai.release()
                g.repo.wipe()
                java.io.File(getApplication<App>().filesDir, "recordings").deleteRecursively()
                getApplication<App>().cacheDir.deleteRecursively()
                if (alsoModels) g.models.deleteAll()
            }
            g.settings.clear()
            toast("All personal data has been deleted.")
        } finally { working.value = null }
    }

    fun catchUpNow() = launch { AutomationRunner(getApplication(), g).catchUp(maySpeak = false) }
    fun finishOnboarding(name: String, nameHi: String) = updateSettings { it.copy(onboarded = true, planner = it.planner.copy(userName = name.ifBlank { "Deepranjan" }, userNameHi = nameHi.ifBlank { "दीपरंजन" })) }
}
