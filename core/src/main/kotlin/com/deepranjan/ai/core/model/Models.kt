package com.deepranjan.ai.core.model

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Domain model of the assistant. These classes are plain Kotlin (no Android types) so the
 * planning, review and reporting logic can run and be tested on any JVM.
 */

enum class Priority(val label: String) {
    CRITICAL("Critical"), HIGH("High"), MEDIUM("Medium"), LOW("Low");

    companion object {
        fun parse(s: String?): Priority? = when (s?.trim()?.lowercase()) {
            "critical", "urgent" -> CRITICAL
            "high" -> HIGH
            "medium", "normal" -> MEDIUM
            "low" -> LOW
            else -> null
        }
    }
}

enum class TaskStatus(val label: String) {
    PENDING("Pending"), IN_PROGRESS("In progress"), DONE("Completed"), CANCELLED("Cancelled");

    val isOpen: Boolean get() = this == PENDING || this == IN_PROGRESS
}

/** Where a record came from. Shown to the user so nothing looks more certain than it is. */
enum class Source(val label: String) {
    USER("Entered by you"),
    VOICE("Spoken by you"),
    MEETING("From a meeting"),
    REVIEW("From an evening review"),
    ASSISTANT("Suggested by the assistant")
}

data class Project(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val category: String = "General",
    val active: Boolean = true,
    val createdAt: LocalDateTime
)

enum class GoalHorizon(val label: String) { SHORT_TERM("Short term"), LONG_TERM("Long term") }

data class Goal(
    val id: Long = 0,
    val title: String,
    val description: String = "",
    val horizon: GoalHorizon = GoalHorizon.LONG_TERM,
    val targetDate: LocalDate? = null,
    val projectId: Long? = null,
    val progressPercent: Int = 0,
    val active: Boolean = true,
    val createdAt: LocalDateTime
)

data class Task(
    val id: Long = 0,
    val title: String,
    val notes: String = "",
    val projectId: Long? = null,
    val goalId: Long? = null,
    val category: String = "General",
    /** Priority chosen by the user. Null means "let the engine decide". */
    val userPriority: Priority? = null,
    /** 1 (trivial) .. 5 (vital). How much this matters, independent of when it is due. */
    val importance: Int = 3,
    val due: LocalDateTime? = null,
    /** True when [due] carries a real time of day, false when only the date matters. */
    val dueHasTime: Boolean = false,
    val estimatedMinutes: Int? = null,
    val status: TaskStatus = TaskStatus.PENDING,
    /** Ids of tasks that must be finished before this one can start. */
    val dependsOn: List<Long> = emptyList(),
    /** A promise made to someone else. Commitments are surfaced separately in briefings. */
    val isCommitment: Boolean = false,
    val committedTo: String = "",
    val source: Source = Source.USER,
    /** How many times this task has been moved to a later day without being done. */
    val carriedOver: Int = 0,
    /** The day the user (or the planner) intends to work on it. */
    val plannedFor: LocalDate? = null,
    val createdAt: LocalDateTime,
    val completedAt: LocalDateTime? = null
) {
    val isOpen: Boolean get() = status.isOpen
}

enum class MeetingStatus(val label: String) {
    SCHEDULED("Scheduled"), RECORDING("Recording"), RECORDED("Recorded, not processed"),
    PROCESSING("Processing"), COMPLETED("Report ready"), FAILED("Processing failed")
}

data class Meeting(
    val id: Long = 0,
    val title: String,
    val start: LocalDateTime,
    val durationMinutes: Int = 30,
    val attendees: String = "",
    val location: String = "",
    val projectId: Long? = null,
    val status: MeetingStatus = MeetingStatus.SCHEDULED,
    val audioPath: String? = null,
    val transcript: String = "",
    val reportJson: String = "",
    val createdAt: LocalDateTime
) {
    val end: LocalDateTime get() = start.plusMinutes(durationMinutes.toLong())
}

enum class MemoryKind(val label: String) {
    PERSONAL("Personal information"), ROUTINE("Routine"), PREFERENCE("Preference"),
    GOAL("Goal"), PROJECT("Business / project"), DECISION("Decision"),
    COMMITMENT("Commitment"), CONVERSATION("Conversation"), MEETING("Meeting"), OTHER("Other");

    companion object {
        fun parse(s: String?): MemoryKind =
            entries.firstOrNull { it.name.equals(s?.trim(), ignoreCase = true) } ?: OTHER
    }
}

/**
 * One remembered fact. [confirmed] is true only for things the user said or approved;
 * anything the model inferred stays unconfirmed until the user accepts it.
 */
data class MemoryItem(
    val id: Long = 0,
    val kind: MemoryKind,
    val text: String,
    val source: Source = Source.USER,
    val confirmed: Boolean = true,
    val createdAt: LocalDateTime,
    val updatedAt: LocalDateTime = createdAt
)

data class Decision(
    val id: Long = 0,
    val title: String,
    val detail: String = "",
    val projectId: Long? = null,
    val meetingId: Long? = null,
    val source: Source = Source.USER,
    val decidedAt: LocalDateTime
)

enum class Repeat(val label: String) { NONE("Once"), DAILY("Every day"), WEEKDAYS("Weekdays"), WEEKLY("Every week") }

data class Reminder(
    val id: Long = 0,
    val title: String,
    val at: LocalDateTime,
    val repeat: Repeat = Repeat.NONE,
    val taskId: Long? = null,
    val enabled: Boolean = true,
    val lastFired: LocalDateTime? = null
)

/** A fixed block that repeats (morning walk, daily stock check). Planned around, never rescheduled. */
data class Routine(
    val id: Long = 0,
    val title: String,
    val time: LocalTime,
    val durationMinutes: Int = 30,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val active: Boolean = true
)

data class ChatMessage(
    val id: Long = 0,
    val fromUser: Boolean,
    /** English text shown on screen. */
    val text: String,
    /** Hindi text that was (or will be) spoken. Empty for user messages. */
    val speechHi: String = "",
    val at: LocalDateTime
)

/** User-adjustable settings that the planning and automation logic depends on. */
data class PlannerSettings(
    val userName: String = "Deepranjan",
    /** The name as it should be spoken and written in Hindi. */
    val userNameHi: String = "दीपरंजन",
    val workStart: LocalTime = LocalTime.of(9, 0),
    val workEnd: LocalTime = LocalTime.of(19, 0),
    val morningBriefingTime: LocalTime = LocalTime.of(6, 30),
    val eveningReviewTime: LocalTime = LocalTime.of(20, 30),
    /** Minutes assumed for a task that has no estimate. */
    val defaultTaskMinutes: Int = 45,
    /** Gap kept free between scheduled blocks. */
    val bufferMinutes: Int = 10
)
