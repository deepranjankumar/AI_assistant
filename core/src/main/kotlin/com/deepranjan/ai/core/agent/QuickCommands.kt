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
    /** An alarm switched off: the one at [time], or all when null. */
    data class AlarmOff(val time: LocalTime?, val dayPartSaid: Boolean = true) : QuickCommand
    data class Timer(val seconds: Int?) : QuickCommand
    data class Torch(val on: Boolean) : QuickCommand
    data class Volume(val change: Change) : QuickCommand { enum class Change { UP, DOWN, MUTE, MAX } }
    data class Media(val key: Key) : QuickCommand { enum class Key { PLAY, PAUSE, NEXT, PREVIOUS } }
    data class OpenApp(val name: String) : QuickCommand
    data class Navigate(val place: String) : QuickCommand
    data class WebSearch(val query: String) : QuickCommand
    data class SmallTalk(val kind: Kind) : QuickCommand { enum class Kind { HELLO, THANKS, WHO, BYE } }
    /** "Play Kesariya", "अरिजीत के गाने बजाओ", "YouTube पर भजन चलाओ": a music app plays it. [app] is empty for the phone's usual one. */
    data class Play(val query: String, val app: String = "") : QuickCommand
    /** "Book a Rapido", "कैब बुलाओ": the ride app is opened; the ride is confirmed there. [service] is empty for whichever is installed. */
    data class Ride(val service: String, val to: String = "", val from: String = "") : QuickCommand
    /** "आज की खबरें": the phone's news app or the browser shows them. */
    data object News : QuickCommand
    /** "Wi-Fi चालू करो": Android lets only the user switch these, so the right switch is put on screen. */
    data class Panel(val which: Which) : QuickCommand { enum class Which { WIFI, BLUETOOTH, HOTSPOT, INTERNET, LOCATION } }
    /** "फोटो खींचो", "वीडियो रिकॉर्ड करो": the camera is opened ready. */
    data class Photo(val video: Boolean) : QuickCommand
}

object QuickCommandParser {
    /**
     * Whether [cmd] may be carried out on the rules' reading alone when a model is there to read the sentence instead:
     * only what does no harm or is undone at once (the time, the battery, the light, the sound, what is playing). The
     * rules read "5 बजे का अलार्म बंद कर दो" as an alarm to set; anything with consequences is left to the model, which
     * understands "off", "not", "tomorrow's" and the like.
     */
    fun light(cmd: QuickCommand): Boolean = cmd is QuickCommand.TellTime || cmd is QuickCommand.TellDate || cmd is QuickCommand.Battery ||
        cmd is QuickCommand.Torch || cmd is QuickCommand.Volume || cmd is QuickCommand.Media || cmd is QuickCommand.SmallTalk ||
        // Looking something up does no harm either ("आज सोने का भाव क्या है" went to the day's plan when it was left out).
        cmd is QuickCommand.WebSearch || cmd is QuickCommand.News

    /** One word as heard, and its Latin spelling for matching. */
    private class Tok(val orig: String, val l: String)

    private fun toks(text: String) = text.split(Regex("\\s+")).mapNotNull { o ->
        val l = Translit.toLatin(o).lowercase().replace(Regex("[^a-z0-9]"), "")
        if (l.isEmpty()) null else Tok(o.trim(',', '.', '!', '?', '।', '"', ':', ';'), l)
    }
    private fun List<Tok>.text() = joinToString(" ") { it.orig }.trim()

    /**
     * The Hindi speech model writes English loanwords by ear, and not always the same way. These are
     * spellings it was seen to produce for the test recordings: "अलार्म" as "अलार में", "लार में" or "आलाम",
     * "टॉर्च" as "टॉर", "तौर" or "टॉच".
     */
    private fun asHeard(w: List<Tok>): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < w.size) {
            val next = w.getOrNull(i + 1)?.l
            if (w[i].l in setOf("alar", "lar", "kalar", "aalar", "elar", "alaar", "klam", "kalam", "klar") && next in setOf("men", "me", "mein", "main", "m")) { out += Tok("अलार्म", "alarm"); i += 2 }
            // A name written as two words: "रैपि दो" for Rapido.
            else if (next != null && (w[i].l + next) in joined) { out += Tok(w[i].orig + w[i + 1].orig, w[i].l + next); i += 2 }
            // Two words written as one: "तोचबंद" for "टॉर्च बंद".
            else if (w[i].l.length > 6 && w[i].l.endsWith("band") && w[i].l.removeSuffix("band").trimEnd('a') in torchByEar + torch) { out += Tok("टॉर्च", "torch"); out += Tok("बंद", "band"); i++ }
            else { out += w[i]; i++ }
        }
        return out
    }
    private val joined: Set<String> by lazy { rideApps.keys + services.keys + musicApps.keys }
    /** Said for a torch only next to a word that lights or puts out; alone they are ordinary words ("तौर", "तोड़"). */
    private val torchByEar = setOf("tor", "taur", "toch", "tauch", "torc", "tar", "torth", "tot", "toth", "tort", "taut", "tauth", "torch", "tarch", "tos", "taus", "toz", "top", "taup", "tosh")
    private val light = setOf("jala", "jalao", "jalado", "jalaiye", "jalana")
    private val putOut = setOf("bujha", "bujhao", "bujhado", "bujhaiye", "bujhana")

    private fun List<Tok>.has(words: Set<String>) = any { it.l in words }

    private val on = setOf("on", "chalu", "chaalu", "jala", "jalao", "jalado", "jalaiye", "an", "aun", "start")
    private val off = setOf("off", "band", "of", "auf", "bujha", "bujhao", "bujhado", "stop")
    private val torch = setOf("torch", "tarch", "torcha", "flashlight", "flash", "tauch", "taurch", "toarch", "phlaishlait", "flaishlait", "flaish")
    private val alarm = setOf("alarm", "alaram", "alarama", "elarm", "alarma", "alam", "aalam", "alaam", "larm", "laram")
    private val timer = setOf("timer", "taimar", "taimer", "taimara")
    private val volume = setOf("volume", "volyum", "volyuma", "valyum", "valyuma", "awaz", "avaz", "aavaz", "avaj", "awaaz", "aawaz", "sound")
    private val volumeByEar = Regex("a+h?a?[vw]a+[rzjs]h?")
    private val open = setOf("open", "kholo", "khol", "kholie", "kholiye", "kholna", "opan", "launch", "khola", "kholu")
    private val polite = setOf("please", "pliz", "plij", "zara", "jara", "can", "you", "could", "do", "dijiye", "dijie", "karo", "kar", "app", "aip", "ep", "aipa", "aiplikeshan", "application", "the", "my", "mera", "meri", "mere", "ko", "abhi", "now", "up", "deep", "a", "an")
    private val later = setOf("remind", "reminder", "yaad", "yad", "kyon", "why", "how", "kaise", "tha", "thi", "nahi", "nahin", "mat", "dont", "hai", "hain", "chahie", "chahiye", "should", "tomorrow", "kal", "task", "meeting", "miting")
    private val songs = setOf("song", "music", "gana", "gaana", "gane", "gaane", "myujik", "myuzik", "songs", "song", "sang")

    fun parse(raw: String, now: LocalDateTime): QuickCommand? {
        val text = WakePhrase.strip(raw).second
        val w = asHeard(toks(text))
        if (w.isEmpty() || w.size > 14) return null
        val s = " " + w.joinToString(" ") { it.l } + " "
        return smallTalk(w, s) ?: info(w, s) ?: clock(w, text, now) ?: controls(w, s) ?: handOff(w, text) ?: goTo(w, text)
    }

    // ------------------------------------------------------------------ small talk, time, date, battery

    private fun smallTalk(w: List<Tok>, s: String): QuickCommand? {
        fun only(vararg x: String) = x.any { s == " $it " || s == " $it deep " || s == " $it ji " }
        return when {
            only("hello", "hi", "hey", "helo", "namaste", "namste", "namskar", "namaskar", "good morning", "good evening", "gud morning", "suprabhat", "pranam") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.HELLO)
            only("thank you", "thanks", "thank you so much", "thank you very much", "dhanyavad", "dhanyvad", "dhaniyavad", "dhanyawad", "dhaniyawad", "shukriya", "thaink yu", "thainkyu", "thenk yu", "bahut dhanyavad", "bahut shukriya") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.THANKS)
            w.size <= 5 && Regex(" (who are you|tum kaun ho|ap kaun hain|aap kaun hain|aap kaun ho|ap kaun ho|tumhara nam kya hai|apka nam kya hai|aapka naam kya hai|what is your name|whats your name) ").containsMatchIn(s) -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.WHO)
            only("bye", "goodbye", "good night", "bas", "bas itna hi", "kuch nahi", "kuchh nahin", "kuchh nahi", "nothing", "never mind", "rahne do", "rehne do", "bay", "gud nait", "alvida", "stop", "ruko", "chup", "cancel", "kainsal") -> QuickCommand.SmallTalk(QuickCommand.SmallTalk.Kind.BYE)
            else -> null
        }
    }

    private fun info(w: List<Tok>, s: String): QuickCommand? {
        if (w.size > 8) return null
        if (Regex(" (what time is it( now)?|whats the time|what is the time|time kya (hai|hua|ho raha)|taim kya (hai|hua|ho)|samay kya (hai|hua|ho)|kya (time|taim|samay) (hai|hua|ho)|kitne baje( hain| hai| hue| gaye)*|abhi kitne bache( hain| hai)?|kitna baja( hai)?|kitna (time|taim|samay) hua|time batao|taim batao|samay batao|tell me the time) ").containsMatchIn(s)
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
        // "आलम का फ़ोन आया था" has nothing to set; an alarm needs a verb that sets one, or a time and nothing else.
        val sets = w.has(setOf("set", "sait", "seta", "laga", "lagao", "lagado", "lagaiye", "lagana", "rakho", "rakh", "make", "chahiye", "chahie"))
        val about = w.has(alarm) && (sets || (w.size <= 7 && DateTimeParser.parse(text, now).time != null && w.none { it.l in later - setOf("kal", "tomorrow") }))
        if (about || wake) {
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
        if (w.has(torch)) return when { w.has(off) || w.has(putOut) -> QuickCommand.Torch(false); w.has(on) || w.has(setOf("karo", "do")) || w.size == 1 -> QuickCommand.Torch(true); else -> null }
        // "टॉर जला दो", and "जला दो" when the speech model lost the word: on a phone only the torch is lit or put out.
        val rest = w.filter { it.l !in torchByEar && it.l !in polite && it.l !in setOf("to", "toh", "tau", "ise", "isko", "light", "lait", "batti") }
        if (w.size <= 4 && rest.isNotEmpty() && rest.all { it.l in light || it.l in putOut || it.l in setOf("do", "dijiye", "dijie", "de", "on", "off", "band", "chalu") } && (w.has(torchByEar) || w.has(light) || w.has(putOut))) {
            if (w.has(putOut) || (w.has(torchByEar) && w.has(setOf("off", "band")))) return QuickCommand.Torch(false)
            if (w.has(light) || (w.has(torchByEar) && w.has(setOf("on", "chalu")))) return QuickCommand.Torch(true)
        }
        // "आहवार बढ़ाओ": the word for the volume written by ear, in two or three words with one that raises or lowers.
        if (w.has(volume) || (w.size <= 3 && w.any { volumeByEar.matches(it.l) })) return when {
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
            w.has(setOf("play", "bajao", "baja", "chalao", "chala", "ple", "sunao", "chalu")) -> play(w) ?: QuickCommand.Media(QuickCommand.Media.Key.PLAY)
            else -> null
        }
        return null
    }

    // ------------------------------------------------------------------ what another app does: music, a ride, the news, live facts

    private val musicApps = mapOf("youtube" to "YouTube", "yutyub" to "YouTube", "yutub" to "YouTube", "yutiub" to "YouTube", "spotify" to "Spotify", "spotifai" to "Spotify", "spotiphai" to "Spotify",
        "saavn" to "JioSaavn", "jiosaavn" to "JioSaavn", "savan" to "JioSaavn", "gaana" to "Gaana", "wynk" to "Wynk Music", "vink" to "Wynk Music")
    /** Kinds of music: part of what is asked for ("भजन चलाओ"), unlike "गाना" or "music". */
    private val musicKinds = setOf("bhajan", "gazal", "ghazal", "gajal", "qawwali", "kavvali", "playlist", "album", "radio", "rediyo", "podcast", "arti", "aarti", "kirtan", "geet", "git", "lori")
    private val playWords = setOf("play", "ple", "bajao", "baja", "bajado", "chalao", "chala", "chalado", "sunao", "suna", "sunado", "lagao", "laga", "lagado")
    private val rideApps = mapOf("rapido" to "Rapido", "raipido" to "Rapido", "repido" to "Rapido", "rapedo" to "Rapido", "raipdo" to "Rapido", "ola" to "Ola", "uber" to "Uber", "ubar" to "Uber", "oobar" to "Uber",
        "indrive" to "inDrive", "yatri" to "Namma Yatri")
    private val hired = setOf("cab", "kaib", "keb", "taxi", "taiksi", "teksi", "auto", "oto", "rickshaw", "riksha", "ride", "raid")
    private val newsWords = setOf("news", "nyuz", "nyuj", "nyus", "khabren", "khabaren", "khabre", "khabare", "samachar", "headlines", "headline", "hedlains", "hedlain")
    private val services = mapOf("zomato" to "Zomato", "jomato" to "Zomato", "zomaito" to "Zomato", "jomaito" to "Zomato", "swiggy" to "Swiggy", "svigi" to "Swiggy", "swigi" to "Swiggy", "sviggi" to "Swiggy",
        "amazon" to "Amazon", "amezan" to "Amazon", "amejan" to "Amazon", "amaizan" to "Amazon", "flipkart" to "Flipkart", "phlipkart" to "Flipkart", "blinkit" to "Blinkit", "zepto" to "Zepto", "jepto" to "Zepto",
        "paytm" to "Paytm", "petiem" to "Paytm", "phonepe" to "PhonePe", "fonpe" to "PhonePe", "phonpe" to "PhonePe", "gpay" to "GPay", "irctc" to "IRCTC", "myntra" to "Myntra", "meesho" to "Meesho")
    private val market = setOf("gold", "sona", "sone", "silver", "chandi", "petrol", "diesel", "dijal", "dizal", "dollar", "dolar", "share", "sheyar", "stock", "stak", "sensex", "senseks", "nifty", "nifti",
        "bitcoin", "bitkoin", "lpg", "cylinder", "silendar")
    private val priceWords = setOf("bhav", "bhaav", "rate", "ret", "price", "prais", "kimat", "keemat", "dam", "daam")
    private val weatherWords = setOf("weather", "vedar", "wedar", "mausam", "barish", "baarish", "temperature", "tapman", "taapman")
    private val games = setOf("cricket", "kriket", "match", "maich", "ipl", "football", "futbal")
    private val asking = setOf("kya", "kitna", "kitne", "kitni", "batao", "bata", "what", "how", "aj", "aaj", "today", "abhi", "now", "dikhao", "live", "laiv", "kaisa", "kaisi", "hoga", "hogi")
    /** "कितना है", "अपना है": they end like "करना है" and are no work to be done. */
    private val notAVerb = setOf("kitna", "kitni", "kitne", "itna", "itni", "utna", "jitna", "apna", "apni", "apne", "kaunsa", "kaunsi", "purana", "mahina", "zamana")
    /** A plan, a "not", or the past: these are not orders to do something now. */
    private val notNow = setOf("remind", "reminder", "yaad", "yad", "kal", "tomorrow", "parson", "meeting", "miting", "task", "cancel", "kainsal", "mat", "nahi", "nahin", "tha", "thi", "kyon", "why")
    private val doNow = setOf("mangao", "manga", "mangvao", "mangwao", "kholo", "khol", "kholie", "kholiye", "khola", "karo", "kar", "kijiye", "kijie", "dikhao", "dikha", "dekho", "chalao", "chala", "bulao", "bula",
        "lagao", "laga", "bajao", "baja", "sunao", "suna", "batao", "bata", "chahiye", "chahie")
    private val englishOrders = setOf("open", "order", "book", "check", "recharge", "pay", "launch", "play", "get", "call", "show", "start", "take")

    /** The verb an order ends with ("... मंगा दो" -> "manga"), or begins with in English. */
    private fun isOrder(w: List<Tok>): Boolean =
        w.dropLastWhile { it.l in setOf("do", "dijiye", "dijie", "de", "na", "please", "pliz", "abhi", "jaldi") }.lastOrNull()?.l in doNow || w.first().l in englishOrders

    private fun handOff(w: List<Tok>, text: String): QuickCommand? {
        if (w.size > 9 || w.has(notNow)) return null
        // "... करना है": something to do later, not now.
        if (w.size >= 2 && w.last().l in setOf("hai", "hain") && w[w.size - 2].l.let { it.length > 3 && it !in notAVerb && (it.endsWith("na") || it.endsWith("ni") || it.endsWith("ne")) }) return null

        // The speech model may run the next word into it ("न्यूज़ेनाव" for "न्यूज़ सुनाओ").
        val news = w.has(newsWords) || w.any { it.l.length <= 10 && (it.l.startsWith("nyuz") || it.l.startsWith("nyuj")) }
        if (w.size <= 7 && (news || (w.has(setOf("khabar")) && w.has(setOf("aj", "aaj", "taza", "taja", "top", "sunao", "dikhao", "batao", "kya"))))) return QuickCommand.News
        // What changes by the hour is looked up in the browser, in the user's own words.
        if (w.has(weatherWords) && (w.has(asking) || w.size <= 3)) return QuickCommand.WebSearch(w.text())
        if (w.has(market) && (w.has(priceWords) || w.has(setOf("kitna", "kitne", "kitni", "kya"))) && !w.has(setOf("mera", "mere", "meri", "hamara", "hamare"))) return QuickCommand.WebSearch(w.text())
        if (w.has(setOf("score", "skor")) && (w.has(games) || w.has(asking))) return QuickCommand.WebSearch(w.text())
        // "आज बाज़ार कैसा है", "market me kya chal raha hai": how the market is doing today.
        if (w.has(setOf("market", "markit", "bazar", "bajar", "baazar", "bazaar")) && w.has(setOf("kaisa", "kaisi", "kya", "hal", "haal", "update", "kitna")) && !w.has(setOf("mera", "mere", "meri", "hamara", "hamare", "jana", "jao")))
            return QuickCommand.WebSearch(w.text())

        val service = w.firstNotNullOfOrNull { rideApps[it.l] }
        // Only the plain request: where a ride goes and starts ("… से … तक") is understood by the model, which has those details.
        if (service != null && w.size <= 6 && (isOrder(w) || w.has(setOf("book", "buk")) || w.size <= 2)) return QuickCommand.Ride(service)
        if (service == null && w.has(hired) && w.has(setOf("book", "buk", "bulao", "bula", "mangao", "manga", "mangvao", "chahiye", "chahie")) && isOrder(w)) return QuickCommand.Ride("")
        if (service == null && w.has(setOf("bike", "baik")) && w.has(hired + setOf("book", "buk", "bulao", "bula")) && isOrder(w)) return QuickCommand.Ride("")

        // Another app's own business: "Zomato से खाना मंगाओ", "Amazon पर order check करो".
        w.firstNotNullOfOrNull { services[it.l] }?.let { app -> if (w.size <= 7 && isOrder(w)) return QuickCommand.OpenApp(app) }

        play(w)?.let { return it }

        if (w.size <= 5) {
            val panel = when {
                w.has(setOf("wifi", "vaiphai", "vaifai", "vaiphay", "waifai")) -> QuickCommand.Panel.Which.WIFI
                w.has(setOf("bluetooth", "blututh", "blututh", "blutooth")) -> QuickCommand.Panel.Which.BLUETOOTH
                w.has(setOf("hotspot", "hautspaut", "hotspat", "hautspot", "hatspat", "hotspaut")) -> QuickCommand.Panel.Which.HOTSPOT
                w.has(setOf("location", "lokeshan", "gps", "jipies")) -> QuickCommand.Panel.Which.LOCATION
                w.has(setOf("data", "deta", "internet", "intarnet", "net")) && w.has(setOf("mobile", "mobail", "internet", "intarnet", "net")) -> QuickCommand.Panel.Which.INTERNET
                else -> null
            }
            if (panel != null && (w.has(on) || w.has(off) || w.has(open) || w.has(setOf("setting", "settings", "seting", "setings", "karo", "kar")))) return QuickCommand.Panel(panel)
            if (w.has(setOf("photo", "foto", "photo", "selfie", "selphi", "selfi", "tasvir", "tasveer", "picture", "pikchar")) && w.has(setOf("khicho", "khincho", "khinch", "khich", "lo", "le", "take", "click", "klik", "nikalo", "nikal")))
                return QuickCommand.Photo(false)
            if (w.has(setOf("video", "vidiyo", "vidio")) && w.has(setOf("record", "rikard", "rikord", "rekard", "banao", "bana", "shuru", "start"))) return QuickCommand.Photo(true)
        }
        return null
    }

    /** "play Kesariya", "अरिजीत के गाने बजाओ", "यूट्यूब पर भजन चलाओ". Null when it is not about music. */
    private fun play(w: List<Tok>): QuickCommand? {
        if (w.has(setOf("store", "stor")) || w.has(notNow)) return null             // "Play Store"
        val english = w.first().l in setOf("play", "ple")
        val hindi = w.dropLastWhile { it.l in setOf("do", "dijiye", "dijie", "de", "na", "please", "pliz", "karo", "kar") }.lastOrNull()?.l in playWords
        if (!english && !hindi) return null
        val app = w.firstNotNullOfOrNull { musicApps[it.l] }.orEmpty()
        val small = polite + setOf("par", "pe", "me", "mein", "on", "in", "ka", "ke", "ki", "koi", "ek", "some", "any", "sa", "se", "vala", "wala", "vale", "wale", "for", "by", "of", "do", "dijiye", "de", "karo", "kar", "achha", "accha", "badhiya")
        val about = w.filter { it.l !in playWords && it.l !in small && musicApps[it.l] == null }
        // "AC चलाओ", "गाड़ी चलाओ": in Hindi it is music only with a music word or a music app.
        if (!english && app.isEmpty() && about.none { it.l in songs || it.l in musicKinds }) return null
        val named = about.filter { it.l !in songs }
        if (named.isEmpty() && app.isEmpty()) return QuickCommand.Media(QuickCommand.Media.Key.PLAY)
        return if (named.size > 6) null else QuickCommand.Play(named.text(), app)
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
        // "nearest ATM", "नज़दीकी पेट्रोल पंप कहाँ है", "पास में कोई होटल दिखाओ".
        val nearWords = setOf("nearest", "nearby", "najdiki", "nazdiki", "najdik", "nazdik", "najadiki", "nazadiki")
        val nearMe = w.zipWithNext().any { (a, b) -> (a.l == "near" && b.l == "me") || (a.l in setOf("pas", "paas") && b.l in setOf("me", "mein", "men")) }
        if (w.size <= 7 && (w.has(nearWords) || (nearMe && (w.first().l != "mere") && (w.has(setOf("koi", "kahan", "kaha", "dikhao", "batao", "dhundho", "find", "where")) || w.any { it.l == "near" })))) {
            val place = w.filter { it.l !in nearWords && it.l !in polite && it.l !in setOf("near", "me", "mein", "men", "pas", "paas", "koi", "kahan", "kaha", "hai", "hain", "where", "is", "dikhao", "batao", "dhundho", "find", "sabse", "ka", "ki", "ke", "rasta") }.text()
            if (place.isNotBlank()) return QuickCommand.Navigate("$place near me")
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
        "phone" to listOf("fon", "dialer", "phon"), "messages" to listOf("maisej", "message", "mesej"), "contacts" to listOf("kontaikt", "kantekt", "contact"), "paytm" to listOf("petiem", "peteem"), "rapido" to listOf("raipido", "repido", "rapedo"), "uber" to listOf("ubar", "oobar"), "zomato" to listOf("jomaito", "zomaito", "jomato"), "swiggy" to listOf("svigi", "swigi"),
        "amazon" to listOf("amezan", "amejan", "amaizan"), "flipkart" to listOf("phlipkart"), "phonepe" to listOf("fonpe", "phonpe"), "gpay" to listOf("google pay", "jipe", "gugal pe"), "play store" to listOf("ple stor", "playstore", "plestor"), "files" to listOf("fails", "fail", "file")
    )

    /**
     * The installed app [name] means. When the whole of it fits none, its last words are tried, longest first: the
     * phone's recognition sometimes leaves a misheard piece of the wake words in front ("यू कनऊ यूट्यूब").
     */
    fun find(name: String, labels: List<String>): String? {
        val words = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        for (from in words.indices) findWhole(words.drop(from).joinToString(" "), labels)?.let { return it }
        return null
    }

    private fun findWhole(name: String, labels: List<String>): String? {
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
