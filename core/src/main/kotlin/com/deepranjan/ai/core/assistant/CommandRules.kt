package com.deepranjan.ai.core.assistant

import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.QuickCommandParser
import java.time.LocalDateTime

/** Whether a sentence is a request the rules understand completely, without the language model. */
object CommandRules {
    fun recognises(text: String, now: LocalDateTime): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return QuickCommandParser.parse(t, now) != null || DeviceCommandParser.parse(t) != null || Calculator.answer(t) != null || FastPath.parse(t, now) != null || Composer.kind(t) != null
    }
}

/** Whether recording may stop early, and how a long speech is taken apart. */
object LongSpeech {
    private val unfinished = setOf("और", "फिर", "कि", "लेकिन", "तो", "या", "क्योंकि", "ताकि", "के", "की", "का", "को", "से", "में", "बाद", "लिए", "पर", "and", "then", "but", "or", "because", "that", "to",
        "for", "with", "aur", "phir", "ki", "lekin", "ya", "kyunki", "ke", "ko", "se", "mein", "baad", "liye")

    /**
     * A short order that is finished ("टॉर्च जला दो", "call papa", "45000 पर 18% जीएसटी"): recording may stop after a
     * short pause. Anything dictated or longer is given the long pause, so that the rest of the sentence is not lost.
     */
    fun shortAndComplete(text: String, now: LocalDateTime): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 7 || words.last().lowercase().trim('.', ',', '।', '?', '!') in unfinished) return false
        val device = DeviceCommandParser.parse(text)
        return QuickCommandParser.parse(text, now) != null || Calculator.answer(text) != null ||
            device is com.deepranjan.ai.core.agent.DeviceCommand.Call || device is com.deepranjan.ai.core.agent.DeviceCommand.ReadLastMessage || device is com.deepranjan.ai.core.agent.DeviceCommand.AnalyzeLastMessage
    }

    private val between = Regex("\\s*[।.!?;]+\\s+|\\s*,?\\s+(?:(?:और फिर|उसके बाद|इसके बाद|इसके अलावा|साथ ही|फिर|और|and then|after that|and also|then|and|aur phir|uske baad|iske baad|phir|aur)\\s+)+", RegexOption.IGNORE_CASE)

    /**
     * A long speech that says several things ("कल ... करना है, उसके बाद ... और ..."), as its parts, so that each is
     * dealt with and none is dropped. Null for a short sentence, and for a long question or a request for advice,
     * which the model has to read whole.
     */
    fun clauses(text: String, now: LocalDateTime): List<String>? {
        val t = text.trim()
        if (t.split(Regex("\\s+")).size <= 16 || FastPath.parse(t, now) != null) return null
        val parts = t.split(between).map { it.trim(' ', ',', '.', '।') }.filter { it.isNotEmpty() }
        return parts.takeIf { it.size in 2..6 && it.all { p -> p.split(Regex("\\s+")).size >= 3 } }
    }
}

/**
 * A sanity check on text from the small English speech model. Given Hindi speech and told to write
 * English, it writes English-looking nonsense ("Gennla Colo"); real English is mostly everyday words.
 */
object EnglishCheck {
    private val common: Set<String> = ("a about after again all also always am an and any are as ask at back be because been before best big book both but buy by call can cancel change check close come could " +
        "day did do does done down each end every find first for from get give go good got had has have he hello help her here hi him his how i if in into is it its just keep know last later left let like " +
        "list long look make many may me meeting message more most much must my name near need new next no not note now of off ok okay on one only open or order other our out over pay phone photo play " +
        "please put read remind reminder right same save say search see send set she should show so some song songs start stop take task tell than thank thanks that the their them then there these they thing " +
        "this time timer to today tomorrow tonight too turn two up us use very want was way we week well were what when where which who why will with work would write year yes yesterday you your " +
        "alarm am pm morning evening night afternoon minute minutes hour hours music video camera torch flashlight volume battery wifi bluetooth hotspot news weather price rate gold score cab taxi auto ride " +
        "youtube whatsapp google maps amazon zomato swiggy rapido ola uber email mail bank payment bill gst tax percent plus minus into divided business plan letter capital explain mean meaning much many " +
        "papa mummy sir madam ji office shop home number date three four five six seven eight nine ten twenty thirty fifty hundred thousand lakh crore").split(' ').toSet()

    /** A small model sometimes says its sentence again and again until it runs out of room: once is what was said. */
    fun tidy(text: String): String {
        val parts = text.trim().split(Regex("(?<=[.?!])\\s+")).filter { it.isNotBlank() }
        if (parts.size < 2) return text.trim()
        val first = parts[0]
        val kept = parts.filterIndexed { i, s -> i == 0 || !(s.equals(first, ignoreCase = true) || first.startsWith(s.trimEnd('.', '?', '!'), ignoreCase = true)) }
        return if (kept.size == parts.size) text.trim() else kept.joinToString(" ")
    }

    /** At least two words, and most of them everyday English. */
    fun plausible(text: String): Boolean {
        val words = text.lowercase().split(Regex("[^a-z0-9']+")).filter { it.isNotEmpty() }
        if (words.size < 2) return false
        val known = words.count { it in common || it.toIntOrNull() != null }
        return known * 10 >= words.size * 6
    }
}
