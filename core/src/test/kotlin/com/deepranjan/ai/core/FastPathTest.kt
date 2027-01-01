package com.deepranjan.ai.core

import com.deepranjan.ai.core.assistant.FastPath
import com.deepranjan.ai.core.assistant.IntentType
import com.deepranjan.ai.core.speech.SentenceStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class FastPathTest {
    private val now = LocalDateTime.of(2026, 12, 29, 8, 0)

    @Test fun aReminderWithItsTimeNeedsNoModelAndTheTimeIsNotRepeatedInTheTitle() {
        for ((said, title) in listOf(
            "Remind me to call the bank at 4 pm today" to "Call the bank",
            "Remind me to call the bank at 4 pm" to "Call the bank",
            "मुझे शाम चार बजे बैंक को कॉल करने की याद दिलाना" to "बैंक को कॉल करने",
            "शाम 4 बजे बैंक को कॉल करने की याद दिला दो" to "बैंक को कॉल करने"
        )) {
            val i = FastPath.parse(said, now)
            assertNotNull(said, i)
            assertEquals(said, IntentType.ADD_REMINDER, i!!.type)
            assertEquals(said, LocalTime.of(16, 0), i.time)
            assertEquals(said, title, i.title)
        }
    }

    @Test fun anIncompleteOrDoubtfulReminderGoesToTheModel() {
        for (said in listOf("Remind me about the insurance", "मुझे 6 बजे याद दिलाना", "Remind me at 6 pm", "Cancel the 4 pm reminder, do not remind me", "क्या तुम मुझे 4 बजे याद दिलाओगे"))
            assertNull(said, FastPath.parse(said, now))
    }

    @Test fun plainQuestionsAreRecognised() {
        for (said in listOf("What meetings do I have tomorrow?", "आज क्या काम हैं", "कल मेरी कौन सी मीटिंग है", "Verma Traders ko kitne din ka credit milta hai", "what is planned for today"))
            assertEquals(said, IntentType.QUERY, FastPath.parse(said, now)?.type)
    }

    @Test fun requestsAdviceAndStatementsAreNeverTakenForAPlainQuestion() {
        for (said in listOf(
            "क्या तुम कल 5 बजे मीटिंग रख सकते हो", "Can you set a meeting at 5 when Sharma comes", "क्या मुझे नया warehouse लेना चाहिए",
            "kya mujhe yeh plan lena chahiye", "कल मुझे distributor से मिलना है", "GST return file kar diya", "याद रखना कि मुझे चाय पसंद है",
            "मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा", "What should I do first", "जो काम कल का है क्या वो आज में जोड़ दो", "hello", ""))
            assertNull(said, FastPath.parse(said, now, dictation = false))
    }

    // ---------------------------------------------------------------- speaking while the answer is being written

    /** Feeds the text one character at a time, as a model writes it. */
    private fun spoken(full: String): List<String> {
        val s = SentenceStream(); val out = ArrayList<String>()
        for (n in 1..full.length) out += s.update(full.take(n))
        s.finish(full)?.let(out::add)
        return out
    }

    @Test fun sentencesAreHandedOutAsSoonAsTheyAreCompleteAndNothingIsLostOrRepeated() {
        assertEquals(listOf("आज दो मीटिंग हैं।", "पहली 10.30 बजे है।", "दूसरी शाम को"), spoken("आज दो मीटिंग हैं। पहली 10.30 बजे है। दूसरी शाम को"))
        assertEquals(listOf("Dr. Rao is at 4.", "Then you are free!"), spoken("Dr. Rao is at 4. Then you are free!"))
        assertEquals(emptyList<String>(), spoken(" । "))
        val s = SentenceStream()
        assertTrue(s.update("अभी पूरा नहीं").isEmpty()); assertFalse(s.started)
        assertEquals(listOf("अभी पूरा नहीं हुआ।"), s.update("अभी पूरा नहीं हुआ। अब")); assertTrue(s.started)
        // The model was cut off and its answer could not be read: what is left is nothing, not a repeat.
        assertNull(s.finish(""))
    }

    @Test fun dictatedWorkIsSavedAtOnceInTheUsersOwnWords() {
        fun got(said: String) = FastPath.parse(said, now)
        got("कल बैंक जाना है")!!.let { assertEquals(IntentType.ADD_TASK, it.type); assertEquals("बैंक जाना है", it.title); assertEquals(now.toLocalDate().plusDays(1), it.date) }
        got("Friday ko supplier ka payment karna hai")!!.let { assertEquals(IntentType.ADD_TASK, it.type) }
        got("I have to send the quotation by Friday")!!.let { assertEquals(IntentType.ADD_TASK, it.type) }
        got("Sharma ji se kal 5 baje milna hai")!!.let { assertEquals(IntentType.ADD_MEETING, it.type); assertEquals("Sharma ji", it.person); assertEquals(LocalTime.of(17, 0), it.time) }
        got("कल मुझे distributor से मिलना है")!!.let { assertEquals(IntentType.ADD_MEETING, it.type); assertEquals("distributor", it.person); assertEquals("Distributor से मिलना है", it.title) }
        got("याद रखना कि Verma Traders को 45 दिन का credit मिलता है")!!.let { assertEquals(IntentType.ADD_MEMORY, it.type); assertEquals("Verma Traders को 45 दिन का credit मिलता है", it.title) }
        got("Remember that Verma Traders gets 45 days credit")!!.let { assertEquals(IntentType.ADD_MEMORY, it.type); assertEquals("Verma Traders gets 45 days credit", it.title) }
    }

    @Test fun workSaidWithoutADayOrAnHourIsOnlyLikelyAndTheModelHasTheFirstSay() {
        // Found with the rules alone: both were noted as tasks, where the phone's own setting was meant.
        for (said in listOf("bluetooth chalu karna hai", "hotspot on karna hai", "बैंक जाना है", "supplier ko payment karna hai", "I have to call the bank")) {
            assertNull(said, FastPath.parse(said, now))
            FastPath.likely(said, now)!!.let { assertEquals(said, IntentType.ADD_TASK, it.type); assertNull(it.date); assertNull(it.time) }
        }
        assertEquals("बैंक जाना है", FastPath.likely("बैंक जाना है", now)!!.title)
        // With its day or hour it is work to note for certain, and not merely likely.
        for (said in listOf("कल बैंक जाना है", "Friday ko supplier ka payment karna hai", "शाम 5 बजे बैंक जाना है")) { assertNotNull(said, FastPath.parse(said, now)); assertNull(said, FastPath.likely(said, now)) }
        // Nothing that the rules leave to the model for another reason becomes likely work.
        for (said in listOf("शायद बैंक जाना है", "बैंक जाना था", "आज मौसम सुहाना है", "bluetooth kya hota hai", "bluetooth chalu karo", "बैंक मत जाना")) assertNull(said, FastPath.likely(said, now))
    }

    @Test fun doubtAdviceThePastAndDescriptionsStillGoToTheModel() {
        for (said in listOf("शायद कल बैंक जाना है", "कल बैंक जाना था", "मुझे बैंक जाना चाहिए", "आज मौसम सुहाना है", "कल का माल पुराना है", "Verma ka order complete nahi hua", "bank jana hai ya nahi",
            "Sharma ji se milna hai", "याद रखना", "कल बैंक मत जाना", "अगर Verma आए तो कल बैंक जाना है", "मैं सोच रहा हूँ कि कल बैंक जाना है"))
            assertNull(said, FastPath.parse(said, now))
        assertNull("switched off in Settings", FastPath.parse("कल बैंक जाना है", now, dictation = false))
    }

    @Test fun severalDictatedItemsInOneSentenceAreTakenApart() {
        val split = com.deepranjan.ai.core.assistant.SeveralRequests::split
        assertEquals(listOf("कल बैंक जाना है", "परसों 5 बजे Verma से मिलना है"), split("कल बैंक जाना है और परसों 5 बजे Verma से मिलना है", now, true))
        assertNull("one task about two things", split("कल दूध और ब्रेड लाना है", now, true))
        assertNull(split("कल बैंक जाना है और परसों 5 बजे Verma से मिलना है", now, false))
    }

    @Test fun theWordingDecidesWhatTheModelOnlyHasToAnswer() {
        fun type(said: String) = FastPath.parse(said, now)?.type
        assertEquals(IntentType.COMPLETE_TASK, type("GST return file kar diya hai")); assertEquals(IntentType.COMPLETE_TASK, type("बैंक का काम हो गया"))
        assertEquals(IntentType.DECISION_SUPPORT, type("क्या मुझे नया warehouse लेना चाहिए, सही रहेगा"))
        for (q in listOf("GST में input tax credit क्या होता है", "explain input tax credit", "tell me about the capital of Australia", "ब्याज कैसे निकालते हैं समझाओ", "why is the sky blue"))
            assertEquals(q, IntentType.QUERY, type(q))
        // A request, a negation or a plain remark is still read by the model.
        for (said in listOf("Verma ka order complete nahi hua", "क्या तुम कल 5 बजे मीटिंग रख सकते हो", "hello", "कल Verma आया था"))
            assertNull(said, type(said))
    }
}
