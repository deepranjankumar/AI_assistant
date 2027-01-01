package com.deepranjan.ai.core.agent

import com.deepranjan.ai.core.nlp.DateTimeParser

/**
 * Things the assistant can do on the phone when told to: place a call, answer a message, open a
 * prepared email. Each is recognised here by rules, not by the language model, so "call papa"
 * works instantly and can never be invented by a model. Sending anything in the user's name is
 * always preceded by reading the draft back and an explicit yes (see the app's DeviceAgent).
 */
sealed interface DeviceCommand {
    /** "Call papa", "पापा को कॉल करो". */
    data class Call(val who: String) : DeviceCommand
    /** "Reply to him", "isko reply karo ki main 5 baje aaunga". [to] is empty for "the last message". */
    data class Reply(val to: String, val instruction: String) : DeviceCommand
    /** "Analyse my last message". */
    data object AnalyzeLastMessage : DeviceCommand
    /** "Read my last message", "kiska message aaya". */
    data object ReadLastMessage : DeviceCommand
    /** "Mail Verma ji that the quotation will come on Friday". */
    data class Email(val who: String, val about: String) : DeviceCommand
    /** "Message papa that I will be late", "पापा को मैसेज करो कि...": a new message, in the user's own words. [text] is empty when only the person was named. */
    data class Message(val who: String, val text: String, val sms: Boolean = false) : DeviceCommand
}

/** Rough Devanagari to Latin, good enough to compare spoken Hindi with names and keywords typed in Latin. */
object Translit {
    private val consonants = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n", 'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n", 'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m", 'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h", 'ळ' to "l"
    )
    private val nukta = mapOf("j" to "z", "ph" to "f", "d" to "r", "dh" to "rh", "k" to "q")
    /** Letters that carry their dot in a single code point (U+0958..U+095F). */
    private val dotted = mapOf('\u0958' to "q", '\u0959' to "kh", '\u095A' to "g", '\u095B' to "z", '\u095C' to "r", '\u095D' to "rh", '\u095E' to "f", '\u095F' to "y")
    private val vowels = mapOf('अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e", 'ऋ' to "ri")
    private val matras = mapOf('ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e", 'ृ' to "ri")
    private const val VIRAMA = '्'
    private const val NUKTA = '़'

    fun hasDevanagari(s: String) = s.any { it in '\u0900'..'\u097F' }

    fun toLatin(text: String): String {
        if (!hasDevanagari(text)) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val base = consonants[c] ?: dotted[c]
            when {
                base != null -> {
                    var cons = base
                    var j = i + 1
                    if (j < text.length && text[j] == NUKTA) { cons = nukta[cons] ?: cons; j++ }
                    out.append(cons)
                    val next = text.getOrNull(j)
                    when {
                        next == VIRAMA -> j++                                        // conjunct: no vowel
                        next != null && matras.containsKey(next) -> { out.append(matras[next]); j++ }
                        // The inherent "a" is not spoken at the end of a word ("दीप" is "dip").
                        next == null || !(next in '\u0900'..'\u097F') || next == '।' -> {}
                        else -> out.append(SCHWA)
                    }
                    i = j
                }
                vowels.containsKey(c) -> { out.append(vowels[c]); i++ }
                c == 'ं' || c == 'ँ' -> { out.append('n'); i++ }
                c == 'ः' -> { out.append('h'); i++ }
                c == '।' || c == '॥' -> { out.append(' '); i++ }
                c in '\u0966'..'\u096F' -> { out.append('0' + (c - '\u0966')); i++ }
                c in '\u0900'..'\u097F' -> i++                                     // any other sign: skip
                else -> { out.append(c); i++ }
            }
        }
        return dropSilentVowels(out)
    }

    private const val SCHWA = '\u0259'
    private fun isVowel(c: Char) = c == SCHWA || c in "aeiou"

    /**
     * The unwritten "a" of a Hindi consonant is silent between two syllables ("रहने" is "rahne",
     * not "rahane"; "इसको" is "isko"). Standard rule, applied from the end of each word: drop it when
     * a vowel and one consonant stand before it and one consonant and a vowel after it.
     */
    private fun dropSilentVowels(sb: StringBuilder): String {
        var i = sb.length - 1
        while (i >= 0) {
            if (sb[i] == SCHWA) {
                var b = i - 1; var nb = 0
                while (b >= 0 && sb[b].isLetter() && !isVowel(sb[b])) { b--; nb++ }
                var f = i + 1; var nf = 0
                while (f < sb.length && sb[f].isLetter() && !isVowel(sb[f])) { f++; nf++ }
                val before = b >= 0 && isVowel(sb[b]) && nb in 1..3
                val after = f < sb.length && isVowel(sb[f]) && nf in 1..3
                if (before && after) sb.deleteCharAt(i) else sb.setCharAt(i, 'a')
            }
            i--
        }
        return sb.toString()
    }

    /** Lower-case Latin words without punctuation; Hindi is transliterated first. */
    fun words(text: String): List<String> =
        toLatin(text).lowercase().replace(Regex("[^a-z0-9@._' -]"), " ").replace(Regex("[.'_-]+(?=\\s|$)|(?<=\\s|^)[.'_-]+"), " ")
            .split(Regex("\\s+")).filter { it.isNotBlank() }
}

/** "Hey Deep" at the start of what was heard. */
object WakePhrase {
    private val latin = Regex("^\\W*(hey|hay|hai|hei|he|hi|ey|eh|a|ae|e|are|arey|ok|okay)[\\s,.!-]+(jeno|jenno|geno|gino|zeno|jino|jenu|jeeno|deep|dip|dipu|deepu|dheep|dhip)\\b[\\s,.!?-]*", RegexOption.IGNORE_CASE)

    /** @return whether the phrase was there, and what follows it (in the original script). */
    fun strip(text: String): Pair<Boolean, String> {
        val t = text.trim()
        // Compare in Latin, but cut the original: the phrase is the first two words.
        val w = t.split(Regex("\\s+"))
        if (w.size >= 2 && latin.containsMatchIn(Translit.toLatin("${w[0]} ${w[1]} ").lowercase()))
            return true to rest(w, 2)
        return false to t
    }

    private fun rest(w: List<String>, n: Int) = w.drop(n).joinToString(" ").trimStart(',', '.', '!', '-', ' ', '।')
    private fun near(a: String, targets: List<String>, d: Int) = targets.any { NameMatcher.distance(a, it) <= d }

    /**
     * Removes the wake phrase from what the full speech model heard, once the listener has already
     * decided the phrase was spoken. Speech models spell this short phrase in many ways ("खेत दीप",
     * "के दीप", "हेदी", "दीप"), so the first one or two words are dropped when they sound like it.
     * Nothing is removed when they do not.
     */
    fun stripAfterWake(text: String): String {
        val exact = strip(text)
        if (exact.first) return exact.second
        val w = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (w.isEmpty()) return ""
        val k0 = NameMatcher.key(w[0])
        val k1 = w.getOrNull(1)?.let { NameMatcher.key(it) }
        val name = listOf("jeno", "jino", "geno", "gino", "jenu", "jena", "ji", "je")
        val deep = listOf("dip", "di", "dipa", "dib", "tip")
        return when {
            k1 != null && k0.length <= 4 && near(k1, name, 1) && k1.length <= 5 -> rest(w, 2)             // "हे जीनो ...", "के जेनो ..."
            near(k0, listOf("hejeno", "hijeno", "ejeno", "hejino"), 1) || near(k0, name, 0) -> rest(w, 1)  // "हेजेनो ...", "जेनो ..."
            // The earlier wake words, "हे दीप", said out of habit.
            k1 != null && k0.length <= 4 && near(k1, deep, 1) && k1.length <= 4 -> rest(w, 2)            // "खेत दीप ...", "के दीप ...", "यह दीपा ..."
            near(k0, listOf("hedip", "hidip", "hedi", "edip"), 1) || near(k0, listOf("dip", "dipa", "di"), 0) -> rest(w, 1)   // "हेदीप ...", "हेदी ...", "दीप ...", "दी ..."
            k0 in setOf("he", "hi", "e", "hei") -> rest(w, 1)                                               // "हे इसको ..."
            else -> text.trim()
        }
    }
}

/** Yes, no, or neither, for "Shall I send this?". */
object Confirmation {
    private val yes = setOf(
        "yes", "y", "ya", "yeah", "yep", "yup", "ok", "okay", "oke", "k", "sure", "correct", "right", "send", "send it", "yes send", "yes send it", "ok send", "ok send it",
        "okay send it", "go ahead", "do it", "haan", "han", "ha", "haa", "ji", "ji haan", "ji han", "haan ji", "han ji", "theek hai", "thik hai", "thik", "theek", "sahi", "sahi hai",
        "bilkul", "kar do", "bhej do", "bhejo", "bhej", "haan bhej do", "han bhej do", "ok bhej do", "oke bhej do", "thik hai bhej do", "theek hai bhej do", "send kar do", "send karo",
        "call karo", "call kar do", "laga do", "lagao", "yes call", "haan call karo", "han kol karo", "kol karo", "kol kar do"
    )
    private val no = setOf(
        "no", "n", "nope", "nah", "cancel", "cancel it", "stop", "dont", "don't", "dont send", "don't send", "do not send", "dont send it", "don't send it", "not now", "leave it",
        "nahi", "nahin", "nai", "na", "mat", "mat karo", "mat bhejo", "mat bhejna", "nahi bhejna", "nahin bhejna", "rehne do", "rahne do", "rahane do", "kainsal", "kensal", "kansal", "chhodo", "chhod do",
        "nahi karna", "nahin karna", "mat lagao"
    )

    // A yes or a no said with a word or two more ("हां कर दो", "नहीं रहने दो", "जी हाँ ठीक है"): the first word decides, and
    // every other word must be one that only strengthens it. "हाँ लेकिन कल भेजना" is neither: it asks for something else.
    private val yesFirst = setOf("yes", "ya", "yeah", "ok", "okay", "oke", "sure", "haan", "han", "ha", "haa", "ji", "theek", "thik", "bilkul", "sahi", "achha", "accha", "acha")
    private val yesMore = yesFirst + setOf("hai", "kar", "karo", "do", "dijiye", "dijie", "kijiye", "kijie", "please", "pliz", "plij", "bhej", "bhejo", "send", "it", "call", "kol", "laga", "lagao")
    private val noFirst = setOf("no", "nope", "nah", "nahi", "nahin", "nai", "na", "mat", "cancel", "kainsal", "kensal", "rehne", "rahne", "rahane", "chhodo", "chhod", "dont", "don't")
    private val noMore = noFirst + setOf("ji", "abhi", "karo", "karna", "kar", "do", "dijiye", "dijie", "bhejo", "bhejna", "send", "it", "lagao", "koi", "baat", "hai", "please", "pliz", "plij", "now", "not")

    fun parse(text: String): Boolean? {
        val words = Translit.words(text)
        val t = words.joinToString(" ").replace("'", "")
        val u = words.joinToString(" ")
        return when {
            t in yes || u in yes -> true
            t in no || u in no -> false
            words.size !in 2..5 -> null
            // "जी नहीं", "नहीं रहने दो", "हाँ मत करो": a no anywhere among such words is a no.
            (words[0] in noFirst || words[0] == "ji") && words.all { it in noMore } && words.any { it in noFirst } -> false
            words[0] in yesFirst && words.all { it in yesMore } -> true
            else -> null
        }
    }
}

object DeviceCommandParser {
    /** One word as heard, and the same word in lower-case Latin for matching. */
    private class Tok(val orig: String, val l: String)

    private fun toks(text: String): List<Tok> = text.split(Regex("\\s+")).mapNotNull { o ->
        val l = Translit.toLatin(o).lowercase().replace(Regex("[^a-z0-9@'-]"), "").trim('\'', '-')
        if (l.isEmpty()) null else Tok(o.trim(',', '.', '!', '?', '।', '"', ':', ';'), if (whatsApp.matches(l)) "whatsapp" else l)
    }
    private fun List<Tok>.text() = joinToString(" ") { it.orig }.trim()

    /** Every way the speech model spells it: "व्हाट्सऐप", "वॉट्सएप", "व्हाट्स अप". */
    private val whatsApp = Regex("[vw]h?[ao]+t+a?s+[aei]+p+")

    // "kaur" and "kaul" are how the speech model sometimes writes "call" in Hindi ("कौर", "कौल").
    private val callWords = setOf("call", "kol", "coll", "kaul", "kaur", "phone", "phon", "fon", "fone", "dial", "ring")
    private val doNow = setOf("karo", "kar", "kardo", "kijiye", "kijie", "kariye", "karie", "lagao", "laga", "milao", "mila", "lagaiye", "do", "dijiye", "please", "pliz", "plij", "abhi", "jaldi", "zara", "jara", "now")
    private val polite = setOf("please", "pliz", "plij", "can", "you", "could", "zara", "jara", "abhi", "now", "ok", "okay", "just")
    private val fillers = setOf("my", "to", "the", "mere", "meri", "mera", "apne", "apni", "apna", "please", "pliz", "plij", "zara", "jara", "abhi", "now", "up", "ko", "se", "a", "an")
    private val pronouns = setOf("him", "her", "them", "this", "it", "that", "isko", "usko", "inko", "unko", "ise", "use", "inhe", "unhe", "inhen", "unhen", "isse", "usse", "is", "us", "back", "ye", "yeh", "vo", "voh", "iska", "uska")
    private val replyWords = setOf("reply", "riplai", "riplay", "replai", "javab", "jawab", "jabab", "respond", "uttar")
    private val messageWords = setOf("message", "messages", "msg", "maisej", "mesej", "mesaj", "massage", "sandesh", "whatsapp", "vhatsaep", "vhatsap", "watsap", "vatsap", "vhatsep", "vhatsaip", "vatsaep", "chat")
    private val analyseWords = setOf("analyse", "analyze", "analysis", "analisis", "enalisis", "enalaiz", "analaiz", "vishleshan", "samjhao", "samjha", "explain", "matlab", "meaning", "mean")
    private val readVerbs = setOf("read", "rid", "padho", "parho", "padh", "sunao", "suna", "dikhao", "show")
    private val lastWords = setOf("last", "latest", "akhiri", "aakhiri", "naya", "new", "pichhla", "pichla")
    private val whoWords = setOf("kiska", "kisne", "kaun", "kiski", "who", "whose")
    private val mailWords = setOf("mail", "email", "e-mail", "mel", "imel", "meil", "imeil")
    private val sendWords = setOf("karo", "kar", "bhejo", "bhej", "likho", "likh", "send", "write", "kijiye", "dijiye", "do", "de", "kardo")
    private val thatWords = setOf("that", "ki", "saying", "say", "about", "regarding", "bolo", "kaho", "bol", "kah", "with")
    private val remindWords = setOf("remind", "reminder", "yaad", "yad")
    /** Words that mean "I have to do this later": planning, not an order to do it now. */
    private val planning = remindWords + setOf("tomorrow", "kal", "parson", "later", "baad", "schedule", "need", "have", "should", "must", "chahiye", "task", "hai", "hoga", "hogi", "tha", "thi")
    private val notNames = setOf("with", "went", "was", "is", "are", "were", "from", "about", "in", "on", "at", "for", "of", "and", "will", "did", "has", "had", "me", "not", "when", "if")
    private val questions = setOf("did", "kiya", "kya", "aaya", "aya", "what", "id", "address", "check", "inbox", "kab", "when")

    fun parse(raw: String): DeviceCommand? {
        val text = WakePhrase.strip(raw).second
        val w = toks(text)
        if (w.isEmpty()) return null
        return message(w) ?: reply(w) ?: email(w) ?: newMessage(w) ?: call(w, text)
    }

    private fun name(words: List<Tok>): String = words.dropWhile { it.l in fillers }.dropLastWhile { it.l in fillers }.text()

    private fun call(w: List<Tok>, original: String): DeviceCommand? {
        val idx = w.indexOfFirst { it.l in callWords }
        if (idx < 0) return null
        // "Remind me to call the bank at 4", "bank ko call karna hai", "kal papa ko call karo": that is planning.
        if (w.any { it.l in planning }) return null
        if (DateTimeParser.hasTimeEvidence(original) || DateTimeParser.hasDateEvidence(original)) return null
        val who: List<Tok> = if (w.take(idx).all { it.l in polite }) {
            // English order: "call (to) (my) papa (now)", also "call karo papa ko"
            w.drop(idx + 1).filter { it.l !in doNow }
        } else {
            // Hindi order: "papa ko call karo / phone lagao". What follows must be an order to do it now.
            val rest = w.drop(idx + 1)
            if (rest.any { it.l !in doNow }) return null
            if (rest.isEmpty() && w[idx - 1].l != "ko") return null
            w.take(idx).filter { it.l !in polite }
        }
        // "call with Sharma ji went well" talks about a call; it does not ask for one.
        if (who.any { it.l in notNames }) return null
        val n = name(who)
        return if (n.isBlank() || who.size > 4) null else DeviceCommand.Call(n)
    }

    private fun reply(w: List<Tok>): DeviceCommand? {
        val idx = w.indexOfFirst { it.l in replyWords }
        if (idx < 0) return null
        if (w.any { it.l in remindWords } || w.take(idx).any { it.l in questions }) return null
        // "इसका जवाब क्या है", "जवाब बताओ", "how do I reply": asks about an answer, and does not order a reply to a message.
        if (w.any { it.l in asksAbout }) return null
        val skip = pronouns + fillers + messageWords + lastWords + polite + setOf("ka", "ke", "ki", "par", "pe", "on")
        // "papa ko reply karo": the person stands before the verb.
        var to = w.take(idx).filter { it.l !in skip }
        val after = w.drop(idx + 1)
        val cut = after.indexOfFirst { it.l in thatWords }
        var head = if (cut < 0) after else after.take(cut)
        var instruction = if (cut < 0) emptyList() else after.drop(cut + 1)
        head = head.dropWhile { it.l in sendWords }
        val hadTo = head.firstOrNull()?.l == "to"
        head = head.dropWhile { it.l in skip || it.l in sendWords }
        if (head.isNotEmpty()) {
            // "reply to papa" names a person; "reply him I will come at five" carries what to say.
            if (hadTo && to.isEmpty() && head.size <= 3) to = head.filter { it.l !in skip }
            else if (instruction.isEmpty()) instruction = head
        }
        return DeviceCommand.Reply(name(to), instruction.text())
    }

    private fun message(w: List<Tok>): DeviceCommand? {
        if (w.none { it.l in messageWords }) return null
        if (w.any { it.l in replyWords || it.l in mailWords || it.l in remindWords }) return null
        if (w.any { it.l in analyseWords }) return DeviceCommand.AnalyzeLastMessage
        // "Send a message to ..." is a new message; see newMessage.
        if (w.any { it.l in setOf("send", "bhejo", "bhej", "likho", "write") }) return null
        val read = w.any { it.l in readVerbs } || w.any { it.l in lastWords } || w.first().l in whoWords
        return if (read && w.size <= 9) DeviceCommand.ReadLastMessage else null
    }

    private val smsWords = setOf("sms", "text", "tekst", "esemes", "esaemaes", "esaemes", "esemaes")
    private val order = sendWords + setOf("kariye", "karie", "bhejiye", "bhejie", "bhejdo", "likhie", "likhiye", "dena", "drop")
    /** "WhatsApp kholo", "message aaya kya", "whatsapp par ...": about the app or what has arrived, not a message to somebody. */
    private val aboutApp = questions + readVerbs + lastWords.minus("new") + whoWords + setOf("open", "kholo", "khol", "kholie", "band", "close", "delete", "group", "par", "pe", "sab", "all", "ka", "ke", "notification", "wala", "vala")

    private fun newMessage(w: List<Tok>): DeviceCommand? {
        val idx = w.indexOfFirst { it.l in messageWords || it.l in smsWords }
        if (idx < 0 || idx > 7) return null
        // "text" is an order only as the first word ("text Rakesh ..."); elsewhere it is an ordinary word. A question is no order at all.
        if ((w[idx].l == "text" && idx != 0) || w.any { it.l in asksAbout }) return null
        val before = w.take(idx); val after = w.drop(idx + 1)
        if (w.any { it.l in remindWords } || before.any { it.l in planning || it.l in notNames || it.l in aboutApp || it.l in thatWords }) return null
        val sms = w[idx].l in smsWords
        val small = fillers + polite + setOf("ek", "one", "new", "naya")
        val who: List<Tok>; val rest: List<Tok>
        val ko = before.indexOfLast { it.l == "ko" }
        if (ko > 0) {
            // "papa ko message karo ki main late aaunga"
            who = before.take(ko)
            if (after.firstOrNull()?.l !in order + thatWords) return null
            val verbs = after.takeWhile { it.l in order }
            rest = after.drop(verbs.size)
            // "papa ko message karna hai / karo to batana": nothing but an order, or an order and what to say.
            if (rest.isNotEmpty() && (rest[0].l in planning || rest[0].l in aboutApp)) return null
        } else if (before.any { it.l in order } && before.any { it.l !in order && it.l !in small }) {
            // "send papa a message that I will be late"
            who = before.filter { it.l !in order && it.l !in small }; rest = after
        } else {
            // "send a message to papa that ...", "whatsapp papa I am on the way"
            if (before.any { it.l !in order && it.l !in small }) return null
            val named = after.dropWhile { it.l in small || it.l in messageWords }
            val cut = named.indexOfFirst { it.l in thatWords }
            val end = if (cut >= 0) cut else if (named.size <= 2) named.size else if (named[1].l in setOf("ji", "sir", "bhai", "uncle", "aunty")) 2 else 1
            who = named.take(end); rest = named.drop(end)
        }
        if (who.isEmpty() || who.size > 4 || who.any { it.l in order || it.l in notNames || it.l in aboutApp || it.l in planning || it.l in pronouns }) return null
        val n = name(who)
        // "... about the payment" names a subject, not the words to send: they are asked for.
        if (n.isNotBlank() && rest.firstOrNull()?.l in setOf("about", "regarding", "with")) return DeviceCommand.Message(n, "", sms)
        return if (n.isBlank()) null else DeviceCommand.Message(n, rest.dropWhile { it.l in thatWords }.text(), sms)
    }

    private val asksAbout = setOf("kya", "kaise", "kyon", "kyun", "kaun", "kab", "batao", "bata", "bataiye", "what", "how", "why", "which", "explain", "samjhao", "matlab", "chahiye", "chahie")

    private fun email(w: List<Tok>): DeviceCommand? {
        val idx = w.indexOfFirst { it.l in mailWords }
        if (idx < 0) return null
        if (w.any { it.l in remindWords } || w.any { it.l in asksAbout }) return null
        val before = w.take(idx).filter { it.l !in fillers && it.l !in polite && it.l !in setOf("send", "write", "ek", "one") }
        val after = w.drop(idx + 1)
        val who: List<Tok>; val about: List<Tok>
        if (before.isNotEmpty()) {
            // "verma ji ko mail karo ki quotation friday ko aayega"
            who = before
            about = after.dropWhile { it.l in sendWords || it.l in fillers }.dropWhile { it.l in thatWords }
        } else {
            val rest = after.dropWhile { it.l in fillers || it.l in sendWords }
            val cut = rest.indexOfFirst { it.l in thatWords }
            if (cut < 0) { who = rest; about = emptyList() } else { who = rest.take(cut); about = rest.drop(cut + 1) }
        }
        if (who.any { it.l in questions }) return null
        val n = name(who)
        return if (n.isBlank() || who.size > 5) null else DeviceCommand.Email(n, about.text())
    }
}

/** A person as the phone's contacts know them. */
data class ContactEntry(val name: String, val phones: List<String> = emptyList(), val emails: List<String> = emptyList())

data class NameMatch(val contact: ContactEntry, val score: Double)

/**
 * Finds the contact a spoken name refers to. Speech arrives in Devanagari or Latin and contacts
 * are saved in either, with honorifics and relations ("Papa", "Sharma Ji", "शर्मा जी"), so names
 * are compared by sound, not by spelling.
 */
object NameMatcher {
    private val relations = listOf(
        setOf("papa", "papaji", "dad", "daddy", "father", "pitaji", "pita", "pappa", "abbu", "baba", "bapu"),
        setOf("mummy", "mumma", "mom", "mama", "maa", "ma", "mother", "mataji", "mata", "amma", "ammi", "mammi", "mami"),
        setOf("bhai", "bhaiya", "brother", "bro", "bhaia"),
        setOf("didi", "sister", "sis", "behen", "bahan", "behan"),
        setOf("wife", "patni", "biwi", "bivi", "missus"),
        setOf("husband", "pati"),
        setOf("boss", "sir", "saheb", "sahab"),
        setOf("home", "ghar")
    )
    private val honorifics = setOf("ji", "jee", "sir", "madam", "mam", "shri", "sri", "mr", "mrs", "ms", "dr", "sahab", "saheb", "bhai", "bhaiya")

    /** A spelling-independent form: "Sharma", "शर्मा" and "sharmaa" all give the same key. */
    fun key(word: String): String {
        var s = Translit.toLatin(word).lowercase().replace(Regex("[^a-z0-9]"), "")
        for ((a, b) in listOf("ph" to "f", "w" to "v", "z" to "j", "q" to "k", "ck" to "k", "x" to "ks", "sh" to "s", "chh" to "c", "ch" to "c", "th" to "t", "dh" to "d", "bh" to "b", "gh" to "g", "kh" to "k", "jh" to "j",
            "ee" to "i", "ea" to "i", "oo" to "u", "ou" to "u", "aa" to "a", "ai" to "e", "ay" to "e", "ey" to "e", "au" to "o", "y" to "i"))
            s = s.replace(a, b)
        s = s.replace(Regex("(.)\\1+"), "$1")
        return s
    }
    private fun skeleton(k: String) = if (k.isEmpty()) k else k[0] + k.drop(1).replace(Regex("[aeiou]"), "")

    private fun tokens(name: String) = Translit.toLatin(name).lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }

    fun distance(a: String, b: String): Int = lev(a, b)

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }
    private fun sim(a: String, b: String): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else 1.0 - lev(a, b).toDouble() / maxOf(a.length, b.length)

    private fun wordScore(a: String, b: String): Double {
        val ka = key(a); val kb = key(b)
        if (ka == kb) return 1.0
        if (relations.any { a in it && b in it }) return 0.97
        // Vowels are unreliable across scripts ("Verma"/"वर्मा" = "varma"), so the consonant frame counts too,
        // and decides when it is long enough to be distinctive.
        val sa = skeleton(ka); val sb = skeleton(kb)
        val mixed = 0.55 * sim(ka, kb) + 0.45 * sim(sa, sb)
        return if (sa == sb && sa.length >= 3) maxOf(mixed, 0.93) else mixed
    }

    /** How well [spoken] names [contactName], 0..1. Every spoken word must be found; extra words in the contact cost a little. */
    fun score(spoken: String, contactName: String): Double {
        val all = tokens(spoken)
        val s = all.filter { it !in honorifics }.ifEmpty { all }
        val c = tokens(contactName)
        if (s.isEmpty() || c.isEmpty()) return 0.0
        val core = c.filter { it !in honorifics }.ifEmpty { c }
        var total = 0.0
        for (w in s) total += core.maxOf { wordScore(w, it) }
        val coverage = total / s.size
        val extra = (core.size - s.size).coerceAtLeast(0)
        return (coverage - 0.04 * extra).coerceIn(0.0, 1.0)
    }

    /**
     * Like [rank], but forgiving of a stray first word: speech recognition sometimes glues a
     * misheard sound in front of the name ("खेती पापा" for "पापा"). The full name is tried first.
     */
    fun rankLoose(spoken: String, contacts: List<ContactEntry>): List<NameMatch> {
        val full = rank(spoken, contacts)
        if (full.isNotEmpty()) return full
        val words = spoken.trim().split(Regex("\\s+"))
        for (drop in 1 until words.size.coerceAtMost(3)) {
            val shorter = rank(words.drop(drop).joinToString(" "), contacts)
            if (unique(shorter) != null) return shorter
        }
        return emptyList()
    }

    /** Best matches first, only those that could plausibly be meant. */
    fun rank(spoken: String, contacts: List<ContactEntry>, floor: Double = 0.72): List<NameMatch> =
        contacts.map { NameMatch(it, score(spoken, it.name)) }.filter { it.score >= floor }.sortedByDescending { it.score }

    /**
     * The one contact meant, if that is clear: a strong match with no close rival under a different name.
     * Otherwise null, and the caller asks.
     */
    fun unique(ranked: List<NameMatch>, strong: Double = 0.9, margin: Double = 0.06): NameMatch? {
        val best = ranked.firstOrNull() ?: return null
        if (best.score < strong) return null
        val rival = ranked.drop(1).firstOrNull { key(it.contact.name) != key(best.contact.name) }
        return if (rival == null || best.score - rival.score >= margin) best else null
    }
}
