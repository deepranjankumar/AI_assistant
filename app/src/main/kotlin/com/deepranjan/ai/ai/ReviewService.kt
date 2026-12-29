package com.deepranjan.ai.ai

import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.review.ReviewAnswers
import com.deepranjan.ai.core.review.ReviewOutcome
import com.deepranjan.ai.core.review.ReviewParser
import com.deepranjan.ai.core.review.ReviewProcessor
import com.deepranjan.ai.core.speech.HindiSpeech
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.data.Repository
import com.deepranjan.ai.data.SettingsStore
import java.time.LocalDate
import java.time.LocalDateTime

data class ReviewResult(val outcome: ReviewOutcome, val usedModel: Boolean, val tomorrowPlanReportId: Long, val speechHi: String)

/** The evening review: understand the answers, update the records, write the report, prepare tomorrow. */
class ReviewService(
    private val repo: Repository,
    private val ai: AiRuntime,
    private val planner: PlannerService,
    private val settings: SettingsStore,
    private val onDataChanged: suspend () -> Unit
) {
    private fun relevantToday(t: Task, date: LocalDate) =
        t.isOpen || (t.status == TaskStatus.DONE && t.completedAt?.toLocalDate() == date)

    suspend fun submit(answers: ReviewAnswers, now: LocalDateTime = LocalDateTime.now()): ReviewResult {
        val s = settings.get()
        val date = now.toLocalDate()
        val tasks = repo.allTasks().filter { relevantToday(it, date) }
        val openTitles = tasks.filter { it.isOpen }.map { it.title }

        var usedModel = false
        val extraction = if (!answers.isBlank && ai.llmAvailable()) {
            runCatching {
                val out = ai.withLlm("Understanding your review") { llm ->
                    llm.generate(LlmRequest(
                        listOf(LlmMessage.system(Prompts.reviewSystem(s.planner.userName, now, openTitles.take(30))), LlmMessage.user(answers.asPrompt())),
                        maxTokens = 600, temperature = 0.2f, jsonSchema = Prompts.reviewSchema)).text
                }
                ReviewParser.fromModelOutput(out, now)?.also { usedModel = true }
            }.getOrNull()
        } else null
        val ex = extraction ?: ReviewParser.withoutModel(answers, now)

        val outcome = ReviewProcessor().process(date, now, answers, ex, tasks, repo.allProjects(), repo.allGoals())

        // Apply what is certain. Uncertain items are returned to the screen for a yes/no.
        for (t in outcome.toComplete) repo.completeTask(t, now)
        for (c in outcome.toCarry) repo.saveTask(c.task.copy(plannedFor = date.plusDays(1), carriedOver = c.task.carriedOver + 1))
        for (t in outcome.toPlanTomorrow) repo.task(t.id)?.let { cur -> if (cur.isOpen) repo.saveTask(cur.copy(plannedFor = date.plusDays(1))) }
        for (t in outcome.newTasks) repo.saveTask(t)
        for (d in outcome.newDecisions) {
            repo.saveDecision(d)
            repo.addMemory(MemoryKind.DECISION, d.title, Source.REVIEW, confirmed = true, now = now)
        }
        repo.saveReport(ReportType.DAILY, date, "Daily performance report", outcome.report.english(), now = now, replaceSameDay = true)
        settings.update { it.copy(automation = it.automation.copy(lastReviewDoneDate = date, lastReviewPromptDate = date)) }

        // "After the evening review: prepare tomorrow's plan."
        val plan = planner.generateAndSave(date.plusDays(1), now)
        onDataChanged()
        return ReviewResult(outcome, usedModel, plan.id,
            HindiSpeech.reviewDone(s.planner.userNameHi, outcome.report.doneCount, outcome.toCarry.size))
    }

    /** The user's answer to "is this still relevant?" for a task the review did not carry forward by itself. */
    suspend fun resolveStale(task: Task, keep: Boolean, date: LocalDate) {
        val cur = repo.task(task.id) ?: return
        if (keep) repo.saveTask(cur.copy(plannedFor = date.plusDays(1), carriedOver = cur.carriedOver + 1))
        else repo.saveTask(cur.copy(status = TaskStatus.CANCELLED))
        planner.generateAndSave(date.plusDays(1))
        onDataChanged()
    }

    suspend fun confirmCompleted(task: Task, now: LocalDateTime = LocalDateTime.now()) {
        repo.task(task.id)?.let { repo.completeTask(it, now) }
        onDataChanged()
    }
}
