package com.deepranjan.ai.core

import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmResult
import com.deepranjan.ai.core.meeting.MeetingReport
import com.deepranjan.ai.core.meeting.MeetingSummarizer
import com.deepranjan.ai.core.meeting.SpeakerAssigner
import com.deepranjan.ai.core.meeting.SpeakerTurn
import com.deepranjan.ai.core.meeting.TranscriptChunker
import com.deepranjan.ai.core.meeting.TranscriptSegment
import com.deepranjan.ai.core.meeting.deadlineDate
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.review.CarryAction
import com.deepranjan.ai.core.review.CarryForwardPolicy
import com.deepranjan.ai.core.review.ReviewAnswers
import com.deepranjan.ai.core.review.ReviewParser
import com.deepranjan.ai.core.review.ReviewProcessor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReviewMeetingTest {

    private val evening = TODAY.atTime(20, 30)
    private val modelReview = """{"completed":["File GST return","Meeting with Sharma ji"],"incomplete":["Warehouse audit"],
        "decisions":["Dispatch fixed on Monday and Thursday"],
        "new_commitments":[{"what":"Send quotation","to_whom":"Verma Traders","by_when":"Thursday"}],
        "problems":["Staff shortage delayed the audit"],"lessons":["Plan audits on days with full staff"],
        "tomorrow_targets":["Finish warehouse audit","Go to the bank"]}"""

    @Test fun reviewIsAppliedToRealTasksOnly() {
        val tasks = listOf(
            task(1, "File GST return", due = TODAY.atStartOfDay()),
            task(2, "Finish warehouse audit", due = TODAY.atStartOfDay(), importance = 5),
            task(3, "Pay supplier", plannedFor = TODAY),
            task(4, "Order packaging", due = TODAY.plusDays(5).atStartOfDay()),
            task(5, "Morning stock check", plannedFor = TODAY).copy(status = TaskStatus.DONE, completedAt = TODAY.atTime(9, 30))
        )
        val ex = ReviewParser.fromModelOutput(modelReview, evening)!!
        assertEquals(LocalDate.of(2026, 12, 31), ex.newCommitments.single().due)
        val out = ReviewProcessor().process(TODAY, evening, ReviewAnswers(accomplished = "x"), ex, tasks, emptyList(), emptyList())

        assertEquals(listOf(1L), out.toComplete.map { it.id })
        assertEquals(listOf("Meeting with Sharma ji"), out.otherAccomplishments)
        // Unfinished and still relevant: carried. The future task (4) is untouched.
        assertEquals(setOf(2L, 3L), out.toCarry.map { it.task.id }.toSet())
        assertTrue(out.toAsk.isEmpty())
        // "Finish warehouse audit" is an existing task, so it is planned, not duplicated.
        assertEquals(listOf(2L), out.toPlanTomorrow.map { it.id })
        val newTitles = out.newTasks.map { it.title }
        assertEquals(listOf("Go to the bank", "Send quotation"), newTitles)
        val commitment = out.newTasks.first { it.isCommitment }
        assertEquals("Verma Traders", commitment.committedTo)
        assertEquals(LocalDate.of(2026, 12, 31), commitment.due!!.toLocalDate())
        assertEquals(TODAY.plusDays(1), out.newTasks.first { !it.isCommitment }.plannedFor)
        assertEquals(1, out.newDecisions.size)

        val r = out.report
        assertEquals(2, r.doneCount)                         // task 5 was already done, task 1 completed now
        assertTrue(r.completed.containsAll(listOf("Morning stock check", "File GST return", "Meeting with Sharma ji")))
        assertEquals(listOf("Finish warehouse audit", "Pay supplier"), r.incomplete)
        val text = r.english()
        for (h in listOf("DAILY PERFORMANCE REPORT", "COMPLETED TASKS", "INCOMPLETE TASKS", "IMPORTANT DECISIONS", "NEW COMMITMENTS", "PROBLEMS IDENTIFIED", "LESSONS LEARNED (AI-GENERATED", "TOMORROW'S PRIORITIES")) assertTrue(h, text.contains(h))
        assertTrue(text.contains("Send quotation (to Verma Traders), by 2026-12-31"))
    }

    @Test fun unclearCompletionIsAskedNotAssumed() {
        val tasks = listOf(task(1, "Pay supplier Gupta", due = TODAY.atStartOfDay()), task(2, "Pay supplier Verma", due = TODAY.atStartOfDay()))
        val ex = ReviewParser.fromModelOutput("""{"completed":["supplier payment"],"incomplete":[],"decisions":[],"new_commitments":[],"problems":[],"lessons":[],"tomorrow_targets":[]}""", evening)!!
        val out = ReviewProcessor().process(TODAY, evening, ReviewAnswers(), ex, tasks, emptyList(), emptyList())
        assertTrue(out.toComplete.isEmpty())
        assertEquals(1, out.uncertainCompletions.size)
        assertNotNull(out.uncertainCompletions.single().task)
    }

    @Test fun staleTasksAreNotCarriedForwardSilently() {
        fun decide(t: com.deepranjan.ai.core.model.Task, said: String = "", projects: Map<Long, Project> = emptyMap()) =
            CarryForwardPolicy.decide(t, TODAY, said, projects, emptyMap())
        assertEquals(CarryAction.CARRY, decide(task(1, "Pay supplier", due = TODAY.atStartOfDay())).action)
        assertEquals(CarryAction.ASK, decide(task(2, "Update brochure", carried = 3)).action)
        assertEquals(CarryAction.ASK, decide(task(3, "Attend trade fair", due = TODAY.atTime(11, 0), dueHasTime = true)).action)
        assertEquals(CarryAction.ASK, decide(task(4, "Old cleanup", due = TODAY.minusDays(20).atStartOfDay(), importance = 1)).action)
        val said = "Brochure update ki ab zaroorat nahi hai. Audit kal karunga."
        assertEquals(CarryAction.ASK, decide(task(5, "Update brochure"), said).action)
        assertEquals(CarryAction.CARRY, decide(task(6, "Finish warehouse audit"), said).action)
        val closed = mapOf(9L to Project(9, "Diwali campaign", active = false, createdAt = NOW))
        assertEquals(CarryAction.ASK, decide(task(7, "Print banners").copy(projectId = 9), projects = closed).action)
        // A commitment with a time today is still owed tomorrow.
        assertEquals(CarryAction.CARRY, decide(task(8, "Send quotation", due = TODAY.atTime(17, 0), dueHasTime = true, commitment = true)).action)
    }

    @Test fun reviewWithoutModelKeepsTheUsersOwnWordsAndInventsNoLessons() {
        val a = ReviewAnswers(accomplished = "GST return file kiya, Sharma ji se meeting", notCompleted = "nahi", problems = "Staff kam tha.", tomorrowTargets = "Audit khatam karna\nBank jana")
        val ex = ReviewParser.withoutModel(a, evening)
        assertEquals(listOf("GST return file kiya", "Sharma ji se meeting"), ex.completed)
        assertTrue(ex.incomplete.isEmpty())
        assertEquals(listOf("Audit khatam karna", "Bank jana"), ex.tomorrowTargets)
        assertTrue(ex.lessons.isEmpty()); assertFalse(ex.fromModel)
        assertTrue(a.asPrompt().contains("Q: What did you accomplish?\nA: GST return file kiya"))
    }

    @Test fun placeholdersFromTheModelAreNotTreatedAsContent() {
        val ex = ReviewParser.fromModelOutput("""{"completed":["None"],"incomplete":["N/A"],"decisions":[],"new_commitments":[{"what":"None","to_whom":"","by_when":""}],"problems":["Not stated"],"lessons":[],"tomorrow_targets":[]}""", evening)!!
        assertTrue(ex.completed.isEmpty() && ex.incomplete.isEmpty() && ex.newCommitments.isEmpty() && ex.problems.isEmpty())
    }

    // ---------------------------------------------------------------- meetings

    @Test fun speakersAreAssignedByOverlapAndRendered() {
        val segs = listOf(TranscriptSegment(0, 4000, "Chaliye shuru karte hain."), TranscriptSegment(4000, 6000, "Agenda sales hai."),
            TranscriptSegment(6200, 9000, "Sir, sales giri hai."), TranscriptSegment(20000, 21000, "Theek hai."))
        val turns = listOf(SpeakerTurn(0, 6100, 0), SpeakerTurn(6100, 9500, 1))
        val out = SpeakerAssigner.assign(segs, turns)
        assertEquals(listOf(0, 0, 1, -1), out.map { it.speaker })
        assertEquals("Speaker 1: Chaliye shuru karte hain. Agenda sales hai.\nSpeaker 2: Sir, sales giri hai.\nSpeaker ?: Theek hai.", SpeakerAssigner.render(out))
        assertEquals("a\nb", SpeakerAssigner.render(listOf(TranscriptSegment(0, 1, "a"), TranscriptSegment(1, 2, "b"))))
    }

    private val modelReport = """{"objective":"Review Patna sales and onboard Gupta Enterprises.","summary":"Sales fell 12 percent because of dispatch delays.",
        "decisions":["Dispatch fixed on Monday and Thursday"],
        "action_items":[{"task":"Send new rate card","owner":"Rakesh","deadline":"Friday"},{"task":"Follow up deposit","owner":"Amit","deadline":"5 January"},{"task":"Check stock","owner":"","deadline":""}],
        "risks":["January target may be missed"],"follow_up":["Review meeting next Tuesday"]}"""

    @Test fun meetingReportHasEveryRequiredSection() {
        val r = MeetingReport.fromModelOutput(modelReport)!!
        assertEquals(listOf("Rakesh", "Amit"), r.responsiblePersons)
        assertEquals("Not stated", r.actionItems[2].owner)
        assertEquals(2, r.deadlines.size)
        assertEquals(LocalDate.of(2027, 1, 1), r.actionItems[0].deadlineDate(NOW))
        assertEquals(LocalDate.of(2027, 1, 5), r.actionItems[1].deadlineDate(NOW))
        assertNull(r.actionItems[2].deadlineDate(NOW))
        val text = r.english("Patna sales review", NOW, 42, "Rakesh, Amit")
        for (h in listOf("MEETING REPORT", "Meeting Objective:", "Discussion Summary:", "Important Decisions:", "Action Items:", "Responsible Persons:", "Deadlines:", "Risks:", "Follow-up Required:")) assertTrue(h, text.contains(h))
        assertEquals(r, MeetingReport.fromJson(r.toJson()))
        assertNull(MeetingReport.fromModelOutput("no json"))
    }

    /** Stand-in model with a tiny context so the long-meeting path is exercised deterministically. */
    private class ScriptedLlm(override val contextSize: Int, val reply: (LlmRequest) -> String) : LlmEngine {
        val requests = ArrayList<LlmRequest>()
        override fun countTokens(text: String) = text.length / 4
        override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult { requests += request; return LlmResult(reply(request)) }
        override fun cancel() {}
    }

    @Test fun shortMeetingIsSummarisedInOnePass() = runTest {
        val llm = ScriptedLlm(4096) { modelReport }
        val r = MeetingSummarizer(llm).summarize("Speaker 1: Aaj ka agenda sales hai.", NOW)
        assertEquals(1, llm.requests.size)
        assertEquals(3, r.actionItems.size)
        assertTrue(r.provenance.contains("automatic transcript"))
        assertTrue(llm.requests[0].messages[0].content.contains("Do not invent"))
        assertNotNull(llm.requests[0].jsonSchema)
    }

    @Test fun longMeetingIsSummarisedInPartsThenCombined() = runTest {
        val transcript = (1..400).joinToString("\n") { "Speaker ${it % 3 + 1}: Point number $it about distributor stock and payment schedule." }
        val llm = ScriptedLlm(2048) { req ->
            if (req.messages[0].content.contains("take notes")) """{"points":["Stock discussed"],"decisions":["Dispatch twice a week"],"action_items":[{"task":"Send rate card","owner":"Rakesh","deadline":"Friday"}],"risks":[]}"""
            else modelReport
        }
        var last = 0 to 0
        val r = MeetingSummarizer(llm).summarize(transcript, NOW) { d, t -> last = d to t }
        val noteCalls = llm.requests.count { it.messages[0].content.contains("take notes") }
        assertTrue("expected several parts, got $noteCalls", noteCalls >= 3)
        assertEquals(noteCalls + 1, llm.requests.size)
        assertTrue(llm.requests.all { llm.countTokens(it.messages.joinToString { m -> m.content }) + it.maxTokens <= llm.contextSize })
        assertTrue(llm.requests.last().messages[1].content.contains("Action: Send rate card | Owner: Rakesh | Deadline: Friday"))
        assertTrue(r.provenance.contains("summarised in $noteCalls parts"))
        assertEquals(last.first, last.second)
    }

    @Test fun chunkerNeverExceedsTheBudgetAndLosesNothing() {
        val text = (1..200).joinToString("\n") { "Line $it " + "word ".repeat(it % 40) } + "\n" + "x".repeat(5000)
        val count: (String) -> Int = { it.length / 4 }
        val chunks = TranscriptChunker.split(text, 300, count)
        assertTrue(chunks.all { count(it) <= 300 })
        assertEquals(text.replace(Regex("\\s+"), ""), chunks.joinToString("").replace(Regex("\\s+"), ""))
    }
}
