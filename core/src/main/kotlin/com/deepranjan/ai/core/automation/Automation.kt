package com.deepranjan.ai.core.automation

import com.deepranjan.ai.core.model.PlannerSettings
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

enum class AutomationEvent { MORNING_BRIEFING, EVENING_REVIEW }

/** What has already run, persisted by the app so it survives restarts. */
data class AutomationState(
    val lastBriefingDate: LocalDate? = null,
    val lastReviewPromptDate: LocalDate? = null,
    val lastReviewDoneDate: LocalDate? = null
)

data class CatchUp(val event: AutomationEvent, val late: Boolean)

/**
 * Pure timing rules for the automation engine. The Android layer only asks "when is the next
 * alarm?" and "what did we miss while the phone was off?" and arms the system accordingly.
 */
object AutomationPlanner {

    /** Next time the daily event should fire, strictly after [now]. */
    fun nextDaily(time: LocalTime, now: LocalDateTime): LocalDateTime {
        val today = now.toLocalDate().atTime(time)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    fun next(event: AutomationEvent, settings: PlannerSettings, now: LocalDateTime): LocalDateTime = when (event) {
        AutomationEvent.MORNING_BRIEFING -> nextDaily(settings.morningBriefingTime, now)
        AutomationEvent.EVENING_REVIEW -> nextDaily(settings.eveningReviewTime, now)
    }

    /**
     * Events whose time has passed today without running, e.g. because the phone was switched off
     * or the process was killed. A morning briefing is still useful until the evening review time;
     * an evening review prompt is still useful until midnight.
     */
    fun missed(settings: PlannerSettings, state: AutomationState, now: LocalDateTime): List<CatchUp> {
        val today = now.toLocalDate()
        val t = now.toLocalTime()
        val out = ArrayList<CatchUp>()
        if (state.lastBriefingDate != today && !t.isBefore(settings.morningBriefingTime) && t.isBefore(settings.eveningReviewTime)) {
            out += CatchUp(AutomationEvent.MORNING_BRIEFING, late = ChronoUnit.MINUTES.between(settings.morningBriefingTime, t) > LATE_AFTER_MINUTES)
        }
        if (state.lastReviewPromptDate != today && state.lastReviewDoneDate != today && !t.isBefore(settings.eveningReviewTime)) {
            out += CatchUp(AutomationEvent.EVENING_REVIEW, late = ChronoUnit.MINUTES.between(settings.eveningReviewTime, t) > LATE_AFTER_MINUTES)
        }
        return out
    }

    const val LATE_AFTER_MINUTES = 10L
}

data class ReminderFire(val reminder: Reminder, val scheduledFor: LocalDateTime, val late: Boolean)

object ReminderPlanner {

    /** The next moment this reminder should fire at or after [from], or null if it is finished. */
    fun nextFire(r: Reminder, from: LocalDateTime): LocalDateTime? {
        if (!r.enabled) return null
        val lastFired = r.lastFired
        return when (r.repeat) {
            Repeat.NONE -> if (lastFired == null) r.at else null
            Repeat.DAILY -> advance(r.at, from, lastFired) { it.plusDays(1) }
            Repeat.WEEKLY -> advance(r.at, from, lastFired) { it.plusWeeks(1) }
            Repeat.WEEKDAYS -> advance(firstWeekday(r.at), from, lastFired) { nextWeekday(it) }
        }
    }

    private fun advance(first: LocalDateTime, from: LocalDateTime, lastFired: LocalDateTime?, step: (LocalDateTime) -> LocalDateTime): LocalDateTime {
        var t = first
        // Skip occurrences that already fired; then skip stale ones older than the grace window.
        while ((lastFired != null && !t.isAfter(lastFired)) || t.isBefore(from.minusHours(REPEAT_GRACE_HOURS))) t = step(t)
        return t
    }

    private fun isWeekend(d: LocalDateTime) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
    private fun firstWeekday(d: LocalDateTime): LocalDateTime { var t = d; while (isWeekend(t)) t = t.plusDays(1); return t }
    private fun nextWeekday(d: LocalDateTime): LocalDateTime { var t = d.plusDays(1); while (isWeekend(t)) t = t.plusDays(1); return t }

    /**
     * Reminders that should fire right now, including ones missed while the device was off.
     * A one-off reminder missed by more than [ONE_OFF_GRACE_HOURS] is still delivered, marked late,
     * because silently dropping something the user asked to be reminded of is worse than a late notice.
     */
    fun due(reminders: List<Reminder>, now: LocalDateTime): List<ReminderFire> = reminders.mapNotNull { r ->
        val t = nextFire(r, now) ?: return@mapNotNull null
        if (t.isAfter(now)) null else ReminderFire(r, t, late = ChronoUnit.MINUTES.between(t, now) > 5)
    }

    /** The earliest upcoming fire time across all reminders, for arming a single alarm. */
    fun nextAlarm(reminders: List<Reminder>, now: LocalDateTime): LocalDateTime? =
        reminders.mapNotNull { nextFire(it, now) }.filter { it.isAfter(now) }.minOrNull()

    const val REPEAT_GRACE_HOURS = 6L
    const val ONE_OFF_GRACE_HOURS = 12L
}
