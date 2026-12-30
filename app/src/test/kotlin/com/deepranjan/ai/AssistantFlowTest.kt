package com.deepranjan.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.review.ReviewAnswers
import com.deepranjan.ai.data.ReportType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * The assistant end to end with no AI model installed: the state the app is in straight after
 * installation, and the floor it never drops below. (With a model, command understanding is
 * exercised against the real model in the engine integration tests.)
 */
@RunWith(AndroidJUnit4::class)
class AssistantFlowTest {
    private val graph get() = testApp().graph
    private val devanagari = Regex("[\\u0900-\\u097F]")

    @Before fun reset() = runBlocking { graph.repo.wipe(); graph.settings.clear() }

    @Test fun spokenRequestsBecomeRecordsAndAreConfirmedInHindi() = runBlocking {
        val a = graph.assistant

        val r1 = a.handle("कल मुझे distributor से मिलना है।", viaVoice = true, now = NOW)
        val planned = graph.repo.allTasks().single()
        assertEquals(NOW.toLocalDate().plusDays(1), planned.plannedFor)
        assertEquals(Source.VOICE, planned.source)
        assertTrue(r1.speechHi.contains("दीपरंजन") && r1.speechHi.contains("कल की planning में जोड़ दिया"))
        assertFalse("screen text must be English", devanagari.containsMatchIn(r1.text.substringBefore('"')))

        val r2 = a.handle("Kal shaam 6 baje Sharma ji ke saath meeting rakh do.", viaVoice = false, now = NOW)
        val m = graph.repo.allMeetings().single()
        assertEquals(NOW.toLocalDate().plusDays(1).atTime(18, 0), m.start); assertEquals(MeetingStatus.SCHEDULED, m.status)
        assertTrue(r2.text.startsWith("Scheduled") && r2.speechHi.contains("शाम 6 बजे"))

        val r3 = a.handle("Remind me to call the bank at 4 pm today.", viaVoice = false, now = NOW)
        val rem = graph.repo.allReminders().single()
        assertEquals(NOW.withHour(16), rem.at); assertEquals("Call the bank at 4 pm today", rem.title)
        assertTrue(r3.speechHi.contains("याद दिला दूँगा"))

        // "tak" (by) makes it a deadline; "ko" (on) only plans the day.
        a.handle("Friday tak quotation bhejna hai", viaVoice = false, now = NOW)
        val byFriday = graph.repo.allTasks().first { it.title.contains("quotation", true) }
        assertEquals(LocalDate.of(2027, 1, 1), byFriday.due?.toLocalDate()); assertFalse(byFriday.dueHasTime)
        assertEquals(null, planned.due)

        // A reminder with no time is not guessed: the assistant asks.
        val r4 = a.handle("Remind me about the insurance", viaVoice = false, now = NOW)
        assertEquals(1, graph.repo.allReminders().size)
        assertTrue(r4.text.contains("When should I remind you"))
        // A time that has already passed is refused rather than silently scheduled.
        val r5 = a.handle("Remind me to call Verma at 6:00 am today", viaVoice = false, now = NOW)
        assertTrue(r5.text.contains("already passed")); assertEquals(1, graph.repo.allReminders().size)

        a.handle("याद रखना कि मुझे सुबह की चाय बिना चीनी के पसंद है।", viaVoice = true, now = NOW)
        val mem = graph.repo.allMemories().single().item
        assertTrue(mem.confirmed); assertEquals(Source.VOICE, mem.source); assertTrue(mem.text.contains("चाय"))

        // Questions about the day are answered from the database, exactly, with no model.
        val q = a.handle("What meetings do I have tomorrow?", viaVoice = false, now = NOW)
        assertTrue(q.text.contains("18:00") && q.text.contains("Sharma"))
        assertTrue(q.speechHi.contains("कल आपकी 1 meeting"))
        val none = a.handle("आज मेरी कोई meeting है?", viaVoice = false, now = NOW)
        assertEquals("You have no meetings today.", none.text)

        // Things that need reasoning say so plainly instead of pretending.
        val d = a.handle("मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?", viaVoice = false, now = NOW)
        assertTrue(d.text.contains("needs an AI model")); assertTrue(d.speechHi.contains("model"))

        // The whole conversation is kept, in order.
        val chat = graph.repo.chat.first()
        assertEquals(20, chat.size); assertTrue(chat.first().fromUser); assertFalse(chat.last().fromUser)
    }

    @Test fun aSpokenReminderKeepsTheUsersWordsWithoutTheTimeAndAQuestionIsNotAReminder() = runBlocking {
        val r = graph.assistant.handle("शाम चार बजे बैंक को कॉल करने की याद दिला दो", viaVoice = true, now = NOW)
        val rem = graph.repo.allReminders().single()
        assertEquals("बैंक को कॉल करने", rem.title); assertEquals(NOW.withHour(16), rem.at)
        assertEquals("the time is said once", 1, Regex("बजे").findAll(r.speechHi).count())
        val q = graph.assistant.handle("आज मेरी कौन सी मीटिंग है", viaVoice = true, now = NOW)
        assertEquals("You have no meetings today.", q.text); assertEquals(1, graph.repo.allReminders().size)
    }

    @Test fun completingATaskActsOnlyWhenItIsClearWhichOneIsMeant() = runBlocking {
        val a = graph.assistant
        graph.repo.saveTask(Task(title = "File GST return", createdAt = NOW))
        graph.repo.saveTask(Task(title = "Pay supplier Gupta", createdAt = NOW))
        graph.repo.saveTask(Task(title = "Pay supplier Verma", createdAt = NOW))

        val r = a.handle("GST return file kar diya hai, usko complete mark kar do.", viaVoice = false, now = NOW)
        assertEquals(TaskStatus.DONE, graph.repo.allTasks().first { it.title == "File GST return" }.status)
        assertTrue(r.speechHi.contains("पूरा हो गया"))

        // Two tasks fit: ask, do nothing yet.
        val ask = a.handle("supplier payment ho gaya", viaVoice = false, now = NOW)
        assertTrue(ask.needsConfirmation && ask.text.startsWith("Do you mean the task"))
        assertEquals(2, graph.repo.allTasks().count { it.isOpen })
        // "नहीं" leaves everything as it was.
        assertEquals("Okay, nothing was changed.", a.handle("नहीं", viaVoice = true, now = NOW).text)
        assertEquals(2, graph.repo.allTasks().count { it.isOpen })
        // Asked again and confirmed: exactly one task is completed.
        a.handle("supplier payment ho gaya", viaVoice = false, now = NOW)
        a.handle("haan", viaVoice = true, now = NOW)
        assertEquals(1, graph.repo.allTasks().count { it.isOpen })

        // No matching task: nothing changes and the assistant says so.
        val miss = a.handle("gym membership renew kar diya", viaVoice = false, now = NOW)
        assertTrue(miss.text.contains("could not find")); assertEquals(1, graph.repo.allTasks().count { it.isOpen })
    }

    @Test fun eveningReviewUpdatesTasksWritesTheReportAndPreparesTomorrow() = runBlocking {
        val today: LocalDate = NOW.toLocalDate()
        val evening = NOW.withHour(20).withMinute(30)
        graph.repo.saveTask(Task(title = "File GST return", due = today.atStartOfDay(), createdAt = NOW.minusDays(2)))
        graph.repo.saveTask(Task(title = "Finish warehouse audit", due = today.atStartOfDay(), importance = 5, createdAt = NOW.minusDays(2)))
        graph.repo.saveTask(Task(title = "Update brochure", plannedFor = today, carriedOver = 3, createdAt = NOW.minusDays(9)))

        val result = graph.review.submit(ReviewAnswers(
            accomplished = "File GST return", notCompleted = "warehouse audit", newCommitments = "", problems = "Staff kam tha",
            tomorrowTargets = "Finish warehouse audit\nBank jana hai"), now = evening)

        assertFalse(result.usedModel)
        val tasks = graph.repo.allTasks()
        assertEquals(TaskStatus.DONE, tasks.first { it.title == "File GST return" }.status)
        val audit = tasks.first { it.title == "Finish warehouse audit" }
        assertEquals(today.plusDays(1), audit.plannedFor); assertEquals(1, audit.carriedOver)
        // Postponed three times already: not carried silently, the user is asked.
        assertEquals(listOf("Update brochure"), result.outcome.toAsk.map { it.task.title })
        assertEquals(3, tasks.first { it.title == "Update brochure" }.carriedOver)
        assertTrue(tasks.any { it.title == "Bank jana hai" && it.plannedFor == today.plusDays(1) && it.source == Source.REVIEW })
        assertEquals(1, tasks.count { it.title == "Finish warehouse audit" })        // not duplicated

        val daily = graph.repo.latestReport(ReportType.DAILY, today)!!
        assertTrue(daily.body.contains("DAILY PERFORMANCE REPORT") && daily.body.contains("File GST return") && daily.body.contains("Staff kam tha"))
        assertFalse("no lessons are invented without a model", daily.body.contains("AI-GENERATED"))
        val tomorrow = graph.repo.report(result.tomorrowPlanReportId)!!
        assertEquals(today.plusDays(1), tomorrow.date); assertTrue(tomorrow.body.contains("Finish warehouse audit"))
        assertEquals(today, graph.settings.get().automation.lastReviewDoneDate)
        assertTrue(result.speechHi.contains("कल की योजना तैयार है"))

        // The user's answer to "still relevant?": dropping cancels the task and it leaves tomorrow's plan.
        graph.review.resolveStale(tasks.first { it.title == "Update brochure" }, keep = false, date = today)
        assertEquals(TaskStatus.CANCELLED, graph.repo.allTasks().first { it.title == "Update brochure" }.status)
        assertNotNull(graph.repo.latestReport(ReportType.BRIEFING, today.plusDays(1)))
    }
}
