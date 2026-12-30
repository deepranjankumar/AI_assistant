package com.deepranjan.ai.core.agent

import com.deepranjan.ai.core.nlp.DateTimeParser
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The small everyday requests a phone assistant is expected to do at once: the time, an alarm, the
 * torch, opening an app. Like calls, they are recognised by rules and never invented by a model.
 */
sealed interface QuickCommand {
    data object TellTime : QuickCommand
    data object TellDate : QuickCommand
    data object Battery : QuickCommand
    /** [time] is null when none was said; the assistant asks. */
    data class Alarm(val time: LocalTime?) : QuickCommand
    data class Timer(val seconds: Int?) : QuickCommand
    data class Torch(val on: Boolean) : QuickCommand
    data class Volume(val change: Change) : QuickCommand { enum class Change { UP, DOWN, MUTE, MAX } }
    data class Media(val key: Key) : QuickCommand { enum class Key { PLAY, PAUSE, NEXT, PREVIOUS } }
    data class OpenApp(val name: String) : QuickCommand
    data class Navigate(val place: String) : QuickCommand
    data class WebSearch(val query: String) : QuickCommand
    data class SmallTalk(val kind: Kind) : QuickCommand { enum class Kind { HELLO, THANKS, WHO, BYE } }
}

object QuickCommandParser {
    /** One word as heard, and its Latin spelling for matching. */
    private class Tok(val orig: String, val l: String)

    private fun toks(text: String) = text.split(Regex("\\s+")).mapNotNull { o ->
        val l = Translit.toLatin(o).lowercase().replace(Regex("[^a-z0-9]"), "")
        if (l.isEmpty()) null else Tok(o.trim(',', '.', '!', '?', '।', '"', ':', ';'), l)
    }
    private fun List<Tok>.text() = joinToString(" ") { it.orig }.trim()
    private fun List<Tok>.has(words: Set<String>) = any { it.l in words }

    private val on = setOf("on", "chalu", "chaalu", "jala", "jalao", "jalado", "jalaiye", "an", "aun", "start")
    private val off = setOf("off", "band", "of", "auf", "bujha", "bujhao", "bujhado", "stop")
    private val torch = setOf("torch", "tarch", "torcha", "flashlight", "flash", "tauch", "taurch", "toarch", "phlaishlait", "flaishlait", "flaish")
    private val alarm = setOf("alarm", "alaram", "alarama", "elarm", "alarma")
    private val timer = setOf("timer", "taimar", "taimer", "taimara")
    private val volume = setOf("volume", "volyum", "volyuma", "valyum", "valyuma", "awaz", "avaz", "aavaz", "avaj", "awaaz", "aawaz", "sound")
    private val open = setOf("open", "kholo", "khol", "kholie", "kholiye", "kholna", "opan", "launch")
    private val polite = setOf("please", "pliz", "plij", "zara", "jara", "can", "you", "could", "do", "dijiye", "dijie", "karo", "kar", "app", "aip", "ep", "aipa", "aiplikeshan", "application", "the", "my", "mera", "meri", "mere", "ko", "abhi", "now", "up", "deep", "a", "an")
    private val later = setOf("remind", "reminder", "yaad", "yad", "kyon", "why", "how", "kaise", "tha", "thi", "nahi", "nahin", "mat", "dont", "hai", "hain", "chahie", "chahiye", "should", "tomorrow", "kal", "task", "meeting", "miting")
    private val songs = setOf("song", "music", "gana", "gaana", "gane", "gaane", "myujik", "myuzik", "songs", "song", "sang")

    fun parse(raw: String, now: LocalDateTime): QuickCommand? {
        val text = WakePhrase.strip(raw).second
        val w = toks(text)
        if (w.isEmpty() || w.size > 14) return null
        val s = " " + w.joinToString(" ") { it.l } + " "
        return smallTalk(w, s) ?: info(w, s) ?: clock(w, text, now) ?: controls(w, s) ?: goTo(w, text)
    }

    // ------------------------------------------------------------------ small talk, time, date, battery

    private fun smallTalk(w: List<Tok>, s: String): QuickCommand? {
        fun only(vararg x: String) = x.any { s == " $it " || s == " $it deep " || s == " $it ji " }
        return when {
            only("hello", "hi", "hey", "helo", "namaste", "namste", "namskar", "namaskar", "good morning", "good evening", "gud morning", "suprabhat", "pranam") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.HELLO)
            only("thank you", "thanks", "thank you so much", "thank you very much", "dhanyavad", "dhanyvad", "shukriya", "thaink yu", "thainkyu", "thenk yu", "bahut dhanyavad", "bahut shukriya") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.THANKS)
            w.size <= 5 && Regex(" (who are you|tum kaun ho|ap kaun hain|aap kaun hain|aap kaun ho|ap kaun ho|tumhara nam kya hai|apka nam kya hai|aapka naam kya hai|what is your name|whats your name) ").containsMatchIn(s) -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.WHO)
            only("bye", "goodbye", "good night", "bas", "bas itna hi", "kuch nahi", "kuchh nahin", "kuchh nahi", "nothing", "never mind", "rahne do", "rehne do", "bay", "gud nait", "alvida", "stop", "ruko", "chup", "cancel", "kainsal") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.BYE)
            else -> null
        }
    }

    private fun info(w: List<Tok>, s: String): QuickCommand? {
        if (w.size > 8) return null
        if (Regex(" (what time is it( now)?|whats the time|what is the time|time kya (hai|hua|ho raha)|taim kya (hai|hua|ho)|samay kya (hai|hua|ho)|kya (time|taim|samay) (hai|hua|ho)|kitne baje( hain| hai| hue| gaye)*|kitna baja( hai)?|kitna (time|taim|samay) hua|time batao|taim batao|samay batao|tell me the time) ").containsMatchIn(s)
            && !w.has(setOf("meeting", "miting", "milna", "jana", "ko", "ka", "ki", "se", "alarm", "alaram", "remind", "yaad", "train", "flight"))) return QuickCommand.TellTime
        if (Regex(" (what(s| is) the date( today)?|what(s| is) todays date|what day is( it)?( today)?|(aj )?(kya|kaun si|kaunsi) (tarikh|date|det) hai( aj)?|(tarikh|date|det) kya hai|kaun ?sa din hai|kya din hai|(aj ki )?(tarikh|date|det) batao) ").containsMatchIn(s)
            && !w.has(setOf("meeting", "miting", "kal", "ko", "se"))) return QuickCommand.TellDate
        if (w.has(setOf("battery", "baitri", "batri", "baitari", "batteri", "baitry", "charge")) && w.has(setOf("kitni", "kitna", "how", "level", "kya", "what", "batao", "percent", "bachi", "check")) && !w.has(setOf("kharid", "buy", "price", "why", "kyon"))) return QuickCommand.Battery
        return null
    }

    // ------------------------------------------------------------------ alarm and timer

    private val orders = setOf("set", "set", "laga", "lagao", "lagado", "lagaiye", "lagana", "start", "shuru", "chalu", "karo", "kar", "do", "wake", "utha", "uthao", "uthana", "jaga", "jagana", "rakho", "rakh", "make", "for", "ka", "set", "sait", "seta")

    private fun clock(w: List<Tok>, text: String, now: LocalDateTime): QuickCommand? {
        if (w.has(setOf("cancel", "delete", "band", "off", "hata", "hatao", "remove", "stop", "mat", "nahi", "nahin", "why", "kyon", "kab", "when", "remind", "yad", "yaad"))) return null
        if (w.has(timer) && w.has(orders)) {
            val length = DateTimeParser.durationSeconds(text)
            // Without a length it must be about nothing but a timer: "timer company ka payment karna hai" is work.
            if (length != null || w.all { it.l in timer || it.l in orders || it.l in polite || it.l == "ek" }) return QuickCommand.Timer(length)
        }
        val wake = " ${w.joinToString(" ") { it.l }} ".let { s -> s.contains(" wake me ") || Regex(" mujhe .*(utha|jaga)(na|o| do| dena| dijiye)? ").containsMatchIn(s) }
        if ((w.has(alarm) && w.has(orders)) || wake) {
            // An alarm rings within the next 24 hours; one for Friday is a reminder, which the planner handles.
            val at = DateTimeParser.parse(text, now)
            val next = at.time?.let { t -> if (t.isAfter(now.toLocalTime())) now.toLocalDate() else now.toLocalDate().plusDays(1) }
            if (at.date != null && next != null && at.date != next) return null
            if (wake && at.time == null) return null
            return QuickCommand.Alarm(at.time)
        }
        return null
    }

    // ------------------------------------------------------------------ torch, volume, music

    private fun controls(w: List<Tok>, s: String): QuickCommand? {
        if (w.size > 7 || w.has(later)) return null
        if (w.has(torch)) return when { w.has(off) -> QuickCommand.Torch(false); w.has(on) || w.has(setOf("karo", "do")) || w.size == 1 -> QuickCommand.Torch(true); else -> null }
        if (w.has(volume)) return when {
            w.has(setOf("full", "max", "maximum", "phul")) || s.contains(" puri ") -> QuickCommand.Volume(QuickCommand.Volume.Change.MAX)
            w.has(setOf("mute", "band", "myut", "off")) -> QuickCommand.Volume(QuickCommand.Volume.Change.MUTE)
            w.has(setOf("up", "badhao", "badha", "barhao", "barha", "tez", "tej", "increase", "zyada", "jyada", "louder", "unchi", "ap")) -> QuickCommand.Volume(QuickCommand.Volume.Change.UP)
            w.has(setOf("down", "kam", "ghatao", "ghata", "decrease", "dhimi", "dheemi", "dhire", "lower", "daun")) -> QuickCommand.Volume(QuickCommand.Volume.Change.DOWN)
            else -> null
        }
        if (w.has(songs) && w.size <= 5) return when {
            w.has(setOf("next", "agla", "agli", "nekst", "change", "badlo")) -> QuickCommand.Media(QuickCommand.Media.Key.NEXT)
            w.has(setOf("previous", "pichhla", "pichla", "last", "back")) -> QuickCommand.Media(QuickCommand.Media.Key.PREVIOUS)
            w.has(setOf("pause", "stop", "band", "roko", "rok", "poz")) -> QuickCommand.Media(QuickCommand.Media.Key.PAUSE)
            // Only "play music", not "play <a particular song>": the app cannot know what a music app has.
            w.has(setOf("play", "bajao", "baja", "chalao", "chala", "ple", "sunao", "chalu")) -> QuickCommand.Media(QuickCommand.Media.Key.PLAY)
            else -> null
        }
        return null
    }

    // ------------------------------------------------------------------ apps, directions, web search

    private fun goTo(w: List<Tok>, text: String): QuickCommand? {
        if (w.has(setOf("remind", "reminder", "yaad", "yad"))) return null
        // Directions: "navigate to ...", "... ka rasta dikhao"
        val nav = w.indexOfFirst { it.l in setOf("navigate", "directions", "direction", "neviget", "naiviget") }
        if (nav in 0..2) {
            val place = w.drop(nav + 1).dropWhile { it.l in setOf("to", "me", "for", "the") }.text()
            if (place.isNotBlank()) return QuickCommand.Navigate(place)
        }
        val way = w.indexOfFirst { it.l in setOf("rasta", "raasta", "rast") }
        if (way >= 2 && w[way - 1].l in setOf("ka", "tak") && w.drop(way + 1).has(setOf("dikhao", "batao", "dikha", "bata", "dikhaiye", "bataiye")))
            return QuickCommand.Navigate(w.take(way - 1).dropWhile { it.l in polite }.dropLastWhile { it.l == "tak" }.text())
        // Web search: "google ...", "search for ...", "... google karo", "internet par ... dhundho"
        val find = setOf("google", "gugal", "gugl", "search", "sarch", "sarcha")
        val i = w.indexOfFirst { it.l in find }
        // "google ads ka budget badhana hai" says what has to be done; it is not a search.
        val work = w.size >= 2 && w.last().l in setOf("hai", "hain") && w[w.size - 2].l.let { it.length > 3 && it.endsWith("na") }
        if (i >= 0 && !w.has(open) && !work) {
            val end = w.drop(i + 1)
            val query = if (end.all { it.l in setOf("karo", "kar", "do", "par", "pe", "search", "sarch", "kijiye", "karna") }) w.take(i) else if (i <= 1) end else emptyList()
            val q = query.filter { it.l !in find }.dropWhile { it.l in setOf("for", "on", "par", "pe", "karo", "ki", "web", "the", "internet", "please", "do", "kar") }.dropLastWhile { it.l in setOf("karo", "ko", "par", "pe", "on", "do", "kar", "search") }.text()
            if (q.isNotBlank()) return QuickCommand.WebSearch(q)
        }
        // Apps: "open WhatsApp", "व्हाट्सऐप खोलो"
        val o = w.indexOfFirst { it.l in open }
        if (o >= 0 && w.size <= 6 && !w.has(later)) {
            val name = (if (w.take(o).all { it.l in polite }) w.drop(o + 1) else if (w.drop(o + 1).all { it.l in polite }) w.take(o) else return null).filter { it.l !in polite }
            if (name.isNotEmpty() && name.size <= 3) return QuickCommand.OpenApp(name.text())
        }
        return null
    }
}

/** Finds the installed app a spoken name means. Speech recognition writes brand names by ear, so the common ones are listed. */
object AppNames {
    private val spoken = mapOf(
        "whatsapp" to listOf("vhatsap", "vatsap", "vatsep", "vhatsep", "vhatsaip", "watsapp", "vatsaip"), "youtube" to listOf("yutyub", "yutub", "yutiub", "yootyoob"), "camera" to listOf("kaimara", "kemara", "kamera", "kaimra"),
        "chrome" to listOf("krom", "chrom"), "maps" to listOf("maips", "maip", "map", "google maps", "naksha"), "gmail" to listOf("jimel", "jimeil"),
        "settings" to listOf("setings", "setting", "seting", "saitings", "saiting", "setinga"), "calendar" to listOf("kailendar", "kelendar", "kaileandar"), "calculator" to listOf("kailkuletar", "kelkuletar", "kailkulatar"),
        "photos" to listOf("fotos", "photo", "foto", "gallery", "gailari", "gelari", "gailri", "gelri", "gailaree", "gailree"), "clock" to listOf("klok", "ghadi", "ghari"), "facebook" to listOf("phesabuk", "fesbuk", "phesbuk"), "instagram" to listOf("instagram", "instagraim", "insta"),
        "phone" to listOf("fon", "dialer", "phon"), "messages" to listOf("maisej", "message", "mesej"), "contacts" to listOf("kontaikt", "kantekt", "contact"), "paytm" to listOf("petiem", "peteem"), "play store" to listOf("ple stor", "playstore", "plestor"), "files" to listOf("fails", "fail", "file")
    )

    fun find(name: String, labels: List<String>): String? {
        val latin = Translit.toLatin(name).lowercase().trim()
        val key = NameMatcher.key(latin.replace(" ", ""))
        val wanted = listOf(latin) + spoken.filter { (real, heard) -> (heard + real).any { NameMatcher.key(it.replace(" ", "")) == key } }.keys
        for (n in wanted) labels.firstOrNull { it.equals(n, ignoreCase = true) }?.let { return it }
        for (n in wanted) {
            val ranked = NameMatcher.rank(n, labels.map { ContactEntry(it) }, floor = 0.8)
            NameMatcher.unique(ranked, strong = 0.85, margin = 0.03)?.let { return it.contact.name }
        }
        return null
    }
}
