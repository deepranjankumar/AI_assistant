package com.deepranjan.ai.core

import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Task
import java.time.LocalDate
import java.time.LocalDateTime

/** Tuesday 29 December 2026, 08:00. */
val NOW: LocalDateTime = LocalDateTime.of(2026, 12, 29, 8, 0)
val TODAY: LocalDate = NOW.toLocalDate()

fun task(
    id: Long, title: String, due: LocalDateTime? = null, dueHasTime: Boolean = false, importance: Int = 3,
    minutes: Int? = 30, dependsOn: List<Long> = emptyList(), commitment: Boolean = false, to: String = "",
    userPriority: Priority? = null, goalId: Long? = null, carried: Int = 0, plannedFor: LocalDate? = null
) = Task(
    id = id, title = title, due = due, dueHasTime = dueHasTime, importance = importance, estimatedMinutes = minutes,
    dependsOn = dependsOn, isCommitment = commitment, committedTo = to, userPriority = userPriority, goalId = goalId,
    carriedOver = carried, plannedFor = plannedFor, createdAt = NOW.minusDays(3)
)

fun meeting(id: Long, title: String, h: Int, m: Int = 0, minutes: Int = 60, date: LocalDate = TODAY, attendees: String = "") =
    Meeting(id = id, title = title, start = date.atTime(h, m), durationMinutes = minutes, attendees = attendees, createdAt = NOW.minusDays(1))

fun goal(id: Long, title: String) = Goal(id = id, title = title, createdAt = NOW.minusDays(30))
