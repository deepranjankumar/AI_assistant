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
            assertNull(said, FastPath.parse(said, now))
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
}
