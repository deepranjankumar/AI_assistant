package com.deepranjan.ai.core

import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.agent.Tools
import com.deepranjan.ai.core.assistant.IntentType
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.Prompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

/** The model is shown what the phone can do and names an action; no test here depends on how a request is worded. */
class ToolsTest {
    private val now = LocalDateTime.of(2026, 12, 31, 8, 0)
    private fun chosen(json: String, said: String = "") = Tools.chosen(JsonTools.firstObject(json)!!, said, now)
    private fun quick(json: String, said: String = "") = (chosen(json, said) as Tools.Chosen.Quick).command
    private fun device(json: String, said: String = "") = (chosen(json, said) as Tools.Chosen.Device).command

    @Test fun everyActionIsShownToTheModelInTheFormItAnswersIn() {
        val shown = Tools.forModel().lines()
        assertEquals(Tools.all.size, shown.size)
        for ((tool, line) in Tools.all.zip(shown)) {
            assertTrue(line, line.startsWith("""{"do":"${tool.name}""""))
            // What the model is shown is itself an answer the phone understands as that action.
            assertEquals(line, tool.name, Tools.named(JsonTools.firstObject(line.substringBefore(" - "))!!))
            for ((field, _) in tool.fields) assertTrue("$field in $line", line.contains("\"$field\":"))
        }
        assertEquals("no action is listed twice", Tools.all.size, Tools.all.map { it.name }.toSet().size)
    }

    @Test fun everyActionHasAnExampleThatThePhoneCarriesOutAsThatAction() {
        for (tool in Tools.all) {
            assertTrue("${tool.name} has no example", tool.examples.isNotEmpty())
            for ((said, reply) in tool.examples) {
                val o = JsonTools.firstObject(reply)
                assertNotNull("$reply is not a reply", o)
                assertEquals(reply, tool.name, Tools.named(o!!))
                assertNotNull("\"$said\" -> $reply gives nothing to carry out", Tools.chosen(o, said, now))
                // An example only uses the details its action has.
                for (key in o.keys) assertTrue("$key in $reply", key == "do" || tool.fields.any { it.first == key })
                assertTrue(Tools.forModel().contains("\"$said\" -> $reply"))
            }
        }
        // Both ways of a detail that is yes or no are shown: a small model that has only seen "true" answers "true".
        assertEquals(setOf(true, false), Tools.all.first { it.name == "torch" }.examples.map { (said, reply) -> (quick(reply, said) as QuickCommand.Torch).on }.toSet())
    }

    @Test fun theFormForAModelHeldToOneIsValidAndListsEveryAction() {
        val o = JsonTools.firstObject(Tools.schema)!!
        val names = o["properties"].toString()
        for (tool in Tools.all) { assertTrue(tool.name, names.contains("\"${tool.name}\"")); for ((f, _) in tool.fields) assertTrue(f, names.contains("\"$f\"")) }
        assertNotNull(JsonTools.firstObject(Prompts.voiceReplyOrActionSchema)); assertNotNull(JsonTools.firstObject(Prompts.replyOrActionSchema))
    }

    @Test fun theActionTheModelNamesBecomesTheCommandThePhoneCarriesOut() {
        assertEquals(QuickCommand.OpenApp("YouTube"), quick("""{"do":"open_app","name":"YouTube"}"""))
        assertEquals(QuickCommand.Play("Arijit Singh", "Spotify"), quick("""{"do":"play","query":"Arijit Singh","app":"Spotify"}"""))
        assertEquals(QuickCommand.Navigate("Patna Junction"), quick("""{"do":"navigate","place":"Patna Junction"}"""))
        assertEquals(QuickCommand.WebSearch("gold rate"), quick("""{"do":"web_search","query":"gold rate"}"""))
        assertEquals(QuickCommand.Alarm(LocalTime.of(6, 30)), quick("""{"do":"alarm","time":"06:30"}"""))
        assertEquals(QuickCommand.Alarm(LocalTime.of(6, 30)), quick("""{"do":"alarm","time":"6:30"}"""))
        assertEquals(QuickCommand.Timer(600), quick("""{"do":"timer","minutes":"10"}"""))
        assertEquals(QuickCommand.Timer(90), quick("""{"do":"timer","minutes":1.5}"""))
        assertEquals(QuickCommand.Torch(true), quick("""{"do":"torch","on":"true"}"""))
        assertEquals(QuickCommand.Torch(false), quick("""{"do":"torch","on":false}"""))
        assertEquals(QuickCommand.Volume(QuickCommand.Volume.Change.DOWN), quick("""{"do":"volume","change":"down"}"""))
        assertEquals(QuickCommand.Media(QuickCommand.Media.Key.NEXT), quick("""{"do":"media","key":"next"}"""))
        assertEquals(QuickCommand.Panel(QuickCommand.Panel.Which.WIFI), quick("""{"do":"settings","which":"wifi"}"""))
        assertEquals(QuickCommand.Photo(true), quick("""{"do":"camera","video":"true"}"""))
        // The news action asks the user's own question: "iPhone Pro Max का price" was once answered with the top ten news.
        assertEquals(Tools.Chosen.AskAi("com.google.android.apps.bard", "आईफोन प्रो मैक्स का क्या प्राइस है"),
            chosen("""{"do":"news"}""", "आईफोन प्रो मैक्स का क्या प्राइस है"))
        assertEquals(QuickCommand.Ride("Rapido"), quick("""{"do":"ride","service":"Rapido"}"""))
        assertEquals(QuickCommand.Ride("Rapido", "Meril", "Premium Height"), quick("""{"do":"ride","service":"Rapido","to":"Meril","from":"Premium Height"}"""))
        assertEquals(QuickCommand.Battery, quick("""{"do":"battery"}"""))
        assertEquals(DeviceCommand.Call("Sharma ji"), device("""{"do":"call","who":"Sharma ji"}"""))
        assertEquals(DeviceCommand.Message("Papa", "आ रहा हूँ", sms = false), device("""{"do":"message","who":"Papa","text":"आ रहा हूँ","app":"whatsapp"}"""))
        assertEquals(DeviceCommand.Message("Papa", "late", sms = true), device("""{"do":"message","who":"Papa","text":"late","app":"SMS"}"""))
        assertEquals(DeviceCommand.Email("Verma", "invoice"), device("""{"do":"email","who":"Verma","about":"invoice"}"""))
        assertEquals(DeviceCommand.ReadLastMessage, device("""{"do":"read_message"}"""))
    }

    @Test fun aReplyThatPutsTheActionsNameWhereDoBelongsIsStillThatAction() {
        assertEquals(QuickCommand.Volume(QuickCommand.Volume.Change.DOWN), quick("""{ "volume": "down" }"""))
        assertEquals(QuickCommand.OpenApp("Spotify"), quick("""{"open_app":{"name":"Spotify"}}"""))
        assertEquals("Verma 45 दिन में पेमेंट करता है", (chosen("""{ "remember": { "fact": "Verma 45 दिन में पेमेंट करता है" } }""") as Tools.Chosen.Record).intent.title)
        assertTrue(chosen("""{"news":""}""", "आज की खबरें") is Tools.Chosen.AskAi)
        assertNull("words with a stray field are words", Tools.named(JsonTools.firstObject("""{"speech_hi":"आज की ख़बरें नहीं देख सकता।","news":"x"}""")!!))
        assertNull("two actions at once are not guessed at", Tools.named(JsonTools.firstObject("""{"torch":"true","volume":"up"}""")!!))
    }

    @Test fun aDetailWithAFewAllowedValuesLeftOutByTheModelIsTheOneTheUserNamed() {
        // Measured on the phone: "Amit को SMS भेजो कि मीटिंग कल होगी" came back without the app.
        assertEquals(DeviceCommand.Message("Amit", "मीटिंग कल होगी", sms = true), device("""{"do":"message","who":"Amit","text":"मीटिंग कल होगी"}""", "Amit को SMS भेजो कि मीटिंग कल होगी"))
        assertEquals(DeviceCommand.Message("Amit", "मीटिंग कल होगी", sms = false), device("""{"do":"message","who":"Amit","text":"मीटिंग कल होगी"}""", "Amit को बता दो कि मीटिंग कल होगी"))
        // What the model wrote is taken first.
        assertEquals(DeviceCommand.Message("Amit", "sms mat karna", sms = false), device("""{"do":"message","who":"Amit","text":"sms mat karna","app":"whatsapp"}""", "Amit ko WhatsApp karo sms mat karna"))
        assertEquals(QuickCommand.Volume(QuickCommand.Volume.Change.MUTE), quick("""{"do":"volume","change":"silent"}""", "phone ko mute kar do"))
        assertEquals(QuickCommand.Panel(QuickCommand.Panel.Which.BLUETOOTH), quick("""{"do":"settings","which":"Bluetooth"}"""))
        // Nothing allowed was written or said: there is nothing to carry out.
        assertNull(chosen("""{"do":"volume","change":"somehow"}""", "आवाज़ का कुछ करो"))
    }

    @Test fun theTimeTheUserSaidWinsOverTheOneTheModelWrote() {
        assertEquals(QuickCommand.Alarm(LocalTime.of(5, 30)), quick("""{"do":"alarm","time":"08:00"}""", "मुझे सुबह साढ़े पाँच बजे उठा देना"))
        assertEquals(QuickCommand.Timer(1800), quick("""{"do":"timer","minutes":"8"}""", "आधे घंटे का टाइमर लगाओ"))
        assertEquals("nothing exact in the words: the model's", QuickCommand.Alarm(LocalTime.of(6, 45)), quick("""{"do":"alarm","time":"06:45"}""", "wake me before the sun is up"))
    }

    @Test fun somethingForTheUsersRecordsKeepsTheDayAndTimeTheySaid() {
        val task = (chosen("""{"do":"task","title":"Go to the bank","date":"","time":""}""", "कल बैंक का काम निपटाना है") as Tools.Chosen.Record).intent
        assertEquals(IntentType.ADD_TASK, task.type); assertEquals("Go to the bank", task.title); assertEquals(now.toLocalDate().plusDays(1), task.date)
        val meeting = (chosen("""{"do":"meeting","title":"Supplier review","person":"Verma","date":"2027-01-02","time":"17:00"}""", "2 जनवरी को शाम 5 बजे Verma के साथ बैठना है") as Tools.Chosen.Record).intent
        assertEquals(IntentType.ADD_MEETING, meeting.type); assertEquals("Verma", meeting.person); assertEquals(LocalTime.of(17, 0), meeting.time)
        assertEquals(IntentType.ADD_REMINDER, (chosen("""{"do":"reminder","title":"Medicine","time":"21:00"}""", "रात 9 बजे दवाई") as Tools.Chosen.Record).intent.type)
        val fact = (chosen("""{"do":"remember","fact":"Verma pays in 45 days"}""", "Verma 45 दिन में पेमेंट करता है") as Tools.Chosen.Record).intent
        assertEquals(IntentType.ADD_MEMORY, fact.type); assertEquals("Verma pays in 45 days", fact.title)
        assertEquals(IntentType.COMPLETE_TASK, (chosen("""{"do":"task_done","title":"bank"}""", "bank वाला निपट गया") as Tools.Chosen.Record).intent.type)
    }

    @Test fun anAnswerInWordsOrAnActionThatDoesNotExistIsNoAction() {
        assertNull(Tools.named(JsonTools.firstObject("""{"speech_hi":"भारत की राजधानी नई दिल्ली है।"}""")!!))
        assertNull(Tools.named(JsonTools.firstObject("""{"do":"answer","speech_hi":"ठीक है"}""")!!))
        assertNull(Tools.named(JsonTools.firstObject("""{"do":null,"speech_hi":"ठीक है"}""")!!))
        assertEquals("fly", Tools.named(JsonTools.firstObject("""{"do":"fly"}""")!!))
        assertNull("an action the phone does not have", chosen("""{"do":"fly"}"""))
        assertNull("a call with nobody named", chosen("""{"do":"call","who":""}"""))
        assertNull("an app with no name", chosen("""{"do":"open_app"}"""))
        assertNull(chosen("""{"do":"volume","change":"sideways"}"""))
    }

    @Test fun theInstructionsListTheActionsBeforeWhatChangesAndAreTheSameForEveryRequest() {
        val one = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, "(nothing that is saved is about this question)")
        val many = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now.plusHours(5), "TASKS\n- Call the bank\n- Pay Verma\nMEETINGS\n- 17:00 Supplier review")
        assertTrue(Prompts.fixedPart(one).contains(Tools.forModel()))
        assertEquals("what is kept by the model does not depend on the saved information", Prompts.fixedPart(one), Prompts.fixedPart(many))
        assertTrue(many.endsWith("END OF SAVED INFORMATION"))
        assertTrue("no line of the instructions is indented by accident", Prompts.fixedPart(many).lines().none { it.startsWith("        ") })
        val typed = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, "TASKS\n- Call the bank")
        assertTrue(Prompts.fixedPart(typed).contains(Tools.forModel())); assertEquals(Prompts.fixedPart(typed), Prompts.fixedPart(Prompts.chatSystem("Deepranjan", "दीपरंजन", now, "x")))
        val advice = Prompts.adviceSystem("Deepranjan", "दीपरंजन", now, "A\nB")
        assertTrue("advice is always words", !advice.contains("\"do\"")); assertEquals(Prompts.fixedPart(advice), Prompts.fixedPart(Prompts.adviceSystem("Deepranjan", "दीपरंजन", now, "x")))
    }
}
