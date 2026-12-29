package com.deepranjan.ai.core

import com.deepranjan.ai.core.model.PlannerSettings
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.planning.BlockKind
import com.deepranjan.ai.core.planning.BriefingBuilder
import com.deepranjan.ai.core.planning.BriefingRenderer
import com.deepranjan.ai.core.planning.DayScheduler
import com.deepranjan.ai.core.planning.PriorityEngine
import com.deepranjan.ai.core.planning.Quadrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class PlanningTest {
    private val engine = PriorityEngine()
    private val scheduler = DayScheduler()
    private val settings = PlannerSettings()

    @Test fun overdueBeatsDueTodayBeatsUndated() {
        val ranked = engine.rank(listOf(
            task(1, "Undated"),
            task(2, "Due today", due = TODAY.atStartOfDay()),
            task(3, "Overdue", due = TODAY.minusDays(2).atStartOfDay())
        ), emptyList(), NOW)
        assertEquals(listOf(3L, 2L, 1L), ranked.map { it.task.id })
        assertEquals(2, ranked[0].overdueDays)
        assertTrue(ranked[0].reasons.first().contains("Overdue by 2 days"))
        assertTrue(ranked[1].reasons.first().contains("Due today"))
    }

    @Test fun completedAndCancelledTasksAreNotRanked() {
        val ranked = engine.rank(listOf(
            task(1, "Done").copy(status = TaskStatus.DONE), task(2, "Dropped").copy(status = TaskStatus.CANCELLED), task(3, "Open")
        ), emptyList(), NOW)
        assertEquals(listOf(3L), ranked.map { it.task.id })
    }

    @Test fun urgentVersusImportantQuadrants() {
        val ranked = engine.rank(listOf(
            task(1, "Urgent important", due = TODAY.atStartOfDay(), importance = 5),
            task(2, "Important only", importance = 5),
            task(3, "Urgent only", due = TODAY.atStartOfDay(), importance = 1),
            task(4, "Neither", importance = 1)
        ), emptyList(), NOW).associateBy { it.task.id }
        assertEquals(Quadrant.DO_FIRST, ranked.getValue(1).quadrant)
        assertEquals(Quadrant.SCHEDULE, ranked.getValue(2).quadrant)
        assertEquals(Quadrant.QUICK, ranked.getValue(3).quadrant)
        assertEquals(Quadrant.LATER, ranked.getValue(4).quadrant)
    }

    @Test fun commitmentAndGoalAddWeightWithReasons() {
        val ranked = engine.rank(listOf(
            task(1, "Plain"),
            task(2, "Send quotation", commitment = true, to = "Verma Traders"),
            task(3, "Call 5 new distributors", goalId = 9)
        ), listOf(goal(9, "Reach 50 distributors")), NOW).associateBy { it.task.id }
        assertTrue(ranked.getValue(2).score > ranked.getValue(1).score)
        assertTrue(ranked.getValue(2).reasons.any { it == "You committed this to Verma Traders" })
        assertTrue(ranked.getValue(3).reasons.any { it.contains("Reach 50 distributors") })
        assertEquals(Quadrant.SCHEDULE, ranked.getValue(3).quadrant)
    }

    @Test fun blockerInheritsUrgencyOfWhatWaitsOnIt() {
        val ranked = engine.rank(listOf(
            task(1, "Collect invoices"),
            task(2, "File GST return", due = TODAY.atStartOfDay(), importance = 5, dependsOn = listOf(1)),
            task(3, "Tidy desk")
        ), emptyList(), NOW)
        val collect = ranked.first { it.task.id == 1L }
        assertTrue("blocker must outrank unrelated work", ranked.indexOf(collect) < ranked.indexOfFirst { it.task.id == 3L })
        assertTrue(collect.reasons.any { it.contains("Needed before \"File GST return\"") })
        val gst = ranked.first { it.task.id == 2L }
        assertTrue(gst.isBlocked)
        assertTrue(gst.reasons.last().startsWith("Waiting on: \"Collect invoices\""))
    }

    @Test fun userPriorityIsRespected() {
        val ranked = engine.rank(listOf(task(1, "A", userPriority = Priority.LOW), task(2, "B", userPriority = Priority.CRITICAL)), emptyList(), NOW)
        assertEquals(2L, ranked.first().task.id)
        assertEquals(Priority.CRITICAL, ranked.first().priority)
        assertEquals(Priority.LOW, ranked.last().priority)
    }

    @Test fun cyclicDependenciesDoNotHang() {
        val ranked = engine.rank(listOf(task(1, "A", dependsOn = listOf(2)), task(2, "B", dependsOn = listOf(1))), emptyList(), NOW)
        assertEquals(2, ranked.size)
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), emptyList(), ranked)
        assertEquals(2, plan.blocked.size)
    }

    // ---------------------------------------------------------------- scheduler

    @Test fun tasksArePlacedAroundMeetingsInsideWorkingHours() {
        val ranked = engine.rank(listOf(
            task(1, "Audit", due = TODAY.atStartOfDay(), minutes = 120), task(2, "Emails", due = TODAY.atStartOfDay(), minutes = 30)
        ), emptyList(), NOW)
        val plan = scheduler.plan(TODAY, NOW, settings, listOf(meeting(7, "Sharma ji", 10, 0, 60)), emptyList(), ranked)
        val tasks = plan.blocks.filter { it.kind == BlockKind.TASK }
        assertTrue(tasks.isNotEmpty())
        val m = plan.blocks.first { it.kind == BlockKind.MEETING }
        for (b in tasks) {
            assertFalse("task overlaps meeting", b.start < m.end && m.start < b.end)
            assertFalse(b.start.toLocalTime().isBefore(settings.workStart))
            assertFalse(b.end.toLocalTime().isAfter(settings.workEnd))
        }
        assertTrue(plan.conflicts.isEmpty())
        assertEquals(150, plan.taskMinutes)
    }

    @Test fun overlappingMeetingsAreReportedAsConflict() {
        val plan = scheduler.plan(TODAY, NOW, settings, listOf(meeting(1, "Bank", 11, 0, 60), meeting(2, "Supplier", 11, 30, 60)), emptyList(), emptyList())
        assertEquals(1, plan.conflicts.size)
        assertTrue(plan.conflicts[0].contains("Bank") && plan.conflicts[0].contains("Supplier"))
    }

    @Test fun dependentTaskIsScheduledAfterItsBlocker() {
        val ranked = engine.rank(listOf(
            task(1, "Collect invoices", minutes = 60), task(2, "File GST return", due = TODAY.atStartOfDay(), importance = 5, dependsOn = listOf(1), minutes = 60)
        ), emptyList(), NOW)
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), emptyList(), ranked)
        val collect = plan.blocks.first { it.refId == 1L }; val gst = plan.blocks.first { it.refId == 2L }
        assertTrue(!gst.start.isBefore(collect.end))
    }

    @Test fun taskWithTimedDeadlineIsPlacedBeforeItOrFlagged() {
        val ok = engine.rank(listOf(task(1, "Send report", due = TODAY.atTime(11, 0), dueHasTime = true, minutes = 60)), emptyList(), NOW)
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), emptyList(), ok)
        assertTrue(!plan.blocks.single().end.isAfter(TODAY.atTime(11, 0)))

        // Meeting fills the whole morning: the deadline cannot be met and the user is told.
        val plan2 = scheduler.plan(TODAY, NOW, settings, listOf(meeting(5, "Workshop", 9, 0, 180)), emptyList(), ok)
        assertTrue(plan2.conflicts.any { it.contains("cannot be finished before its 11:00 deadline") })
    }

    @Test fun overCapacityDayListsWhatDidNotFit() {
        val many = (1..12L).map { task(it, "Job $it", due = TODAY.atStartOfDay(), minutes = 90) }
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), emptyList(), engine.rank(many, emptyList(), NOW))
        assertTrue(plan.unplaced.isNotEmpty())
        assertTrue(plan.loadPercent > 100)
        assertEquals(12, plan.blocks.map { it.refId }.distinct().size + plan.unplaced.size)
    }

    @Test fun undatedBacklogOnlyFillsSpareTimeAndIsNeverReportedAsMissed() {
        val backlog = (1..30L).map { task(it, "Someday $it", minutes = 60) }
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), emptyList(), engine.rank(backlog, emptyList(), NOW))
        assertTrue(plan.unplaced.isEmpty())
        assertTrue(plan.blocks.isNotEmpty())
    }

    @Test fun longTaskIsSplitAcrossFreeSlots() {
        val ranked = engine.rank(listOf(task(1, "Deep work", due = TODAY.atStartOfDay(), minutes = 240)), emptyList(), NOW)
        val meetings = listOf(meeting(1, "A", 11, 0, 60), meeting(2, "B", 14, 0, 60), meeting(3, "C", 16, 30, 60))
        val plan = scheduler.plan(TODAY, NOW, settings, meetings, emptyList(), ranked)
        val parts = plan.blocks.filter { it.kind == BlockKind.TASK }
        assertTrue(parts.size >= 2)
        assertEquals(240, parts.sumOf { it.minutes })
        assertTrue(parts.all { it.part.isNotEmpty() })
    }

    @Test fun planningTodayStartsFromNowNotFromMorning() {
        val afternoon = TODAY.atTime(15, 2)
        val ranked = engine.rank(listOf(task(1, "Call bank", due = TODAY.atStartOfDay())), emptyList(), afternoon)
        val plan = scheduler.plan(TODAY, afternoon, settings, emptyList(), emptyList(), ranked)
        assertEquals(TODAY.atTime(15, 5), plan.blocks.single().start)
    }

    @Test fun routinesAreFixedBlocks() {
        val routine = Routine(1, "Stock check", LocalTime.of(9, 0), 30)
        val ranked = engine.rank(listOf(task(1, "Audit", due = TODAY.atStartOfDay(), minutes = 60)), emptyList(), NOW)
        val plan = scheduler.plan(TODAY, NOW, settings, emptyList(), listOf(routine), ranked)
        val r = plan.blocks.first { it.kind == BlockKind.ROUTINE }; val t = plan.blocks.first { it.kind == BlockKind.TASK }
        assertTrue(!t.start.isBefore(r.end))
    }

    // ---------------------------------------------------------------- briefing

    @Test fun briefingShowsThreeActionablePrioritiesMeetingsAndCommitments() {
        val tasks = listOf(
            task(1, "Finish warehouse audit", due = TODAY.minusDays(1).atStartOfDay(), importance = 5, minutes = 120),
            task(2, "Pay supplier", due = TODAY.atStartOfDay(), importance = 4),
            task(3, "Send quotation", due = TODAY.plusDays(1).atStartOfDay(), commitment = true, to = "Verma Traders"),
            task(4, "File GST return", due = TODAY.atStartOfDay(), importance = 5, dependsOn = listOf(5)),
            task(5, "Collect invoices"),
            task(6, "Someday idea", importance = 1)
        )
        val b = BriefingBuilder().build(TODAY, NOW.withHour(6).withMinute(30), settings, tasks, emptyList(),
            listOf(meeting(1, "Sharma ji review", 16, 0, 45, attendees = "Sharma ji")), emptyList(),
            listOf(Reminder(1, "Take medicine", TODAY.atTime(21, 0))))
        assertEquals(3, b.top.size)
        assertTrue("blocked task must not be a top priority", b.top.none { it.task.id == 4L })
        assertEquals(1L, b.top.first().task.id)
        assertEquals(1, b.overdue.size)
        assertEquals(listOf(3L), b.commitments.map { it.task.id })

        val en = BriefingRenderer.english(b)
        assertTrue(en.startsWith("GOOD MORNING, DEEPRANJAN."))
        for (label in listOf("Priority:", "Deadline:", "Estimated duration:", "Dependencies:", "Reason:", "Status:", "MEETINGS", "PENDING COMMITMENTS", "OVERDUE", "SCHEDULE", "FOCUS")) {
            assertTrue("missing $label", en.contains(label))
        }
        assertTrue(en.contains("16:00-16:45  Sharma ji review with Sharma ji"))
        assertTrue(b.focus.any { it.contains("overdue") })

        val hi = BriefingRenderer.hindi(b)
        assertTrue(hi.startsWith("सुप्रभात दीपरंजन।"))
        assertTrue(hi.contains("तीन सबसे ज़रूरी प्राथमिकताएँ"))
        assertTrue(hi.contains("Finish warehouse audit"))
        assertTrue(hi.contains("शाम 4 बजे, Sharma ji review"))
        assertTrue(hi.contains("commitment"))
    }

    @Test fun emptyDayIsStatedHonestlyRatherThanFilledWithInventedTasks() {
        val b = BriefingBuilder().build(TODAY, NOW, settings, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertTrue(b.top.isEmpty() && b.others.isEmpty())
        assertTrue(BriefingRenderer.english(b).contains("Nothing is saved for this day yet"))
        assertTrue(BriefingRenderer.hindi(b).contains("अभी कुछ सेव नहीं है"))
    }

    @Test fun planningTomorrowUsesTomorrowsMeetingsAndDeadlines() {
        val tomorrow = TODAY.plusDays(1)
        val tasks = listOf(task(1, "Bank visit", due = tomorrow.atStartOfDay()), task(2, "Later", due = TODAY.plusDays(20).atStartOfDay()))
        val b = BriefingBuilder().build(tomorrow, NOW.withHour(21), settings, tasks, emptyList(),
            listOf(meeting(1, "Today only", 10), meeting(2, "Tomorrow call", 11, date = tomorrow)), emptyList(), emptyList())
        assertEquals(listOf("Tomorrow call"), b.meetings.map { it.title })
        assertEquals(1L, b.top.first().task.id)
        assertTrue(b.top.first().reasons.first().contains("Due today"))
        assertTrue(BriefingRenderer.hindi(b).contains("कल की आपकी योजना"))
    }
}
