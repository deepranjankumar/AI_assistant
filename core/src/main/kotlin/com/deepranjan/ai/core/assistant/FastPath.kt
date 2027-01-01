package com.deepranjan.ai.core.assistant

import com.deepranjan.ai.core.nlp.DateTimeParser
import java.time.LocalDateTime

/**
 * Spoken requests that can be understood for certain without the language model, so that they are
 * answered at once: a reminder with its time, a plain question, and work that is dictated in the usual
 * words with its day or hour ("कल बैंक जाना है", "Sharma ji se kal 5 baje milna hai", "याद रखना कि ...").
 * Work said without a day ("बैंक जाना है") is only [likely]: the model has the first say on it.
 *
 * It answers only when the wording leaves no doubt. Anything else returns null and goes to the
 * model as before, because a slow right answer is better than a quick wrong one.
 */
object FastPath {
    private fun words(vararg w: String) = Regex("(?<![\\p{L}\\p{M}])(${w.joinToString("|")})(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)

    private val remind = words("remind me", "याद दिला\\S*", "याद दला\\S*", "yaad dila\\S*", "याद दिला (देना|दो|दीजिए)", "yaad dila (dena|do)")
    private val undo = words("cancel", "delete", "remove", "don'?t", "do not", "मत", "mat", "कैंसल", "कैंसिल", "हटा\\S*", "hata\\S*", "डिलीट")

    private val question = words("what", "which", "when", "who", "where", "how many", "how much", "kya", "kaun", "kaunsa", "kab", "kitne", "kitna", "kitni", "kahan", "kaisa", "kaisi", "कैसा", "कैसी",
        "क्या", "कौन", "कौनसा", "कौनसी", "कब", "कितने", "कितना", "कितनी", "कहाँ", "कहां")
    /** Words that make a question into a request to do something, a finished task, or a request for advice. */
    private val notAPlainQuestion = words(
        "can you", "could you", "will you", "would you", "please", "add", "set", "book", "create", "make", "schedule a", "cancel", "delete", "remove", "remember", "done", "should",
        "सकते", "सकती", "सकता", "sakte", "sakti", "sakta", "चाहिए", "chahiye", "सोच", "soch", "सही", "sahi", "idea", "आइडिया",
        "रख", "रखो", "रखना", "rakh", "rakho", "rakhna", "जोड़\\S*", "jod\\S*", "लगा\\S*", "laga\\S*", "डाल\\S*", "daal\\S*",
        "दो", "देना", "दीजिए", "do", "dena", "कर दिया", "कर लिया", "हो गया", "हो गई", "kar diya", "kar liya", "ho gaya", "ho gayi", "याद", "yaad")

    /** @param dictation also understand dictated tasks, meetings and facts; they keep the user's own words as their title. */
    fun parse(said: String, now: LocalDateTime, dictation: Boolean = true): ParsedIntent? {
        val text = said.trim()
        val count = text.split(Regex("\\s+")).size
        if (text.isEmpty() || count > MAX_LONG_WORDS) return null
        // A long speech: the rules for short sentences are not safe on it. A long question, or a request for advice
        // or analysis, goes whole to the model to be answered; anything else is taken apart elsewhere (LongSpeech).
        if (count > MAX_WORDS) return if (!dictation) null else when {
            weigh.containsMatchIn(text) -> RuleIntentParser.parse(text, now).copy(type = IntentType.DECISION_SUPPORT)
            question.containsMatchIn(text) || explain.containsMatchIn(text) -> RuleIntentParser.parse(text, now).copy(type = IntentType.QUERY)
            else -> null
        }
        if (remind.containsMatchIn(text)) return reminder(text, now)
        // "What do I have today": here "do" is English grammar, not the Hindi "do" (give / two).
        val checked = text.replace(Regex("\\b(do|does|did) (i|we|you)\\b", RegexOption.IGNORE_CASE), "")
        if (question.containsMatchIn(text) && !notAPlainQuestion.containsMatchIn(checked)) {
            return RuleIntentParser.parse(text, now).takeIf { it.type == IntentType.QUERY }
        }
        if (dictation && !question.containsMatchIn(text)) dictated(text, now)?.let { return it }
        return if (dictation) spoken(text, checked, now) else null
    }

    /** "GST क्या होता है समझाओ", "tell me about ...", "why ...": something to explain, on any subject. */
    private val explain = words("why", "how", "explain", "tell me", "meaning", "difference", "क्यों", "कैसे", "समझाओ", "समझाइए", "बताओ", "बताइए", "सुनाओ", "सुनाइए", "दिखाओ", "sunao", "dikhao", "मतलब", "फर्क", "फ़र्क", "अंतर", "kyon", "kyun", "kaise", "samjhao", "batao", "bataiye", "matlab", "fark")
    private val finished = words("done", "completed", "finished", "ho gaya", "ho gayi", "kar diya", "kar liya", "हो गया", "हो गई", "कर दिया", "कर लिया", "पूरा हो गया")
    private val weigh = words("should i", "what do you think", "good idea", "evaluate", "सही रहेगा", "ठीक रहेगा", "sahi rahega", "theek rahega", "thik rahega", "क्या मुझे", "kya mujhe", "चाहिए या नहीं", "chahiye ya nahi",
        "analysis", "analyse", "analyze", "विश्लेषण", "एनालिसिस", "एनालाइज\\S*", "राय", "सलाह", "सुझाव", "advice", "suggest\\S*", "क्या करूँ", "क्या करूं", "क्या करना चाहिए", "kya karu", "kya karun", "kya karna chahiye")
    private val negated = words("नहीं", "nahi", "nahin", "not", "मत", "mat", "never", "कभी नहीं", "no")

    /**
     * What is left of a spoken sentence once nothing else fitted. On a phone the model needs a quarter
     * of a minute only to say what kind of sentence it heard, so the wording decides where it clearly
     * can: a finished task, an idea to weigh, or a question to answer. The model then does only the answering.
     */
    private fun spoken(text: String, checked: String, now: LocalDateTime): ParsedIntent? {
        val i = RuleIntentParser.parse(text, now)
        return when (i.type) {
            IntentType.COMPLETE_TASK -> i.takeIf { finished.containsMatchIn(text) && !negated.containsMatchIn(text) && !question.containsMatchIn(text) }
            // Weighing an idea is long work for the model: only when that is plainly what was asked.
            IntentType.DECISION_SUPPORT -> i.takeIf { weigh.containsMatchIn(text) }
            IntentType.QUERY, IntentType.CHAT -> if ((question.containsMatchIn(text) || explain.containsMatchIn(text)) && !notAPlainQuestion.containsMatchIn(checked)) i.copy(type = if (i.type == IntentType.CHAT) IntentType.QUERY else i.type) else null
            else -> null
        }
    }

    /** "…करना है", "…bhejna hai": the form Hindi uses for something that has to be done. */
    private val obligation = Regex("(ना|नी|ने|na|ni|ne)\\s+(है|हैं|hai|hain)\\s*[.।!]*$", RegexOption.IGNORE_CASE)
    private val haveTo = words("i have to", "i need to", "i must", "we have to", "we need to")
    private val arrange = words("meeting with", "appointment with", "meeting hai", "मीटिंग है", "meeting rakh (do|dena|dijiye)", "मीटिंग रख (दो|देना|दीजिए)", "meeting fix kar\\S*", "मीटिंग फिक्स कर\\S*", "schedule a meeting", "set up a meeting")
    private val memoryLead = Regex("^(please\\s+|कृपया\\s+)?(याद रख(ना|ो|िए|िये|ें)?|yaad rakh(na|o|iye)?|remember that|remember|note kar (lo|lena|lijiye)|नोट कर (लो|लेना|लीजिए)|लिख लो|likh lo)(\\s+(कि|ki|that))?[\\s,:]+", RegexOption.IGNORE_CASE)
    /** Doubt, a condition, a reason, a choice, a "not", advice wanted, or the past: the model reads those. */
    private val unsure = words("शायद", "shayad", "maybe", "perhaps", "लगता", "lagta", "अगर", "agar", "if", "क्योंकि", "kyunki", "kyonki", "because", "या", "ya", "or", "नहीं", "nahi", "nahin", "not",
        "चाहिए", "chahiye", "should", "सोच\\S*", "soch\\S*", "था", "थी", "थे", "हो गया", "हो गई", "कर दिया", "कर लिया", "ho gaya", "ho gayi", "kar diya", "kar liya", "done", "finished")
    private val someone = Regex("([\\p{L}\\p{M}.]+(?:\\s+(?:जी|ji|sir|साहब|sahab|traders|ट्रेडर्स|enterprises))?)\\s+(?:से|se|के साथ|ke saath|ke sath)\\s+(?:\\S+\\s+){0,4}?(?:मिलना|मिलने|milna|milne|meeting|मीटिंग|मुलाकात|mulakat|बैठक)", RegexOption.IGNORE_CASE)
    private val notSomeone = setOf("मुझे", "mujhe", "कल", "आज", "परसों", "kal", "aaj", "parso", "उन", "उस", "इन", "इस", "un", "us", "in", "is", "सुबह", "शाम", "subah", "shaam", "sham", "बजे", "baje")

    /** "आज मौसम सुहाना है": words that end like a verb in "-ना है" and are none. */
    private val notToDo = Regex("(सुहाना|पुराना|दीवाना|जमाना|ज़माना|कोना|महीना|पसीना|नमूना|खजाना|ख़ज़ाना|ठिकाना|अपना|कितना|इतना|उतना|जितना|दुगना|दोगुना|तिगुना|गुना|मना|घना|चना|गन्ना|थाना|दाना|नाना|ताना|बेगाना|बहाना|" +
        "purana|suhana|apna|kitna|itna|utna|jitna|mahina|zamana|bahana|khazana|namoona|thikana|mana|dugna|deewana)\\s+(है|हैं|hai|hain)\\s*[.।!]*$", RegexOption.IGNORE_CASE)

    /** "..., बहुत ज़रूरी है", "..., urgent hai": said after the work itself; it sets the priority and is not part of the title. */
    private val urgency = Regex("\\s*[,।]?\\s*(और\\s+)?(यह\\s+|ये\\s+|yeh\\s+|ye\\s+|it is\\s+|it's\\s+)?(बहुत\\s+|bahut\\s+|very\\s+|काफी\\s+)?(ज़रूरी|जरूरी|zaroori|zaruri|jaruri|urgent|important|अर्जेंट)(\\s+(है|hai))?\\s*[.।!]*$", RegexOption.IGNORE_CASE)

    /**
     * "bluetooth chalu karna hai", "बैंक जाना है": something that has to be done, said with no day and no hour. It
     * may be work to note, and it may be something to do on the phone now ("hotspot on karna hai" was noted as a
     * task). The wording cannot tell, so [parse] does not take it: the model is asked, and this reading is what
     * is done when the model names nothing to do on the phone.
     */
    fun likely(said: String, now: LocalDateTime): ParsedIntent? {
        val text = said.trim()
        if (text.isEmpty() || text.split(Regex("\\s+")).size > MAX_WORDS || remind.containsMatchIn(text) || question.containsMatchIn(text)) return null
        return dictated(text, now, certain = false)?.takeIf { it.type == IntentType.ADD_TASK && it.date == null && it.time == null }
    }

    /** Whether [said] is work dictated in the usual words, with or without its day (a part of a long speech). */
    fun dictatable(said: String, now: LocalDateTime): Boolean = said.trim().let { t -> t.isNotEmpty() && !question.containsMatchIn(t) && dictated(t, now, certain = false) != null }

    /** @param certain only what the wording leaves no doubt about: work to do is said with its day or its hour */
    private fun dictated(said: String, now: LocalDateTime, certain: Boolean = true): ParsedIntent? {
        if (unsure.containsMatchIn(said) || undo.containsMatchIn(said) || notToDo.containsMatchIn(said)) return null
        val text = said.replace(urgency, "").ifBlank { said }
        val i = RuleIntentParser.parse(text, now).copy(priority = RuleIntentParser.parse(said, now).priority, originalText = said)
        fun own(): ParsedIntent? = withoutTime(i.title).takeIf { TextMatch.tokens(it).isNotEmpty() }?.let { i.copy(title = it.replaceFirstChar { c -> c.uppercase() }) }
        return when (i.type) {
            IntentType.ADD_MEMORY -> memoryLead.find(text)?.let { m ->
                val fact = text.substring(m.range.last + 1).trim().trimEnd('.', '।')
                if (TextMatch.tokens(fact).size >= 3) i.copy(title = fact.replaceFirstChar { it.uppercase() }) else null
            }
            IntentType.ADD_TASK -> if ((obligation.containsMatchIn(text) || haveTo.containsMatchIn(text)) && (!certain || i.date != null || i.time != null)) own() else null
            // A meeting needs its day or hour; without one the model may still find it in the wording.
            IntentType.ADD_MEETING -> if ((obligation.containsMatchIn(text) || arrange.containsMatchIn(text)) && (i.date != null || i.time != null))
                own()?.copy(person = someone.find(text)?.groupValues?.get(1)?.takeIf { p -> p.split(' ').none { it.lowercase() in notSomeone } }.orEmpty()) else null
            else -> null
        }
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
    private const val MAX_LONG_WORDS = 160
}
