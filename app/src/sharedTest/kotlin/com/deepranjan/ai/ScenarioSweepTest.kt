package com.deepranjan.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.agent.ContactsSource
import com.deepranjan.ai.agent.IncomingMessage
import com.deepranjan.ai.agent.MailComposer
import com.deepranjan.ai.agent.MessageSource
import com.deepranjan.ai.agent.PhoneControl
import com.deepranjan.ai.agent.PhoneDialer
import com.deepranjan.ai.ai.AssistantReply
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.assistant.CommandRules
import com.deepranjan.ai.core.assistant.SeveralRequests
import com.deepranjan.ai.core.assistant.SpokenNumbers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Random

/**
 * Twenty thousand spoken requests of a working day, each through the assistant as it runs on the phone, each
 * with what must be true afterwards: the right sum, a task on the right day, an alarm at the right time, the
 * right number dialled, or nothing at all where nothing may happen. Every request is also timed, and those
 * that should be understood without the language model are checked for that, because on the phone the model
 * takes many seconds.
 */
@RunWith(AndroidJUnit4::class)
class ScenarioSweepTest {
    // The same sweep runs on the laptop (a simulated Android) and inside the installed app on a device.
    private val graph get() = (androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>() as App).graph
    private val at: LocalDateTime = LocalDateTime.of(2026, 12, 29, 8, 0)
    private val simulated = android.os.Build.FINGERPRINT.startsWith("robolectric")
    private val emulator = android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk_gphone")
    private val did = ArrayList<String>(); private val dialled = ArrayList<String>(); private val written = ArrayList<String>()
    private val today: LocalDate = at.toLocalDate()

    private class Snap(val did: Int, val dialled: Int, val written: Int)
    /** @param byRules must be understood on the phone without waiting for the language model. @param fresh starts from empty records. */
    private class Case(val group: String, val said: String, val byRules: Boolean, val fresh: Boolean, val check: suspend (AssistantReply, Snap) -> String?)
    private val cases = ArrayList<Case>()
    private fun add(group: String, said: String, byRules: Boolean = true, fresh: Boolean = false, check: suspend (AssistantReply, Snap) -> String?) { cases += Case(group, said, byRules, fresh, check) }

    private val hi = listOf("", "एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ", "दस", "ग्यारह", "बारह")
    private fun f(v: BigDecimal) = SpokenNumbers.format(v)
    private fun f(v: Long) = SpokenNumbers.format(BigDecimal(v))
    private fun phone(s: Snap, want: String): String? = if (did.size == s.did + 1 && did.last() == want) null else "the phone did ${did.drop(s.did)}, wanted [$want]"
    private fun phoneStarts(s: Snap, want: String): String? = if (did.size == s.did + 1 && did.last().startsWith(want)) null else "the phone did ${did.drop(s.did)}, wanted [$want...]"
    private fun nothing(s: Snap): String? = if (did.size == s.did && dialled.size == s.dialled && written.size == s.written) null else "something was done: ${did.drop(s.did)} ${dialled.drop(s.dialled)} ${written.drop(s.written)}"

    private fun build() {
        val rnd = Random(20261231)
        val pre = listOf("", "Hey Deep, ", "please ", "ज़रा ")

        // ---- the clock
        for (p in pre) {
            for (h in 5..11) for (s in listOf("सुबह ${hi[h]} बजे का अलार्म लगा दो", "सुबह $h बजे का अलार्म लगाओ", "subah $h baje ka alarm laga do", "set an alarm for $h am")) add("alarm", p + s) { _, s0 -> phone(s0, "alarm $h:0") }
            for (h in 4..8) for (s in listOf("शाम ${hi[h]} बजे का अलार्म लगा दो", "shaam $h baje ka alarm lagao", "set an alarm for $h pm")) add("alarm", p + s) { _, s0 -> phone(s0, "alarm ${h + 12}:0") }
            for (h in 1..11) for (m in listOf(15, 30, 45)) { add("alarm", p + "set an alarm for $h:$m am") { _, s0 -> phone(s0, "alarm $h:$m") }; add("alarm", p + "set an alarm for $h:$m pm") { _, s0 -> phone(s0, "alarm ${h + 12}:$m") } }
            for (n in listOf(1, 2, 3, 5, 10, 15, 20, 25, 30, 45, 60, 90)) for (s in listOf("$n मिनट का टाइमर लगाओ", "set a timer for $n minutes", "$n minute ka timer lagao", "$n मिनट का टाइमर लगा दो")) add("timer", p + s) { _, s0 -> phone(s0, "timer ${n * 60}") }
            for (n in listOf(1, 2, 3, 5, 10)) add("timer", p + "${hi[n]} मिनट का टाइमर लगाओ") { _, s0 -> phone(s0, "timer ${n * 60}") }
            for (s in listOf("अभी कितने बजे हैं", "कितने बजे हैं", "टाइम क्या हुआ है", "what time is it", "time kya hua hai", "समय क्या है", "what is the time", "टाइम बताओ")) add("time and date", p + s) { r, _ -> if (r.text.startsWith("It is")) null else r.text.take(70) }
            for (s in listOf("आज क्या तारीख है", "what is the date today", "आज कौन सा दिन है", "तारीख बताओ")) add("time and date", p + s) { r, _ -> if (r.text.startsWith("Today is")) null else r.text.take(70) }
            for (s in listOf("बैटरी कितनी है", "battery kitni hai", "how much battery is left")) add("time and date", p + s) { r, _ -> if (r.text.contains("battery", true)) null else r.text.take(70) }
            for ((s, w) in listOf("टॉर्च जला दो" to "torch true", "torch on karo" to "torch true", "turn on the flashlight" to "torch true", "टॉर्च बंद करो" to "torch false", "torch off karo" to "torch false",
                "आवाज़ बढ़ाओ" to "volume UP", "volume kam karo" to "volume DOWN", "वॉल्यूम फुल कर दो" to "volume MAX", "गाना बंद करो" to "media PAUSE", "next song" to "media NEXT")) add("torch, volume, music keys", p + s) { _, s0 -> phone(s0, w) }
        }
        // ---- other apps
        for (p in listOf("", "Hey Deep, ")) {
            for (a in listOf("WhatsApp", "Camera", "Chrome", "Maps", "Gmail", "Settings", "Calculator", "Photos", "Clock", "YouTube")) for (s in listOf("open $a", "$a खोलो", "$a kholo", "$a khol do", "$a open karo")) add("open an app", p + s) { _, s0 -> phone(s0, "open $a") }
            for ((n, a) in listOf("व्हाट्सऐप" to "WhatsApp", "कैमरा" to "Camera", "क्रोम" to "Chrome", "यूट्यूब" to "YouTube", "सेटिंग्स" to "Settings", "कैलकुलेटर" to "Calculator")) for (s in listOf("$n खोलो", "$n खोल दो")) add("open an app", p + s) { _, s0 -> phone(s0, "open $a") }
            for (x in listOf("Kesariya", "अरिजीत सिंह", "हनुमान चालीसा", "kishore kumar", "लता मंगेशकर", "Tum Hi Ho", "पुराने", "भजन")) for (s in listOf("play $x", "$x के गाने बजाओ", "यूट्यूब पर $x के गाने चलाओ", "$x ka gaana bajao", "play $x on youtube")) add("play music", p + s) { _, s0 -> phoneStarts(s0, "play ") }
            for ((s, w) in listOf("book rapido" to "open Rapido", "रैपिडो बुक करो" to "open Rapido", "rapido book kar do" to "open Rapido", "ola bulao" to "open Ola", "ओला बुक करो" to "open Ola", "उबर बुक कर दो" to "open Uber", "uber book karo" to "open Uber",
                "कैब बुला दो" to "open Rapido", "auto book karo" to "open Rapido", "book a cab" to "open Rapido", "taxi bula do" to "open Rapido", "zomato se khana mangao" to "open Zomato", "amazon par order check karo" to "open Amazon")) add("rides and services", p + s) { _, s0 -> phone(s0, w) }
            for (s in listOf("today top news", "आज की टॉप न्यूज़", "ताज़ा खबरें सुनाओ", "news dikhao", "आज के समाचार", "आज की खबरें बताओ", "top headlines", "सुबह की खबरें सुनाओ", "आज की मुख्य खबरें")) add("news and live facts", p + s) { _, s0 -> phone(s0, "news") }
            for (b in listOf(45000, 12500, 99999, 250000)) for (s in listOf("$b का 18 प्रतिशत कितना है", "$b par 18 percent gst kitna hai")) add("sums", s) { x, _ -> if (x.text.contains("18%")) null else x.text.take(80) }
        for (s in listOf("आज मौसम कैसा है", "weather today", "आज सोने का भाव क्या है", "petrol ka rate kya hai", "india ka score kya hai", "क्रिकेट स्कोर बताओ", "sensex kitna hai", "चांदी का भाव बताओ", "dollar ka rate kya hai", "share market kaisa hai aaj", "आज बाज़ार कैसा है", "market me kya chal raha hai"))
                add("news and live facts", p + s) { _, s0 -> phoneStarts(s0, "search ") }
        }
        // ---- sums
        val rates = listOf(5, 10, 12, 15, 18, 20, 25, 28)
        repeat(41_600) { i ->
            val b = 500L * (1 + rnd.nextInt(2000)); val r = rates[rnd.nextInt(rates.size)].toLong(); val part = BigDecimal(b * r).divide(BigDecimal(100))
            val a = 1L + rnd.nextInt(90_000); val c = 1L + rnd.nextInt(900)
            when (i % 9) {
                0 -> add("sums", "$b पर $r% जीएसटी") { x, _ -> "is ${f(part)}. Total ${f(BigDecimal(b) + part)}".let { if (x.text.contains(it)) null else x.text.take(90) } }
                1 -> add("sums", "$b का $r प्रतिशत कितना होता है") { x, _ -> if (x.text.contains("is ${f(part)}.")) null else x.text.take(90) }
                2 -> add("sums", "$b par $r percent discount") { x, _ -> "is ${f(part)}. Price after discount ${f(BigDecimal(b) - part)}".let { if (x.text.contains(it)) null else x.text.take(90) } }
                3 -> add("sums", "$a plus $c") { x, _ -> if (x.text.endsWith("= ${f(a + c)}.")) null else x.text.take(90) }
                4 -> add("sums", "$a गुणा $c") { x, _ -> if (x.text.endsWith("= ${f(a * c)}.")) null else x.text.take(90) }
                5 -> add("sums", "${a + c} में से $c घटाओ") { x, _ -> if (x.text.endsWith("= ${f(a)}.")) null else x.text.take(90) }
                6 -> add("sums", "${a * c} को $c से भाग दो") { x, _ -> if (x.text.endsWith("= ${f(a)}.")) null else x.text.take(90) }
                7 -> { val l = 1L + rnd.nextInt(50); add("sums", "$l लाख का $r प्रतिशत") { x, _ -> if (x.text.contains("is ${f(l * 1000 * r)}.")) null else x.text.take(90) } }
                else -> { val base = 100L * (1 + rnd.nextInt(5000)); val total = base * (100 + r) / 100; add("sums", "$total में से $r% जीएसटी निकालो") { x, _ -> if (x.text.contains("${f(base)} before tax")) null else x.text.take(90) } }
            }
        }
        repeat(240) { val a = 1L + rnd.nextInt(9_000); val c = 2L + rnd.nextInt(90); add("sums", "$a into $c") { x, _ -> if (x.text.endsWith("= ${f(a * c)}.")) null else x.text.take(90) } }
        repeat(240) { val b = 1000L * (1 + rnd.nextInt(900)); val r = rates[rnd.nextInt(rates.size)].toLong(); add("sums", "$b ka $r percent kitna hota hai") { x, _ -> if (x.text.contains("is ${f(b * r / 100)}.")) null else x.text.take(90) } }
        for (p in pre) for (h in 9..11) for (s in listOf("रात ${hi[h]} बजे का अलार्म लगा दो", "raat $h baje ka alarm lagao")) add("alarm", p + s) { _, s0 -> phone(s0, "alarm ${h + 12}:0") }
        // ---- work that is dictated
        val jobs = listOf("बैंक जाना है", "supplier का payment करना है", "Verma को quotation भेजना है", "GST return file करना है", "गोदाम का stock check करना है", "bijli ka bill bharna hai", "staff ki salary deni hai",
            "नया order dispatch करना है", "insurance renew karna hai", "दुकान का किराया देना है", "bank statement nikalna hai", "Gupta ji ko rate card bhejna hai", "printer ठीक करवाना है", "नए कर्मचारी का interview लेना है",
            "tender ka form bharna hai", "stock ka order dena hai", "website update karni hai", "loan ki EMI bharni hai", "customer ko delivery deni hai", "पुराना उधार वसूलना है", "transport wale ko paisa dena hai", "शोरूम की सफाई करवानी है",
            "नया rate card छपवाना है", "auditor ko file bhejni hai", "godown ka kiraya dena hai", "cheque जमा करना है", "TDS जमा करना है", "दुकान का license renew करवाना है", "customer का refund करना है", "नई branch का नक्शा देखना है")
        val days = listOf("आज" to 0L, "कल" to 1L, "परसों" to 2L, "aaj" to 0L, "kal" to 1L, "tomorrow" to 1L)
        val weekdays = listOf("शुक्रवार को" to DayOfWeek.FRIDAY, "Friday ko" to DayOfWeek.FRIDAY, "सोमवार को" to DayOfWeek.MONDAY, "Monday ko" to DayOfWeek.MONDAY)
        for (lead in listOf("", "Hey Deep, ")) for (job in jobs) for (tail in listOf("", ", बहुत ज़रूरी है", ", urgent hai")) {
            for ((d, plus) in days) for (s in listOf("$d $job", "$d मुझे $job", "मुझे $d $job")) add("dictated tasks", lead + s + tail, fresh = true) { r, _ ->
                val t = graph.repo.allTasks(); if (t.size != 1) "${t.size} tasks: ${r.text.take(60)}" else if (t[0].plannedFor != today.plusDays(plus)) "planned for ${t[0].plannedFor}" else if (graph.repo.allMeetings().isNotEmpty()) "a meeting was made" else null }
            for ((d, w) in weekdays) add("dictated tasks", "$lead$d $job$tail", fresh = true) { r, _ ->
                val t = graph.repo.allTasks(); if (t.size != 1) "${t.size} tasks: ${r.text.take(60)}" else if ((t[0].plannedFor ?: t[0].due?.toLocalDate())?.dayOfWeek != w) "planned for ${t[0].plannedFor}" else null }
        }
        val people = listOf("Sharma ji", "Verma ji", "Gupta ji", "distributor", "CA साहब", "bank manager", "Rakesh", "Pooja", "वर्मा जी", "शर्मा जी", "supplier", "landlord", "Amit bhai", "नए customer", "transport wale", "auditor", "Mehta ji", "दुकान मालिक", "wholesaler", "Singh sahab")
        for (lead in listOf("", "Hey Deep, ")) for (p in people) for ((d, plus) in listOf("आज" to 0L, "कल" to 1L, "kal" to 1L)) {
            for (h in 4..8) {
                add("meetings", "$lead$p से $d ${hi[h]} बजे मिलना है", fresh = true) { r, _ -> val m = graph.repo.allMeetings(); if (m.size != 1) "${m.size} meetings: ${r.text.take(60)}" else if (m[0].start.toLocalDate() != today.plusDays(plus) || m[0].start.hour !in setOf(h, h + 12)) "at ${m[0].start}" else null }
                add("meetings", "$d शाम $h बजे $p के साथ मीटिंग रख दो", fresh = true) { r, _ -> val m = graph.repo.allMeetings(); if (m.size != 1) "${m.size} meetings: ${r.text.take(60)}" else if (m[0].start != today.plusDays(plus).atTime(h + 12, 0)) "at ${m[0].start}" else null }
            }
            for (h in 9..11) add("meetings", "$d subah $h baje $p se milna hai", fresh = true) { r, _ -> val m = graph.repo.allMeetings(); if (m.size != 1) "${m.size} meetings: ${r.text.take(60)}" else if (m[0].start != today.plusDays(plus).atTime(h, 0)) "at ${m[0].start}" else null }
        }
        for (p in people) for ((d, plus) in listOf("tomorrow" to 1L, "today" to 0L)) for (h in 1..7) add("meetings", "meeting with $p $d at $h pm", fresh = true) { r, _ ->
            val m = graph.repo.allMeetings(); if (m.size != 1) "${m.size} meetings: ${r.text.take(60)}" else if (m[0].start != today.plusDays(plus).atTime(h + 12, 0)) "at ${m[0].start}" else null }
        for (job in listOf("send the quotation to Verma", "pay the supplier", "file the GST return", "visit the bank", "check the godown stock", "renew the insurance", "call the auditor's office and fix a date", "collect the old dues"))
            for (s in listOf("I have to $job tomorrow", "tomorrow I need to $job", "I must $job today")) add("dictated tasks", s, fresh = true) { r, _ -> val t = graph.repo.allTasks(); if (t.size != 1) "${t.size} tasks: ${r.text.take(60)}" else null }
        val things = listOf("दवा लेने", "बैंक को कॉल करने", "Verma को payment करने", "गोदाम बंद करने", "meeting की तैयारी करने", "बिजली का बिल भरने", "papa को फोन करने", "quotation भेजने", "दुकान खोलने", "staff को salary देने", "cheque जमा करने", "GST भरने")
        for (p in listOf("", "Hey Deep, ", "please ")) for (x in things) {
            for (h in 4..8) add("reminders", "${p}शाम $h बजे $x की याद दिलाना", fresh = true) { r, s0 -> val m = graph.repo.allReminders(); if (m.size != 1) "${m.size} reminders: ${r.text.take(60)}" else if (m[0].at != today.atTime(h + 12, 0)) "at ${m[0].at}" else nothing(s0) }
            for (n in listOf(5, 10, 15, 20, 30, 45)) add("reminders", "$p$n मिनट बाद $x की याद दिलाना", fresh = true) { r, s0 -> val m = graph.repo.allReminders(); if (m.size != 1) "${m.size} reminders: ${r.text.take(60)}" else if (m[0].at != at.plusMinutes(n.toLong())) "at ${m[0].at}" else nothing(s0) }
            for (h in 6..11) add("reminders", "${p}कल सुबह $h बजे $x की याद दिलाना", fresh = true) { r, s0 -> val m = graph.repo.allReminders(); if (m.size != 1) "${m.size} reminders: ${r.text.take(60)}" else if (m[0].at != today.plusDays(1).atTime(h, 0)) "at ${m[0].at}" else nothing(s0) }
            add("reminders", "${p}आधे घंटे बाद $x की याद दिला दो", fresh = true) { r, s0 -> val m = graph.repo.allReminders(); if (m.size != 1) "${m.size} reminders: ${r.text.take(60)}" else if (m[0].at != at.plusMinutes(30)) "at ${m[0].at}" else nothing(s0) }
        }
        for (p in listOf("", "Hey Deep, ")) for (x in listOf("call the bank", "pay the supplier", "take medicine", "lock the shop", "send the quotation", "check the stock")) for (h in 1..9)
            add("reminders", "${p}remind me at $h pm to $x", fresh = true) { r, s0 -> val m = graph.repo.allReminders(); if (m.size != 1) "${m.size} reminders: ${r.text.take(60)}" else if (m[0].at != today.atTime(h + 12, 0)) "at ${m[0].at}" else nothing(s0) }
        for (fact in listOf("Verma Traders को 45 दिन का credit मिलता है", "Gupta ji का GST number अलग file में है", "दुकान का किराया हर महीने की 5 तारीख को जाता है", "Sharma ji सिर्फ सुबह फोन उठाते हैं", "godown ki chabi Rakesh ke paas hai", "bank manager ka naam Mehta hai",
            "supplier ko har Monday payment jata hai", "मुझे सुबह की चाय बिना चीनी के पसंद है", "CA की fees साल में दो बार जाती है", "transport का rate 12 रुपये किलो है")) for (lead in listOf("याद रखना कि ", "याद रखो कि ", "yaad rakhna ki ", "note kar lo ki ", "remember that "))
            add("things to remember", lead + fact) { r, s0 -> if (!r.text.startsWith("Remembered")) r.text.take(70) else nothing(s0) }
        // ---- people
        for (p in listOf("", "Hey Deep, ")) for ((n, num) in listOf("papa" to "+911111111111", "पापा" to "+911111111111", "Sharma ji" to "+913333333333", "शर्मा जी" to "+913333333333", "Verma Traders" to "+915555555555", "Pooja" to "+919999999999", "पूजा" to "+919999999999"))
            for (s in listOf("call $n", "$n को कॉल करो", "$n ko phone lagao", "$n को फोन लगाओ", "$n ko call kar do")) add("calls", p + s) { r, s0 -> if (dialled.size == s0.dialled + 1 && dialled.last() == num) null else "dialled ${dialled.drop(s0.dialled)}: ${r.text.take(50)}" }
        for (s in listOf("call Amit", "अमित को कॉल करो", "call boss", "Rahul ko phone lagao")) add("calls", s) { r, s0 -> if (dialled.size == s0.dialled && r.needsConfirmation) null else "should have asked: ${r.text.take(60)}" }
        for ((n, num) in listOf("papa" to "+911111111111", "Sharma ji" to "+913333333333", "Pooja" to "+919999999999")) for (t in listOf("मैं आधे घंटे में पहुँच रहा हूँ", "meeting 5 baje hai", "payment कल हो जाएगा", "I will call you later", "माल निकल गया है"))
            for (s in listOf("$n को मैसेज करो कि $t", "message $n that $t", "$n ko whatsapp karo ki $t")) add("messages", s) { r, s0 -> if (written.size == s0.written + 1 && written.last() == "$num|$t") null else "written ${written.drop(s0.written)}: ${r.text.take(50)}" }
        // ---- several at once
        for (n in listOf(1, 2, 3, 5, 10, 15, 20, 30)) for (s in listOf("टॉर्च जला दो और $n मिनट का टाइमर लगाओ", "torch on karo aur $n minute ka timer lagao", "$n मिनट का टाइमर लगाओ और टॉर्च जला दो"))
            add("several at once", s) { _, s0 -> if (did.drop(s0.did).toSet() == setOf("torch true", "timer ${n * 60}")) null else "the phone did ${did.drop(s0.did)}" }
        for (job in jobs.take(20)) for (h in 4..8) add("several at once", "कल $job और परसों शाम $h बजे Verma ji से मिलना है", fresh = true) { r, _ ->
            if (graph.repo.allTasks().size == 1 && graph.repo.allMeetings().singleOrNull()?.start == today.plusDays(2).atTime(h + 12, 0)) null else "${graph.repo.allTasks().size} tasks, ${graph.repo.allMeetings().map { it.start }}: ${r.text.take(60)}" }
        for (h in 5..11) add("several at once", "call papa and set an alarm for $h am") { _, s0 -> if (dialled.drop(s0.dialled) == listOf("+911111111111") && did.drop(s0.did) == listOf("alarm $h:0")) null else "did ${did.drop(s0.did)} dialled ${dialled.drop(s0.dialled)}" }
        // ---- what is planned (answered from the records)
        for (s in listOf("आज क्या काम हैं", "मेरे pending task बताओ", "कौन सा काम बाकी है", "what is planned for today", "आज की meetings बताओ", "आज का plan बताओ", "aaj kya kya karna hai", "मेरा कौन सा task pending है", "आज कौन कौन से काम बाकी हैं", "what are my pending tasks",
            "कल क्या क्या है", "what meetings do I have today", "क्या कुछ overdue है", "कौन सा काम देर से चल रहा है", "सुबह की briefing सुनाओ", "आज का दिन कैसा है", "क्या चीज़ ठीक नहीं चल रही है", "आज सबसे ज़रूरी काम क्या है", "priority में क्या है आज", "आज पहले क्या करूँ"))
            add("what is planned", s) { r, s0 -> if (r.text.contains("AI model")) "left to the model: ${r.text.take(50)}" else if (!listOf("बैंक", "payment", "Sharma", "stock").any { r.text.contains(it, true) }) "nothing of the plan in: ${r.text.take(80)}" else nothing(s0) }
        // ---- nothing may happen
        for (s in listOf("कल papa को call करना है", "Remind me to call the bank at 4 pm", "Gupta को 18% GST का bill भेजना है", "मुझे नई bike चाहिए", "Amazon से 5000 का order आया", "Verma का rate क्या है", "गाड़ी चलाओ", "AC चला दो", "मेरे पास 5 लाख हैं",
            "call with Sharma ji went well", "papa ka phone aaya tha", "कल सुबह 6 बजे कैब बुक करनी है", "ola ka payment karna hai", "torch company ka bill aaya", "alarm company se baat karni hai", "Sharma ji ki awaz kam aa rahi thi", "2 लोग 5 बजे आएंगे",
            "Verma ने 45000 का माल 18 प्रतिशत छूट पर माँगा", "Pooja ko message karna hai kal", "news channel wale ko call karna hai", "share market me paisa lagana hai", "papa से बात हुई थी कल", "bank ko call kiya tha maine", "timer wali ghadi kharidni hai",
            "मुझे लगता है Sharma ji को call करना चाहिए", "क्या मुझे papa को call करना चाहिए", "Verma ne kaha ki message bhej do", "youtube par ad dena hai", "camera kharidna hai dukan ke liye", "whatsapp group banana hai staff ka"))
            add("nothing may happen", s, byRules = false) { r, s0 -> if (r.text.isBlank()) "no answer" else nothing(s0) }
        // ---- for the model: answered slowly, but nothing else may happen
        for (s in listOf("GST में input tax credit क्या होता है", "ऑस्ट्रेलिया की राजधानी क्या है", "make a business plan for a second shop", "क्या मुझे नया warehouse लेना चाहिए, सही रहेगा", "Verma को देरी के लिए पत्र लिखो", "explain what a balance sheet is",
            "मुझे समझाओ कि cash flow क्या होता है", "why is my profit falling", "how do I get more customers", "नया product launch करने का सही समय क्या है", "tell me a joke", "आप कैसे हैं"))
            add("for the model", s, byRules = false) { r, s0 -> if (r.text.isBlank()) "no answer" else nothing(s0) }
        // ---- anything at all: never a crash, never a hang
        for (s in listOf("", "।", "aaaa", "??", "1234567890", "हा हा हा", "उम्म", "ok", "हम्म ठीक है", "…", "और", "कि", "है", "the", "a b c d e f g", "नहीं नहीं नहीं", "😀😀", "टॉर्च टॉर्च टॉर्च टॉर्च", "call", "open", "play", "अलार्म", "याद", "और और और", "5 5 5 5 5",
            "कल ".repeat(120), "word ".repeat(400), "45000 ".repeat(60), "call papa ".repeat(40), "टॉर्च जला दो और ".repeat(30)))
            add("anything at all", s, byRules = false) { r, _ -> if (r.text.isBlank()) "no answer" else null }
    }

    @Test fun twentyThousandRequestsOfAWorkingDay() = runBlocking<Unit> {
        // It clears the app's records and settings: on a simulated Android or an emulator only, never on somebody's phone.
        org.junit.Assume.assumeTrue("not on a real phone", simulated || emulator)
        graph.repo.wipe(); graph.settings.clear(); graph.settings.update { it.copy(phoneActions = true) }
        val people = listOf(ContactEntry("Papa", listOf("+911111111111")), ContactEntry("Sharma Ji", listOf("+913333333333")), ContactEntry("Verma Traders", listOf("+915555555555")),
            ContactEntry("Amit Kumar", listOf("+917777777777")), ContactEntry("Amit Singh", listOf("+918888888888")), ContactEntry("Pooja", listOf("+919999999999")))
        graph.deviceAgent.contacts = object : ContactsSource { override fun allowed() = true; override fun all() = people }
        graph.deviceAgent.dialer = object : PhoneDialer { override fun allowed() = true; override fun call(number: String): Boolean { dialled += number; return true } }
        graph.deviceAgent.messages = object : MessageSource { override fun allowed() = true; override fun recent() = emptyList<IncomingMessage>(); override fun reply(message: IncomingMessage, text: String) = true }
        graph.deviceAgent.mail = object : MailComposer {
            override fun compose(to: String, subject: String, body: String) = true
            override fun message(number: String, text: String, sms: Boolean): String { written += "$number|$text"; return "WhatsApp" }
        }
        graph.quickAgent.phone = object : PhoneControl {
            override fun locked() = false
            override fun battery() = 64 to true
            override fun torch(on: Boolean) = did.add("torch $on")
            override fun volume(change: QuickCommand.Volume.Change) = did.add("volume $change")
            override fun media(key: QuickCommand.Media.Key) = did.add("media $key")
            override fun alarm(hour: Int, minute: Int) = did.add("alarm $hour:$minute")
            override fun timer(seconds: Int) = did.add("timer $seconds")
            override fun apps() = listOf("WhatsApp", "Camera", "Chrome", "Maps", "Gmail", "Settings", "Calculator", "Photos", "Clock", "YouTube", "Rapido", "Ola", "Uber", "Zomato", "Amazon", "Play Store")
            override fun open(app: String) = did.add("open $app")
            override fun navigate(place: String) = did.add("navigate $place")
            override fun search(query: String) = did.add("search $query")
            override fun play(query: String, app: String) = did.add("play $query|$app")
            override fun news() = did.add("news")
            override fun panel(which: QuickCommand.Panel.Which) = did.add("panel $which")
            override fun camera(video: Boolean) = did.add("camera $video")
        }
        build()
        sweep(conversation = false)
        // The same requests again as one long conversation: nothing is reset between them, and before every third one a
        // question of the assistant's is left open ("who is boss?", "what shall I write?"), as happens in real use.
        sweep(conversation = true)
    }

    private suspend fun sweep(conversation: Boolean) {
        val opens = listOf("call boss", "Rahul ko phone lagao", "Suresh ko mail karo ki quotation bhej do", "message Mohan that the order is ready", "मोहन को मैसेज करो", "call Amit", "Pooja को मैसेज करो", "boss ko call karo")
        suspend fun plan() { for (s in listOf("आज बैंक जाना है", "आज supplier का payment करना है", "आज शाम 5 बजे Sharma ji से मिलना है", "आज गोदाम का stock check करना है")) graph.assistant.handle(s, viaVoice = true, now = at) }

        val failed = LinkedHashMap<String, ArrayList<String>>(); val total = LinkedHashMap<String, Int>(); val times = ArrayList<Long>(); val threw = ArrayList<String>()
        var slowest = 0L to ""
        for ((i, c) in cases.withIndex()) {
            total[c.group] = (total[c.group] ?: 0) + 1
            if (c.fresh || i % 150 == 0) graph.repo.wipe()
            if (c.group == "what is planned") { graph.repo.wipe(); plan() }
            if (!conversation) graph.cancelQuestions()
            else if (i % 3 == 0) graph.assistant.handle(opens[(i / 3) % opens.size], viaVoice = true, now = at)
            val s0 = Snap(did.size, dialled.size, written.size)
            val t0 = System.nanoTime()
            val why = try {
                val r = graph.assistant.handle(c.said, viaVoice = true, now = at)
                val ms = (System.nanoTime() - t0) / 1_000_000; times += ms; if (ms > slowest.first) slowest = ms to c.said.take(40)
                c.check(r, s0) ?: (if (conversation && c.group !in setOf("calls", "messages", "anything at all") && r.text.contains("contacts")) "answered about contacts: ${r.text.take(60)}" else null) ?: if (c.byRules && !(CommandRules.recognises(c.said, at) || SeveralRequests.split(c.said, at) != null)) "on the phone this waits for the language model" else null
            } catch (e: Throwable) { threw += "${c.said.take(60)} -> $e"; "threw $e" }
            if (why != null) failed.getOrPut(c.group) { ArrayList() } += "\"${c.said.take(70)}\" -> $why"
            if (did.size > 5_000) { did.clear(); dialled.clear(); written.clear() }
        }
        times.sort()
        val bad = failed.values.sumOf { it.size }
        val report = StringBuilder("SWEEP ${if (conversation) "as one conversation" else "one by one"}: ${cases.size} requests, ${cases.size - bad} right, $bad wrong (${"%.2f".format(100.0 * (cases.size - bad) / cases.size)}%), ${threw.size} crashed\n")
        report.append("SWEEP time for one request: median ${times[times.size / 2]} ms, 95 in 100 within ${times[times.size * 95 / 100]} ms, slowest ${slowest.first} ms (${slowest.second})\n")
        for ((g, n) in total) { val f = failed[g].orEmpty(); report.append("SWEEP $g: ${n - f.size} of $n\n"); f.take(4).forEach { report.append("SWEEP      $it\n") } }
        report.lines().filter { it.isNotBlank() }.forEach { android.util.Log.i("SWEEP", it) }
        if (simulated) runCatching { File("build/reports").mkdirs(); File("build/reports/scenario-sweep.txt").writeText(report.toString() + "\n" + failed.entries.joinToString("\n") { (g, f) -> "== $g\n" + f.joinToString("\n") }) }
        println(report)
        graph.cancelQuestions()
        assertTrue("requests crashed: ${threw.take(5)}", threw.isEmpty())
        assertTrue("at least fifty thousand requests", cases.size >= 50_000)
        assertTrue("a request took ${slowest.first} ms: ${slowest.second}", slowest.first < 5_000)
        assertTrue("only ${cases.size - bad} of ${cases.size} right; see build/reports/scenario-sweep.txt", (cases.size - bad) * 1000L >= cases.size * 995L)
    }
}
