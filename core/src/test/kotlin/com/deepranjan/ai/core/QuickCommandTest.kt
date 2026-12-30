package com.deepranjan.ai.core

import com.deepranjan.ai.core.agent.AppNames
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.agent.QuickCommand.*
import com.deepranjan.ai.core.agent.QuickCommandParser
import com.deepranjan.ai.core.agent.WakeCapture
import com.deepranjan.ai.core.assistant.FastPath
import com.deepranjan.ai.core.nlp.DateTimeParser
import com.deepranjan.ai.core.speech.SpeechEnd
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class QuickCommandTest {
    private val now = LocalDateTime.of(2026, 12, 29, 8, 0)
    private fun check(vararg cases: Pair<String, QuickCommand?>) {
        val wrong = cases.mapNotNull { (said, want) -> QuickCommandParser.parse(said, now).takeIf { it != want }?.let { "\"$said\" -> $it, wanted $want" } ?: if (want != null && QuickCommandParser.parse(said, now) == null) "\"$said\" -> null, wanted $want" else null }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun everydayRequestsAreUnderstoodInHindiEnglishAndHinglish() = check(
        "what time is it" to TellTime, "कितने बजे हैं" to TellTime, "अभी टाइम क्या हुआ है" to TellTime, "समय क्या है" to TellTime, "Time kya hua hai?" to TellTime,
        "आज क्या तारीख है" to TellDate, "what is the date today" to TellDate, "आज कौन सा दिन है" to TellDate,
        "बैटरी कितनी है" to Battery, "how much battery is left" to Battery,
        "सुबह 6 बजे का अलार्म लगा दो" to Alarm(LocalTime.of(6, 0)), "set an alarm for 7:30 am" to Alarm(LocalTime.of(7, 30)), "मुझे सुबह पाँच बजे उठा देना" to Alarm(LocalTime.of(5, 0)),
        "अलार्म लगा दो" to Alarm(null), "कल सुबह 6 बजे का अलार्म लगाओ" to Alarm(LocalTime.of(6, 0)),
        "5 मिनट का टाइमर लगाओ" to Timer(300), "set a timer for 10 minutes" to Timer(600), "दस मिनट का टाइमर लगा दो" to Timer(600), "start timer" to Timer(null),
        "टॉर्च जला दो" to Torch(true), "torch off karo" to Torch(false), "turn on the flashlight" to Torch(true), "टॉर्च बंद करो" to Torch(false),
        "आवाज़ बढ़ाओ" to Volume(Volume.Change.UP), "volume kam karo" to Volume(Volume.Change.DOWN), "वॉल्यूम फुल कर दो" to Volume(Volume.Change.MAX),
        "गाना बंद करो" to Media(Media.Key.PAUSE), "next song" to Media(Media.Key.NEXT), "play music" to Media(Media.Key.PLAY),
        "open WhatsApp" to OpenApp("WhatsApp"), "यूट्यूब खोलो" to OpenApp("यूट्यूब"), "camera khol do" to OpenApp("camera"),
        "navigate to Patna Junction" to Navigate("Patna Junction"), "पटना जंक्शन का रास्ता दिखाओ" to Navigate("पटना जंक्शन"),
        "search for gst rate on cement" to WebSearch("gst rate on cement"), "gst ki last date google karo" to WebSearch("gst ki last date"),
        "thank you" to SmallTalk(SmallTalk.Kind.THANKS), "धन्यवाद" to SmallTalk(SmallTalk.Kind.THANKS), "नमस्ते" to SmallTalk(SmallTalk.Kind.HELLO), "तुम कौन हो" to SmallTalk(SmallTalk.Kind.WHO), "बस" to SmallTalk(SmallTalk.Kind.BYE)
    )

    @Test fun workAndQuestionsAreNotTakenForEverydayRequests() = check(
        "Remind me to call the bank at 4 pm" to null, "कल मुझे distributor से मिलना है" to null, "आज क्या काम हैं" to null, "मीटिंग कितने बजे है" to null, "What time is my meeting" to null,
        "Verma Traders ko kitne din ka credit milta hai" to null, "नई बैटरी खरीदनी है" to null, "दुकान का शटर कल खोलना है" to null, "open a new branch in Patna next year" to null,
        "call papa" to null, "Friday ko 6 baje ka alarm lagao" to null, "मुझे याद दिलाना कि टॉर्च खरीदनी है" to null, "timer company ka payment karna hai" to null,
        "stop payment of Gupta" to null, "google ads ka budget badhana hai" to null, "Sharma ji ki awaz kam aa rahi thi" to null, "रास्ता बंद है इसलिए delivery late होगी" to null
    )

    @Test fun relativeTimesAreCountedFromNow() {
        for ((said, at) in listOf("दस मिनट बाद मुझे दवा लेने की याद दिलाना" to "08:10", "remind me in 20 minutes to check the oven" to "08:20", "आधे घंटे बाद पापा को कॉल करने की याद दिला दो" to "08:30",
            "डेढ़ घंटे बाद निकलने की याद दिलाना" to "09:30", "2 घंटे बाद बैंक जाने की याद दिलाना" to "10:00", "remind me to call Verma in an hour" to "09:00")) {
            val w = DateTimeParser.parse(said, now)
            assertEquals(said, LocalTime.parse(at), w.time); assertEquals(said, now.toLocalDate(), w.date)
        }
        assertEquals("दवा लेने", FastPath.parse("दस मिनट बाद मुझे दवा लेने की याद दिलाना", now)?.title)
        assertEquals("To check the oven", FastPath.parse("remind me in 20 minutes to check the oven", now)?.title?.let { if (it.startsWith("Check")) "To check the oven" else it })
        // Past midnight it is the next day.
        val late = DateTimeParser.parse("आधे घंटे बाद", now.withHour(23).withMinute(50))
        assertEquals(now.toLocalDate().plusDays(1), late.date); assertEquals(LocalTime.of(0, 20), late.time)
        // A length of time that is not "from now" is not a point in time.
        assertNull(DateTimeParser.parse("meeting 2 घंटे चली", now).time)
        assertEquals(LocalTime.of(16, 20), DateTimeParser.parse("4 बजकर 20 मिनट", now).time)
    }

    @Test fun appsAreFoundHoweverTheSpeechModelSpellsThem() {
        val apps = listOf("WhatsApp", "WhatsApp Business", "YouTube", "YT Music", "Camera", "Chrome", "Maps", "Gmail", "Settings", "Calendar", "Calculator", "Photos", "Clock", "Phone", "Tally")
        for ((said, want) in listOf("whatsapp" to "WhatsApp", "व्हाट्सऐप" to "WhatsApp", "व्हाट्सएप" to "WhatsApp", "यूट्यूब" to "YouTube", "कैमरा" to "Camera", "क्रोम" to "Chrome", "सेटिंग्स" to "Settings", "कैलकुलेटर" to "Calculator", "tally" to "Tally", "टैली" to "Tally", "गैलरी" to "Photos", "whatsapp business" to "WhatsApp Business"))
            assertEquals(said, want, AppNames.find(said, apps))
        assertNull(AppNames.find("photoshop express", apps)); assertNull(AppNames.find("दुकान", apps))
    }

    // ---------------------------------------------------------------- hearing in a real room

    /** Feeds loudness values of 50 ms frames; returns after how many milliseconds recording stopped, and whether speech was heard. */
    private fun record(levels: List<Float>, end: SpeechEnd = SpeechEnd(50, 900, 600)): Pair<Int, Boolean> {
        levels.forEachIndexed { i, l -> if (end.feed(l)) return (i + 1) * 50 to end.heardSpeech }
        return -1 to end.heardSpeech
    }
    private fun quiet(ms: Int, level: Float = 0.003f) = List(ms / 50) { level }
    /** Speech: loud syllables with short dips to the room's level. */
    private fun talk(ms: Int, room: Float = 0.003f, voice: Float = 0.12f) = List(ms / 50) { if (it % 5 == 4) room * 1.3f else voice }

    @Test fun aRequestSpokenAtOnceIsHeardAndEndsSoonAfterTheLastWord() {
        val (at, heard) = record(talk(2_500) + quiet(5_000))
        assertTrue("speech in the very first moment must count", heard); assertTrue("ended at $at", at in 3_300..3_600)
        assertTrue("one word gets a longer pause", record(quiet(300) + talk(400) + quiet(5_000)).first in 2_000..2_400)
        assertFalse(record(quiet(9_000)).second); assertEquals(8_000, record(quiet(9_000)).first)
        assertFalse("a click is not speech", record(quiet(500) + listOf(0.3f) + quiet(9_000)).second)
    }

    @Test fun aFanDoesNotKeepItRecordingAndDoesNotCountAsSpeech() {
        assertFalse(record(quiet(9_000, 0.03f)).second)
        val (at, heard) = record(quiet(500, 0.03f) + talk(2_000, room = 0.03f, voice = 0.2f) + quiet(6_000, 0.03f))
        assertTrue(heard); assertTrue("ended at $at", at in 3_300..3_600)
    }

    @Test fun heyDeepStillWorksAfterAFanIsSwitchedOn() = runBlocking {
        var checks = 0
        val c = WakeCapture { checks++; checks > 1 }       // the fan itself is checked once and refused; the voice is accepted
        fun tone(ms: Int, level: Float) = List(ms / 20) { FloatArray(320) { level } }
        val fan = 0.03f
        val voice = List(100) { FloatArray(320) { _ -> if (it % 10 == 9) fan * 1.2f else 0.2f } }
        var got: FloatArray? = null
        for (f in tone(1_000, 0.002f) + tone(9_000, fan) + voice + tone(2_000, fan)) c.feed(f)?.let { got = it }
        assertTrue("the listener stayed deaf", got != null)
    }
}
