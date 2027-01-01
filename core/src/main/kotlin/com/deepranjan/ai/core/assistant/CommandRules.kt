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

/**
 * After an answer the microphone stays open for a moment, so that the next request needs no button. What it
 * hears then is often not meant for the assistant at all: people in the room go on talking. On the phone
 * thirteen seconds of such talk were taken for a question, and the language model was busy with it for a minute.
 */
object FollowUp {
    private val asking = Regex("(^|\\s)(क्या|कैसे|कैसा|कैसी|कब|कहाँ|कहां|क्यों|कौन|कौनसा|कितना|कितने|कितनी|किस|किसे|किसको|बताओ|बताइए|बता|समझाओ|सुनाओ|दिखाओ|जानना|समझना|चाहिए|लिखो|बनाओ|सुझाव|सलाह|मदद|" +
        "what|how|why|when|where|who|which|tell|explain|show|help|please|suggest|advice|write|make|kya|kaise|kab|kahan|kyon|kyu|kaun|kitna|kitne|kitni|batao|bata|samjhao|sunao|dikhao|chahiye)(\\s|[?।.!,]|$)", RegexOption.IGNORE_CASE)

    /**
     * Whether what was heard after an answer is a request to the assistant.
     * @param seconds how long the recording is.
     * @param quieter how loud it was against the request before it (1 = the same). Somebody who speaks to the phone
     *   is close to it; talk elsewhere in the room is several times quieter.
     */
    fun meant(text: String, now: LocalDateTime, seconds: Int, quieter: Float = 1f): Boolean {
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        if (words == 0 || quieter < 0.35f) return false
        if (words <= 14 && CommandRules.recognises(text, now)) return true
        return seconds <= 14 && words <= 14 && asking.containsMatchIn(text)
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

    private val asks = setOf("क्या", "कैसे", "कैसा", "कैसी", "कब", "कहाँ", "कहां", "क्यों", "कौन", "कौनसा", "कितना", "कितने", "कितनी", "किस", "किसे", "किसने", "किसको", "किसका", "किसकी", "किसके")
    private val lastWords = setOf("है", "हैं", "हूँ", "था", "थी", "थे", "होगा", "होगी", "होंगे", "होता", "होती", "होते", "करें", "करूँ", "करूं", "चाहिए", "बताओ", "बताइए", "बताइये", "सकता", "सकती", "सकते",
        "जाता", "जाती", "जाते", "मिलेगा", "मिलेगी", "मिलता", "मिलती", "कहते", "बनाते", "लगता", "लगती", "आता", "आती", "समझाओ", "समझाइए")

    /**
     * A question that sounds finished ("भारत की राजधानी क्या है", "चाय कैसे बनाते हैं"): it asks something and ends as a
     * Hindi sentence ends. Recording may stop a little after it, instead of waiting out the long pause.
     */
    fun finishedQuestion(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).map { it.trim('.', ',', '।', '?', '!') }.filter { it.isNotEmpty() }
        if (words.size !in 3..16) return false
        val last = words.last()
        return words.any { it in asks } && (last in lastWords || last in asks) && last !in unfinished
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
        // Taken apart only when most of its parts (two at least) are by themselves requests the rules are sure of. "OS का roadmap तैयार करो और वो मेरे
        // goal में set हो जाए" is one request joined by "और": cut in two, the model planned the goal twice.
        fun sure(p: String) = FastPath.parse(p, now) != null || FastPath.dictatable(p, now) || QuickCommandParser.parse(p, now) != null || com.deepranjan.ai.core.agent.DeviceCommandParser.parse(p) != null
        return parts.takeIf { ps -> ps.size in 2..6 && ps.all { it.split(Regex("\\s+")).size >= 3 } && ps.count(::sure).let { it >= 2 && it * 2 >= ps.size } }
    }
}

/**
 * Whether a sentence written by the Hindi speech model is plainly Hindi: it has the small words Hindi is held
 * together with. English written by that model ("प्लेस आदमी सहन यूट्यूब") has none of them.
 */
object HindiCheck {
    private val small: Set<String> = ("है हैं हूँ हो था थी थे का की के को से में पर ने और या कि तो भी ही क्या कैसे कैसा कैसी कब कहाँ कहां क्यों कौन कितना कितने कितनी मुझे मेरा मेरी मेरे मैं हम आप तुम यह वह ये वो इस उस " +
        "आज कल अभी करो करना करने कर करें दो दे देना लगा लगाओ बताओ बता बताइए होता होती होते होगा होगी नहीं मत एक लिए साथ बजे चाहिए रहा रही रहे गया गई गए जाना वाला वाली वाले कुछ बहुत अपना अपनी अपने").split(' ').toSet()

    fun plain(text: String): Boolean {
        val words = text.split(Regex("\\s+")).map { it.trim(',', '.', '।', '?', '!', '"') }.filter { it.isNotEmpty() }
        val n = words.count { it in small }
        return n >= 2 && n * 4 >= words.size
    }

    /** English from the small model for a sentence the Hindi model wrote at [hindi]'s length: far fewer words means it wrote something else. */
    fun sameLength(hindi: String, english: String): Boolean {
        val h = hindi.split(Regex("\\s+")).count { it.isNotBlank() }
        val e = english.split(Regex("\\s+")).count { it.isNotBlank() }
        return h < 4 || e * 2 >= h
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
    fun tidy(text: String): String = sentencesOnce(wordsOnce(text.trim()))

    /** "Book a cab 2 Book a cab 2 Book a cab 2": the same few words over and over, with no full stop between them. */
    private fun wordsOnce(text: String): String {
        val w = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (n in 1..6) for (start in 0..3) {
            if (start + 3 * n > w.size) break
            var reps = 1
            while (start + (reps + 1) * n <= w.size && (0 until n).all { w[start + reps * n + it].equals(w[start + it], ignoreCase = true) }) reps++
            if (reps < 3) continue
            // What is left after the last whole repeat is often the start of one more: that goes too.
            val rest = w.drop(start + reps * n)
            val unfinished = rest.size < n && rest.indices.all { rest[it].trimEnd('.', '?', '!').equals(w[start + it], ignoreCase = true) }
            return (w.take(start + n) + if (unfinished) emptyList() else rest).joinToString(" ")
        }
        return text
    }

    private fun sentencesOnce(text: String): String {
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
