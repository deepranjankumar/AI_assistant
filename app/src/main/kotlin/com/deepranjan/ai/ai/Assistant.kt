package com.deepranjan.ai.ai

import com.deepranjan.ai.agent.DeviceAgent
import com.deepranjan.ai.agent.QuickAgent
import com.deepranjan.ai.core.agent.Tools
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
import com.deepranjan.ai.core.llm.LlmEngine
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
     * Called when the Assistant screen opens. Does nothing when no model is installed. The reading is a quarter of a
     * minute on the phone's two fast cores, so it is done once and a copy is kept, as for spoken questions: opening
     * the screen again costs a moment, and does not hold the model while somebody is about to speak.
     */
    suspend fun warmUp() {
        if (!ai.llmAvailable()) return
        val system = Prompts.intentSystem(settings.get().planner.userName)
        ai.learn(system, LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user(Prompts.intentUser("ok", LocalDateTime.now()))), maxTokens = 1, temperature = INTENT_TEMPERATURE))
    }

    /** The part of the spoken-answer prompt that is the same for every question: the model reads it once and keeps a copy. */
    private fun fixedPart(system: String) = Prompts.fixedPart(system)

    private suspend fun voicePrompt(advice: Boolean, now: LocalDateTime, context: String): String =
        settings.get().planner.let { Prompts.voiceSystem(it.userName, it.userNameHi, now, context, advice) }

    /**
     * Gets the language model ready for a spoken question: loaded, and with its instructions read. Called when the
     * assistant is opened, so that it happens while the user is still speaking. The first time ever this is a
     * quarter of a minute of reading; from then on a saved copy is put back in a moment.
     */
    suspend fun getReadyToAnswer() {
        if (!ai.llmAvailable()) return
        val system = voicePrompt(advice = false, LocalDateTime.now(), ContextBuilder.NOTHING_RELATED)
        ai.learn(fixedPart(system), LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user("ok")), maxTokens = 1, temperature = ANSWER_TEMPERATURE))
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
        // "Hey Jeno, ..." is how the assistant is addressed; it is not part of the request.
        // Abbreviations that were written letter by letter are put back together ("जी एस टी" is "GST").
        val said = com.deepranjan.ai.core.assistant.ByEar.fix(com.deepranjan.ai.core.assistant.SpokenLetters.join(WakePhrase.strip(text.trim()).let { (had, rest) -> if (had && rest.isBlank()) "" else rest }))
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
        // A sentence that is clearly several requests is never the answer to a question left open: that question is dropped.
        val several = if (viaVoice && pending == null) SeveralRequests.split(said, now, s.instantDictation) else null
        if (several != null) { agent?.cancelPending(); quick?.cancelPending() }
        if (viaVoice && pending == null && agent?.hasPending != true && quick?.hasPending != true) (several ?: LongSpeech.clauses(said, now).takeIf { !inParts })?.let { parts ->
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

        // Who understands the request. A short, plain one ("टॉर्च जला दो", "बैटरी कितनी है") is read by the rules, at once.
        // Anything longer is understood by the model, which sees everything the phone can do and picks what was meant:
        // the rules had read "रापीडो बुक करो प्रीमियम हाइड से मेरिल तक" as a person to call. Parts of a sentence that was
        // taken apart were each understood by the rules already.
        val byRules = inParts || said.trim().split(Regex("\\s+")).count { it.isNotBlank() } <= RULES_MAX_WORDS || !ai.llmAvailable()
        if (!byRules) lastRoute = "left to the model"

        // 0. Something to do on the phone itself (call, message, email), or the answer to a question about one.
        if (agent != null && (agent.hasPending || pending == null)) {
            // Calls, messages and email have consequences: with a model there, it reads them (only the answer to the agent's own question is taken here).
            agent.handle(said, rules = byRules && !ai.llmAvailable())?.let { lastRoute = "phone action, by rules"; return it }
        }
        if (quick != null && (quick.hasPending || (pending == null && agent?.hasPending != true))) {
            quick.handle(said, now, rules = byRules, lightOnly = ai.llmAvailable())?.let { lastRoute = "everyday request, by rules"; return it }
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

        // A greeting, thanks, "how are you": answered at once. The model took eight seconds over it on the phone.
        com.deepranjan.ai.core.assistant.SmallTalk.kind(said)?.let { kind ->
            lastRoute = "small talk, by rules"
            val (en, hi) = com.deepranjan.ai.core.assistant.SmallTalk.answer(kind, nameHi, HindiSpeech.greeting(now.toLocalTime(), nameHi))
            return AssistantReply(en, hi)
        }

        // A bare "हाँ", "ठीक है" or "नहीं रहने दो" with nothing left open: there is nothing to do and nothing to think about.
        // On the phone the model took ten seconds to ask back what was meant.
        com.deepranjan.ai.core.agent.Confirmation.parse(said)?.let { yes ->
            lastRoute = "a yes or no with nothing open, by rules"
            return if (yes) AssistantReply("Yes? Tell me what to do.", "जी $nameHi, बताइए क्या करना है?") else AssistantReply("All right.", "ठीक है $nameHi।", endsTurn = true)
        }

        // 2. Understand the request: at once when a spoken request leaves no doubt, otherwise with the model
        //    when one is installed, by keywords when not. (Typed requests always get the model's English titles.)
        val byWording = if (viaVoice) FastPath.parse(said, now, s.instantDictation) else null
        lastRoute = if (byWording != null) "understood by its wording as ${byWording.type}" else "read by the model"
        // "bluetooth chalu karna hai": work to note, or something to do on the phone now? The wording cannot tell. The
        // model has the first say; when it names nothing to do on the phone, the note is taken.
        if (viaVoice && byWording == null && s.instantDictation && ai.llmAvailable()) FastPath.likely(said, now)?.let { note ->
            return try { grounded(said, now, onSentence, onPartial, otherwise = note) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                // The model could not be asked (too warm, no memory): what was dictated is not lost for that.
                lastRoute = "work to note, by its wording; the model could not be asked"
                carryOut(note, said, source, now, nameHi, onSentence, onPartial, mayAnswer = false)
            }
        }
        // Spoken, and no rule fits: the model answers straight away. Having it first say what kind of sentence this
        // is took a quarter of a minute on the phone before the answer even began.
        val intent: ParsedIntent = byWording ?: if (viaVoice && s.instantDictation && ai.llmAvailable()) RuleIntentParser.parse(said, now).copy(type = IntentType.CHAT)
        else if (ai.llmAvailable()) {
            val out = ai.withLlm("Understanding") { llm ->
                llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.intentSystem(name)), LlmMessage.user(Prompts.intentUser(said, now))),
                    maxTokens = 160, temperature = INTENT_TEMPERATURE, jsonSchema = Prompts.intentSchema)).text
            }
            IntentInterpreter.fromModelOutput(out, said, now) ?: RuleIntentParser.parse(said, now)
        } else RuleIntentParser.parse(said, now)

        return carryOut(intent, said, source, now, nameHi, onSentence, onPartial)
    }

    /**
     * Does what was understood. The same for an intent read by the rules, by the model as a kind of sentence, or
     * chosen by the model as an action ([act]); [mayAnswer] is false for the last, which must not ask the model again.
     */
    private suspend fun carryOut(intent: ParsedIntent, said: String, source: Source, now: LocalDateTime, nameHi: String,
                                 onSentence: ((String) -> Unit)?, onPartial: (String) -> Unit, mayAnswer: Boolean = true): AssistantReply {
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
            IntentType.QUERY -> agendaAnswer(said, now, nameHi) ?: (if (mayAnswer) grounded(said, now, onSentence, onPartial) else notUnderstood(nameHi))
            // Asked by voice, advice is spoken point by point; the long written analysis is for typed requests.
            IntentType.DECISION_SUPPORT -> if (!mayAnswer) notUnderstood(nameHi) else if (onSentence != null) grounded(said, now, onSentence, onPartial, advice = true) else decision(said, now)
            IntentType.CHAT -> if (mayAnswer) grounded(said, now, onSentence, onPartial) else notUnderstood(nameHi)
        }
    }

    private fun notUnderstood(nameHi: String) = AssistantReply("I could not work out what to do. Please say it once more.", "$nameHi, समझ नहीं पाया कि क्या करना है। एक बार फिर बोलिए।")

    /**
     * The model chose to do something instead of answering: the request was worded in a way no rule knows, and the
     * model named one of the phone's actions ([Tools]). It is carried out exactly as if a rule had understood it,
     * with the same questions before a call is placed or a message is sent.
     *
     * @return null when the model named no action; its words are then the answer.
     */
    private suspend fun act(o: kotlinx.serialization.json.JsonObject, said: String, now: LocalDateTime, viaVoice: Boolean): AssistantReply? {
        val name = Tools.named(o) ?: return null
        val nameHi = settings.get().planner.userNameHi
        lastRoute = "action chosen by the model: $name"
        return when (val chosen = Tools.chosen(o, said, now)) {
            is Tools.Chosen.Quick -> quick?.run(chosen.command, now)
            is Tools.Chosen.Device -> agent?.run(chosen.command)
            is Tools.Chosen.Record -> carryOut(chosen.intent, said, if (viaVoice) Source.VOICE else Source.USER, now, nameHi, null, {}, mayAnswer = false)
            is Tools.Chosen.Plan -> planGoal(chosen.goal, said, now, if (viaVoice) Source.VOICE else Source.USER, nameHi, chosen.from)
            is Tools.Chosen.AskAi -> askOther(chosen.app, chosen.question, nameHi)
            null -> null
        } ?: notUnderstood(nameHi)
    }

    // ------------------------------------------------------------------ actions

    /**
     * "OS का roadmap बनाओ और मेरे goal में डाल दो": the model writes the roadmap's steps, and they are kept as a goal
     * with one task for each step, one after another, each with the weeks the model gave it.
     */
    /** Set by the app: ChatGPT and Gemini, asked in their own apps. Null in tests and where the phone cannot. */
    var otherAi: com.deepranjan.ai.agent.OtherAi? = null

    /** "GPT से पूछो …": the question goes to that app, and its answer is read out here. */
    private suspend fun askOther(app: String, question: String, nameHi: String): AssistantReply {
        val other = otherAi?.takeIf { it.canAsk(app) }
            ?: return AssistantReply("To ask ChatGPT or Gemini, that app must be installed and \"Press play\" switched on (Settings > Phone actions).",
                "$nameHi, इसके लिए वह ऐप और सेटिंग्स में Press play चालू होना चाहिए।")
        val answer = other.ask(app, "$question\n(Answer briefly, in simple Hinglish, under 120 words.)")
            ?: return AssistantReply("${other.label(app)} gave no answer.", "$nameHi, ${other.label(app)} से जवाब नहीं मिला।")
        val spoken = com.deepranjan.ai.core.agent.OtherAiAnswer.forSpeech(answer)
        return AssistantReply("${other.label(app)}: $answer", spoken.take(900), endsTurn = true)
    }

    private suspend fun planGoal(goal: String, said: String, now: LocalDateTime, source: Source, nameHi: String, from: String? = null): AssistantReply {
        val s = settings.get()
        // Asked for from ChatGPT or Gemini: the plan is asked for there, in its app, and read back as a list.
        val other = from?.let { f -> otherAi?.takeIf { it.canAsk(f) } }
        if (from != null && other != null) {
            val answer = other.ask(from, "$goal — इसका step-by-step roadmap दो: 5 से 10 steps, हर step एक छोटी लाइन में numbered list, और हर step के साथ कितने weeks लगेंगे।")
            val plan = answer?.let { com.deepranjan.ai.core.planning.GoalPlan.fromList(it, goal) }
            if (plan != null) return keepPlan(plan, now, source, nameHi, other.label(from))
        }
        val out = ai.withLlm("Planning the goal") { llm ->
            val (ctx, _) = contextFor(said, now, (llm.contextSize * 0.25).toInt(), llm::countTokens)
            llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.goalPlanSystem(s.planner.userName, now, ctx)), LlmMessage.user("$goal\n(as said: $said)")),
                maxTokens = 700, temperature = 0.3f, jsonSchema = Prompts.goalPlanSchema)).text
        }
        val plan = com.deepranjan.ai.core.planning.GoalPlan.fromModelOutput(out, goal)
            ?: return AssistantReply("I could not make a plan for \"$goal\". Please say it once more.", "$nameHi, इसका प्लान नहीं बना पाया। एक बार फिर बोलिए।")
        return keepPlan(plan, now, source, nameHi, null)
    }

    /** The plan kept as a goal with one task for each step, one after another. [by] names the app that made it, if another. */
    private suspend fun keepPlan(plan: com.deepranjan.ai.core.planning.GoalPlan, now: LocalDateTime, source: Source, nameHi: String, by: String?): AssistantReply {
        val today = now.toLocalDate()
        val goalId = repo.saveGoal(Goal(title = plan.title, description = plan.steps.joinToString("\n") { "- ${it.text} (${it.weeks} weeks)" },
            targetDate = today.plusWeeks(plan.totalWeeks.toLong()), createdAt = now))
        var start = today
        for (step in plan.steps) {
            val end = start.plusWeeks(step.weeks.toLong())
            repo.saveTask(Task(title = step.text, goalId = goalId, category = "Goal", due = end.atTime(18, 0), plannedFor = start, source = source, createdAt = now))
            start = end
        }
        onDataChanged()
        val en = "Goal \"${plan.title}\" saved with ${plan.steps.size} steps (${plan.totalWeeks} weeks):\n" +
            plan.steps.mapIndexed { i, st -> "${i + 1}. ${st.text} (${st.weeks} w)" }.joinToString("\n")
        val hi = plan.speechHi.ifBlank { "${plan.title} का रोडमैप ${by?.let { "$it से " } ?: ""}बना दिया।" } + " ${plan.steps.size} कदम गोल में डाल दिए हैं। पहला: ${plan.steps.first().text}।"
        return AssistantReply(en, "$nameHi, $hi", endsTurn = true)
    }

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
        // "GST का काम कैसे होता है", "business plan कैसे बनाते हैं", "meeting में क्या बोलना चाहिए": how something is done, not what is on
        // the user's own list. Those are answered by the model, not with the day's plan.
        if (Regex("(कैसे|क्यों|kaise|kyon|kyun|\\bhow\\b|\\bwhy\\b|explain|समझाओ|मतलब|meaning|होता है|होती है|होते हैं|hota hai|hoti hai|चाहिए|chahiye|\\bshould\\b)").containsMatchIn(t) &&
            !Regex("(मेरा|मेरे|मेरी|mera|mere|meri|\\bmy\\b|आज|कल|aaj|\\bkal\\b|today|tomorrow|pending|बाकी|baki|overdue)").containsMatchIn(t)) return null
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

    /**
     * The saved information for a spoken question: only what the question is about, so that the model has little
     * to read before it answers. Remembered facts are searched by meaning only when the question is about the
     * user's own things or shares words with a record; "what is the capital of India" needs neither.
     */
    private suspend fun contextForVoice(query: String, now: LocalDateTime, maxTokens: Int, countTokens: (String) -> Int, own: Boolean): String {
        val tasks = repo.allTasks(); val meetings = repo.allMeetings(); val goals = repo.allGoals(); val decisions = repo.allDecisions(); val projects = repo.allProjects()
        val byWords = ContextBuilder.forQuestion(now, query, emptyList(), tasks, meetings, goals, decisions, projects, maxTokens, countTokens)
        val about = own || ContextBuilder.asksAboutOwn(query) || byWords != ContextBuilder.NOTHING_RELATED
        val hits = runCatching { if (about) memory.search(query) else memory.searchByWords(query) }.getOrDefault(emptyList())
        return if (hits.isEmpty()) byWords else ContextBuilder.forQuestion(now, query, hits, tasks, meetings, goals, decisions, projects, maxTokens, countTokens)
    }

    /** An answer built only from the user's saved records, in English for the screen and Hindi for speech. */
    /** @param advice asked by voice for advice or an analysis: it is said, point by point, instead of being written as a report. */
    /**
     * @param otherwise what is done when the model names nothing to do on the phone: the sentence was most likely work
     *        to note ([FastPath.likely]). Nothing of the model's answer is shown or spoken then.
     */
    private suspend fun grounded(said: String, now: LocalDateTime, onSentence: ((String) -> Unit)?, onPartial: (String) -> Unit, advice: Boolean = false,
                                 otherwise: ParsedIntent? = null): AssistantReply {
        val sentences = SentenceStream()
        var refusing = false
        val s = settings.get()
        if (!ai.llmAvailable()) throw LlmUnavailableException(
            "I can add tasks, reminders and meetings and show your plan without an AI model, but answering this needs one. Open Settings > AI models.")
        val voice = onSentence != null
        val fixed = if (voice) fixedPart(voicePrompt(advice, now, "")) else ""
        val run: suspend (suspend (LlmEngine) -> String) -> String = { block -> if (voice) ai.withLlmKnowing("Thinking", fixed, block) else ai.withLlm("Thinking", block) }
        val out = run { llm ->
            // Asked by voice: only the spoken Hindi answer is written. The English text for the screen would double the wait.
            val ctx = if (voice) contextForVoice(said, now, if (advice) 500 else 350, llm::countTokens, own = advice) else contextFor(said, now, (llm.contextSize * 0.45).toInt(), llm::countTokens).first
            val acc = StringBuilder()
            val system = if (voice) Prompts.voiceSystem(s.planner.userName, s.planner.userNameHi, now, ctx, advice) else Prompts.chatSystem(s.planner.userName, s.planner.userNameHi, now, ctx)
            llm.generate(LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user(said)),
                maxTokens = if (voice) (if (advice) 520 else 400) else 420, temperature = ANSWER_TEMPERATURE,
                // An answer in words, or one of the phone's actions. Advice is always words.
                jsonSchema = if (advice) Prompts.voiceReplySchema else if (voice) Prompts.voiceReplyOrActionSchema else Prompts.replyOrActionSchema)) { piece ->
                acc.append(piece)
                if (otherwise != null) return@generate
                // An answer that turns out to say "I cannot know this now" is not spoken: it is looked up instead (below).
                val soFar = JsonTools.partialString(acc.toString(), "speech_hi")
                if (soFar != null && otherAi != null && com.deepranjan.ai.core.assistant.DoesNotKnow.saysSo(soFar)) refusing = true
                if (refusing) return@generate
                if (onSentence != null) soFar?.let { sentences.update(it).forEach(onSentence) }
                JsonTools.partialString(acc.toString(), if (voice) "speech_hi" else "display_en")?.let(onPartial)
            }.text
        }
        // The first spoken question had the model read its instructions: a copy of them is kept for every later one.
        if (voice && !ai.knows(fixed)) voicePrompt(advice, now, ContextBuilder.NOTHING_RELATED).let { system ->
            ai.learnLater(fixed, LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user("ok")), maxTokens = 1, temperature = ANSWER_TEMPERATURE))
        }
        val o = JsonTools.firstObject(out)
        if (otherwise != null) {
            val chosen = o?.let { Tools.chosen(it, said, now) }
            // The model sees the same kind of note, or only talks: the note is taken, in the user's own words.
            if (chosen == null || (chosen is Tools.Chosen.Record && chosen.intent.type == otherwise.type)) {
                lastRoute = "work to note, by its wording; the model named nothing to do on the phone"
                return carryOut(otherwise, said, Source.VOICE, now, s.planner.userNameHi, null, {}, mayAnswer = false)
            }
        }
        if (o != null && !advice && !sentences.started) act(o, said, now, voice)?.let { return it }
        // If the model ran out of room before closing its answer, what it did write is still the answer: all of it is said.
        val said2 = o?.str("speech_hi").orEmpty().ifBlank { JsonTools.partialString(out, "speech_hi").orEmpty() }
            // A model that is not held to the form and answered in plain words has still answered.
            .ifBlank { if (voice && '{' !in out) out.replace("```", "").trim() else "" }
        // The model said it does not know or cannot see it now (today's news of a place, a price): what it cannot know is
        // looked up instead, in Gemini or ChatGPT, and that answer is given. It was told to do this itself and does not always.
        if (!advice && (refusing || (!sentences.started && com.deepranjan.ai.core.assistant.DoesNotKnow.saysSo(said2)))) otherAi?.let { other ->
            other.anyApp(com.deepranjan.ai.core.agent.OtherAiAnswer.apps.getValue("gemini"))?.let { app ->
                lastRoute = "the model did not know; looked up in ${other.label(app)}"
                return askOther(app, said, s.planner.userNameHi)
            }
        }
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

    private companion object {
        // Getting the model ready ahead of a request is done with the request's own settings: a runtime that keeps
        // what it has read (LiteRT-LM) keeps it together with them, and would read everything again for others.
        const val ANSWER_TEMPERATURE = 0.3f
        /** The longest request the rules read; longer ones are understood by the model. */
        const val RULES_MAX_WORDS = 6
        const val INTENT_TEMPERATURE = 0.1f
    }

    private fun yesNo(text: String): Boolean? {
        val t = text.lowercase().trim().trimEnd('.', '!', '।')
        val yes = setOf("yes", "y", "haan", "han", "ha", "haa", "ji", "ji haan", "ok", "okay", "theek hai", "thik hai", "kar do", "correct", "right", "sahi",
            "हाँ", "हां", "जी", "जी हाँ", "जी हां", "ठीक है", "कर दो", "सही", "बिल्कुल")
        val no = setOf("no", "n", "nahi", "nahin", "na", "mat karo", "cancel", "rehne do", "नहीं", "ना", "मत करो", "रहने दो", "कैंसल")
        // Said with a word more ("हां कर दो", "नहीं रहने दो"), as the phone's recognition writes it: the wider reading the other confirmations use.
        return when (t) { in yes -> true; in no -> false; else -> com.deepranjan.ai.core.agent.Confirmation.parse(text) }
    }
}
