package com.deepranjan.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.core.memory.Vectors
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.GoalHorizon
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import com.deepranjan.ai.core.model.Routine
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.data.AppDatabase
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.data.Repository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalTime

/** Everything the assistant is asked to remember must still be there after the app (and the model) restarts. */
@RunWith(AndroidJUnit4::class)
class PersistenceTest {

    @Test fun everyKindOfRecordSurvivesClosingAndReopeningTheDatabase() = runBlocking {
        val ctx = testApp()
        val name = "persist-${System.nanoTime()}.db"
        var db = AppDatabase.plainFileForTests(ctx, name)
        var repo = Repository(db)

        val projectId = repo.saveProject(Project(name = "Patna distribution", category = "Business", description = "North Bihar", createdAt = NOW))
        val goalId = repo.saveGoal(Goal(title = "Reach 50 distributors", horizon = GoalHorizon.LONG_TERM, targetDate = NOW.toLocalDate().plusYears(1), projectId = projectId, progressPercent = 20, createdAt = NOW))
        val blocker = repo.saveTask(Task(title = "Collect invoices", createdAt = NOW))
        val taskId = repo.saveTask(Task(
            title = "File GST return", notes = "हिंदी नोट", projectId = projectId, goalId = goalId, userPriority = Priority.HIGH, importance = 5,
            due = NOW.plusDays(1).withHour(17), dueHasTime = true, estimatedMinutes = 45, dependsOn = listOf(blocker), isCommitment = true, committedTo = "CA Verma",
            source = Source.VOICE, carriedOver = 2, plannedFor = NOW.toLocalDate(), createdAt = NOW))
        val meetingId = repo.saveMeeting(Meeting(title = "Sharma ji review", start = NOW.withHour(16), durationMinutes = 45, attendees = "Sharma ji", projectId = projectId,
            status = MeetingStatus.COMPLETED, transcript = "Speaker 1: ठीक है", reportJson = "{\"summary\":\"ok\"}", createdAt = NOW), "note")
        val memoryId = repo.addMemory(MemoryKind.PROJECT, "Verma Traders gets 45 days credit", Source.USER, confirmed = true, now = NOW)
        val vector = Vectors.normalize(FloatArray(768) { (it % 7) - 3f })
        repo.setMemoryEmbedding(memoryId, vector, "embed-gemma2")
        repo.saveDecision(Decision(title = "Dispatch on Monday and Thursday", meetingId = meetingId, source = Source.MEETING, decidedAt = NOW))
        repo.saveReminder(Reminder(title = "Medicine", at = NOW.withHour(21), repeat = Repeat.DAILY, lastFired = NOW.minusDays(1).withHour(21)))
        repo.saveRoutine(Routine(title = "Morning walk", time = LocalTime.of(6, 0), durationMinutes = 40, days = setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY)))
        repo.addChat(true, "कल मुझे distributor से मिलना है।", "", NOW)
        repo.addChat(false, "Added task.", "ठीक है दीपरंजन।", NOW)
        val reportId = repo.saveReport(ReportType.DAILY, NOW.toLocalDate(), "Daily performance report", "DAILY PERFORMANCE REPORT\n...", "नमस्ते", now = NOW)

        db.close()                                   // the app is closed, the phone restarts ...
        db = AppDatabase.plainFileForTests(ctx, name)
        repo = Repository(db)

        val t = repo.task(taskId)!!
        assertEquals("File GST return", t.title); assertEquals("हिंदी नोट", t.notes)
        assertEquals(Priority.HIGH, t.userPriority); assertEquals(5, t.importance); assertEquals(45, t.estimatedMinutes)
        assertEquals(NOW.plusDays(1).withHour(17), t.due); assertTrue(t.dueHasTime)
        assertEquals(listOf(blocker), t.dependsOn); assertTrue(t.isCommitment); assertEquals("CA Verma", t.committedTo)
        assertEquals(Source.VOICE, t.source); assertEquals(2, t.carriedOver); assertEquals(NOW.toLocalDate(), t.plannedFor)
        assertEquals(projectId, t.projectId); assertEquals(goalId, t.goalId)

        val g = repo.allGoals().single()
        assertEquals(GoalHorizon.LONG_TERM, g.horizon); assertEquals(20, g.progressPercent); assertEquals(NOW.toLocalDate().plusYears(1), g.targetDate)
        assertEquals("Business", repo.allProjects().single().category)

        val m = repo.meeting(meetingId)!!
        assertEquals(MeetingStatus.COMPLETED, m.status); assertEquals("Speaker 1: ठीक है", m.transcript); assertEquals(45, m.durationMinutes)

        val mem = repo.allMemories().single()
        assertEquals("Verma Traders gets 45 days credit", mem.item.text); assertTrue(mem.item.confirmed)
        assertEquals("embed-gemma2", mem.embeddingModel)
        assertTrue("embedding must come back bit-for-bit", vector.contentEquals(mem.vector!!))

        assertEquals("Dispatch on Monday and Thursday", repo.allDecisions().single().title)
        val r = repo.allReminders().single()
        assertEquals(Repeat.DAILY, r.repeat); assertEquals(NOW.minusDays(1).withHour(21), r.lastFired)
        val routine = repo.allRoutines().single()
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY), routine.days); assertEquals(LocalTime.of(6, 0), routine.time)
        val chat = repo.chat.first()
        assertEquals(listOf("कल मुझे distributor से मिलना है।", "Added task."), chat.map { it.text }); assertEquals("ठीक है दीपरंजन।", chat[1].speechHi)
        val rep = repo.report(reportId)!!
        assertEquals(ReportType.DAILY, rep.type); assertEquals("नमस्ते", rep.speechHi)
        db.close()
        ctx.getDatabasePath(name).delete()
        Unit
    }

    @Test fun editingAndDeletingKeepsTheDataConsistent() = runBlocking<Unit> {
        val repo = testApp().graph.repo
        // Correcting a memory invalidates its old embedding so search never uses a vector of the previous text.
        val id = repo.addMemory(MemoryKind.PREFERENCE, "Tea with sugar", Source.USER, true, NOW)
        repo.setMemoryEmbedding(id, FloatArray(8) { 1f }, "m")
        val item = repo.allMemories().first { it.item.id == id }.item
        repo.updateMemory(item.copy(text = "Tea without sugar"), NOW.plusMinutes(1))
        val after = repo.allMemories().first { it.item.id == id }
        assertEquals("Tea without sugar", after.item.text); assertNull(after.vector); assertEquals(NOW.plusMinutes(1), after.item.updatedAt)
        // Re-categorising without changing the text keeps the embedding.
        repo.setMemoryEmbedding(id, FloatArray(8) { 2f }, "m")
        repo.updateMemory(after.item.copy(kind = MemoryKind.PERSONAL), NOW.plusMinutes(2))
        assertNotNull(repo.allMemories().first { it.item.id == id }.vector)
        repo.deleteMemory(id)
        assertTrue(repo.allMemories().none { it.item.id == id })

        // Deleting a project or goal detaches its tasks instead of deleting or orphaning them.
        val p = repo.saveProject(Project(name = "Diwali campaign", createdAt = NOW))
        val g = repo.saveGoal(Goal(title = "Sell 500 gift boxes", projectId = p, createdAt = NOW))
        val t = repo.saveTask(Task(title = "Print banners", projectId = p, goalId = g, createdAt = NOW))
        repo.deleteProject(repo.allProjects().first { it.id == p })
        assertNull(repo.task(t)!!.projectId); assertNull(repo.allGoals().first { it.id == g }.projectId)
        repo.deleteGoal(repo.allGoals().first { it.id == g })
        assertNull(repo.task(t)!!.goalId)

        // Completing and reopening.
        repo.completeTask(repo.task(t)!!, NOW)
        assertEquals(TaskStatus.DONE, repo.task(t)!!.status); assertEquals(NOW, repo.task(t)!!.completedAt)
        repo.reopenTask(repo.task(t)!!)
        assertEquals(TaskStatus.PENDING, repo.task(t)!!.status); assertNull(repo.task(t)!!.completedAt)

        // A regenerated briefing replaces the earlier one for the same day; other report types accumulate.
        repo.saveReport(ReportType.BRIEFING, NOW.toLocalDate(), "Daily briefing", "v1", now = NOW, replaceSameDay = true)
        repo.saveReport(ReportType.BRIEFING, NOW.toLocalDate(), "Daily briefing", "v2", now = NOW, replaceSameDay = true)
        assertEquals("v2", repo.latestReport(ReportType.BRIEFING, NOW.toLocalDate())!!.body)
        assertEquals(1, repo.reports.first().count { it.type == ReportType.BRIEFING })

        // "Delete all my data" leaves nothing behind.
        repo.wipe()
        assertTrue(repo.allTasks().isEmpty() && repo.allProjects().isEmpty() && repo.allMemories().isEmpty() && repo.reports.first().isEmpty())
    }
}
