package com.deepranjan.ai.core.assistant

import com.deepranjan.ai.core.nlp.DateTimeParser
import java.time.LocalDateTime

/**
 * Spoken requests that can be understood for certain without the language model, so that they are
 * answered at once: a reminder with its time, and a plain question. On a phone the model needs
 * several seconds only to classify a sentence.
 *
 * It answers only when the wording leaves no doubt. Anything else returns null and goes to the
 * model as before, because a slow right answer is better than a quick wrong one.
 */
object FastPath {
    private fun words(vararg w: String) = Regex("(?<![\\p{L}\\p{M}])(${w.joinToString("|")})(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)

    private val remind = words("remind me", "याद दिला\\S*", "yaad dila\\S*", "याद दिला (देना|दो|दीजिए)", "yaad dila (dena|do)")
    private val undo = words("cancel", "delete", "remove", "don'?t", "do not", "मत", "mat", "कैंसल", "कैंसिल", "हटा\\S*", "hata\\S*", "डिलीट")

    private val question = words("what", "which", "when", "who", "where", "how many", "how much", "kya", "kaun", "kaunsa", "kab", "kitne", "kitna", "kitni", "kahan",
        "क्या", "कौन", "कौनसा", "कौनसी", "कब", "कितने", "कितना", "कितनी", "कहाँ", "कहां")
    /** Words that make a question into a request to do something, a finished task, or a request for advice. */
    private val notAPlainQuestion = words(
        "can you", "could you", "will you", "would you", "please", "add", "set", "book", "create", "make", "schedule a", "cancel", "delete", "remove", "remember", "done", "should",
        "सकते", "सकती", "सकता", "sakte", "sakti", "sakta", "चाहिए", "chahiye", "सोच", "soch", "सही", "sahi", "idea", "आइडिया",
        "रख", "रखो", "रखना", "rakh", "rakho", "rakhna", "जोड़\\S*", "jod\\S*", "लगा\\S*", "laga\\S*", "डाल\\S*", "daal\\S*",
        "दो", "देना", "दीजिए", "do", "dena", "कर दिया", "कर लिया", "हो गया", "हो गई", "kar diya", "kar liya", "ho gaya", "ho gayi", "याद", "yaad")

    fun parse(said: String, now: LocalDateTime): ParsedIntent? {
        val text = said.trim()
        if (text.isEmpty() || text.split(Regex("\\s+")).size > MAX_WORDS) return null
        if (remind.containsMatchIn(text)) return reminder(text, now)
        // "What do I have today": here "do" is English grammar, not the Hindi "do" (give / two).
        val checked = text.replace(Regex("\\b(do|does|did) (i|we|you)\\b", RegexOption.IGNORE_CASE), "")
        if (question.containsMatchIn(text) && !notAPlainQuestion.containsMatchIn(checked)) {
            return RuleIntentParser.parse(text, now).takeIf { it.type == IntentType.QUERY }
        }
        return null
    }

    private fun reminder(text: String, now: LocalDateTime): ParsedIntent? {
        if (question.containsMatchIn(text) || undo.containsMatchIn(text)) return null
        val i = RuleIntentParser.parse(text, now)
        if (i.type != IntentType.ADD_REMINDER || i.time == null) return null
        val title = withoutTime(i.title)
        // "Remind me at 6": what about? The model, or the question it leads to, has to sort that out.
        if (TextMatch.tokens(title).isEmpty()) return null
        return i.copy(title = title.replaceFirstChar { it.uppercase() })
    }

    private const val DAY = "today|tomorrow|tonight|aaj|kal|parso|parson|आज|कल|परसों|(this |in the )?(morning|afternoon|evening)|subah|dopahar|shaam|sham|raat|सुबह|दोपहर|शाम|रात"
    private const val AHEAD = "(in )?((half an|half|an?|\\d{1,3}) (hours?|minutes?|mins?)( later| from now)?)|((आधे|एक|डेढ़|ढाई|[^\\s]+) (घंटे|घंटा|मिनट|मिनिट|ghante|ghanta|minute|minat)( (बाद|में|baad|bad|mein|me)))"
    private const val CLOCK = "$AHEAD|(at )?\\d{1,2}([:.]\\d{2})?\\s*(am|pm|a\\.m\\.|p\\.m\\.|o'?clock)|((साढ़े|साढ़े|सवा|पौने|sadhe|saadhe|sava|paune) )?[^\\s]+ (बजे|baje)|at \\d{1,2}([:.]\\d{2})?(?!\\s*(am|pm|a\\.m|p\\.m|o'?clock|\\d))"
    private val leading = Regex("^(($DAY|$CLOCK)( (को|ko|तक|tak|to|that))?[\\s,]+)+", RegexOption.IGNORE_CASE)
    private val trailing = Regex("((^|[\\s,]+)(on )?($DAY|$CLOCK))+$", RegexOption.IGNORE_CASE)
    private val pronoun = Regex("^(मुझे|मुझको|mujhe|mujhko)\\s+", RegexOption.IGNORE_CASE)

    /** The time is said and shown separately, so it is taken off either end of the title, never out of the middle. */
    internal fun withoutTime(title: String): String {
        var s = title.trim()
        repeat(2) { s = s.replace(pronoun, "").replace(trailing, "").replace(leading, "").trim() }
        return s
    }

    private const val MAX_WORDS = 16
}
