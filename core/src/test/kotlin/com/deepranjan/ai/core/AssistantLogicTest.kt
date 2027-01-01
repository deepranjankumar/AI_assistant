package com.deepranjan.ai.core

import com.deepranjan.ai.core.assistant.IntentInterpreter
import com.deepranjan.ai.core.assistant.IntentType
import com.deepranjan.ai.core.assistant.RuleIntentParser
import com.deepranjan.ai.core.assistant.TextMatch
import com.deepranjan.ai.core.decision.DecisionAnalysis
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.memory.ContextBuilder
import com.deepranjan.ai.core.memory.Hit
import com.deepranjan.ai.core.memory.HybridRetriever
import com.deepranjan.ai.core.memory.Indexed
import com.deepranjan.ai.core.memory.Vectors
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Priority
import com.deepranjan.ai.core.model.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class AssistantLogicTest {

    // ---------------------------------------------------------------- model output handling

    @Test fun jsonIsFoundInsideFencesChatterAndReasoning() {
        val text = "<think>user wants a task {not json}</think>Sure!\n```json\n{\"intent\":\"add_task\",\"title\":\"Pay {rent}\"}\n```\nDone."
        val o = JsonTools.firstObject(text)
        assertNotNull(o)
        assertEquals("Pay {rent}", o!!.str("title"))
        assertNull(JsonTools.firstObject("no json here"))
        assertNull(JsonTools.firstObject("{\"broken\": "))
        assertEquals("", JsonTools.stripReasoning("<think>never closed"))
    }

    @Test fun partialStringShowsTextWhileTheModelIsStillWriting() {
        assertEquals("You have two", JsonTools.partialString("{\"display_en\": \"You have two", "display_en"))
        assertEquals("Line1\nLine \"2\"", JsonTools.partialString("{\"display_en\":\"Line1\\nLine \\\"2\\\"\",\"speech_hi\":\"आप", "display_en"))
        assertEquals("आप", JsonTools.partialString("{\"display_en\":\"x\",\"speech_hi\":\"आप", "speech_hi"))
        assertNull(JsonTools.partialString("{\"disp", "display_en"))
    }

    @Test fun spokenDateOverridesTheModelsArithmetic() {
        // The model resolved "परसों" to today (a real failure seen in evaluation); the parser corrects it.
        val out = """{"intent":"add_meeting","title":"doctor appointment","date":"2026-12-29","time":"10:00","person":"Doctor","priority":"high","speech_hi":"ठीक है।"}"""
        val i = IntentInterpreter.fromModelOutput(out, "परसों सुबह दस बजे डॉक्टर के पास जाना है।", NOW)!!
        assertEquals(IntentType.ADD_MEETING, i.type)
        assertEquals(LocalDate.of(2026, 12, 31), i.date)
        assertEquals(LocalTime.of(10, 0), i.time)
        assertEquals("Doctor appointment", i.title)
        assertEquals(Priority.HIGH, i.priority)
        assertTrue(i.fromModel)
    }

    @Test fun modelDateIsUsedOnlyWhenNothingWasSpokenAndIsSane() {
        val ok = """{"intent":"add_task","title":"Renew licence","date":"2027-02-01","time":"09:00","person":"","priority":"unspecified","speech_hi":""}"""
        // "by the end of next month" is a date the parser cannot resolve but the user did say one: the model's is used.
        val spoken = "licence renew karna hai by the end of next month"
        assertEquals(LocalDate.of(2027, 1, 29), IntentInterpreter.fromModelOutput(ok, "licence renew karna hai next month", NOW)!!.date)
        assertEquals(LocalDate.of(2027, 2, 1), IntentInterpreter.fromModelOutput(ok, "licence renew karna hai, 2 mahine ke andar", NOW)!!.date)
        // The user mentioned no date and no time at all: whatever the model put there is discarded.
        val none = IntentInterpreter.fromModelOutput(ok, "licence renew karna hai", NOW)!!
        assertNull(none.date); assertNull(none.time)
        // "Morning" is not a clock time, so the model's 09:00 is not accepted.
        assertNull(IntentInterpreter.fromModelOutput(ok, "परसों सुबह डॉक्टर के पास जाना है", NOW)!!.time)
        val silly = ok.replace("2027-02-01", "1999-01-01")
        assertNull(IntentInterpreter.fromModelOutput(silly, "licence renew karna hai, 2 mahine ke andar", NOW)!!.date)
        val garbage = ok.replace("2027-02-01", "next week sometime")
        assertNull(IntentInterpreter.fromModelOutput(garbage, "licence renew karna hai, 2 mahine ke andar", NOW)!!.date)
        assertNull(IntentInterpreter.fromModelOutput("I cannot help with that", "x", NOW))
        assertNull(IntentInterpreter.fromModelOutput("""{"intent":"launch_rocket","title":"x"}""", "x", NOW))
    }

    @Test fun chatFromModelIsCorrectedWhenWordingIsADecisionRequest() {
        val out = """{"intent":"chat","title":"Warehouse rental","date":"","time":"","person":"","priority":"medium","speech_hi":""}"""
        val i = IntentInterpreter.fromModelOutput(out, "मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?", NOW)!!
        assertEquals(IntentType.DECISION_SUPPORT, i.type)
    }

    @Test fun keywordFallbackCoversTheBasicsWithoutAModel() {
        fun type(s: String) = RuleIntentParser.parse(s, NOW).type
        assertEquals(IntentType.ADD_REMINDER, type("Remind me to call the bank at 4 pm today."))
        assertEquals(IntentType.ADD_REMINDER, type("आज रात नौ बजे मुझे दवाई लेने की याद दिलाना।"))
        assertEquals(IntentType.ADD_MEMORY, type("याद रखना कि मुझे सुबह की चाय बिना चीनी के पसंद है।"))
        assertEquals(IntentType.ADD_MEMORY, type("Remember that Verma Traders gets 45 days credit."))
        assertEquals(IntentType.COMPLETE_TASK, type("GST return file kar diya hai, usko complete mark kar do."))
        assertEquals(IntentType.QUERY, type("आज मेरे कौन कौन से काम बाकी हैं?"))
        assertEquals(IntentType.QUERY, type("What meetings do I have tomorrow?"))
        assertEquals(IntentType.DECISION_SUPPORT, type("मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?"))
        assertEquals(IntentType.ADD_MEETING, type("कल मुझे distributor से मिलना है।"))
        assertEquals(IntentType.ADD_MEETING, type("Kal shaam 6 baje Sharma ji ke saath meeting rakh do."))
        assertEquals(IntentType.ADD_TASK, type("Friday ko supplier ka payment karna hai, bahut zaroori hai."))
        assertEquals(IntentType.ADD_GOAL, type("I want to reach 50 distributors by the end of next year."))
        assertEquals(IntentType.CHAT, type("नमस्ते"))

        val r = RuleIntentParser.parse("Remind me to call the bank at 4 pm today.", NOW)
        assertEquals("Call the bank at 4 pm today", r.title)
        assertEquals(TODAY, r.date); assertEquals(LocalTime.of(16, 0), r.time)
        assertFalse(r.fromModel)
        assertEquals(Priority.HIGH, RuleIntentParser.parse("Friday ko supplier ka payment karna hai, bahut zaroori hai.", NOW).priority)
    }

    @Test fun fuzzyMatchingFindsTheTaskTheUserMeans() {
        val titles = listOf("File GST return", "Pay supplier", "Finish warehouse audit", "Call the bank")
        val (m, clear) = TextMatch.best("GST return file kar diya hai, usko complete mark kar do", titles, { it })!!
        assertEquals("File GST return", m.item); assertTrue(clear)
        assertNull(TextMatch.best("bought vegetables", titles, { it }))
        // Two similar tasks: a match is found but it is not safe to act on without asking.
        val (m2, clear2) = TextMatch.best("supplier payment done", listOf("Pay supplier Gupta", "Pay supplier Verma"), { it })!!
        assertTrue(m2.item.startsWith("Pay supplier")); assertFalse(clear2)
    }

    // ---------------------------------------------------------------- retrieval

    private fun mem(id: Long, text: String, confirmed: Boolean = true) =
        MemoryItem(id, MemoryKind.PREFERENCE, text, Source.USER, confirmed, NOW.minusDays(id))

    @Test fun vectorsSurviveStorageAndNormalise() {
        val v = Vectors.normalize(floatArrayOf(3f, 4f))
        assertEquals(0.6f, v[0], 1e-6f); assertEquals(0.8f, v[1], 1e-6f)
        assertTrue(v.contentEquals(Vectors.fromBytes(Vectors.toBytes(v))))
        assertEquals(1f, Vectors.dot(v, v), 1e-6f)
        assertEquals(0f, Vectors.dot(v, floatArrayOf(1f)), 0f)
    }

    @Test fun hybridSearchBlendsMeaningAndKeywords() {
        val items = listOf(
            Indexed(mem(1, "Verma Traders gets 45 days credit"), "Verma Traders gets 45 days credit", Vectors.normalize(floatArrayOf(1f, 0f, 0f))),
            Indexed(mem(2, "Morning tea without sugar"), "Morning tea without sugar", Vectors.normalize(floatArrayOf(0f, 1f, 0f))),
            Indexed(mem(3, "Gupta Enterprises deposit is two lakh"), "Gupta Enterprises deposit is two lakh", Vectors.normalize(floatArrayOf(0.6f, 0f, 0.8f)))
        )
        val q = Vectors.normalize(floatArrayOf(0.9f, 0.1f, 0.1f))
        val hits = HybridRetriever.search("credit terms for Verma", q, items)
        assertEquals(1L, hits.first().item.id)
        assertTrue(hits.none { it.item.id == 2L })
        // Cosine values in the band where the embedding model puts unrelated text count as no match.
        assertEquals(0.0, HybridRetriever.rescale(0.60), 1e-9)
        assertEquals(1.0, HybridRetriever.rescale(0.95), 1e-9)
        assertTrue(HybridRetriever.rescale(0.76) > 0.45)
        val weak = Vectors.normalize(floatArrayOf(0.65f, 0.76f, 0f))      // cosine 0.65 with item 1: "unrelated" territory
        assertTrue(HybridRetriever.search("something else entirely", weak, items.take(1)).isEmpty())
        // Keyword-only mode (no embedding model installed) still finds exact names.
        val kw = HybridRetriever.search("Gupta deposit", null, items.map { it.copy(vector = null) })
        assertEquals(3L, kw.first().item.id)
        assertTrue(HybridRetriever.search("zebra crossing", null, items.map { it.copy(vector = null) }).isEmpty())
    }

    @Test fun contextBlockMarksProvenanceAndRespectsBudget() {
        val hits = listOf(Hit(mem(1, "Verma Traders gets 45 days credit"), 0.9, 0.9, 0.5), Hit(mem(2, "Might prefer evening meetings", confirmed = false), 0.5, 0.5, 0.1))
        val tasks = (1..40L).map { task(it, "Task number $it", due = TODAY.plusDays(it).atStartOfDay()) }
        val count: (String) -> Int = { it.length / 4 }
        val full = ContextBuilder.build(NOW, hits, tasks, listOf(meeting(1, "Review", 16, attendees = "Sharma ji")), listOf(goal(1, "Reach 50 distributors")), emptyList(), emptyList(), 4000, count)
        assertTrue(full.contains("Verma Traders gets 45 days credit [Preference; confirmed;"))
        assertTrue(full.contains("[Preference; unconfirmed;"))
        assertTrue(full.contains("due tomorrow (2026-12-30)"))
        assertTrue(full.contains("Review | today (2026-12-29) 16:00 | with Sharma ji"))
        val small = ContextBuilder.build(NOW, hits, tasks, emptyList(), emptyList(), emptyList(), emptyList(), 120, count)
        assertTrue(count(small) <= 120)
        assertTrue(small.contains("Verma Traders"))
        assertEquals("(nothing is saved yet)", ContextBuilder.build(NOW, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 100, count))
    }

    /** A spoken question gets only the records it is about: a phone reads a long prompt for half a minute. */
    @Test fun aSpokenQuestionIsGivenOnlyTheRecordsItIsAbout() {
        val count: (String) -> Int = { it.length / 4 }
        val tasks = (1..30L).map { task(it, "Task number $it", due = TODAY.plusDays(it).atStartOfDay()) } +
            listOf(task(40, "वर्मा ट्रेडर्स का पेमेंट करना है", due = TODAY.plusDays(1).atStartOfDay()), task(41, "Call the bank about the loan", due = TODAY.atStartOfDay()))
        val meetings = listOf(meeting(1, "Review", 16, attendees = "Sharma ji"), meeting(2, "गुप्ता जी के साथ मीटिंग", 11, date = TODAY.plusDays(1)))
        val goals = listOf(goal(1, "Reach 50 distributors"))
        fun ctx(q: String, hits: List<Hit<MemoryItem>> = emptyList()) = ContextBuilder.forQuestion(NOW, q, hits, tasks, meetings, goals, emptyList(), emptyList(), 350, count)
        // What everybody asks: nothing of the user's is read.
        for (q in listOf("भारत की राजधानी क्या है", "GST क्या होता है", "What is the capital of Australia?", "चाय कैसे बनाते हैं", "interview की तैयारी कैसे करें", "एक अच्छा चुटकुला सुनाओ", "आप कैसे हैं"))
            assertEquals(q, ContextBuilder.NOTHING_RELATED, ctx(q))
        // What names a record: that record, and not the thirty others.
        ctx("वर्मा ट्रेडर्स का पेमेंट कब करना है").let { assertTrue(it, it.contains("वर्मा ट्रेडर्स का पेमेंट")); assertTrue(it, !it.contains("Task number")) }
        ctx("गुप्ता जी के साथ मीटिंग कब है").let { assertTrue(it, it.contains("गुप्ता जी के साथ मीटिंग | tomorrow")) }
        ctx("what did the bank say about the loan").let { assertTrue(it, it.contains("Call the bank about the loan")) }
        ctx("Sharma ji से कब मिलना है").let { assertTrue(it, it.contains("with Sharma ji")) }
        // A remembered fact that was found is always there, marked as such.
        ctx("सप्लायर को कितने दिन में पैसे देने हैं", listOf(Hit(mem(1, "Verma Traders gets 45 days credit"), 0.8, 0.8, 0.0))).let { assertTrue(it, it.contains("remembered: Verma Traders gets 45 days credit [confirmed;")) }
        // About the user's own things without naming any: what is due next, within the budget.
        ctx("मेरा अगला काम क्या है").let { assertTrue(it, it.contains("Call the bank about the loan")); assertTrue(it, it.contains("meeting: Review")); assertTrue(count(it) <= 350) }
        assertTrue(ContextBuilder.asksAboutOwn("मैंने तुम्हें क्या बताया था")); assertTrue(ContextBuilder.asksAboutOwn("what is my plan")); assertTrue(!ContextBuilder.asksAboutOwn("मुझे बताओ भारत की राजधानी क्या है"))
    }

    // ---------------------------------------------------------------- decision support

    @Test fun decisionReportSeparatesFactsAssumptionsAndSuggestions() {
        val out = """{"problem":"Whether to rent a second warehouse.","user_assumptions":["Sales will keep growing"],"opportunities":["Faster dispatch"],
            "risks":["Fixed rent if sales drop"],"required_resources":["Deposit","Staff"],"estimated_time":"Estimate: 4-6 weeks","expected_outcomes":["Shorter delivery time"],
            "dependencies":["Landlord agreement"],"next_actions":["Get three rent quotes"],"speech_hi":"यह सिर्फ़ एक सुझाव है।"}"""
        val a = DecisionAnalysis.fromModelOutput(out, "Should I rent a new warehouse?", listOf("Patna sales fell 12 percent last month"))!!
        val text = a.english()
        val facts = text.indexOf("CONFIRMED INFORMATION"); val assume = text.indexOf("YOUR ASSUMPTIONS"); val ai = text.indexOf("AI-GENERATED SUGGESTIONS")
        assertTrue(facts in 0 until assume && assume < ai)
        assertTrue(text.substring(facts, assume).contains("Patna sales fell 12 percent"))
        assertTrue(text.substring(assume, ai).contains("Sales will keep growing"))
        assertTrue(text.substring(ai).contains("Faster dispatch"))
        for (h in listOf("Problem identification:", "Potential opportunities:", "Risks:", "Required resources:", "Estimated time:", "Expected outcomes:", "Dependencies:", "Recommended next actions:")) assertTrue(h, text.contains(h))
        assertTrue(text.endsWith("Nothing has been done on your behalf. Any action is yours to take."))
        assertNull(DecisionAnalysis.fromModelOutput("sorry", "q", emptyList()))
    }
}
