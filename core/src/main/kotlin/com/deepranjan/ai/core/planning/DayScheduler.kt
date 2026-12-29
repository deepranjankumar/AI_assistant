package com.deepranjan.ai.core.planning

import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.PlannerSettings
import com.deepranjan.ai.core.model.Routine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

enum class BlockKind { MEETING, ROUTINE, TASK }

data class PlanBlock(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val kind: BlockKind,
    val title: String,
    val refId: Long,
    /** For tasks split across free slots: "1/2", "2/2". Empty otherwise. */
    val part: String = ""
) {
    val minutes: Long get() = ChronoUnit.MINUTES.between(start, end)
}

data class Unplaced(val ranked: RankedTask, val why: String, val minutes: Long = 0)

data class DayPlan(
    val date: LocalDate,
    val blocks: List<PlanBlock>,
    /** Problems the user has to resolve: overlapping meetings, deadlines that cannot be met. */
    val conflicts: List<String>,
    /** Tasks that should happen today but did not fit. */
    val unplaced: List<Unplaced>,
    /** Tasks that cannot start because something else is unfinished and not planned today. */
    val blocked: List<Unplaced>,
    val freeMinutes: Long,
    val taskMinutes: Long,
    val capacityMinutes: Long
) {
    /** Share of the working time left after meetings and routines that tasks would need. */
    val loadPercent: Int
        get() {
            val wanted = taskMinutes + unplaced.sumOf { it.minutes }
            return if (capacityMinutes <= 0) (if (wanted > 0) 999 else 0) else (wanted * 100 / capacityMinutes).toInt()
        }
}

/**
 * Deterministic time-blocking for one day: fixed events first, then tasks in priority order
 * into the remaining free time, respecting dependencies and deadlines.
 */
class DayScheduler {

    fun plan(
        date: LocalDate,
        now: LocalDateTime,
        settings: PlannerSettings,
        meetings: List<Meeting>,
        routines: List<Routine>,
        ranked: List<RankedTask>
    ): DayPlan {
        val conflicts = ArrayList<String>()
        val dayStart = date.atTime(settings.workStart)
        val dayEnd = date.atTime(settings.workEnd)

        // 1. Fixed blocks.
        val fixed = ArrayList<PlanBlock>()
        for (m in meetings) {
            if (m.start.toLocalDate() != date || m.status == MeetingStatus.FAILED) continue
            fixed += PlanBlock(m.start, m.end, BlockKind.MEETING, m.title, m.id)
        }
        for (r in routines) {
            if (!r.active || date.dayOfWeek !in r.days) continue
            val s = date.atTime(r.time)
            fixed += PlanBlock(s, s.plusMinutes(r.durationMinutes.toLong()), BlockKind.ROUTINE, r.title, r.id)
        }
        fixed.sortBy { it.start }

        val meetingBlocks = fixed.filter { it.kind == BlockKind.MEETING }
        for (i in meetingBlocks.indices) for (j in i + 1 until meetingBlocks.size) {
            val a = meetingBlocks[i]; val b = meetingBlocks[j]
            if (a.start < b.end && b.start < a.end) {
                conflicts += "\"${a.title}\" (${hm(a.start)}-${hm(a.end)}) overlaps \"${b.title}\" (${hm(b.start)}-${hm(b.end)})"
            }
        }
        for (m in meetingBlocks) for (r in fixed.filter { it.kind == BlockKind.ROUTINE }) {
            if (m.start < r.end && r.start < m.end) {
                conflicts += "Meeting \"${m.title}\" (${hm(m.start)}) falls on your routine \"${r.title}\""
            }
        }

        // 2. Free intervals inside working hours, from "now" if planning the current day.
        var cursor = dayStart
        if (date == now.toLocalDate() && now.isAfter(dayStart)) cursor = roundUp(now)
        val free = ArrayList<Slot>()
        val buffer = settings.bufferMinutes.toLong()
        if (cursor.isBefore(dayEnd)) {
            var c = cursor
            for (b in fixed) {
                val bs = b.start.minusMinutes(buffer); val be = b.end.plusMinutes(buffer)
                if (be <= c) continue
                if (bs >= dayEnd) break
                if (bs > c) free += Slot(c, minOf(bs, dayEnd))
                c = maxOf(c, be)
                if (c >= dayEnd) break
            }
            if (c < dayEnd) free += Slot(c, dayEnd)
        }
        val capacity = free.sumOf { it.minutes }

        // 3. Candidates for this day, in rank order.
        val candidates = ranked.filter { r ->
            val t = r.task
            val dueDate = t.due?.toLocalDate()
            when {
                dueDate != null && !dueDate.isAfter(date) -> true          // due today or overdue
                t.plannedFor != null -> !t.plannedFor.isAfter(date)        // explicitly planned
                else -> true                                               // unscheduled backlog fills leftover time
            }
        }
        val candidateIds = candidates.map { it.task.id }.toSet()

        // 4. Place, honouring dependencies: a task goes after every open blocker placed today.
        val blocks = ArrayList<PlanBlock>()
        val unplaced = ArrayList<Unplaced>()
        val blocked = ArrayList<Unplaced>()
        val placedEnd = HashMap<Long, LocalDateTime>()
        val failed = HashSet<Long>()
        val pending = ArrayDeque(candidates)
        var guard = candidates.size * candidates.size + 10

        while (pending.isNotEmpty() && guard-- > 0) {
            val r = pending.removeFirst()
            val t = r.task
            val openBlockers = r.blockedBy
            val missing = openBlockers.filter { it.id !in candidateIds || it.id in failed }
            if (missing.isNotEmpty()) {
                blocked += Unplaced(r, "Cannot start until \"${missing.first().title}\" is done")
                failed += t.id
                continue
            }
            val notYet = openBlockers.filter { it.id !in placedEnd }
            if (notYet.isNotEmpty()) {
                // Blocker is a candidate still in the queue: retry after it. Circular waits end via the guard.
                if (pending.any { p -> notYet.any { it.id == p.task.id } }) { pending.addLast(r); continue }
                blocked += Unplaced(r, "Cannot start until \"${notYet.first().title}\" is done")
                failed += t.id
                continue
            }
            val earliest = openBlockers.mapNotNull { placedEnd[it.id] }.maxOrNull() ?: cursor
            val need = (t.estimatedMinutes ?: settings.defaultTaskMinutes).coerceAtLeast(5).toLong()
            val deadline = if (t.dueHasTime && t.due != null && t.due.toLocalDate() == date) t.due else null

            var placed = place(free, need, earliest, deadline, buffer)
            var lateNote: String? = null
            if (placed == null && deadline != null) {
                placed = place(free, need, earliest, null, buffer)
                if (placed != null) lateNote = "\"${t.title}\" cannot be finished before its ${hm(deadline)} deadline with today's schedule"
            }
            if (placed == null) {
                // Backlog items with no date only fill spare time; they are not "missed" when there is none.
                if (mustHappen(r, date)) {
                    unplaced += Unplaced(r, if (capacity == 0L) "No working time left on this day" else "No free time left on this day", need)
                }
                failed += t.id
                continue
            }
            lateNote?.let { conflicts += it }
            placed.forEachIndexed { i, s ->
                blocks += PlanBlock(s.start, s.end, BlockKind.TASK, t.title, t.id, if (placed.size > 1) "${i + 1}/${placed.size}" else "")
            }
            placedEnd[t.id] = placed.last().end
        }
        for (r in pending) blocked += Unplaced(r, "Tasks are waiting on each other in a circle")

        val all = (fixed + blocks).sortedBy { it.start }
        val taskMinutes = blocks.sumOf { it.minutes }
        return DayPlan(
            date = date,
            blocks = all,
            conflicts = conflicts.distinct(),
            unplaced = unplaced,
            blocked = blocked,
            freeMinutes = free.sumOf { it.minutes },
            taskMinutes = taskMinutes,
            capacityMinutes = capacity
        )
    }

    private fun mustHappen(r: RankedTask, date: LocalDate): Boolean {
        val t = r.task
        val dueDate = t.due?.toLocalDate()
        return (dueDate != null && !dueDate.isAfter(date)) || (t.plannedFor != null && !t.plannedFor.isAfter(date))
    }

    private class Slot(var start: LocalDateTime, var end: LocalDateTime) {
        val minutes: Long get() = maxOf(0, ChronoUnit.MINUTES.between(start, end))
    }

    /**
     * First fit: the earliest single free slot that holds the whole task. If none does and the task is
     * long, split it over several slots (pieces of at least [MIN_PIECE] minutes). Consumes the free time used.
     */
    private fun place(free: MutableList<Slot>, need: Long, earliest: LocalDateTime, deadline: LocalDateTime?, buffer: Long): List<Slot>? {
        fun usable(s: Slot): Slot? {
            val st = maxOf(s.start, earliest)
            val en = if (deadline != null) minOf(s.end, deadline) else s.end
            return if (st < en) Slot(st, en) else null
        }
        for (s in free) {
            val u = usable(s) ?: continue
            if (u.minutes >= need) {
                val block = Slot(u.start, u.start.plusMinutes(need))
                consume(free, block, buffer)
                return listOf(block)
            }
        }
        if (need < 2 * MIN_PIECE) return null
        val pieces = ArrayList<Slot>()
        var left = need
        for (s in free) {
            val u = usable(s) ?: continue
            if (u.minutes < MIN_PIECE) continue
            val take = minOf(left, u.minutes)
            if (take < MIN_PIECE && left > take) continue
            pieces += Slot(u.start, u.start.plusMinutes(take))
            left -= take
            if (left <= 0) break
        }
        if (left > 0) return null
        pieces.forEach { consume(free, it, buffer) }
        return pieces
    }

    private fun consume(free: MutableList<Slot>, used: Slot, buffer: Long) {
        val it = free.listIterator()
        while (it.hasNext()) {
            val s = it.next()
            if (used.end <= s.start || used.start >= s.end) continue
            it.remove()
            if (used.start > s.start) it.add(Slot(s.start, used.start))
            val after = used.end.plusMinutes(buffer)
            if (after < s.end) it.add(Slot(after, s.end))
        }
        free.sortBy { it.start }
    }

    private fun roundUp(t: LocalDateTime): LocalDateTime {
        val base = t.truncatedTo(ChronoUnit.MINUTES)
        val up = if (base == t) base else base.plusMinutes(1)
        val rem = up.minute % 5
        return if (rem == 0) up else up.plusMinutes((5 - rem).toLong())
    }

    private fun hm(d: LocalDateTime) = "%02d:%02d".format(d.hour, d.minute)

    companion object {
        const val MIN_PIECE = 25L
    }
}
