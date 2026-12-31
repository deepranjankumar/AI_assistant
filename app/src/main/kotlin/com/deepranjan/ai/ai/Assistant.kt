package com.deepranjan.ai.ai

import com.deepranjan.ai.agent.DeviceAgent
import com.deepranjan.ai.agent.QuickAgent
import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.core.agent.WakePhrase
import com.deepranjan.ai.core.assistant.Calculator
import com.deepranjan.ai.core.assistant.Composer
import com.deepranjan.ai.core.assistant.FastPath
import com.deepranjan.ai.core.assistant.LongSpeech
import com.deepranjan.ai.core.assistant.IntentInterpreter
import com.deepranjan.ai.core.assistant.IntentType
import com.deepranjan.ai.core.assistant.ParsedIntent
import com.deepranjan.ai.core.assistant.RuleIntentParser
import com.deepranjan.ai.core.assistant.SeveralRequests
import com.deepranjan.ai.core.assistant.TextMatch
import com.deepranjan.ai.core.decision.DecisionAnalysis
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmUnavailableException
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.core.memory.ContextBuilder
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.nlp.DateTimeParser
import com.deepranjan.ai.core.planning.BriefingRenderer
import com.deepranjan.ai.core.speech.HindiSpeech
import com.deepranjan.ai.core.speech.SentenceStream
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.data.Repository
import com.deepranjan.ai.data.SettingsStore
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the assistant answers: English for the screen, Hindi for the voice. */
data class AssistantReply(
    val text: String, val speechHi: String,
    /** The assistant asked something and waits for the answer. */
    val needsConfirmation: Boolean = false,
    /** The answer it waits for is a time, a name or a text, not yes or no. */
    val wantsWords: Boolean = false,
    /** Nothing sensible can follow (a call was placed, another app was opened, "thank you"): do not keep listening. */
    val endsTurn: Boolean = false
)

/**
 * Turns one thing the user said or typed into an action and an answer.
 *
 * Things the user explicitly asks for (add a task, set a reminder, remember a fact) are done at
 * once. Anything inferred or ambiguous (which task was meant, a fact the model deduced) is asked
 * about first. Acting outside its own records (a call, a message reply, an email) is the job of
 * [DeviceAgent], which acts only on an explicit command and never sends anything in the user's
 * name before reading it back and hearing yes. It cannot spend money.
 */
class Assistant(
    private val repo: Repository,
    private val ai: AiRuntime,
    private val memory: MemoryIndex,
    private val planner: PlannerService,
    private val settings: SettingsStore,
    private val agent: DeviceAgent? = null,
    private val quick: QuickAgent? = null,
    private val onDataChanged: suspend () -> Unit
) {
    /**
     * Gets the language model ready before the first request: loads it and has it read the fixed
     * command instructions, so that the user's first sentence is answered as fast as later ones.
     * Called when the Assistant screen opens. Does nothing when no model is installed.
     */
    suspend fun warmUp() {
        if (!ai.llmAvailable()) return
        val name = settings.get().planner.userName
        runCatching {
            ai.warmLlm(LlmRequest(listOf(LlmMessage.system(Prompts.intentSystem(name)), LlmMessage.user(Prompts.intentUser("ok", LocalDateTime.now()))),
                maxTokens = 1, temperature = 0f))
        }
    }

    private sealed interface Pending {
        data class CompleteTask(val task: Task) : Pending
    }
    private var pending: Pending? = null
    /** A long speech is being dealt with part by part; its parts are not taken apart again. */
    private var inParts = false
    /** How the last request was understood, for the record shown in Settings. */
    @Volatile var lastRoute = ""
        private set

    private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    /**
     * @param onPartial the English answer so far, while the model is writing it.
     * @param onSentence each finished sentence of the Hindi answer, to be spoken while the rest is
     *   being written. When it was called at all, the whole of [AssistantReply.speechHi] went through it.
     */
    suspend fun handle(text: String, viaVoice: Boolean, now: LocalDateTime = LocalDateTime.now(), onSentence: ((String) -> Unit)? = null, onPartial: (String) -> Unit = {}): AssistantReply {
        // "Hey Deep, ..." is how the assistant is addressed; it is not part of the request.
        val said = WakePhrase.strip(text.trim()).let { (had, rest) -> if (had && rest.isBlank()) "" else rest }
        if (said.isEmpty()) return AssistantReply("I did not catch anything.", "मुझे कुछ सुनाई नहीं दिया।")
        repo.addChat(true, said, "", now)
        val reply = try {
            respond(said, viaVoice, now, onSentence, onPartial)
        } catch (e: LlmUnavailableException) {
            AssistantReply(e.message ?: "The AI model is not available.", HindiSpeech.needsModel(hiName()))
        } catch (e: DeviceTooHotException) {
            AssistantReply(e.message!!, "${hiName()}, फ़ोन बहुत गरम है। थोड़ी देर बाद कोशिश कीजिए।")
        }
        repo.addChat(false, reply.text, reply.speechHi, LocalDateTime.now())
        return reply
    }

    private suspend fun hiName() = settings.get().planner.userNameHi

    private suspend fun respond(said: String, viaVoice: Boolean, now: LocalDateTime, onSentence: ((String) -> Unit)?, onPartial: (String) -> Unit): AssistantReply {
        val s = settings.get()
        val name = s.planner.userName
        val nameHi = s.planner.userNameHi
        val source = if (viaVoice) Source.VOICE else Source.USER

        // Several things in one sentence: "टॉर्च जला दो और पाँच मिनट का टाइमर लगाओ".
        if (viaVoice && pending == null && agent?.hasPending != true && quick?.hasPending != true) (SeveralRequests.split(said, now, s.instantDictation) ?: LongSpeech.clauses(said, now).takeIf { !inParts })?.let { parts ->
            val done = ArrayList<AssistantReply>()
            val outer = inParts
            inParts = true
            try {
                for (part in parts) {
                    val r = respond(part, viaVoice, now, null, {})
                    done += r
                    if (r.needsConfirmation) break          // its question comes first; what is left was not done, and is said
                }
            } finally { inParts = outer }
            val left = parts.drop(done.size)
            return done.last().copy(
                text = done.joinToString("\n") { it.text } + if (left.isEmpty()) "" else "\n(Not done yet: ${left.joinToString("; ")})",
                speechHi = done.joinToString(" ") { it.speechHi })
        }

        // 0. Something to do on the phone itself (call, message, email), or the answer to a question about one.
        if (agent != null && (agent.hasPending || pending == null)) {
            agent.handle(said)?.let { lastRoute = "phone action, by rules"; return it }
        }
        if (quick != null && (quick.hasPending || (pending == null && agent?.hasPending != true))) {
            quick.handle(said, now)?.let { lastRoute = "everyday request, by rules"; return it }
        }

        // A sum: worked out exactly, at once, typed or spoken.
        if (pending == null && agent?.hasPending != true && quick?.hasPending != true) Calculator.answer(said)?.let { lastRoute = "sum, by rules"; return AssistantReply(it.text, it.speechHi) }

        // Something to write: a plan, a letter, an agenda. The model writes it; it is shown as it grows and kept under Reports.
        if (pending == null && agent?.hasPending != true && quick?.hasPending != true) Composer.kind(said)?.let { lastRoute = "writing, by the model"; return compose(said, it, now, onPartial) }

        // 1. An open yes/no question from the previous turn.
        pending?.let { p ->
            pending = null
            when (yesNo(said)) {
                true -> when (p) {
                    is Pending.CompleteTask -> {
                        repo.completeTask(p.task, now); onDataChanged()
                        return AssistantReply("Marked \"${p.task.title}\" as completed.", HindiSpeech.taskCompleted(nameHi, p.task.title))
                    }
                }
                false -> return AssistantReply("Okay, nothing was changed.", HindiSpeech.cancelled(nameHi))
                null -> {}      // not an answer; treat as a new request
            }
        }

        // 2. Understand the request: at once when a spoken request leaves no doubt, otherwise with the model
        //    when one is installed, by keywords when not. (Typed requests always get the model's English titles.)
        val byWording = if (viaVoice) FastPath.parse(said, now, s.instantDictation) else null
        lastRoute = if (byWording != null) "understood by its wording as ${byWording.type}" else "read by the model"
        // Spoken, and no rule fits: the model answers straight away. Having it first say what kind of sentence this
        // is took a quarter of a minute on the phone before the answer even began.
        val intent: ParsedIntent = byWording ?: if (viaVoice && s.instantDictation && ai.llmAvailable()) RuleIntentParser.parse(said, now).copy(type = IntentType.CHAT)
        else if (ai.llmAvailable()) {
            val out = ai.withLlm("Understanding") { llm ->
                llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.intentSystem(name)), LlmMessage.user(Prompts.intentUser(said, now))),
                    maxTokens = 160, temperature = 0.1f, jsonSchema = Prompts.intentSchema)).text
            }
            IntentInterpreter.fromModelOutput(out, said, now) ?: RuleIntentParser.parse(said, now)
        } else RuleIntentParser.parse(said, now)

        val today = now.toLocalDate()
        return when (intent.type) {
            IntentType.ADD_TASK -> addTask(intent, source, now, nameHi)
            IntentType.ADD_MEETING -> {
                val date = intent.date
                val time = intent.time
                if (date == null || time == null) {
                    // A meeting needs a time to go on the schedule; without one it is planned as a task for that day.
                    val r = addTask(intent, source, now, nameHi)
                    r.copy(text = r.text + " Tell me the time and I will put it on the schedule as a meeting.")
                } else {
                    val title = meetingTitle(intent)
                    repo.saveMeeting(Meeting(title = title, start = date.atTime(time), attendees = intent.person, createdAt = now))
                    onDataChanged()
                    AssistantReply("Scheduled \"$title\" on ${date.format(dayFmt)} at $time.",
                        HindiSpeech.meetingAdded(nameHi, title, HindiSpeech.dateTime(date.atTime(time), today, true)))
                }
            }
            IntentType.ADD_REMINDER -> {
                val whenAt = when {
                    intent.date != null && intent.time != null -> intent.date!!.atTime(intent.time)
                    intent.time != null -> if (intent.time!!.isAfter(now.toLocalTime())) today.atTime(intent.time) else today.plusDays(1).atTime(intent.time)
                    intent.date != null -> intent.date!!.atTime(LocalTime.of(9, 0))
                    else -> null
                }
                if (whenAt == null) AssistantReply("When should I remind you about \"${intent.title}\"? Say it again with a day or a time.",
                    "$nameHi, मैं आपको यह कब याद दिलाऊँ? दिन या समय के साथ दोबारा बताइए।")
                else if (!whenAt.isAfter(now)) AssistantReply("That time has already passed. Say it again with a time in the future.",
                    "$nameHi, यह समय निकल चुका है। आगे का समय बताइए।")
                else {
                    repo.saveReminder(Reminder(title = intent.title, at = whenAt))
                    onDataChanged()
                    val noTime = intent.time == null
                    AssistantReply("I will remind you: \"${intent.title}\" on ${whenAt.toLocalDate().format(dayFmt)} at ${whenAt.toLocalTime()}." +
                        if (noTime) " No time was given, so I used 09:00." else "",
                        HindiSpeech.reminderAdded(nameHi, intent.title, HindiSpeech.dateTime(whenAt, today, true)))
                }
            }
            IntentType.ADD_MEMORY -> {
                val fact = intent.title.ifBlank { said }
                repo.addMemory(guessKind(fact), fact, source, confirmed = true, now = now)
                runCatching { memory.indexPending() }
                AssistantReply("Remembered: \"$fact\"" + if (!intent.fromModel && !ai.llmAvailable()) " (saved in your own words; no AI model was available to translate)." else ".",
                    HindiSpeech.memorySaved(nameHi))
            }
            IntentType.ADD_GOAL -> {
                repo.saveGoal(Goal(title = intent.title, targetDate = intent.date, createdAt = now))
                AssistantReply("Added goal: \"${intent.title}\"" + (intent.date?.let { ", target $it." } ?: "."), HindiSpeech.goalAdded(nameHi, intent.title))
            }
            IntentType.COMPLETE_TASK -> completeTask(said, intent, now, nameHi)
            IntentType.QUERY -> agendaAnswer(said, now, nameHi) ?: grounded(said, now, onSentence, onPartial)
            // Asked by voice, advice is spoken point by point; the long written analysis is for typed requests.
            IntentType.DECISION_SUPPORT -> if (onSentence != null) grounded(said, now, onSentence, onPartial, advice = true) else decision(said, now)
            IntentType.CHAT -> grounded(said, now, onSentence, onPartial)
        }
    }

    // ------------------------------------------------------------------ actions

    private suspend fun addTask(i: ParsedIntent, source: Source, now: LocalDateTime, nameHi: String): AssistantReply {
        val today = now.toLocalDate()
        val due = when {
            i.date != null && i.time != null -> i.date!!.atTime(i.time)
            i.time != null -> today.atTime(i.time)
            else -> null
        }
        val title = if (i.type == IntentType.ADD_MEETING) meetingTitle(i) else i.title
        val t = Task(
            title = title,
            notes = if (i.person.isNotBlank() && !title.contains(i.person, true)) "With ${i.person}" else "",
            userPriority = i.priority,
            // "Friday tak" / "by Friday" is a deadline; "Friday ko" / "on Friday" is the day it is planned for.
            due = due ?: i.date?.atStartOfDay()?.takeIf { isDeadlineWording(i.originalText) },
            dueHasTime = due != null,
            plannedFor = i.date ?: (if (due != null) due.toLocalDate() else null),
            source = source,
            createdAt = now
        )
        repo.saveTask(t)
        onDataChanged()
        val whenEn = i.date?.let { " for ${it.format(dayFmt)}" + (i.time?.let { tm -> " at $tm" } ?: "") } ?: ""
        val whenHi = i.date?.let { HindiSpeech.day(it, today) }
        val note = if (!i.fromModel) " (Saved in your own words; no AI model was available to translate.)" else ""
        return AssistantReply("Added task \"$title\"$whenEn.$note", HindiSpeech.taskAdded(nameHi, title, whenHi))
    }

    private fun isDeadlineWording(text: String) =
        Regex("(?<![\\p{L}\\p{M}])(by|until|till|tak|तक|deadline|before|se pehle|से पहले|last date)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE).containsMatchIn(text)

    private fun meetingTitle(i: ParsedIntent): String =
        if (i.person.isNotBlank() && !i.title.contains(i.person, ignoreCase = true)) "${i.title} (${i.person})" else i.title

    private suspend fun completeTask(said: String, i: ParsedIntent, now: LocalDateTime, nameHi: String): AssistantReply {
        val open = repo.allTasks().filter { it.isOpen }
        val match = TextMatch.best("${i.title} $said", open, { it.title }) ?: return AssistantReply(
            "I could not find an open task that matches \"${i.title}\". Nothing was changed.",
            "$nameHi, मुझे ऐसा कोई बाकी काम नहीं मिला। मैंने कुछ नहीं बदला।")
        val (best, clear) = match
        return if (clear) {
            repo.completeTask(best.item, now); onDataChanged()
            AssistantReply("Marked \"${best.item.title}\" as completed.", HindiSpeech.taskCompleted(nameHi, best.item.title))
        } else {
            pending = Pending.CompleteTask(best.item)
            AssistantReply("Do you mean the task \"${best.item.title}\"? Say yes to mark it completed.",
                "$nameHi, क्या आप \"${best.item.title}\" की बात कर रहे हैं? हाँ कहिए तो मैं इसे पूरा कर दूँ।", needsConfirmation = true)
        }
    }

    private fun guessKind(fact: String): MemoryKind {
        val t = fact.lowercase()
        return when {
            Regex("(like|prefer|pasand|पसंद|favourite|favorite|allergic|allergy)").containsMatchIn(t) -> MemoryKind.PREFERENCE
            Regex("(every day|every morning|daily|roz|रोज़|रोज|har din|हर दिन|every week)").containsMatchIn(t) -> MemoryKind.ROUTINE
            Regex("(decided|decision|tay kiya|तय किया|faisla|फ़ैसला|फैसला)").containsMatchIn(t) -> MemoryKind.DECISION
            Regex("(promised|commit|vaada|वादा)").containsMatchIn(t) -> MemoryKind.COMMITMENT
            Regex("(distributor|supplier|credit|traders|enterprises|warehouse|sales|gst|customer|invoice|vendor|client)").containsMatchIn(t) -> MemoryKind.PROJECT
            Regex("(wife|husband|son|daughter|mother|father|birthday|family|पत्नी|बेटी|बेटा|माँ|पिता|जन्मदिन)").containsMatchIn(t) -> MemoryKind.PERSONAL
            else -> MemoryKind.OTHER
        }
    }

    // ------------------------------------------------------------------ answers

    /**
     * Questions about the day's tasks, meetings or plan are answered straight from the database:
     * exact, instant, and available with no model installed.
     */
    private suspend fun agendaAnswer(said: String, now: LocalDateTime, nameHi: String): AssistantReply? {
        val t = said.lowercase()
        val date = DateTimeParser.parse(said, now).date ?: now.toLocalDate()
        val today = now.toLocalDate()
        val dayHi = HindiSpeech.day(date, today)
        val dayEn = if (date == today) "today" else date.format(dayFmt)
        val aboutMeetings = Regex("(meeting|meetings|मीटिंग|बैठक|mulakat|appointment)").containsMatchIn(t)
        val aboutTasks = Regex("(task|tasks|kaam|काम|pending|बाकी|baki|to do|todo|priorit|प्रायोरिटी|overdue|ओवरड्यू|देर से|late|अटका|रुका|ठीक नहीं|theek nahi|thik nahi|पहले क्या|pehle kya|सबसे ज़रूरी|sabse zaroori)").containsMatchIn(t)
        val aboutPlan = Regex("(plan|schedule|योजना|din kaisa|दिन कैसा|what.*today|aaj kya|briefing|ब्रीफिंग|(आज|कल|परसों|aaj|kal|today|tomorrow).*(क्या क्या|kya kya|क्या है|kya hai))").containsMatchIn(t)
        if (!aboutMeetings && !aboutTasks && !aboutPlan) return null

        val b = planner.build(date, now)
        return when {
            aboutMeetings && !aboutTasks && !aboutPlan -> {
                if (b.meetings.isEmpty()) AssistantReply("You have no meetings $dayEn.", "$nameHi, $dayHi आपकी कोई meeting नहीं है।")
                else AssistantReply(
                    "Meetings $dayEn:\n" + b.meetings.joinToString("\n") { m -> "  ${m.start.toLocalTime()}  ${m.title}" + if (m.attendees.isNotBlank()) " with ${m.attendees}" else "" },
                    "$nameHi, $dayHi आपकी ${b.meetings.size} meeting ${if (b.meetings.size == 1) "है" else "हैं"}। " + b.meetings.joinToString(" ") { "${HindiSpeech.time(it.start.toLocalTime())}, ${it.title}।" })
            }
            aboutTasks && !aboutPlan -> {
                val list = b.top + b.others
                if (list.isEmpty()) AssistantReply("No open tasks need attention $dayEn.", "$nameHi, $dayHi के लिए कोई काम बाकी नहीं है।")
                else AssistantReply(
                    "Open tasks $dayEn (${list.size}):\n" + list.take(10).joinToString("\n") { "  - ${it.task.title} [${it.priority.label}] ${it.reasons.firstOrNull().orEmpty()}".trimEnd() } +
                        if (list.size > 10) "\n  ... and ${list.size - 10} more" else "",
                    if (list.size == 1) "$nameHi, $dayHi एक काम बाकी है: ${list[0].task.title}।"
                    else "$nameHi, $dayHi ${list.size} काम बाकी हैं। सबसे ज़रूरी हैं: " + list.take(3).joinToString(", ") { it.task.title } + "।")
            }
            else -> AssistantReply(BriefingRenderer.english(b), BriefingRenderer.hindi(b))
        }
    }

    private suspend fun contextFor(query: String, now: LocalDateTime, maxTokens: Int, countTokens: (String) -> Int): Pair<String, List<String>> {
        val hits = runCatching { memory.search(query) }.getOrDefault(emptyList())
        val ctx = ContextBuilder.build(now, hits, repo.allTasks(), repo.allMeetings(), repo.allGoals(), repo.allDecisions(), repo.allProjects(), maxTokens, countTokens)
        return ctx to hits.filter { it.item.confirmed }.map { it.item.text }
    }

    /** An answer built only from the user's saved records, in English for the screen and Hindi for speech. */
    /** @param advice asked by voice for advice or an analysis: it is said, point by point, instead of being written as a report. */
    private suspend fun grounded(said: String, now: LocalDateTime, onSentence: ((String) -> Unit)?, onPartial: (String) -> Unit, advice: Boolean = false): AssistantReply {
        val sentences = SentenceStream()
        val s = settings.get()
        if (!ai.llmAvailable()) throw LlmUnavailableException(
            "I can add tasks, reminders and meetings and show your plan without an AI model, but answering this needs one. Open Settings > AI models.")
        val out = ai.withLlm("Thinking") { llm ->
            val (ctx, _) = contextFor(said, now, (llm.contextSize * 0.45).toInt(), llm::countTokens)
            val acc = StringBuilder()
            // Asked by voice: only the spoken Hindi answer is written. The English text for the screen would double the wait.
            val voice = onSentence != null
            val system = if (voice) Prompts.voiceSystem(s.planner.userName, s.planner.userNameHi, now, ctx, advice) else Prompts.chatSystem(s.planner.userName, s.planner.userNameHi, now, ctx)
            llm.generate(LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user(said)),
                maxTokens = if (voice) (if (advice) 520 else 400) else 420, temperature = 0.3f, jsonSchema = if (voice) Prompts.voiceReplySchema else Prompts.replySchema)) { piece ->
                acc.append(piece)
                if (onSentence != null) JsonTools.partialString(acc.toString(), "speech_hi")?.let { sentences.update(it).forEach(onSentence) }
                JsonTools.partialString(acc.toString(), if (voice) "speech_hi" else "display_en")?.let(onPartial)
            }.text
        }
        val o = JsonTools.firstObject(out)
        // If the model ran out of room before closing its answer, what it did write is still the answer: all of it is said.
        val said2 = o?.str("speech_hi").orEmpty().ifBlank { JsonTools.partialString(out, "speech_hi").orEmpty() }
        val en = o?.str("display_en").orEmpty().ifBlank { said2 }.ifBlank { "I could not produce an answer. Please try rephrasing." }
        val hi = said2.ifBlank { HindiSpeech.notFound(s.planner.userNameHi) }
        // Whatever came after the last full stop.
        if (onSentence != null && sentences.started) sentences.finish(said2)?.let(onSentence)
        return AssistantReply(en, hi)
    }

    private suspend fun compose(said: String, kind: String, now: LocalDateTime, onPartial: (String) -> Unit): AssistantReply {
        val s = settings.get()
        if (!ai.llmAvailable()) throw LlmUnavailableException("Writing a $kind needs an AI model. Open Settings > AI models.")
        val body = ai.withLlm("Writing") { llm ->
            val (ctx, _) = contextFor(said, now, (llm.contextSize * 0.3).toInt(), llm::countTokens)
            val acc = StringBuilder()
            llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.composeSystem(s.planner.userName, now, ctx)), LlmMessage.user(said)), maxTokens = 650, temperature = 0.4f)) { piece ->
                acc.append(piece); onPartial(acc.toString())
            }.text.trim()
        }
        if (body.length < 40) return AssistantReply("I could not write that. Please say it again with a little more detail.", "${s.planner.userNameHi}, यह नहीं लिख पाया। थोड़ा और बताकर दोबारा कहिए।")
        repo.saveReport(ReportType.DOCUMENT, now.toLocalDate(), said.trim().take(80), body, now = now)
        return AssistantReply(body, "${s.planner.userNameHi}, लिख दिया है। स्क्रीन पर देखिए, यह रिपोर्ट्स में भी सेव है।", endsTurn = true)
    }

    private suspend fun decision(said: String, now: LocalDateTime): AssistantReply {
        val s = settings.get()
        if (!ai.llmAvailable()) throw LlmUnavailableException("Evaluating an idea needs an AI model. Open Settings > AI models.")
        var facts: List<String> = emptyList()
        val out = ai.withLlm("Analysing the idea") { llm ->
            val (ctx, f) = contextFor(said, now, (llm.contextSize * 0.3).toInt(), llm::countTokens)
            facts = f
            llm.generate(LlmRequest(
                listOf(LlmMessage.system(Prompts.decisionSystem(s.planner.userName, s.planner.userNameHi, now, ctx)), LlmMessage.user(said)),
                maxTokens = 900, temperature = 0.4f, jsonSchema = Prompts.decisionSchema)).text
        }
        val a = DecisionAnalysis.fromModelOutput(out, said, facts)
            ?: return AssistantReply("I could not produce a structured analysis. Please try again.", "${s.planner.userNameHi}, मैं इसका विश्लेषण नहीं कर पाया। दोबारा कोशिश कीजिए।")
        val body = a.english()
        repo.saveReport(ReportType.DECISION, now.toLocalDate(), a.problem.take(80).ifBlank { said.take(80) }, body, a.speechHi, now = now)
        return AssistantReply(body, a.speechHi.ifBlank { "${s.planner.userNameHi}, मैंने इस विचार का विश्लेषण तैयार कर दिया है। यह सिर्फ़ एक सुझाव है।" })
    }

    private fun yesNo(text: String): Boolean? {
        val t = text.lowercase().trim().trimEnd('.', '!', '।')
        val yes = setOf("yes", "y", "haan", "han", "ha", "haa", "ji", "ji haan", "ok", "okay", "theek hai", "thik hai", "kar do", "correct", "right", "sahi",
            "हाँ", "हां", "जी", "जी हाँ", "जी हां", "ठीक है", "कर दो", "सही", "बिल्कुल")
        val no = setOf("no", "n", "nahi", "nahin", "na", "mat karo", "cancel", "rehne do", "नहीं", "ना", "मत करो", "रहने दो", "कैंसल")
        return when (t) { in yes -> true; in no -> false; else -> null }
    }
}
