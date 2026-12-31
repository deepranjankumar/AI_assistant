package com.deepranjan.ai.core.assistant

import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.nlp.DateTimeParser
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeParseException

enum class IntentType {
    ADD_TASK, ADD_MEETING, ADD_REMINDER, ADD_MEMORY, ADD_GOAL, COMPLETE_TASK, QUERY, DECISION_SUPPORT, CHAT;

    companion object {
        fun parse(s: String): IntentType? = entries.firstOrNull { it.name.equals(s.trim(), ignoreCase = true) }
    }
}

data class ParsedIntent(
    val type: IntentType,
    /** Short English title (or the user's own words when no model was available to translate). */
    val title: String,
    val date: LocalDate?,
    val time: LocalTime?,
    val person: String,
    val priority: Priority?,
    /** Hindi confirmation proposed by the model. May be empty. */
    val speechHi: String,
    val originalText: String,
    /** False when produced by the keyword fallback because no language model was loaded. */
    val fromModel: Boolean
)

/**
 * Combines what the model understood with what can be read deterministically from the sentence.
 * Dates and times spoken by the user are taken from [DateTimeParser]; the model's values are a fallback.
 */
object IntentInterpreter {

    fun fromModelOutput(modelText: String, userText: String, now: LocalDateTime): ParsedIntent? {
        val o = JsonTools.firstObject(modelText) ?: return null
        var type = IntentType.parse(o.str("intent")) ?: return null
        // When the model sees only small talk but the wording clearly asks for something specific, trust the wording.
        if (type == IntentType.CHAT) {
            val byRule = RuleIntentParser.parse(userText, now).type
            if (byRule == IntentType.DECISION_SUPPORT || byRule == IntentType.ADD_REMINDER || byRule == IntentType.ADD_MEMORY) type = byRule
        }
        val spoken = DateTimeParser.parse(userText, now)

        val modelDate = o.str("date").takeIf { it.isNotEmpty() }?.let {
            try { LocalDate.parse(it) } catch (_: DateTimeParseException) { null }
        }?.takeIf { it.isAfter(now.toLocalDate().minusYears(1)) && it.isBefore(now.toLocalDate().plusYears(5)) }
            ?.takeIf { DateTimeParser.hasDateEvidence(userText) }          // never a date the user did not mention
        val modelTime = o.str("time").takeIf { it.isNotEmpty() }?.let {
            try { LocalTime.parse(if (it.length == 4) "0$it" else it) } catch (_: DateTimeParseException) { null }
        }?.takeIf { DateTimeParser.hasTimeEvidence(userText) }             // "morning" is not 09:00

        val title = o.str("title").ifEmpty { userText.trim() }
        return ParsedIntent(
            type = type,
            title = title.replaceFirstChar { it.uppercase() },
            date = spoken.date ?: modelDate,
            time = spoken.time ?: modelTime,
            person = o.str("person"),
            priority = Priority.parse(o.str("priority")),
            speechHi = o.str("speech_hi"),
            originalText = userText,
            fromModel = true
        )
    }
}

/**
 * Keyword-based understanding used when no language model is installed or loaded, so the basics
 * (add a task, a reminder, a meeting, mark done) keep working. It does not translate.
 */
object RuleIntentParser {

    private fun has(t: String, vararg words: String) = words.any { w ->
        Regex("(?<![\\p{L}\\p{M}])${Regex.escape(w)}(?![\\p{L}\\p{M}])").containsMatchIn(t)
    }

    fun parse(userText: String, now: LocalDateTime): ParsedIntent {
        val t = userText.lowercase().trim()
        val whenParsed = DateTimeParser.parse(userText, now)
        val isQuestion = t.endsWith("?") || has(t, "what", "which", "when", "who", "how many", "kya", "kaun", "kab", "kitne", "kitna",
            "क्या", "कौन", "कब", "कितने", "कितना", "कहाँ", "कहां", "show me", "tell me", "batao", "बताओ", "बताइए", "कैसा", "कैसी", "kaisa", "kaisi", "सुनाओ", "sunao", "दिखाओ", "dikhao")

        val type = when {
            has(t, "remind", "reminder", "yaad dila", "yaad dilana", "याद दिला", "याद दिलाना", "याद दिला देना", "याद दलाना", "याद दला") -> IntentType.ADD_REMINDER
            has(t, "remember that", "remember", "yaad rakh", "yaad rakhna", "yaad rakho", "याद रख", "याद रखना", "याद रखो", "याद रखिए", "याद रखिये", "note kar", "नोट कर") -> IntentType.ADD_MEMORY
            has(t, "should i", "soch raha", "soch rahi", "सोच रहा", "सोच रही", "sahi rahega", "सही रहेगा", "evaluate", "idea hai", "what do you think") -> IntentType.DECISION_SUPPORT
            !isQuestion && has(t, "done", "completed", "complete", "finished", "ho gaya", "ho gayi", "kar diya", "kar liya", "हो गया", "हो गई", "कर दिया", "कर लिया", "पूरा हो") -> IntentType.COMPLETE_TASK
            isQuestion -> IntentType.QUERY
            has(t, "my goal", "goal is", "lakshya", "लक्ष्य", "i want to reach", "i want to achieve", "target hai") -> IntentType.ADD_GOAL
            has(t, "meeting", "meet", "milna", "milne", "mulakat", "appointment", "मिलना", "मिलने", "मीटिंग", "मुलाकात", "बैठक") -> IntentType.ADD_MEETING
            !whenParsed.isEmpty || has(t, "karna hai", "करना है", "have to", "need to", "must", "to do", "jana hai", "जाना है", "bhejna hai", "भेजना है", "dena hai", "देना है", "task") -> IntentType.ADD_TASK
            else -> IntentType.CHAT
        }
        val priority = when {
            has(t, "urgent", "bahut zaroori", "bahut jaruri", "बहुत ज़रूरी", "बहुत जरूरी", "critical", "asap", "important", "zaroori", "ज़रूरी", "जरूरी") -> Priority.HIGH
            has(t, "low priority", "jab time mile", "whenever") -> Priority.LOW
            else -> null
        }
        return ParsedIntent(
            type = type,
            title = cleanTitle(userText, type),
            date = whenParsed.date,
            time = whenParsed.time,
            person = "",
            priority = priority,
            speechHi = "",
            originalText = userText,
            fromModel = false
        )
    }

    private val leadIns = listOf(
        "please ", "remind me to ", "remind me that ", "remind me ", "remember that ", "remember ", "याद रखना कि ", "याद रखो कि ",
        "yaad rakhna ki ", "yaad rakho ki ", "note kar lo ki ", "mujhe ", "मुझे "
    )

    private fun cleanTitle(text: String, type: IntentType): String {
        var s = text.trim().trimEnd('.', '।', '!', '?')
        var changed = true
        while (changed) {
            changed = false
            for (l in leadIns) if (s.lowercase().startsWith(l)) { s = s.substring(l.length); changed = true }
        }
        if (type == IntentType.ADD_REMINDER) {
            s = s.replace(Regex("\\s*(की|ki)?\\s*(याद दि?ला(ना|ओ| देना| दो)?|yaad dila(na|o| dena| do)?)\\s*$"), "")
        }
        return s.trim().replaceFirstChar { it.uppercase() }.ifEmpty { text.trim() }
    }
}

/** Fuzzy matching of what the user said against saved titles ("GST return file kar diya" -> "File GST return"). */
object TextMatch {
    private val stop = setOf(
        "the", "a", "an", "to", "of", "for", "and", "is", "it", "my", "me", "i", "with", "on", "in", "at", "has", "have", "been", "was",
        "ka", "ki", "ke", "ko", "se", "hai", "hain", "ho", "gaya", "gayi", "kar", "diya", "liya", "kiya", "usko", "isko", "wala", "aur", "bhi",
        "का", "की", "के", "को", "से", "है", "हैं", "हो", "गया", "गई", "कर", "दिया", "लिया", "किया", "और", "भी", "मैंने", "मेरा",
        "done", "complete", "completed", "mark", "finished", "task", "do", "kaam", "काम"
    )

    fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length > 1 && it !in stop }.map(::stem).toSet()

    private fun stem(w: String): String = when {
        w.length > 6 && w.endsWith("ment") -> w.dropLast(4)      // payment -> pay
        w.length > 4 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 3 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") -> w.dropLast(1)
        else -> w
    }

    /**
     * 0..1. High when the candidate title's words appear in what was said, or when everything that
     * was said appears in the title (people rarely repeat a whole title aloud).
     */
    fun score(query: String, candidate: String): Double {
        val q = tokens(query); val c = tokens(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0.0
        val common = q.intersect(c).size.toDouble()
        if (common == 0.0) return 0.0
        val coverage = maxOf(common / c.size, 0.85 * common / q.size)
        val jaccard = common / (q.size + c.size - common)
        return 0.75 * coverage + 0.25 * jaccard
    }

    data class Match<T>(val item: T, val score: Double)

    /** Best match, and whether it is clearly ahead of the runner-up (safe to act on without asking). */
    fun <T> best(query: String, items: List<T>, text: (T) -> String, minScore: Double = 0.45): Pair<Match<T>, Boolean>? {
        val scored = items.map { Match(it, score(query, text(it))) }.filter { it.score >= minScore }.sortedByDescending { it.score }
        val top = scored.firstOrNull() ?: return null
        val second = scored.getOrNull(1)
        val clear = top.score >= 0.7 && (second == null || top.score - second.score >= 0.2)
        return top to clear
    }
}
