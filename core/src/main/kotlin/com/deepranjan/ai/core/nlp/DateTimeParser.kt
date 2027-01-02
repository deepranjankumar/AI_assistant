package com.deepranjan.ai.core.nlp

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

data class ParsedWhen(val date: LocalDate?, val time: LocalTime?) {
    val isEmpty: Boolean get() = date == null && time == null

    /** Date and time combined; a time with no date means the next occurrence of that time. */
    fun resolve(now: LocalDateTime): LocalDateTime? = when {
        date != null && time != null -> date.atTime(time)
        date != null -> date.atStartOfDay()
        time != null -> if (time.isAfter(now.toLocalTime())) now.toLocalDate().atTime(time) else now.toLocalDate().plusDays(1).atTime(time)
        else -> null
    }
}

/**
 * Reads dates and times out of Hindi, English and Hinglish sentences ("कल शाम 6 बजे",
 * "parso subah das baje", "next Monday at 4 pm", "5 January").
 *
 * Small language models are unreliable at calendar arithmetic, so dates the user speaks are
 * resolved here, deterministically, and the model's own guess is only a fallback.
 */
object DateTimeParser {

    private val devanagariDigits = "०१२३४५६७८९"

    private val numberWords: Map<String, Int> = buildMap {
        fun add(n: Int, vararg w: String) = w.forEach { put(it, n) }
        add(1, "एक", "ek", "one"); add(2, "दो", "do", "two"); add(3, "तीन", "teen", "tin", "three")
        add(4, "चार", "char", "chaar", "four"); add(5, "पाँच", "पांच", "paanch", "panch", "five")
        add(6, "छह", "छः", "छे", "छ", "छै", "chhe", "chhah", "cheh", "chhe", "six"); add(7, "सात", "saat", "sat", "seven")
        add(8, "आठ", "aath", "aat", "eight"); add(9, "नौ", "nau", "nine"); add(10, "दस", "das", "dus", "ten")
        add(11, "ग्यारह", "gyarah", "gyaarah", "eleven"); add(12, "बारह", "barah", "baarah", "twelve")
        add(13, "तेरह", "terah"); add(14, "चौदह", "chaudah"); add(15, "पंद्रह", "पन्द्रह", "pandrah")
        add(16, "सोलह", "solah"); add(17, "सत्रह", "satrah"); add(18, "अठारह", "atharah"); add(19, "उन्नीस", "unnis")
        add(20, "बीस", "bees"); add(21, "इक्कीस", "ikkis"); add(22, "बाईस", "bais"); add(23, "तेईस", "teis")
        add(24, "चौबीस", "chaubis"); add(25, "पच्चीस", "pachchis", "pachis"); add(26, "छब्बीस", "chhabbis")
        add(27, "सत्ताईस", "sattais"); add(28, "अट्ठाईस", "atthais"); add(29, "उनतीस", "untis"); add(30, "तीस", "tees")
        add(31, "इकतीस", "ikattis")
    }

    /**
     * Speech recognition writes English words the user spoke in Devanagari ("फ्राइडे", "टुमॉरो", "पीएम").
     * They are mapped back before parsing so spoken Hinglish works as well as typed Hinglish.
     */
    private val spokenEnglish: List<Pair<Regex, String>> = listOf(
        "मंडे" to "monday", "ट्यूज़डे|ट्यूजडे|ट्यूसडे" to "tuesday", "वेडनेसडे|वेन्सडे|वेंसडे" to "wednesday", "थर्सडे|थर्स्डे" to "thursday",
        "फ्राइडे|फ्राईडे|फ़्राइडे" to "friday", "सैटरडे|सेटरडे" to "saturday", "संडे|सन्डे" to "sunday",
        "टुडे|टूडे" to "today", "टुमॉरो|टुमारो|टूमारो|टुमोरो|टुमॉरौ" to "tomorrow", "नेक्स्ट" to "next", "वीक" to "week", "मंथ" to "month",
        "पी\\.?\\s?एम\\.?" to "pm", "ए\\.?\\s?एम\\.?" to "am", "नून" to "noon", "मॉर्निंग" to "morning", "इवनिंग|ईवनिंग" to "evening", "नाइट" to "night"
    ).map { (p, r) -> Regex("(?<![\\p{L}\\p{M}])(?:$p)(?![\\p{L}\\p{M}])") to r }

    private val weekdays: List<Pair<Regex, DayOfWeek>> = listOf(
        "monday|mon|somvar|somwar|सोमवार" to DayOfWeek.MONDAY,
        "tuesday|tue|tues|mangalvar|mangalwar|mangal|मंगलवार|मंगल" to DayOfWeek.TUESDAY,
        "wednesday|wed|budhvar|budhwar|budh|बुधवार|बुध" to DayOfWeek.WEDNESDAY,
        "thursday|thu|thur|thurs|guruvar|guruwar|veervar|virvar|brihaspativar|गुरुवार|बृहस्पतिवार|वीरवार" to DayOfWeek.THURSDAY,
        "friday|fri|shukravar|shukrawar|shukrvar|शुक्रवार|शुक्र" to DayOfWeek.FRIDAY,
        "saturday|sat|shanivar|shaniwar|shanivaar|शनिवार|शनि" to DayOfWeek.SATURDAY,
        "sunday|sun|ravivar|raviwar|itvar|itwar|रविवार|इतवार" to DayOfWeek.SUNDAY
    ).map { (p, d) -> Regex("(?<![\\p{L}\\p{M}])(?:$p)(?![\\p{L}\\p{M}])") to d }

    private val months: List<Pair<String, Int>> = listOf(
        "january|jan|जनवरी" to 1, "february|feb|फरवरी|फ़रवरी" to 2, "march|mar|मार्च" to 3, "april|apr|अप्रैल" to 4,
        "may|मई" to 5, "june|jun|जून" to 6, "july|jul|जुलाई" to 7, "august|aug|अगस्त" to 8,
        "september|sept|sep|सितंबर|सितम्बर" to 9, "october|oct|अक्टूबर|अक्तूबर" to 10,
        "november|nov|नवंबर|नवम्बर" to 11, "december|dec|दिसंबर|दिसम्बर" to 12
    )
    private val monthAlt = months.joinToString("|") { it.first }

    private const val B = "(?<![\\p{L}\\p{M}\\d])"   // start boundary that also works for Devanagari
    private const val E = "(?![\\p{L}\\p{M}\\d])"    // end boundary
    private val numAlt: String by lazy { "\\d{1,2}|" + numberWords.keys.sortedByDescending { it.length }.joinToString("|") }

    private val pastMarkers = Regex("$B(था|थी|थे|tha|thi|gaya tha|gayi thi|kiya tha|hua tha|yesterday|kar diya|कर दिया|हो गया|हो गई|ho gaya|ho gayi)$E")

    /**
     * Whether the sentence mentions a clock time at all (a number, "baje", "pm", "noon"...). A
     * language model's time is only believed when this is true; "morning" alone is not a time.
     */
    fun hasTimeEvidence(raw: String): Boolean {
        val t = normalise(raw)
        return Regex("\\d").containsMatchIn(t) || Regex("$B(baje|बजे|am|pm|o'clock|noon|midnight|bajkar|बजकर)$E").containsMatchIn(t)
    }

    /** Whether the sentence mentions a calendar date in any form. Same purpose as [hasTimeEvidence]. */
    fun hasDateEvidence(raw: String): Boolean {
        val t = normalise(raw)
        return Regex("\\d").containsMatchIn(t) || weekdays.any { it.first.containsMatchIn(t) } ||
            Regex("$B($monthAlt|today|tonight|tomorrow|yesterday|week|month|year|day|days|weekend|aaj|kal|parso|din|hafte|hafta|mahine|mahina|saal|" +
                "आज|कल|परसों|दिन|हफ्ते|हफ़्ते|सप्ताह|महीने|महीना|साल|तारीख|tarikh)$E").containsMatchIn(t)
    }

    /** The speech model sometimes writes "बजे" as "बचे". After a part of the day and a number it can only be the hour. */
    private val heardBaje = Regex("(सुबह|शाम|रात|दोपहर|subah|sham|shaam|raat|rat|dopahar)(\\s+\\S+)\\s+(?:बचे|बछे|bache)(?=\\s|$)")

    fun parse(rawSaid: String, now: LocalDateTime): ParsedWhen {
        val raw = heardBaje.replace(rawSaid) { it.groupValues[1] + it.groupValues[2] + " बजे" }
        val text = normalise(raw)
        // "in 10 minutes", "दस मिनट बाद", "आधे घंटे में": counted from now, to the minute.
        relativeSeconds(text)?.let { val at = now.plusSeconds(it.toLong()); return ParsedWhen(at.toLocalDate(), at.toLocalTime().withSecond(0).withNano(0)) }
        return ParsedWhen(parseDate(text, now.toLocalDate()), parseTime(text))
    }

    private const val HOUR = "ghante|ghanta|ghanti|घंटे|घंटा|घण्टे|घण्टा|घन्टे|घंटो|आवर|hours?|hrs?"
    private const val MINUTE = "minutes?|minat|minut|mint|mins?|मिनट|मिनिट|मिनटों|मिंट"
    private const val SECOND = "seconds?|sekand|secs?|सेकंड|सेकेंड|सैकंड|सेकण्ड|सेकिंड"
    private const val HALF = "aadhe|aadha|adhe|adha|half an|half a|half|आधे|आधा"

    /** A length of time ("10 minutes", "डेढ़ घंटे", "1 घंटा 20 मिनट") in seconds, or null. */
    fun durationSeconds(raw: String): Int? = lengthOf(normalise(raw))

    /** Whether the sentence says which half of the day it means ("शाम", "subah", "pm", "raat", or an hour past 12). */
    fun saysDayPart(raw: String): Boolean {
        val t = normalise(raw)
        return dayPart(t) != null || Regex("$B(am|pm|noon|midnight)$E").containsMatchIn(t) ||
            Regex("$B(1[3-9]|2[0-3])[:.]\\d{2}$E").containsMatchIn(t) || Regex("$B(1[3-9]|2[0-3])\\s*(baje|बजे)$E").containsMatchIn(t)
    }

    private fun lengthOf(t: String): Int? {
        var total = 0.0; var found = false
        fun add(rx: String, each: Double) { Regex("$B$rx$E").find(t)?.let { total += each; found = true } }
        add("(?:$HALF)\\s+(?:$HOUR)", 1800.0)
        add("(?:dedh|derh|डेढ़|डेढ)\\s+(?:$HOUR)", 5400.0)
        add("(?:dhai|adhai|ढाई|अढ़ाई)\\s+(?:$HOUR)", 9000.0)
        fun count(unit: String, each: Double) {
            if (found && unit == HOUR) return
            Regex("$B(\\d{1,3}|$numAlt|an|a)\\s*(?:$unit)$E").find(t)?.let { m ->
                val n = if (m.groupValues[1] in setOf("a", "an")) 1 else number(m.groupValues[1]) ?: return
                total += n * each; found = true
            }
        }
        count(HOUR, 3600.0); count(MINUTE, 60.0); count(SECOND, 1.0)
        return total.toInt().takeIf { found && it in 1..86_400 }
    }

    /** A length of time that is said to lie ahead ("... later", "in ...", "... बाद"), in seconds. */
    private fun relativeSeconds(t: String): Int? {
        val unit = "(?:$HOUR|$MINUTE|$SECOND)"
        val ahead = Regex("$unit\\s*(?:baad|bad|बाद|later|from now|mein|me|में|के बाद|ke baad)$E").containsMatchIn(t) ||
            Regex("${B}in\\s+(?:$HALF|an?|$numAlt|\\d{1,3})\\s*$unit$E").containsMatchIn(t)
        return if (ahead) lengthOf(t) else null
    }

    private fun normalise(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw.lowercase()) {
            val i = devanagariDigits.indexOf(c)
            sb.append(if (i >= 0) ('0' + i) else c)
        }
        var t = sb.toString().replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
        for ((rx, r) in spokenEnglish) t = rx.replace(t, r)
        // Number words directly before a time or date word become digits: "पाँच जनवरी" -> "5 जनवरी".
        t = numberBeforeUnit.replace(t) { m -> numberWords[m.groupValues[1]]?.toString() ?: m.value }
        return t
    }

    private val numberBeforeUnit: Regex by lazy {
        val words = numberWords.keys.sortedByDescending { it.length }.joinToString("|")
        val units = "baje|बजे|bajkar|bajke|बजकर|बजके|tarikh|taarikh|tareekh|तारीख|तारीख़|din|दिन|days?|hafte|hafta|हफ्ते|हफ़्ते|सप्ताह|weeks?|" +
            "minute|mint|मिनट|am|pm|$monthAlt"
        Regex("$B($words)(?=\\s*(?:$units)$E)")
    }

    // ---------------------------------------------------------------- dates

    private fun parseDate(t: String, today: LocalDate): LocalDate? {
        // ISO and numeric dates
        Regex("$B(\\d{4})-(\\d{1,2})-(\\d{1,2})$E").find(t)?.let { m ->
            safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { return it }
        }
        Regex("$B(\\d{1,2})[/.](\\d{1,2})(?:[/.](\\d{2,4}))?$E").find(t)?.let { m ->
            val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
            val yRaw = m.groupValues[3]
            if (yRaw.isNotEmpty()) {
                val y = yRaw.toInt().let { if (it < 100) 2000 + it else it }
                safeDate(y, mo, d)?.let { return it }
            } else if (mo in 1..12 && d in 1..31 && !Regex("${m.value}\\s*(am|pm|baje|बजे)").containsMatchIn(t)) {
                nextOccurrence(mo, d, today)?.let { return it }
            }
        }
        // "5 january", "5th jan 2027", "january 5", "5 जनवरी"
        Regex("$B(\\d{1,2})(?:st|nd|rd|th)?\\s+($monthAlt)\\.?(?:,?\\s+(\\d{4}))?$E").find(t)?.let { m ->
            return monthDay(m.groupValues[2], m.groupValues[1].toInt(), m.groupValues[3], today)
        }
        Regex("$B($monthAlt)\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?$E").find(t)?.let { m ->
            return monthDay(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3], today)
        }
        // "5 tarikh" / "5 तारीख": that day this month, or next month if it has passed
        Regex("$B(\\d{1,2})\\s*(?:tarikh|taarikh|tareekh|तारीख|तारीख़)$E").find(t)?.let { m ->
            val d = m.groupValues[1].toInt()
            val thisMonth = safeDate(today.year, today.monthValue, d)
            if (thisMonth != null && !thisMonth.isBefore(today)) return thisMonth
            val nm = today.plusMonths(1)
            safeDate(nm.year, nm.monthValue, d)?.let { return it }
        }
        // relative days
        if (Regex("$B(day after tomorrow|parso|parson|parsoon|परसों|परसो|पर्सों|पर्सो)$E").containsMatchIn(t)) return today.plusDays(2)
        if (Regex("$B(yesterday)$E").containsMatchIn(t)) return today.minusDays(1)
        Regex("$B($numAlt)\\s*(?:din|दिन|days?)\\s*(?:baad|bad|बाद|mein|me|में|later|from now)$E").find(t)?.let { m ->
            number(m.groupValues[1])?.let { return today.plusDays(it.toLong()) }
        }
        Regex("${B}in\\s+($numAlt)\\s+(day|week|month)s?$E").find(t)?.let { m ->
            val n = number(m.groupValues[1])?.toLong() ?: return@let
            return when (m.groupValues[2]) { "day" -> today.plusDays(n); "week" -> today.plusWeeks(n); else -> today.plusMonths(n) }
        }
        Regex("$B($numAlt)\\s*(?:hafte|hafta|हफ्ते|हफ़्ते|सप्ताह|weeks?)\\s*(?:baad|bad|बाद|later)$E").find(t)?.let { m ->
            number(m.groupValues[1])?.let { return today.plusWeeks(it.toLong()) }
        }

        val next = Regex("$B(next|agle|agla|agli|अगले|अगला|अगली)$E").containsMatchIn(t)
        for ((rx, dow) in weekdays) {
            if (!rx.containsMatchIn(t)) continue
            val nearest = today.with(TemporalAdjusters.next(dow))
            if (!next) return nearest
            // "next Monday" means the one in the following calendar week.
            val startOfNextWeek = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
            return if (nearest.isBefore(startOfNextWeek)) nearest.plusWeeks(1) else nearest
        }
        if (next) {
            if (Regex("$B(week|hafte|hafta|हफ्ते|हफ़्ते|सप्ताह)$E").containsMatchIn(t)) return today.plusWeeks(1)
            if (Regex("$B(month|mahine|mahina|महीने|महीना|माह)$E").containsMatchIn(t)) return today.plusMonths(1)
        }
        if (Regex("$B(today|tonight|aaj|aj|आज)$E").containsMatchIn(t)) return today
        if (Regex("$B(tomorrow|tmrw|tmr)$E").containsMatchIn(t)) return today.plusDays(1)
        if (Regex("$B(kal|कल)$E").containsMatchIn(t)) {
            // "कल" is both yesterday and tomorrow; past-tense wording decides.
            return if (pastMarkers.containsMatchIn(t)) today.minusDays(1) else today.plusDays(1)
        }
        return null
    }

    private fun monthDay(monthWord: String, day: Int, yearRaw: String, today: LocalDate): LocalDate? {
        val month = months.first { (alt, _) -> monthWord in alt.split('|') }.second
        if (yearRaw.isNotEmpty()) return safeDate(yearRaw.toInt(), month, day)
        return nextOccurrence(month, day, today)
    }

    private fun nextOccurrence(month: Int, day: Int, today: LocalDate): LocalDate? {
        val thisYear = safeDate(today.year, month, day) ?: return null
        return if (thisYear.isBefore(today)) safeDate(today.year + 1, month, day) else thisYear
    }

    private fun safeDate(y: Int, m: Int, d: Int): LocalDate? = try { LocalDate.of(y, m, d) } catch (e: DateTimeException) { null }

    private fun number(s: String): Int? = s.toIntOrNull() ?: numberWords[s]

    // ---------------------------------------------------------------- times

    private enum class DayPart { MORNING, AFTERNOON, EVENING, NIGHT }

    private fun dayPart(t: String): DayPart? = when {
        Regex("$B(subah|subh|savere|morning|सुबह|सवेरे)$E").containsMatchIn(t) -> DayPart.MORNING
        Regex("$B(dopahar|dopahr|dopeher|afternoon|दोपहर)$E").containsMatchIn(t) -> DayPart.AFTERNOON
        Regex("$B(shaam|sham|evening|शाम|शम)$E").containsMatchIn(t) -> DayPart.EVENING
        Regex("$B(raat|rat|night|tonight|रात)$E").containsMatchIn(t) -> DayPart.NIGHT
        else -> null
    }

    private fun parseTime(t: String): LocalTime? {
        val part = dayPart(t)

        // 16:30, 4:30 pm, 4.30pm
        Regex("$B(\\d{1,2})[:.](\\d{2})\\s*(am|pm|a\\.m\\.|p\\.m\\.)?$E").find(t)?.let { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            if (h <= 23 && min <= 59 && !Regex("${Regex.escape(m.value)}\\s*[/.]\\s*\\d").containsMatchIn(t)) {
                val marker = m.groupValues[3]
                return clock(h, min, marker, part, explicit24 = marker.isEmpty() && (h > 12 || m.groupValues[1].startsWith("0")))
            }
        }
        // 4 pm, 4pm, 11 a.m.
        Regex("$B(\\d{1,2})\\s*(am|pm|a\\.m\\.|p\\.m\\.)$E").find(t)?.let { m ->
            return clock(m.groupValues[1].toInt(), 0, m.groupValues[2], part, false)
        }
        if (Regex("$B(noon|midday)$E").containsMatchIn(t)) return LocalTime.NOON
        if (Regex("$B(midnight|aadhi raat|आधी रात)$E").containsMatchIn(t)) return LocalTime.MIDNIGHT

        // Hindi fixed halves
        if (Regex("$B(dedh|derh|डेढ़|डेढ)\\s*(baje|बजे)$E").containsMatchIn(t)) return clock(1, 30, "", part ?: DayPart.AFTERNOON, false)
        if (Regex("$B(dhai|adhai|ढाई|अढ़ाई)\\s*(baje|बजे)$E").containsMatchIn(t)) return clock(2, 30, "", part ?: DayPart.AFTERNOON, false)

        // "साढ़े 4 बजे", "sava paanch baje", "paune 6 baje", "4 बजकर 20 मिनट"
        val frac = "(saadhe|sadhe|sade|साढ़े|साढे|sava|sawa|सवा|paune|pone|पौने)"
        Regex("$B$frac\\s+($numAlt)\\s*(?:baje|बजे)$E").find(t)?.let { m ->
            val h = number(m.groupValues[2]) ?: return@let
            return when (m.groupValues[1]) {
                "saadhe", "sadhe", "sade", "साढ़े", "साढे" -> clock(h, 30, "", part, false)
                "sava", "sawa", "सवा" -> clock(h, 15, "", part, false)
                else -> clock(h, 0, "", part, false).minusMinutes(15)
            }
        }
        // The same in English: "quarter to seven", "half past 4", "quarter past nine".
        Regex("$B(quarter to|quarter past|half past)\\s+($numAlt)$E").find(t)?.let { m ->
            val h = number(m.groupValues[2]) ?: return@let
            return when (m.groupValues[1]) {
                "half past" -> clock(h, 30, "", part, false)
                "quarter past" -> clock(h, 15, "", part, false)
                else -> clock(h, 0, "", part, false).minusMinutes(15)
            }
        }
        Regex("$B($numAlt)\\s*(?:bajkar|bajke|baj kar|बजकर|बजके)\\s*($numAlt|\\d{1,2})\\s*(?:minute|mint|min|मिनट)$E").find(t)?.let { m ->
            val h = number(m.groupValues[1]) ?: return@let
            val min = number(m.groupValues[2]) ?: return@let
            if (min in 0..59) return clock(h, min, "", part, false)
        }
        Regex("$B($numAlt)\\s*(?:baje|बजे)$E").find(t)?.let { m ->
            number(m.groupValues[1])?.let { return clock(it, 0, "", part, false) }
        }
        // "at 4", "at 10"
        Regex("${B}at\\s+(\\d{1,2})$E(?!\\s*(?:st|nd|rd|th|$monthAlt|/|-))").find(t)?.let { m ->
            return clock(m.groupValues[1].toInt(), 0, "", part, false)
        }
        return null
    }

    /**
     * Turns a spoken hour into a 24-hour time. With no am/pm and no day part, 1-7 is taken as
     * afternoon/evening and 8-11 as morning, which matches how business hours are spoken.
     */
    private fun clock(hIn: Int, min: Int, marker: String, part: DayPart?, explicit24: Boolean): LocalTime {
        var h = hIn
        if (h > 23 || min > 59) return LocalTime.of(h.coerceIn(0, 23), min.coerceIn(0, 59))
        val mk = marker.replace(".", "")
        when {
            explicit24 || h > 12 -> {}
            mk == "am" -> if (h == 12) h = 0
            mk == "pm" -> if (h != 12) h += 12
            part == DayPart.MORNING -> if (h == 12) h = 0
            part == DayPart.AFTERNOON -> if (h in 1..6) h += 12
            part == DayPart.EVENING -> if (h in 1..11) h += 12
            part == DayPart.NIGHT -> h = when (h) { 12 -> 0; in 1..4 -> h; else -> h + 12 }
            else -> if (h in 1..7) h += 12
        }
        return LocalTime.of(h % 24, min)
    }
}
