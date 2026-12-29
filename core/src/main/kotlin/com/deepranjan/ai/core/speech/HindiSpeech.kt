package com.deepranjan.ai.core.speech

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Hindi wording for everything the assistant says without needing the language model:
 * briefings, reminders, confirmations. Screen text stays English; this is speech only.
 */
object HindiSpeech {

    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "सोमवार", DayOfWeek.TUESDAY to "मंगलवार", DayOfWeek.WEDNESDAY to "बुधवार",
        DayOfWeek.THURSDAY to "गुरुवार", DayOfWeek.FRIDAY to "शुक्रवार", DayOfWeek.SATURDAY to "शनिवार",
        DayOfWeek.SUNDAY to "रविवार"
    )
    private val months = listOf(
        "जनवरी", "फ़रवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर"
    )
    private val ordinals = listOf("पहली", "दूसरी", "तीसरी", "चौथी", "पाँचवीं")

    fun weekday(d: LocalDate): String = weekdays.getValue(d.dayOfWeek)

    fun date(d: LocalDate): String = "${d.dayOfMonth} ${months[d.monthValue - 1]}"

    fun ordinal(i: Int): String = ordinals.getOrElse(i) { "${i + 1}वीं" }

    /** "सुबह 9 बजे", "दोपहर 2 बजकर 30 मिनट", "शाम साढ़े 4 बजे" style, kept simple for clear TTS. */
    fun time(t: LocalTime): String {
        val part = when (t.hour) {
            in 4..11 -> "सुबह"
            in 12..15 -> "दोपहर"
            in 16..19 -> "शाम"
            else -> "रात"
        }
        val h12 = when {
            t.hour == 0 -> 12
            t.hour > 12 -> t.hour - 12
            else -> t.hour
        }
        return when (t.minute) {
            0 -> "$part $h12 बजे"
            30 -> "$part साढ़े $h12 बजे"
            else -> "$part $h12 बजकर ${t.minute} मिनट पर"
        }
    }

    /** "आज", "कल", "परसों" or weekday + date, relative to [today]. */
    fun day(d: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, d)) {
        0L -> "आज"
        1L -> "कल"
        2L -> "परसों"
        -1L -> "बीते कल"
        in 3..6 -> weekday(d)
        else -> "${date(d)}, ${weekday(d)}"
    }

    fun dateTime(dt: LocalDateTime, today: LocalDate, withTime: Boolean): String =
        if (withTime) "${day(dt.toLocalDate(), today)} ${time(dt.toLocalTime())}" else day(dt.toLocalDate(), today)

    fun greeting(t: LocalTime, name: String): String = when (t.hour) {
        in 4..11 -> "सुप्रभात $name।"
        in 12..16 -> "नमस्ते $name।"
        in 17..20 -> "शुभ संध्या $name।"
        else -> "नमस्ते $name।"
    }

    fun minutes(m: Long): String = when {
        m < 60 -> "$m मिनट"
        m % 60 == 0L -> "${m / 60} घंटे"
        else -> "${m / 60} घंटे ${m % 60} मिनट"
    }

    fun reminder(name: String, title: String): String = "$name, याद दिला दूँ: $title।"

    fun taskAdded(name: String, title: String, whenHi: String?): String =
        if (whenHi.isNullOrBlank()) "ठीक है $name, मैंने \"$title\" आपके कामों में जोड़ दिया है।"
        else "ठीक है $name, मैंने \"$title\" $whenHi की planning में जोड़ दिया है।"

    fun meetingAdded(name: String, title: String, whenHi: String): String =
        "ठीक है $name, \"$title\" $whenHi के लिए तय कर दी है।"

    fun reminderAdded(name: String, title: String, whenHi: String): String =
        "ठीक है $name, मैं आपको $whenHi \"$title\" की याद दिला दूँगा।"

    fun memorySaved(name: String): String = "ठीक है $name, मैंने यह याद रख लिया है।"

    fun goalAdded(name: String, title: String): String = "ठीक है $name, \"$title\" को आपके लक्ष्यों में जोड़ दिया है।"

    fun taskCompleted(name: String, title: String): String = "बहुत बढ़िया $name, \"$title\" पूरा हो गया, मैंने इसे complete कर दिया है।"

    fun notFound(name: String): String = "$name, इस बारे में मेरे पास कोई जानकारी सेव नहीं है।"

    fun needsModel(name: String): String =
        "$name, इसके लिए AI model चाहिए जो अभी install नहीं है। Settings में जाकर model install कर लीजिए।"

    fun confirmQuestion(name: String): String = "$name, क्या मैं इसे सेव कर दूँ?"

    fun cancelled(name: String): String = "ठीक है $name, मैंने इसे रद्द कर दिया।"

    fun eveningOpening(name: String): String = "$name, आपका दिन कैसा रहा?"

    val reviewQuestionsHi: List<String> = listOf(
        "आज आपने क्या-क्या पूरा किया?",
        "कौन से काम आज पूरे नहीं हो पाए?",
        "क्या आज आपने कोई नया वादा या commitment किया है?",
        "आज क्या-क्या दिक्कतें आईं?",
        "कल के लिए आपके मुख्य लक्ष्य क्या हैं?"
    )

    fun reviewDone(name: String, done: Int, carried: Int): String =
        "धन्यवाद $name। आज आपने $done काम पूरे किए। $carried काम कल के लिए आगे बढ़ा दिए हैं और कल की योजना तैयार है।"
}
