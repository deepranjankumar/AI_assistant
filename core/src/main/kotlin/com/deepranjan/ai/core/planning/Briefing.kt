package com.deepranjan.ai.core.planning

import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.PlannerSettings
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.speech.HindiSpeech
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Everything the morning briefing shows. Built only from saved records; nothing is invented. */
data class DailyBriefing(
    val date: LocalDate,
    val userName: String,
    val userNameHi: String,
    val generatedAt: LocalDateTime,
    val top: List<RankedTask>,
    val others: List<RankedTask>,
    val meetings: List<Meeting>,
    val commitments: List<RankedTask>,
    val overdue: List<RankedTask>,
    val reminders: List<Reminder>,
    val plan: DayPlan,
    /** Rule-based observations about the day. Each is derived from the data above. */
    val focus: List<String>,
    val goals: List<Goal>
) {
    val isEmpty: Boolean get() = top.isEmpty() && meetings.isEmpty() && reminders.isEmpty()
}

class BriefingBuilder(
    private val priorityEngine: PriorityEngine = PriorityEngine(),
    private val scheduler: DayScheduler = DayScheduler()
) {

    fun build(
        date: LocalDate,
        now: LocalDateTime,
        settings: PlannerSettings,
        tasks: List<Task>,
        goals: List<Goal>,
        meetings: List<Meeting>,
        routines: List<Routine>,
        reminders: List<Reminder>
    ): DailyBriefing {
        // Rank as of the planned day so "due tomorrow" reads correctly when planning ahead.
        val asOf = if (date == now.toLocalDate()) now else date.atTime(settings.workStart)
        val ranked = priorityEngine.rank(tasks, goals, asOf)
        val dayMeetings = meetings
            .filter { it.start.toLocalDate() == date && it.status != MeetingStatus.FAILED }
            .sortedBy { it.start }
        val plan = scheduler.plan(date, asOf, settings, dayMeetings, routines, ranked)

        // Relevant today: due/overdue, planned for today or earlier, or actually placed in today's schedule.
        val placedIds = plan.blocks.filter { it.kind == BlockKind.TASK }.map { it.refId }.toSet()
        val relevant = ranked.filter { r ->
            val t = r.task
            val dueDate = t.due?.toLocalDate()
            (dueDate != null && !dueDate.isAfter(date)) ||
                (t.plannedFor != null && !t.plannedFor.isAfter(date)) ||
                t.id in placedIds ||
                r.quadrant == Quadrant.DO_FIRST
        }
        val actionable = relevant.filter { !it.isBlocked }
        val top = actionable.take(3)
        val others = relevant.filter { it !in top }
        val commitments = ranked.filter { it.task.isCommitment }
        val overdue = ranked.filter { it.overdueDays > 0 || (it.task.dueHasTime && it.task.due != null && it.task.due.isBefore(asOf)) }
        val dayReminders = reminders.filter { it.enabled && it.at.toLocalDate() == date }.sortedBy { it.at }
        val activeGoals = goals.filter { it.active }

        return DailyBriefing(
            date = date,
            userName = settings.userName,
            userNameHi = settings.userNameHi,
            generatedAt = now,
            top = top,
            others = others,
            meetings = dayMeetings,
            commitments = commitments,
            overdue = overdue,
            reminders = dayReminders,
            plan = plan,
            focus = focus(date, top, ranked, relevant, overdue, commitments, plan, activeGoals),
            goals = activeGoals
        )
    }

    private fun focus(
        date: LocalDate,
        top: List<RankedTask>,
        ranked: List<RankedTask>,
        relevant: List<RankedTask>,
        overdue: List<RankedTask>,
        commitments: List<RankedTask>,
        plan: DayPlan,
        goals: List<Goal>
    ): List<String> {
        val out = ArrayList<String>()
        if (overdue.isNotEmpty()) {
            out += "Clear the ${overdue.size} overdue item${s(overdue.size)} first, starting with \"${overdue.first().task.title}\"."
        }
        plan.conflicts.forEach { out += "Resolve a clash: $it." }
        if (plan.unplaced.isNotEmpty()) {
            val over = plan.unplaced.sumOf { it.minutes }
            val last = plan.unplaced.last().ranked.task.title
            out += "The day is over capacity by about ${over} minutes. Consider moving \"$last\" to another day."
        }
        commitments.firstOrNull { c ->
            val due = c.task.due?.toLocalDate()
            due != null && !due.isBefore(date) && due.toEpochDay() - date.toEpochDay() <= 2
        }?.let { c ->
            val to = if (c.task.committedTo.isNotBlank()) " to ${c.task.committedTo}" else ""
            out += "You promised \"${c.task.title}\"$to by ${c.task.due!!.toLocalDate()}."
        }
        plan.blocked.firstOrNull()?.let { out += "\"${it.ranked.task.title}\" is stuck: ${it.why.replaceFirstChar { c -> c.lowercase() }}." }
        ranked.firstOrNull { it.task.carriedOver >= 3 }?.let {
            out += "\"${it.task.title}\" has been postponed ${it.task.carriedOver} times. Decide today: do it, delegate it or drop it."
        }
        if (goals.isNotEmpty() && relevant.isNotEmpty() && relevant.none { it.task.goalId != null }) {
            val g = goals.first()
            out += "Nothing planned today moves a goal forward. Consider 30 minutes for \"${g.title}\"."
        }
        if (out.isEmpty() && top.isNotEmpty()) out += "The day looks manageable. Start with \"${top.first().task.title}\"."
        return out
    }

    private fun s(n: Int) = if (n == 1) "" else "s"
}

/** Turns a [DailyBriefing] into the English screen text and the Hindi speech script. */
object BriefingRenderer {

    private val dateFmt = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    fun english(b: DailyBriefing): String = buildString {
        val greet = if (b.generatedAt.toLocalDate() == b.date && b.generatedAt.hour < 12) "GOOD MORNING" else "PLAN FOR ${b.date.format(dateFmt).uppercase()}"
        appendLine("$greet, ${b.userName.uppercase()}.")
        appendLine(b.date.format(dateFmt))
        appendLine()
        if (b.isEmpty && b.others.isEmpty()) {
            appendLine("Nothing is saved for this day yet. Tell me your objectives and I will plan them.")
            return@buildString
        }
        appendLine("TODAY'S PRIORITIES")
        if (b.top.isEmpty()) appendLine("  No open tasks need attention today.")
        b.top.forEachIndexed { i, r -> append(taskLines(i + 1, r)) }
        if (b.meetings.isNotEmpty()) {
            appendLine()
            appendLine("MEETINGS")
            b.meetings.forEach { m ->
                val who = if (m.attendees.isNotBlank()) " with ${m.attendees}" else ""
                appendLine("  ${m.start.format(timeFmt)}-${m.end.format(timeFmt)}  ${m.title}$who")
            }
        }
        if (b.commitments.isNotEmpty()) {
            appendLine()
            appendLine("PENDING COMMITMENTS")
            b.commitments.forEach { c ->
                val to = if (c.task.committedTo.isNotBlank()) " (to ${c.task.committedTo})" else ""
                val due = c.task.due?.let { ", due ${it.toLocalDate()}" } ?: ""
                appendLine("  - ${c.task.title}$to$due")
            }
        }
        if (b.overdue.isNotEmpty()) {
            appendLine()
            appendLine("OVERDUE")
            b.overdue.forEach { appendLine("  - ${it.task.title} (${it.reasons.firstOrNull() ?: "overdue"})") }
        }
        if (b.others.isNotEmpty()) {
            appendLine()
            appendLine("ALSO ON YOUR LIST")
            b.others.take(8).forEach { appendLine("  - ${it.task.title} [${it.priority.label}] ${if (it.isBlocked) "- " + it.reasons.last() else ""}".trimEnd()) }
            if (b.others.size > 8) appendLine("  ... and ${b.others.size - 8} more")
        }
        if (b.reminders.isNotEmpty()) {
            appendLine()
            appendLine("REMINDERS")
            b.reminders.forEach { appendLine("  ${it.at.format(timeFmt)}  ${it.title}") }
        }
        if (b.plan.blocks.isNotEmpty()) {
            appendLine()
            appendLine("SCHEDULE")
            b.plan.blocks.forEach { blk ->
                val tag = when (blk.kind) { BlockKind.MEETING -> "Meeting"; BlockKind.ROUTINE -> "Routine"; BlockKind.TASK -> "Task" }
                val part = if (blk.part.isNotEmpty()) " (part ${blk.part})" else ""
                appendLine("  ${blk.start.format(timeFmt)}-${blk.end.format(timeFmt)}  [$tag] ${blk.title}$part")
            }
        }
        if (b.focus.isNotEmpty()) {
            appendLine()
            appendLine("FOCUS")
            b.focus.forEach { appendLine("  - $it") }
        }
    }.trimEnd()

    private fun taskLines(n: Int, r: RankedTask): String = buildString {
        val t = r.task
        appendLine("  $n. ${t.title}")
        appendLine("     Priority: ${r.priority.label} (${r.quadrant.label})")
        appendLine("     Deadline: ${t.due?.let { if (t.dueHasTime) it.format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH)) else it.toLocalDate().format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) } ?: "None set"}")
        appendLine("     Estimated duration: ${t.estimatedMinutes?.let { "$it min" } ?: "Not estimated"}")
        appendLine("     Dependencies: ${if (r.blockedBy.isEmpty()) "None" else r.blockedBy.joinToString(", ") { it.title }}")
        appendLine("     Reason: ${r.reason}")
        appendLine("     Status: ${t.status.label}")
    }

    /**
     * The spoken briefing. Mirrors the product goal: greeting, the plan, three highest priorities,
     * meetings, pending commitments, and what to focus on.
     */
    fun hindi(b: DailyBriefing): String = buildString {
        append(HindiSpeech.greeting(b.generatedAt.toLocalTime(), b.userNameHi)).append(' ')
        val today = b.generatedAt.toLocalDate()
        if (b.date == today) append("आज ${HindiSpeech.weekday(b.date)}, ${HindiSpeech.date(b.date)} है। यह रही आज की आपकी योजना। ")
        else append("यह रही ${HindiSpeech.day(b.date, today)} की आपकी योजना। ")

        if (b.isEmpty && b.others.isEmpty()) {
            append("इस दिन के लिए अभी कुछ सेव नहीं है। मुझे अपने लक्ष्य बताइए, मैं योजना बना दूँगा।")
            return@buildString
        }
        when (b.top.size) {
            0 -> append("आज कोई ज़रूरी काम बाकी नहीं है। ")
            1 -> append("आज की सबसे ज़रूरी प्राथमिकता है: ${b.top[0].task.title}। ")
            else -> {
                append("आज की ${hiCount(b.top.size)} सबसे ज़रूरी प्राथमिकताएँ हैं। ")
                b.top.forEachIndexed { i, r -> append("${HindiSpeech.ordinal(i)}, ${r.task.title}। ") }
            }
        }
        if (b.meetings.isEmpty()) append("आज कोई meeting नहीं है। ")
        else {
            append("आज आपकी ${b.meetings.size} meeting ${if (b.meetings.size == 1) "है" else "हैं"}। ")
            b.meetings.forEach { m -> append("${HindiSpeech.time(m.start.toLocalTime())}, ${m.title}। ") }
        }
        if (b.commitments.isNotEmpty()) {
            append("आपके ${b.commitments.size} commitment बाकी हैं। ")
            b.commitments.take(3).forEach { c ->
                val to = if (c.task.committedTo.isNotBlank()) "${c.task.committedTo} को, " else ""
                append("$to${c.task.title}। ")
            }
        }
        if (b.overdue.isNotEmpty()) append("${b.overdue.size} काम अपनी समय-सीमा पार कर चुके हैं। ")
        if (b.plan.conflicts.isNotEmpty()) append("ध्यान दीजिए, आज के schedule में ${b.plan.conflicts.size} टकराव है। ")
        if (b.top.isNotEmpty()) append("आज सबसे पहले ${b.top[0].task.title} पर ध्यान दीजिए। ")
        append("आपका दिन शुभ हो।")
    }.trim()

    private fun hiCount(n: Int) = when (n) { 2 -> "दो"; 3 -> "तीन"; else -> n.toString() }
}
