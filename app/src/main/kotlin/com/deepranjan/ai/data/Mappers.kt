package com.deepranjan.ai.data

import com.deepranjan.ai.core.model.ChatMessage
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.GoalHorizon
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

private fun dt(s: String): LocalDateTime = LocalDateTime.parse(s)
private fun dtOrNull(s: String?): LocalDateTime? = s?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
private fun dOrNull(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
private inline fun <reified E : Enum<E>> enumOr(s: String?, default: E): E = enumValues<E>().firstOrNull { it.name == s } ?: default

fun ProjectEntity.toModel() = Project(id, name, description, category, active, dt(createdAt))
fun Project.toEntity() = ProjectEntity(id, name, description, category, active, createdAt.toString())

fun GoalEntity.toModel() = Goal(id, title, description, enumOr(horizon, GoalHorizon.LONG_TERM), dOrNull(targetDate), projectId, progressPercent, active, dt(createdAt))
fun Goal.toEntity() = GoalEntity(id, title, description, horizon.name, targetDate?.toString(), projectId, progressPercent, active, createdAt.toString())

fun TaskEntity.toModel() = Task(
    id = id, title = title, notes = notes, projectId = projectId, goalId = goalId, category = category,
    userPriority = userPriority?.let { p -> Priority.entries.firstOrNull { it.name == p } },
    importance = importance, due = dtOrNull(due), dueHasTime = dueHasTime, estimatedMinutes = estimatedMinutes,
    status = enumOr(status, TaskStatus.PENDING),
    dependsOn = dependsOn.split(',').mapNotNull { it.trim().toLongOrNull() },
    isCommitment = isCommitment, committedTo = committedTo, source = enumOr(source, Source.USER),
    carriedOver = carriedOver, plannedFor = dOrNull(plannedFor), createdAt = dt(createdAt), completedAt = dtOrNull(completedAt)
)

fun Task.toEntity() = TaskEntity(
    id = id, title = title, notes = notes, projectId = projectId, goalId = goalId, category = category,
    userPriority = userPriority?.name, importance = importance, due = due?.toString(), dueHasTime = dueHasTime,
    estimatedMinutes = estimatedMinutes, status = status.name, dependsOn = dependsOn.joinToString(","),
    isCommitment = isCommitment, committedTo = committedTo, source = source.name, carriedOver = carriedOver,
    plannedFor = plannedFor?.toString(), createdAt = createdAt.toString(), completedAt = completedAt?.toString()
)

fun MeetingEntity.toModel() = Meeting(
    id, title, dt(start), durationMinutes, attendees, location, projectId, enumOr(status, MeetingStatus.SCHEDULED),
    audioPath, transcript, reportJson, dt(createdAt)
)

fun Meeting.toEntity(progressNote: String = "", processedSamples: Long = 0, partialSegments: String = "") = MeetingEntity(
    id, title, start.toString(), durationMinutes, attendees, location, projectId, status.name, audioPath, transcript, reportJson,
    progressNote, processedSamples, partialSegments, createdAt.toString()
)

fun MemoryEntity.toModel() = MemoryItem(id, enumOr(kind, MemoryKind.OTHER), text, enumOr(source, Source.USER), confirmed, dt(createdAt), dt(updatedAt))

fun DecisionEntity.toModel() = Decision(id, title, detail, projectId, meetingId, enumOr(source, Source.USER), dt(decidedAt))
fun Decision.toEntity() = DecisionEntity(id, title, detail, projectId, meetingId, source.name, decidedAt.toString())

fun ReminderEntity.toModel() = Reminder(id, title, dt(at), enumOr(repeat, Repeat.NONE), taskId, enabled, dtOrNull(lastFired))
fun Reminder.toEntity() = ReminderEntity(id, title, at.toString(), repeat.name, taskId, enabled, lastFired?.toString())

fun RoutineEntity.toModel() = Routine(
    id, title, LocalTime.parse(time), durationMinutes,
    DayOfWeek.entries.filter { daysMask and (1 shl (it.value - 1)) != 0 }.toSet(), active
)
fun Routine.toEntity() = RoutineEntity(id, title, time.toString(), durationMinutes, days.fold(0) { m, d -> m or (1 shl (d.value - 1)) }, active)

fun ChatEntity.toModel() = ChatMessage(id, fromUser, text, speechHi, dt(at))
