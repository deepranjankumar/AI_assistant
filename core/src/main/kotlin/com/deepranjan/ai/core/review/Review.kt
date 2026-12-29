package com.deepranjan.ai.core.review

import com.deepranjan.ai.core.assistant.TextMatch
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.objList
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.JsonTools.strList
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.model.TaskStatus
import com.deepranjan.ai.core.nlp.DateTimeParser
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The five questions of the evening review, in order. English for the screen; Hindi is in HindiSpeech. */
object ReviewQuestions {
    const val OPENING = "Deepranjan, how was your day?"
    val questions = listOf(
        "What did you accomplish?",
        "What did you fail to complete?",
        "What new commitments did you make?",
        "What problems occurred?",
        "What are tomorrow's targets?"
    )
    fun opening(userName: String) = "$userName, how was your day?"
}

data class ReviewAnswers(
    val accomplished: String = "",
    val notCompleted: String = "",
    val newCommitments: String = "",
    val problems: String = "",
    val tomorrowTargets: String = ""
) {
    val isBlank: Boolean get() = listOf(accomplished, notCompleted, newCommitments, problems, tomorrowTargets).all { it.isBlank() }

    /** The answers as one labelled text for the language model. */
    fun asPrompt(): String = buildString {
        fun add(q: String, a: String) { if (a.isNotBlank()) { appendLine("Q: $q"); appendLine("A: ${a.trim()}") } }
        add(ReviewQuestions.questions[0], accomplished)
        add(ReviewQuestions.questions[1], notCompleted)
        add(ReviewQuestions.questions[2], newCommitments)
        add(ReviewQuestions.questions[3], problems)
        add(ReviewQuestions.questions[4], tomorrowTargets)
    }.trim()
}

data class CommitmentDraft(val what: String, val toWhom: String, val byWhen: String, val due: LocalDate?)

data class ReviewExtraction(
    val completed: List<String>,
    val incomplete: List<String>,
    val decisions: List<String>,
    val newCommitments: List<CommitmentDraft>,
    val problems: List<String>,
    /** Written by the model from the problems described. Always labelled as AI-generated. */
    val lessons: List<String>,
    val tomorrowTargets: List<String>,
    val fromModel: Boolean
)

object ReviewParser {

    fun fromModelOutput(text: String, now: LocalDateTime): ReviewExtraction? {
        val o = JsonTools.firstObject(text) ?: return null
        val commitments = o.objList("new_commitments").mapNotNull { c ->
            val what = c.str("what")
            if (what.isEmpty() || JsonTools.isPlaceholder(what)) return@mapNotNull null
            val by = c.str("by_when").takeUnless { JsonTools.isPlaceholder(it) }.orEmpty()
            CommitmentDraft(what, c.str("to_whom").takeUnless { JsonTools.isPlaceholder(it) }.orEmpty(), by,
                if (by.isEmpty()) null else DateTimeParser.parse(by, now).date)
        }
        return ReviewExtraction(
            completed = o.strList("completed"),
            incomplete = o.strList("incomplete"),
            decisions = o.strList("decisions"),
            newCommitments = commitments,
            problems = o.strList("problems"),
            lessons = o.strList("lessons").take(3),
            tomorrowTargets = o.strList("tomorrow_targets"),
            fromModel = true
        )
    }

    /**
     * Without a language model the answers are split into items as typed (one per line, sentence or
     * comma-separated phrase). No translation and no lessons, because those would have to be invented.
     */
    fun withoutModel(a: ReviewAnswers, now: LocalDateTime): ReviewExtraction {
        fun items(s: String): List<String> = s.split(Regex("[\\n;।]+|(?<=[.!?])\\s+|,\\s+(?=\\S)| and then | aur phir | और फिर "))
            .map { it.trim().trimEnd('.', '!', '?') }
            .filter { it.length > 2 && !isNothing(it) }
        return ReviewExtraction(
            completed = items(a.accomplished),
            incomplete = items(a.notCompleted),
            decisions = emptyList(),
            newCommitments = items(a.newCommitments).map { CommitmentDraft(it, "", "", DateTimeParser.parse(it, now).date) },
            problems = items(a.problems),
            lessons = emptyList(),
            tomorrowTargets = items(a.tomorrowTargets),
            fromModel = false
        )
    }

    private fun isNothing(s: String) = s.lowercase().trim() in setOf(
        "nothing", "none", "no", "nahi", "nahin", "kuch nahi", "kuch nahin", "नहीं", "कुछ नहीं", "na", "nil", "nope"
    )
}

enum class CarryAction { CARRY, ASK }

data class CarryDecision(val task: Task, val action: CarryAction, val reason: String)

/**
 * Decides what happens to an unfinished task at the end of the day. Tasks are moved to tomorrow
 * automatically only when nothing suggests they have gone stale; otherwise the user is asked.
 */
object CarryForwardPolicy {

    private val dropWords = Regex(
        "(not needed|no longer|cancel|cancelled|drop it|drop this|skip it|zaroorat nahi|zarurat nahi|jarurat nahi|" +
            "nahi karna|rehne do|chhod do|ज़रूरत नहीं|जरूरत नहीं|नहीं करना|रहने दो|छोड़ दो|कैंसल)", RegexOption.IGNORE_CASE
    )

    fun decide(
        task: Task,
        today: LocalDate,
        notCompletedAnswer: String,
        projects: Map<Long, Project>,
        goals: Map<Long, Goal>
    ): CarryDecision {
        // The user said, about this task, that it is no longer wanted.
        val mention = notCompletedAnswer.split(Regex("[\\n.;।]+")).firstOrNull { TextMatch.score(it, task.title) >= 0.5 }
        if (mention != null && dropWords.containsMatchIn(mention)) {
            return CarryDecision(task, CarryAction.ASK, "You said it may no longer be needed")
        }
        if (task.carriedOver >= 3) {
            return CarryDecision(task, CarryAction.ASK, "Already postponed ${task.carriedOver} times")
        }
        task.projectId?.let { pid -> projects[pid]?.let { if (!it.active) return CarryDecision(task, CarryAction.ASK, "Its project \"${it.name}\" is closed") } }
        task.goalId?.let { gid -> goals[gid]?.let { if (!it.active) return CarryDecision(task, CarryAction.ASK, "Its goal \"${it.title}\" is no longer active") } }
        if (task.dueHasTime && task.due != null && task.due.toLocalDate() == today && !task.isCommitment) {
            // Tied to a specific time today that has gone by: it may have been an event rather than work.
            return CarryDecision(task, CarryAction.ASK, "It was fixed for ${"%02d:%02d".format(task.due.hour, task.due.minute)} today, which has passed")
        }
        if (task.due != null && ChronoUnit.DAYS.between(task.due.toLocalDate(), today) > 14 && task.importance <= 2 && !task.isCommitment) {
            return CarryDecision(task, CarryAction.ASK, "More than two weeks overdue and rated low importance")
        }
        return CarryDecision(task, CarryAction.CARRY, "Still relevant")
    }
}

data class CompletedMatch(val said: String, val task: Task?, val certain: Boolean)

/** Everything the evening review wants to change, split into what is applied and what needs a yes/no. */
data class ReviewOutcome(
    val date: LocalDate,
    /** Open tasks the user clearly said they finished. Applied. */
    val toComplete: List<Task>,
    /** Statements that probably refer to a saved task, but not clearly enough to act on. Asked. */
    val uncertainCompletions: List<CompletedMatch>,
    /** Accomplishments that are not saved tasks. Recorded in the report only. */
    val otherAccomplishments: List<String>,
    /** Unfinished tasks moved to tomorrow. Applied. */
    val toCarry: List<CarryDecision>,
    /** Unfinished tasks that may be stale. Asked. */
    val toAsk: List<CarryDecision>,
    /** Existing open tasks named as tomorrow's targets: planned for tomorrow. Applied. */
    val toPlanTomorrow: List<Task>,
    val newTasks: List<Task>,
    val newDecisions: List<Decision>,
    val report: DailyPerformanceReport
)

data class DailyPerformanceReport(
    val date: LocalDate,
    val completed: List<String>,
    val incomplete: List<String>,
    val decisions: List<String>,
    val newCommitments: List<String>,
    val problems: List<String>,
    val lessons: List<String>,
    val tomorrowPriorities: List<String>,
    val plannedCount: Int,
    val doneCount: Int,
    val lessonsAreAiGenerated: Boolean
) {
    val completionPercent: Int get() = if (plannedCount == 0) 0 else (doneCount * 100 / plannedCount).coerceAtMost(100)

    fun english(): String = buildString {
        appendLine("DAILY PERFORMANCE REPORT")
        appendLine(date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)))
        if (plannedCount > 0) appendLine("Completed $doneCount of $plannedCount planned tasks ($completionPercent%).")
        section("Completed tasks", completed)
        section("Incomplete tasks", incomplete)
        section("Important decisions", decisions)
        section("New commitments", newCommitments)
        section("Problems identified", problems)
        section(if (lessonsAreAiGenerated) "Lessons learned (AI-generated from the problems you described)" else "Lessons learned", lessons)
        section("Tomorrow's priorities", tomorrowPriorities)
    }.trimEnd()

    private fun StringBuilder.section(title: String, items: List<String>) {
        appendLine()
        appendLine(title.uppercase())
        if (items.isEmpty()) appendLine("  None recorded.") else items.forEach { appendLine("  - $it") }
    }
}

class ReviewProcessor {

    /**
     * @param dayTasks all tasks relevant to the day: open ones plus those completed today.
     */
    fun process(
        date: LocalDate,
        now: LocalDateTime,
        answers: ReviewAnswers,
        extraction: ReviewExtraction,
        dayTasks: List<Task>,
        projects: List<Project>,
        goals: List<Goal>
    ): ReviewOutcome {
        val open = dayTasks.filter { it.isOpen }
        val doneAlready = dayTasks.filter { it.status == TaskStatus.DONE && it.completedAt?.toLocalDate() == date }
        val tomorrow = date.plusDays(1)

        // 1. What the user says was finished.
        val toComplete = LinkedHashMap<Long, Task>()
        val uncertain = ArrayList<CompletedMatch>()
        val otherDone = ArrayList<String>()
        for (said in extraction.completed) {
            val m = TextMatch.best(said, open.filter { it.id !in toComplete }, { it.title })
            when {
                m == null -> if (doneAlready.none { TextMatch.score(said, it.title) >= 0.5 }) otherDone += said
                m.second -> toComplete[m.first.item.id] = m.first.item
                else -> uncertain += CompletedMatch(said, m.first.item, false)
            }
        }

        // 2. What stays unfinished: open tasks that were due or planned up to today.
        val unfinished = open.filter { t ->
            t.id !in toComplete && ((t.due != null && !t.due.toLocalDate().isAfter(date)) || (t.plannedFor != null && !t.plannedFor.isAfter(date)))
        }
        val projectMap = projects.associateBy { it.id }
        val goalMap = goals.associateBy { it.id }
        val decisions = unfinished.map { CarryForwardPolicy.decide(it, date, answers.notCompleted, projectMap, goalMap) }

        // 3. Tomorrow's targets: reuse an existing open task when the user means one, else create.
        val planTomorrow = LinkedHashMap<Long, Task>()
        val newTasks = ArrayList<Task>()
        for (target in extraction.tomorrowTargets) {
            val m = TextMatch.best(target, open.filter { it.id !in toComplete }, { it.title })
            if (m != null && m.second) planTomorrow[m.first.item.id] = m.first.item
            else if (newTasks.none { TextMatch.score(target, it.title) >= 0.8 }) {
                val whenParsed = DateTimeParser.parse(target, now)
                newTasks += Task(
                    title = target.replaceFirstChar { it.uppercase() },
                    plannedFor = tomorrow,
                    due = whenParsed.time?.let { tomorrow.atTime(it) },
                    dueHasTime = whenParsed.time != null,
                    importance = 4,
                    source = Source.REVIEW,
                    createdAt = now
                )
            }
        }
        // 4. New commitments become tasks flagged as commitments.
        for (c in extraction.newCommitments) {
            if (open.any { it.isCommitment && TextMatch.score(c.what, it.title) >= 0.8 }) continue
            newTasks += Task(
                title = c.what.replaceFirstChar { it.uppercase() },
                isCommitment = true,
                committedTo = c.toWhom,
                due = c.due?.atStartOfDay(),
                importance = 4,
                source = Source.REVIEW,
                createdAt = now
            )
        }
        val newDecisions = extraction.decisions.map { Decision(title = it, source = Source.REVIEW, decidedAt = now) }

        val carry = decisions.filter { it.action == CarryAction.CARRY }
        val ask = decisions.filter { it.action == CarryAction.ASK }

        val completedTitles = (doneAlready.map { it.title } + toComplete.values.map { it.title } + otherDone).distinct()
        val incompleteTitles = (unfinished.map { it.title } +
            extraction.incomplete.filter { said -> unfinished.none { TextMatch.score(said, it.title) >= 0.5 } }).distinct()
        val tomorrowTitles = (planTomorrow.values.map { it.title } + newTasks.filter { it.plannedFor == tomorrow }.map { it.title } +
            carry.map { it.task.title }).distinct()

        val planned = (open + doneAlready).count { t ->
            (t.due != null && !t.due.toLocalDate().isAfter(date)) || (t.plannedFor != null && !t.plannedFor.isAfter(date)) || t.status == TaskStatus.DONE
        }
        val report = DailyPerformanceReport(
            date = date,
            completed = completedTitles,
            incomplete = incompleteTitles,
            decisions = extraction.decisions,
            newCommitments = extraction.newCommitments.map { c ->
                buildString {
                    append(c.what)
                    if (c.toWhom.isNotBlank()) append(" (to ${c.toWhom})")
                    if (c.due != null) append(", by ${c.due}") else if (c.byWhen.isNotBlank()) append(", by ${c.byWhen}")
                }
            },
            problems = extraction.problems,
            lessons = extraction.lessons,
            tomorrowPriorities = tomorrowTitles,
            plannedCount = planned,
            doneCount = doneAlready.size + toComplete.size,
            lessonsAreAiGenerated = extraction.fromModel && extraction.lessons.isNotEmpty()
        )
        return ReviewOutcome(
            date = date,
            toComplete = toComplete.values.toList(),
            uncertainCompletions = uncertain,
            otherAccomplishments = otherDone,
            toCarry = carry,
            toAsk = ask,
            toPlanTomorrow = planTomorrow.values.toList(),
            newTasks = newTasks,
            newDecisions = newDecisions,
            report = report
        )
    }
}
