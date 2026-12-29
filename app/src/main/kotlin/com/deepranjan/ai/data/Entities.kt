package com.deepranjan.ai.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Database tables. Dates and times are stored as ISO-8601 local strings ("2026-12-29T16:00"),
 * which sort correctly as text and do not shift when the phone's time zone changes.
 */

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val category: String = "General",
    val active: Boolean = true,
    val createdAt: String
)

@Entity(tableName = "goals", indices = [Index("projectId")])
data class GoalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val horizon: String,
    val targetDate: String? = null,
    val projectId: Long? = null,
    val progressPercent: Int = 0,
    val active: Boolean = true,
    val createdAt: String
)

@Entity(tableName = "tasks", indices = [Index("status"), Index("due"), Index("projectId"), Index("goalId"), Index("plannedFor")])
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val notes: String = "",
    val projectId: Long? = null,
    val goalId: Long? = null,
    val category: String = "General",
    val userPriority: String? = null,
    val importance: Int = 3,
    val due: String? = null,
    val dueHasTime: Boolean = false,
    val estimatedMinutes: Int? = null,
    val status: String,
    /** Comma-separated ids of tasks this one waits on. */
    val dependsOn: String = "",
    val isCommitment: Boolean = false,
    val committedTo: String = "",
    val source: String,
    val carriedOver: Int = 0,
    val plannedFor: String? = null,
    val createdAt: String,
    val completedAt: String? = null
)

@Entity(tableName = "meetings", indices = [Index("start"), Index("status")])
data class MeetingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val start: String,
    val durationMinutes: Int = 30,
    val attendees: String = "",
    val location: String = "",
    val projectId: Long? = null,
    val status: String,
    val audioPath: String? = null,
    val transcript: String = "",
    val reportJson: String = "",
    /** Human-readable progress or failure reason while a recording is being processed. */
    val progressNote: String = "",
    /** How much of the recording has been transcribed so far, in samples, and what was recognised in it. */
    val processedSamples: Long = 0,
    val partialSegments: String = "",
    val createdAt: String
)

@Entity(tableName = "memories", indices = [Index("kind")])
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val text: String,
    val source: String,
    val confirmed: Boolean = true,
    val createdAt: String,
    val updatedAt: String,
    /** Unit-length embedding of [text], little-endian floats. Null until an embedding model has processed it. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val embedding: ByteArray? = null,
    /** Which embedding model produced [embedding]; vectors from different models are not comparable. */
    val embeddingModel: String? = null
)

@Entity(tableName = "decisions", indices = [Index("decidedAt")])
data class DecisionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val detail: String = "",
    val projectId: Long? = null,
    val meetingId: Long? = null,
    val source: String,
    val decidedAt: String
)

@Entity(tableName = "reminders", indices = [Index("at")])
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val at: String,
    val repeat: String,
    val taskId: Long? = null,
    val enabled: Boolean = true,
    val lastFired: String? = null
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val time: String,
    val durationMinutes: Int = 30,
    /** Bit 0 = Monday ... bit 6 = Sunday. */
    val daysMask: Int = 0x7F,
    val active: Boolean = true
)

@Entity(tableName = "chat", indices = [Index("at")])
data class ChatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fromUser: Boolean,
    val text: String,
    val speechHi: String = "",
    val at: String
)

/** Every generated document the user can re-read: briefings, daily reports, meeting reports, decision analyses. */
@Entity(tableName = "reports", indices = [Index("type"), Index("date")])
data class ReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** BRIEFING, DAILY, MEETING, DECISION */
    val type: String,
    val date: String,
    val title: String,
    val body: String,
    /** Hindi speech script for this report, when there is one. */
    val speechHi: String = "",
    val refId: Long? = null,
    val createdAt: String
)
