package com.deepranjan.ai.data

import com.deepranjan.ai.core.memory.Vectors
import com.deepranjan.ai.core.model.ChatMessage
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalDateTime

enum class ReportType(val label: String) { BRIEFING("Daily briefing"), DAILY("Daily performance"), MEETING("Meeting report"), DECISION("Decision support"), DOCUMENT("Written for you") }

data class Report(
    val id: Long, val type: ReportType, val date: LocalDate, val title: String, val body: String,
    val speechHi: String, val refId: Long?, val createdAt: LocalDateTime
)

fun ReportEntity.toModel() = Report(
    id, ReportType.entries.firstOrNull { it.name == type } ?: ReportType.BRIEFING, LocalDate.parse(date), title, body, speechHi, refId,
    LocalDateTime.parse(createdAt)
)

data class StoredMemory(val item: MemoryItem, val vector: FloatArray?, val embeddingModel: String?)

/** Single entry point to the encrypted database, speaking the domain model of :core. */
class Repository(private val db: AppDatabase) {

    // ---- projects
    val projects: Flow<List<Project>> = db.projects().observe().map { l -> l.map { it.toModel() } }
    suspend fun allProjects() = db.projects().all().map { it.toModel() }
    suspend fun saveProject(p: Project): Long = if (p.id == 0L) db.projects().insert(p.toEntity()) else { db.projects().update(p.toEntity()); p.id }
    suspend fun deleteProject(p: Project) { db.tasks().clearProject(p.id); db.goals().clearProject(p.id); db.projects().delete(p.toEntity()) }

    // ---- goals
    val goals: Flow<List<Goal>> = db.goals().observe().map { l -> l.map { it.toModel() } }
    suspend fun allGoals() = db.goals().all().map { it.toModel() }
    suspend fun saveGoal(g: Goal): Long = if (g.id == 0L) db.goals().insert(g.toEntity()) else { db.goals().update(g.toEntity()); g.id }
    suspend fun deleteGoal(g: Goal) { db.tasks().clearGoal(g.id); db.goals().delete(g.toEntity()) }

    // ---- tasks
    val tasks: Flow<List<Task>> = db.tasks().observe().map { l -> l.map { it.toModel() } }
    suspend fun allTasks() = db.tasks().all().map { it.toModel() }
    suspend fun task(id: Long) = db.tasks().byId(id)?.toModel()
    suspend fun saveTask(t: Task): Long = if (t.id == 0L) db.tasks().insert(t.toEntity()) else { db.tasks().update(t.toEntity()); t.id }
    suspend fun deleteTask(t: Task) = db.tasks().delete(t.toEntity())
    suspend fun completeTask(t: Task, now: LocalDateTime) = saveTask(t.copy(status = TaskStatus.DONE, completedAt = now))
    suspend fun reopenTask(t: Task) = saveTask(t.copy(status = TaskStatus.PENDING, completedAt = null))

    // ---- meetings
    val meetings: Flow<List<Meeting>> = db.meetings().observe().map { l -> l.map { it.toModel() } }
    fun meetingEntity(id: Long): Flow<MeetingEntity?> = db.meetings().observeById(id)
    suspend fun allMeetings() = db.meetings().all().map { it.toModel() }
    suspend fun meeting(id: Long) = db.meetings().byId(id)?.toModel()
    /** Saves the meeting, keeping whatever transcription progress is already stored for it. */
    suspend fun saveMeeting(m: Meeting, progressNote: String = ""): Long {
        if (m.id == 0L) return db.meetings().insert(m.toEntity(progressNote))
        val old = db.meetings().byId(m.id)
        db.meetings().update(m.toEntity(progressNote, old?.processedSamples ?: 0, old?.partialSegments.orEmpty()))
        return m.id
    }
    /** Transcription progress, saved after every window so interrupted processing continues instead of starting over. */
    suspend fun meetingProgress(id: Long): Pair<Long, String> = db.meetings().byId(id)?.let { it.processedSamples to it.partialSegments } ?: (0L to "")
    suspend fun setMeetingTranscriptionProgress(id: Long, processedSamples: Long, segments: String) = db.meetings().setProgress(id, processedSamples, segments)
    suspend fun setMeetingProgress(id: Long, status: MeetingStatus, note: String) {
        db.meetings().byId(id)?.let { db.meetings().update(it.copy(status = status.name, progressNote = note)) }
    }
    suspend fun deleteMeeting(m: Meeting) = db.meetings().delete(m.toEntity())
    suspend fun unprocessedMeetings() = db.meetings().unprocessed().map { it.toModel() }

    // ---- memory
    val memories: Flow<List<MemoryItem>> = db.memories().observe().map { l -> l.map { it.toModel() } }
    suspend fun allMemories(): List<StoredMemory> = db.memories().all().map { StoredMemory(it.toModel(), it.embedding?.let(Vectors::fromBytes), it.embeddingModel) }
    suspend fun addMemory(kind: MemoryKind, text: String, source: Source, confirmed: Boolean, now: LocalDateTime): Long =
        db.memories().insert(MemoryEntity(kind = kind.name, text = text.trim(), source = source.name, confirmed = confirmed, createdAt = now.toString(), updatedAt = now.toString()))
    /** Editing the text invalidates the stored embedding, so it is cleared and recomputed later. */
    suspend fun updateMemory(m: MemoryItem, now: LocalDateTime) {
        val e = db.memories().byId(m.id) ?: return
        val textChanged = e.text != m.text.trim()
        db.memories().update(e.copy(
            kind = m.kind.name, text = m.text.trim(), confirmed = m.confirmed, updatedAt = now.toString(),
            embedding = if (textChanged) null else e.embedding, embeddingModel = if (textChanged) null else e.embeddingModel
        ))
    }
    suspend fun deleteMemory(id: Long) { db.memories().byId(id)?.let { db.memories().delete(it) } }
    suspend fun setMemoryEmbedding(id: Long, vector: FloatArray, model: String) = db.memories().setEmbedding(id, Vectors.toBytes(vector), model)
    suspend fun memoriesNeedingEmbedding(model: String) = db.memories().countNeedingEmbedding(model)

    // ---- decisions
    val decisions: Flow<List<Decision>> = db.decisions().observe().map { l -> l.map { it.toModel() } }
    suspend fun allDecisions() = db.decisions().all().map { it.toModel() }
    suspend fun saveDecision(d: Decision) = db.decisions().insert(d.toEntity())
    suspend fun deleteDecision(d: Decision) = db.decisions().delete(d.toEntity())

    // ---- reminders
    val reminders: Flow<List<Reminder>> = db.reminders().observe().map { l -> l.map { it.toModel() } }
    suspend fun allReminders() = db.reminders().all().map { it.toModel() }
    suspend fun saveReminder(r: Reminder): Long = if (r.id == 0L) db.reminders().insert(r.toEntity()) else { db.reminders().update(r.toEntity()); r.id }
    suspend fun deleteReminder(r: Reminder) = db.reminders().delete(r.toEntity())

    // ---- routines
    val routines: Flow<List<Routine>> = db.routines().observe().map { l -> l.map { it.toModel() } }
    suspend fun allRoutines() = db.routines().all().map { it.toModel() }
    suspend fun saveRoutine(r: Routine): Long = if (r.id == 0L) db.routines().insert(r.toEntity()) else { db.routines().update(r.toEntity()); r.id }
    suspend fun deleteRoutine(r: Routine) = db.routines().delete(r.toEntity())

    // ---- chat
    val chat: Flow<List<ChatMessage>> = db.chat().observeRecent().map { l -> l.map { it.toModel() } }
    suspend fun addChat(fromUser: Boolean, text: String, speechHi: String, now: LocalDateTime) =
        db.chat().insert(ChatEntity(fromUser = fromUser, text = text, speechHi = speechHi, at = now.toString()))
    suspend fun clearChat() = db.chat().clear()

    // ---- reports
    val reports: Flow<List<Report>> = db.reports().observe().map { l -> l.map { it.toModel() } }
    suspend fun report(id: Long) = db.reports().byId(id)?.toModel()
    suspend fun latestReport(type: ReportType, date: LocalDate) = db.reports().latest(type.name, date.toString())?.toModel()
    fun observeLatestReport(type: ReportType, date: LocalDate): Flow<Report?> = db.reports().observeLatest(type.name, date.toString()).map { it?.toModel() }
    suspend fun saveReport(type: ReportType, date: LocalDate, title: String, body: String, speechHi: String = "", refId: Long? = null, now: LocalDateTime, replaceSameDay: Boolean = false): Long {
        if (replaceSameDay) db.reports().deleteFor(type.name, date.toString())
        return db.reports().insert(ReportEntity(type = type.name, date = date.toString(), title = title, body = body, speechHi = speechHi, refId = refId, createdAt = now.toString()))
    }
    suspend fun deleteReport(id: Long) { db.reports().byId(id)?.let { db.reports().delete(it) } }

    /** Removes every record. Model files and settings are handled by the caller. */
    fun wipe() = db.clearAllTables()
}
