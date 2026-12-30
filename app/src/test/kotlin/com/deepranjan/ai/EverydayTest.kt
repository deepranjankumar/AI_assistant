package com.deepranjan.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.agent.PhoneControl
import com.deepranjan.ai.ai.AssistantReply
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.voice.VoiceTurn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EverydayTest {
    private val graph get() = testApp().graph
    private val did = ArrayList<String>()
    private var isLocked = false
    private lateinit var real: PhoneControl

    @Before fun reset() = runBlocking {
        graph.repo.wipe(); graph.settings.clear(); graph.cancelQuestions(); did.clear()
        real = graph.quickAgent.phone
        graph.quickAgent.phone = object : PhoneControl {
            override fun locked() = isLocked
            override fun battery() = 64 to true
            override fun torch(on: Boolean) = did.add("torch $on")
            override fun volume(change: QuickCommand.Volume.Change) = did.add("volume $change")
            override fun media(key: QuickCommand.Media.Key) = did.add("media $key")
            override fun alarm(hour: Int, minute: Int) = did.add("alarm $hour:$minute")
            override fun timer(seconds: Int) = did.add("timer $seconds")
            override fun apps() = listOf("WhatsApp", "Camera", "Rapido")
            override fun open(app: String) = did.add("open $app")
            override fun navigate(place: String) = did.add("navigate $place")
            override fun search(query: String) = did.add("search $query")
            override fun play(query: String, app: String) = did.add("play $query|$app")
            override fun news() = did.add("news")
            override fun panel(which: QuickCommand.Panel.Which) = did.add("panel $which")
            override fun camera(video: Boolean) = did.add("camera $video")
        }
    }
    @After fun restore() { graph.quickAgent.phone = real; graph.deviceAgent.locked = { false } }

    private fun say(t: String) = runBlocking { graph.assistant.handle(t, viaVoice = true, now = NOW) }

    @Test fun everydayRequestsAreDoneAndAnsweredWithoutAModel() {
        assertEquals("It is 8:00 AM.", say("कितने बजे हैं").text); assertTrue(say("battery kitni hai").speechHi.contains("64 प्रतिशत"))
        say("टॉर्च जला दो"); say("सुबह 6 बजे का अलार्म लगा दो"); say("5 मिनट का टाइमर लगाओ")
        assertEquals(listOf("torch true", "alarm 6:0", "timer 300"), did)
        assertTrue("nothing became a task", runBlocking { graph.repo.allTasks().isEmpty() && graph.repo.allReminders().isEmpty() })
    }

    @Test fun sumsAreAnsweredAtOnceAndSeveralDictatedItemsAreAllSaved() = runBlocking<Unit> {
        assertEquals("GST at 18% on 45,000 is 8,100. Total 53,100.", say("पैंतालीस हज़ार पर अठारह प्रतिशत जीएसटी कितना होगा").text)
        assertEquals("typed too", "15% of 2,00,000 is 30,000.", graph.assistant.handle("2 lakh ka 15 percent", viaVoice = false, now = NOW).text)
        assertTrue("a sum is not a task", graph.repo.allTasks().isEmpty())
        val r = say("कल बैंक जाना है और परसों 5 बजे Verma से मिलना है")
        assertEquals(listOf("बैंक जाना है"), graph.repo.allTasks().map { it.title })
        assertEquals(1, graph.repo.allMeetings().size)
        assertTrue(r.text, r.text.lines().size == 2)
        // A plan that contains numbers stays a plan.
        say("Friday ko Gupta ko 18 percent GST ka bill bhejna hai"); assertEquals(2, graph.repo.allTasks().size)
    }

    @Test fun musicARideTheNewsAndLiveFactsGoToTheAppThatDoesThem() = runBlocking<Unit> {
        assertTrue("off until phone actions are allowed", say("book rapido").text.contains("switched off")); assertTrue(did.isEmpty())
        graph.settings.update { it.copy(phoneActions = true) }
        assertTrue(say("रैपिडो बुक करो").text.contains("confirm the ride there")); say("ola bulao").let { assertTrue(it.text, it.text.contains("could not find Ola")) }
        say("अरिजीत के गाने बजाओ"); say("आज की टॉप न्यूज़"); say("आज सोने का भाव क्या है"); say("wifi on karo"); say("फोटो खींचो")
        assertEquals(listOf("open Rapido", "play अरिजीत|", "news", "search आज सोने का भाव क्या है", "panel WIFI", "camera false"), did)
        isLocked = true; did.clear(); assertTrue(say("book rapido").text.contains("Unlock")); assertTrue(did.isEmpty())
    }

    @Test fun whenIsAskedAndTheAnswerCompletesTheRequest() {
        val q = say("अलार्म लगा दो"); assertTrue(q.needsConfirmation && q.wantsWords)
        say("सुबह सात बजे"); assertEquals(listOf("alarm 7:0"), did)
        say("start timer"); assertFalse(say("नहीं").needsConfirmation); assertEquals(1, did.size)
    }

    @Test fun otherAppsOpenOnlyWhenAllowedAndUnlocked() = runBlocking {
        assertTrue(say("open whatsapp").text.contains("switched off")); assertTrue(did.isEmpty())
        graph.settings.update { it.copy(phoneActions = true) }
        isLocked = true; assertTrue(say("open whatsapp").text.contains("Unlock")); assertTrue(did.isEmpty())
        isLocked = false; assertTrue(say("व्हाट्सऐप खोलो").endsTurn); assertEquals(listOf("open WhatsApp"), did)
    }

    @Test fun onALockedPhoneMessagesStayPrivate() = runBlocking {
        graph.settings.update { it.copy(phoneActions = true) }; graph.deviceAgent.locked = { true }
        assertTrue(say("read my last message").text.startsWith("Unlock the phone"))
        assertTrue(say("reply him that yes").text.startsWith("Unlock the phone"))
        graph.settings.update { it.copy(assistWhenLocked = true) }
        assertFalse(say("read my last message").text.startsWith("Unlock the phone"))
    }

    @Test fun afterAnAnswerTheNextRequestNeedsNoButtonAndSilenceEndsIt() = runBlocking {
        val heard = ArrayDeque(listOf("one", "two", "thanks")); val asked = ArrayList<VoiceTurn.For>(); val handled = ArrayList<String>()
        fun turn(follow: Boolean) = VoiceTurn(listen = { asked += it; heard.removeFirstOrNull() ?: "" }, speak = {}, cancelPending = {}, followUps = follow,
            handle = { said, _ -> handled += said; AssistantReply(said, said, endsTurn = said == "thanks") })
        assertEquals("thanks", turn(true).run().heard); assertEquals(listOf("one", "two", "thanks"), handled)
        assertEquals(listOf(VoiceTurn.For.REQUEST, VoiceTurn.For.FOLLOW_UP, VoiceTurn.For.FOLLOW_UP), asked)
        assertEquals("the last answer stays on screen", "four", turn(true).run("four").answer)
        handled.clear(); turn(false).run("five"); assertEquals(listOf("five"), handled)
    }
}
