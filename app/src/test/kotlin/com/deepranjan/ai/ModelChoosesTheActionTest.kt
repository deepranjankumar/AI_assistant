package com.deepranjan.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.agent.ContactsSource
import com.deepranjan.ai.agent.PhoneControl
import com.deepranjan.ai.agent.PhoneDialer
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.agent.Tools
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmResult
import com.deepranjan.ai.core.llm.Prompts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A request worded in a way no rule knows is still carried out: the model is shown what the phone can do and
 * names the action. The model here is a stand-in that gives the reply a test hands it; what is tested is that the
 * assistant shows the model the actions and does what it names. How well a real model chooses is measured on
 * the phone (docs/TESTING.md).
 */
@RunWith(AndroidJUnit4::class)
class ModelChoosesTheActionTest {
    private val graph get() = testApp().graph
    private val did = ArrayList<String>()
    private val asked = ArrayList<LlmRequest>()
    private var modelSays = ""
    private var planSays = ""
    private var nextAlarmAt: java.time.LocalTime? = null
    private lateinit var realPhone: PhoneControl
    private lateinit var realContacts: ContactsSource
    private lateinit var realDialer: PhoneDialer

    @Before fun reset() = runBlocking {
        graph.repo.wipe(); graph.settings.clear(); graph.cancelQuestions(); did.clear(); asked.clear()
        graph.settings.update { it.copy(phoneActions = true) }
        realPhone = graph.quickAgent.phone; realContacts = graph.deviceAgent.contacts; realDialer = graph.deviceAgent.dialer
        graph.quickAgent.phone = object : PhoneControl {
            override fun locked() = false
            override fun battery() = 64 to true
            override fun torch(on: Boolean) = did.add("torch $on")
            override fun volume(change: QuickCommand.Volume.Change) = did.add("volume $change")
            override fun media(key: QuickCommand.Media.Key) = did.add("media $key")
            override fun alarm(hour: Int, minute: Int) = did.add("alarm $hour:$minute")
            override fun alarmOff(hour: Int?, minute: Int?) = did.add("alarm off $hour:$minute")
            override fun nextAlarm() = nextAlarmAt
            override fun timer(seconds: Int) = did.add("timer $seconds")
            override fun apps() = listOf("WhatsApp", "YouTube", "Rapido")
            override fun open(app: String) = did.add("open $app")
            override fun navigate(place: String) = did.add("navigate $place")
            override fun search(query: String) = did.add("search $query")
            override fun play(query: String, app: String) = did.add("play $query|$app")
        }
        graph.deviceAgent.contacts = object : ContactsSource { override fun allowed() = true; override fun all() = listOf(ContactEntry("Sharma Ji", listOf("+913333333333"))) }
        graph.deviceAgent.dialer = object : PhoneDialer { override fun allowed() = true; override fun call(number: String) = did.add("call $number") }
        graph.ai.standIn = object : LlmEngine {
            override val contextSize = 4096
            override fun countTokens(text: String) = text.length / 4
            override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult {
                asked += request
                val says = if (request.jsonSchema == Prompts.goalPlanSchema) planSays else modelSays
                onToken?.invoke(says); return LlmResult(says)
            }
            override fun cancel() {}
        }
    }
    @After fun restore() { graph.ai.standIn = null; graph.quickAgent.phone = realPhone; graph.deviceAgent.contacts = realContacts; graph.deviceAgent.dialer = realDialer; graph.cancelQuestions() }

    private val spoken = ArrayList<String>()
    private fun say(words: String, model: String) = runBlocking { modelSays = model; spoken.clear(); graph.assistant.handle(words, viaVoice = true, now = NOW, onSentence = { spoken += it }) }
    private val route get() = graph.assistant.lastRoute

    @Test fun aRequestNoRuleKnowsIsDoneByTheActionTheModelNames() {
        val r = say("यार यहाँ कुछ दिख नहीं रहा ज़रा उजाला कर", """{"do":"torch","on":"true"}""")
        assertEquals(route, "action chosen by the model: torch", route)
        assertEquals(listOf("torch true"), did); assertEquals("टॉर्च जला दी।", r.speechHi)
        assertTrue("nothing of the action itself is read out", spoken.isEmpty())
        // The model was shown everything the phone can do, and may answer in words or with an action.
        val request = asked.last()
        assertTrue(request.messages.first().content.contains(Tools.forModel()))
        assertEquals(Prompts.voiceReplyOrActionSchema, request.jsonSchema)
    }

    @Test fun whateverTheModelNamesIsCarriedOutTheSameWayARuleWouldHaveDoneIt() {
        say("वो वीडियो वाला खोल दे जिसमें सब देखते हैं", """{"do":"open_app","name":"YouTube"}""")
        say("कुछ पुराने किशोर के नग़मे सुनवा दे", """```json
{"do":"play","query":"Kishore Kumar old songs","app":""}
```""")
        say("मुझे भोर में साढ़े पाँच उठा देना", """{"do":"alarm","time":"05:30"}""")
        say("स्टेशन तक कैसे पहुँचूँ ज़रा दिखा", """{"do":"navigate","place":"railway station"}""")
        assertEquals(listOf("open YouTube", "play Kishore Kumar old songs|", "alarm 5:30", "navigate railway station"), did)
    }

    @Test fun aQuestionIsStillAnsweredInWords() {
        val r = say("ऑस्ट्रेलिया की राजधानी कौन सी है", """{"speech_hi":"ऑस्ट्रेलिया की राजधानी कैनबरा है।"}""")
        assertEquals("ऑस्ट्रेलिया की राजधानी कैनबरा है।", r.speechHi); assertTrue(route, !route.startsWith("action chosen"))
        assertEquals("spoken sentence by sentence while it is written", listOf("ऑस्ट्रेलिया की राजधानी कैनबरा है।"), spoken)
        assertTrue(did.isEmpty())
    }

    @Test fun aCallIsPlacedAtOnceHoweverItWasWorded() {
        // Asked for by the user: "call him" must call, not ask to confirm.
        val r = say("शर्मा जी से ज़रा बात करवा दो", """{"do":"call","who":"Sharma ji"}""")
        assertEquals(r.text + " / " + route, listOf("call +913333333333"), did)
        assertTrue(r.text, !r.needsConfirmation)
    }

    @Test fun anActionThePhoneDoesNotHaveDoesNothing() {
        val r = say("इस कमरे को ठंडा कर दे भाई बहुत गर्मी लग रही", """{"do":"cool_room","degrees":"22"}""")
        assertTrue(did.isEmpty()); assertTrue(r.text, r.text.startsWith("I could not work out what to do"))
    }

    @Test fun somethingToKeepThatTheModelChoseIsSaved() = runBlocking<Unit> {
        val r = say("Verma वाला पैंतालीस दिन में पैसा चुकाता है ये दिमाग में रखियो", """{"do":"remember","fact":"Verma pays in 45 days"}""")
        if (route.startsWith("action chosen by the model")) assertTrue(r.text, r.text.contains("Verma pays in 45 days"))
        assertTrue(graph.repo.allMemories().any { it.item.text.contains("Verma") })
    }

    @Test fun somethingThatHasToBeDoneIsNotedUnlessTheModelSeesSomethingToDoOnThePhone() = runBlocking<Unit> {
        // The rules alone noted this as a task. The model is asked first now, and it names the phone's own setting.
        var r = say("bluetooth chalu karna hai", """{"do":"settings","which":"bluetooth"}""")
        assertEquals(route, "action chosen by the model: settings", route)
        assertTrue("no task was noted", graph.repo.allTasks().isEmpty())
        // Work for the user: the model names the same kind of note, and it is taken in the user's own words.
        r = say("supplier ko payment karna hai", """{"do":"task","title":"Pay the supplier","date":"","time":""}""")
        assertTrue(route, route.startsWith("work to note, by its wording"))
        assertEquals(listOf("Supplier ko payment karna hai"), graph.repo.allTasks().map { it.title })
        // The model only talks: nothing of that is said, and the note is not lost.
        r = say("बैंक जाना है", """{"speech_hi":"ठीक है, मैं याद रखूँगा कि आपको बैंक जाना है।"}""")
        assertTrue(route, route.startsWith("work to note, by its wording"))
        assertTrue(graph.repo.allTasks().any { it.title == "बैंक जाना है" })
        assertTrue("the model's promise is not spoken: $spoken", spoken.none { it.contains("याद रखूँगा") }); assertTrue(r.speechHi, !r.speechHi.contains("याद रखूँगा"))
        // Said with its day it is certain, and the model is not asked at all.
        val before = asked.size
        say("कल बैंक जाना है", "")
        assertEquals(before, asked.size); assertEquals(route, "understood by its wording as ADD_TASK", route)
    }

    @Test fun aRoadmapAskedForIsKeptAsAGoalWithItsSteps() = runBlocking<Unit> {
        // Asked for by the user: "OS का roadmap GPT से बनाओ और वो मेरे goal में set हो जाए".
        planSays = """{"title":"Operating system roadmap","steps":[{"step":"Learn C and computer architecture","weeks":4},{"step":"Write a bootloader","weeks":2},{"step":"Build a simple kernel","weeks":6}],"speech_hi":"पहले C और computer architecture सीखिए।"}"""
        val r = say("मेरे को ऑपरेटिंग सिस्टम का अच्छा खासा रोड मैप गपीटी से तैयार करो और वो मेरे गोल में सेट हो जाए", """{"do":"goal_plan","goal":"operating system roadmap"}""")
        assertEquals(route, "action chosen by the model: goal_plan", route)
        assertEquals(graph.repo.allGoals().map { it.title }.toString(), 1, graph.repo.allGoals().size)
        val goal = graph.repo.allGoals().single()
        assertEquals("Operating system roadmap", goal.title)
        val tasks = graph.repo.allTasks().filter { it.goalId == goal.id }.sortedBy { it.plannedFor }
        assertEquals(listOf("Learn C and computer architecture", "Write a bootloader", "Build a simple kernel"), tasks.map { it.title })
        assertEquals(NOW.toLocalDate().plusWeeks(12), goal.targetDate)
        assertTrue(r.speechHi, r.speechHi.contains("3 कदम"))
    }

    @Test fun aRequestWithConsequencesIsReadByTheModelNotTheRules() {
        // Reported: "5 बजे का अलार्म बंद कर दो" set an alarm, because the rules saw "alarm" and "5 बजे" and not "बंद".
        // Which 5 o'clock: the one that is set (here the evening one); with "शाम" said, the evening one whatever the model wrote.
        nextAlarmAt = java.time.LocalTime.of(17, 0)
        say("5 बजे का अलार्म बंद कर दो", """{"do":"alarm","time":"05:00","on":"false"}""")
        assertEquals(route, listOf("alarm off 17:0"), did)
        did.clear(); nextAlarmAt = java.time.LocalTime.of(5, 0)
        say("5 बजे का अलार्म बंद कर दो", """{"do":"alarm","time":"05:00","on":"false"}""")
        assertEquals(listOf("alarm off 5:0"), did)
        did.clear()
        say("शाम 5 बजे वाला अलार्म बंद कर दो", """{"do":"alarm","time":"05:00","on":"false"}""")
        assertEquals(listOf("alarm off 17:0"), did)
        // What does no harm is still done by the rules at once, without the model.
        did.clear(); val before = asked.size
        say("टॉर्च बंद करो", "")
        assertEquals(listOf("torch false"), did); assertEquals(before, asked.size)
    }

    @Test fun aTypedRequestIsCarriedOutTheSameWay() {
        val r = runBlocking { modelSays = """{"do":"open_app","name":"Rapido"}"""; graph.assistant.handle("bring up whatever I use for two-wheeler trips", viaVoice = false, now = NOW) }
        assertEquals(r.text + " / " + route, listOf("open Rapido"), did)
        assertEquals(Prompts.replyOrActionSchema, asked.last().jsonSchema)
        assertTrue(asked.last().messages.first().content.contains(Tools.forModel()))
    }
}
