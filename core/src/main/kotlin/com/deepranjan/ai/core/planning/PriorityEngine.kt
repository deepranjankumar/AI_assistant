package com.deepranjan.ai.core.planning

import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.GoalHorizon
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Task
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** The urgent/important grid. Drives both ordering and the wording of the reason. */
enum class Quadrant(val label: String) {
    DO_FIRST("Urgent and important"),
    SCHEDULE("Important, not urgent"),
    QUICK("Urgent, less important"),
    LATER("Neither urgent nor important")
}

data class RankedTask(
    val task: Task,
    val score: Double,
    val priority: Priority,
    val quadrant: Quadrant,
    /** Plain-English reasons, most significant first. Shown to the user next to the task. */
    val reasons: List<String>,
    /** Open tasks that must be finished before this one can start. */
    val blockedBy: List<Task>,
    val overdueDays: Long
) {
    val isBlocked: Boolean get() = blockedBy.isNotEmpty()
    val reason: String get() = reasons.take(2).joinToString("; ").ifEmpty { "No deadline or special importance recorded" }
}

/**
 * Deterministic, rule-based ranking. The language model never decides what is important;
 * it only words things. Every point added here has a reason the user can read.
 */
class PriorityEngine {

    fun rank(tasks: List<Task>, goals: List<Goal>, now: LocalDateTime): List<RankedTask> {
        val open = tasks.filter { it.isOpen }
        val byId = open.associateBy { it.id }
        val goalById = goals.filter { it.active }.associateBy { it.id }

        // Tasks that other open tasks are waiting on.
        val dependents = HashMap<Long, MutableList<Task>>()
        for (t in open) for (d in t.dependsOn) if (d in byId) dependents.getOrPut(d) { mutableListOf() }.add(t)

        val ownUrgency = open.associate { it.id to urgency(it, now) }

        // A blocker is as urgent as the most urgent thing waiting on it (minus a little),
        // followed through chains of dependencies. Cycles are ignored via the visited set.
        fun inherited(id: Long, seen: MutableSet<Long>): Double {
            if (!seen.add(id)) return 0.0
            var best = ownUrgency[id] ?: 0.0
            for (dep in dependents[id].orEmpty()) best = maxOf(best, inherited(dep.id, seen) - 3.0)
            return best
        }

        return open.map { t ->
            val reasons = ArrayList<Pair<Double, String>>()
            val today = now.toLocalDate()
            val own = ownUrgency.getValue(t.id)
            val eff = inherited(t.id, HashSet())
            var score = eff

            val overdueDays = t.due?.let { due ->
                if (t.dueHasTime) { if (due.isBefore(now)) maxOf(0, ChronoUnit.DAYS.between(due.toLocalDate(), today)) else -1 }
                else { if (due.toLocalDate().isBefore(today)) ChronoUnit.DAYS.between(due.toLocalDate(), today) else -1 }
            } ?: -1

            t.due?.let { due ->
                val days = ChronoUnit.DAYS.between(today, due.toLocalDate())
                val text = when {
                    overdueDays > 0 -> "Overdue by $overdueDays day${if (overdueDays == 1L) "" else "s"}"
                    overdueDays == 0L -> "Deadline passed today at ${hm(due)}"
                    days == 0L -> if (t.dueHasTime) "Due today at ${hm(due)}" else "Due today"
                    days == 1L -> "Due tomorrow"
                    days <= 7 -> "Due in $days days"
                    else -> "Due on ${due.toLocalDate()}"
                }
                reasons += own + 1 to text
            }
            if (eff > own + 0.5) {
                val waiting = dependents[t.id].orEmpty()
                val names = waiting.take(2).joinToString(", ") { "\"${it.title}\"" }
                reasons += eff to "Needed before $names, which ${if (waiting.size == 1) "is" else "are"} time-critical"
            }

            val imp = t.importance.coerceIn(1, 5)
            score += imp * 6.0
            if (imp >= 4) reasons += imp * 6.0 to if (imp == 5) "Rated vital by you" else "Rated important by you"

            when (t.userPriority) {
                Priority.CRITICAL -> { score += 25; reasons += 25.0 to "Marked critical by you" }
                Priority.HIGH -> { score += 15; reasons += 15.0 to "Marked high priority by you" }
                Priority.LOW -> { score -= 10 }
                else -> {}
            }

            if (t.isCommitment) {
                score += 12
                reasons += 14.0 to if (t.committedTo.isNotBlank()) "You committed this to ${t.committedTo}" else "It is a commitment you made"
            }

            val goal = t.goalId?.let { goalById[it] }
            if (goal != null) {
                val near = goal.horizon == GoalHorizon.SHORT_TERM ||
                    (goal.targetDate != null && ChronoUnit.DAYS.between(today, goal.targetDate) in 0..30)
                val pts = if (near) 10.0 else 6.0
                score += pts
                reasons += pts to "Moves your ${goal.horizon.label.lowercase()} goal \"${goal.title}\" forward"
            }

            val waiting = dependents[t.id].orEmpty()
            if (waiting.isNotEmpty()) {
                val pts = minOf(12.0, waiting.size * 4.0)
                score += pts
                reasons += pts to "${waiting.size} other task${if (waiting.size == 1) " is" else "s are"} waiting on this"
            }

            if (t.carriedOver > 0) {
                val pts = minOf(9.0, t.carriedOver * 3.0)
                score += pts
                if (t.carriedOver >= 2) reasons += pts to "Already postponed ${t.carriedOver} times"
            }

            if (t.plannedFor != null && !t.plannedFor.isAfter(today)) {
                score += 8
                if (t.due == null) reasons += 8.0 to if (t.plannedFor == today) "You planned it for today" else "You planned it for ${t.plannedFor}"
            }

            val blockers = t.dependsOn.mapNotNull { byId[it] }
            val urgent = eff >= URGENT_THRESHOLD
            val important = imp >= 4 || t.userPriority == Priority.CRITICAL || t.userPriority == Priority.HIGH ||
                t.isCommitment || goal != null
            val quadrant = when {
                urgent && important -> Quadrant.DO_FIRST
                important -> Quadrant.SCHEDULE
                urgent -> Quadrant.QUICK
                else -> Quadrant.LATER
            }
            val derived = when {
                score >= 85 -> Priority.CRITICAL
                score >= 60 -> Priority.HIGH
                score >= 35 -> Priority.MEDIUM
                else -> Priority.LOW
            }
            val ordered = reasons.sortedByDescending { it.first }.map { it.second }.toMutableList()
            if (blockers.isNotEmpty()) ordered += "Waiting on: " + blockers.joinToString(", ") { "\"${it.title}\"" }

            RankedTask(
                task = t,
                score = score,
                priority = t.userPriority ?: derived,
                quadrant = quadrant,
                reasons = ordered,
                blockedBy = blockers,
                overdueDays = maxOf(0, overdueDays)
            )
        }.sortedWith(compareByDescending<RankedTask> { it.score }.thenBy { it.task.due ?: LocalDateTime.MAX }.thenBy { it.task.id })
    }

    /** 0..60. How close the deadline is, on its own. */
    private fun urgency(t: Task, now: LocalDateTime): Double {
        val due = t.due ?: return 0.0
        val today = now.toLocalDate()
        val days = ChronoUnit.DAYS.between(today, due.toLocalDate())
        return when {
            days < 0 -> 50.0 + minOf(10, -days)
            days == 0L -> when {
                t.dueHasTime && due.isBefore(now) -> 52.0
                t.dueHasTime && ChronoUnit.MINUTES.between(now, due) <= 180 -> 50.0
                else -> 45.0
            }
            days == 1L -> 35.0
            days <= 3 -> 25.0
            days <= 7 -> 15.0
            days <= 14 -> 8.0
            else -> 2.0
        }
    }

    private fun hm(d: LocalDateTime) = "%02d:%02d".format(d.hour, d.minute)

    companion object {
        /** Due today, tomorrow or already late. */
        const val URGENT_THRESHOLD = 32.0
    }
}
