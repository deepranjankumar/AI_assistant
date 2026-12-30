package com.deepranjan.ai.core

import com.deepranjan.ai.core.assistant.Calculator
import com.deepranjan.ai.core.assistant.SpokenNumbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class CalculatorTest {
    private fun check(vararg cases: Pair<String, String?>) {
        val wrong = cases.mapNotNull { (said, want) -> Calculator.answer(said)?.text.let { got -> if (got == want) null else "\"$said\" -> $got, wanted $want" } }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun numbersAreUnderstoodAsTheyAreSaid() {
        fun n(s: String) = SpokenNumbers.items(s).filterIsInstance<SpokenNumbers.Item.Num>().map { it.value.stripTrailingZeros().toPlainString() }
        assertEquals(listOf("45000"), n("पैंतालीस हज़ार")); assertEquals(listOf("45000"), n("45,000")); assertEquals(listOf("45000"), n("45k")); assertEquals(listOf("45000"), n("forty five thousand"))
        assertEquals(listOf("150000"), n("डेढ़ लाख")); assertEquals(listOf("2500"), n("ढाई हज़ार")); assertEquals(listOf("350000"), n("साढ़े तीन लाख")); assertEquals(listOf("125000"), n("सवा लाख"))
        assertEquals(listOf("250500"), n("दो लाख पचास हज़ार पाँच सौ")); assertEquals(listOf("125"), n("एक सौ पच्चीस")); assertEquals(listOf("25000000"), n("2.5 crore")); assertEquals(listOf("1999"), n("एक हज़ार नौ सौ निन्यानवे"))
        assertEquals("the two encodings of ज़", listOf("3000"), n("तीन ह\u091C\u093Cार")); assertEquals(listOf("3000"), n("तीन ह\u095Bार"))
        assertEquals("\"दो\" after a verb means give", listOf("5", "3"), n("5 में से 3 घटा दो")); assertEquals(listOf("2", "3"), n("दो और तीन"))
        assertEquals("1,25,000", SpokenNumbers.format(BigDecimal(125000))); assertEquals("49.95", SpokenNumbers.format(BigDecimal("49.950"))); assertEquals("5,20,03,450", SpokenNumbers.format(BigDecimal(52003450)))
        assertEquals("1 लाख 25 हज़ार", SpokenNumbers.hindi(BigDecimal(125000))); assertEquals("53 हज़ार 100", SpokenNumbers.hindi(BigDecimal(53100))); assertEquals("450", SpokenNumbers.hindi(BigDecimal(450)))
    }

    @Test fun theSumsOfABusinessDayAreWorkedOutExactly() = check(
        "18% of 45000" to "18% of 45,000 is 8,100.", "45000 का 18 प्रतिशत कितना होता है" to "18% of 45,000 is 8,100.", "2 लाख का 15 परसेंट" to "15% of 2,00,000 is 30,000.",
        "999 का 5 प्रतिशत" to "5% of 999 is 49.95.",
        "पैंतालीस हज़ार पर अठारह प्रतिशत जीएसटी कितना होगा" to "GST at 18% on 45,000 is 8,100. Total 53,100.", "45000 par 18 percent gst" to "GST at 18% on 45,000 is 8,100. Total 53,100.",
        "45000 पर 18 प्रतिशत जी एस टी लगाकर कितना होगा" to "GST at 18% on 45,000 is 8,100. Total 53,100.",
        "53100 में से 18% जीएसटी निकालो" to "53,100 including 18% GST: 45,000 before tax, GST 8,100.", "1180 including 18% gst" to "1,180 including 18% GST: 1,000 before tax, GST 180.",
        "2500 पर 20% डिस्काउंट" to "20% off 2,500 is 500. Price after discount 2,000.", "45000 प्लस 18 प्रतिशत" to "45,000 plus 18% is 53,100.",
        "5 लाख पर 12% ब्याज 2 साल" to "Simple interest on 5,00,000 at 12% for 2 years is 1,20,000. Total 6,20,000.",
        "interest on 1 lakh at 9 percent for 6 months" to "Simple interest on 1,00,000 at 9% for 6 months is 4,500. Total 1,04,500.",
        "800 में खरीदा 1000 में बेचा मुनाफा कितना" to "Profit 200: 25% on cost, 20% margin on the selling price.", "cost 1000 selling price 900 profit" to "Loss 100: 10% of the cost.",
        "450, 9000 का कितना प्रतिशत है" to "450 is 5% of 9,000.", "what percent of 9000 is 450" to "450 is 5% of 9,000.",
        "1250 गुणा 36" to "1,250 × 36 = 45,000.", "5000 में से 1250 घटाओ" to "5,000 - 1,250 = 3,750.", "90000 को 12 से भाग दो" to "90,000 ÷ 12 = 7,500.", "450 plus 380 minus 30" to "450 + 380 - 30 = 800.",
        "12 * 45" to "12 × 45 = 540.", "2 lakh divided by 8" to "2,00,000 ÷ 8 = 25,000.", "डेढ़ लाख प्लस ढाई हज़ार कितना होता है" to "1,50,000 + 2,500 = 1,52,500.",
        "साढ़े तीन लाख में से पचास हज़ार घटाओ" to "3,50,000 - 50,000 = 3,00,000.", "100 + 20 × 3" to "100 + 20 × 3 = 160.", "10 divided by 4" to "10 ÷ 4 = 2.5."
    )

    @Test fun plansOrdersAndStoriesWithNumbersAreNotSums() = check(
        "Gupta को 18% GST का bill भेजना है" to null, "कल 5 बजे 2 लाख का payment करना है" to null, "Remind me at 5 to pay 20 percent advance of 50000" to null, "2 लोग 5 बजे आएंगे" to null,
        "Verma ने 45000 का माल 18 प्रतिशत छूट पर माँगा" to null, "आज 2 meeting हैं और 3 task" to null, "एक दो दिन में बता दूंगा" to null, "call 9876543210" to null, "10 divided by 0" to null,
        "याद रखना कि Verma को 45 दिन का credit और 2 प्रतिशत छूट मिलती है" to null, "what time is it" to null, "Sharma ji se kal 5 baje milna hai" to null
    )

    @Test fun aRequestToWriteSomethingIsRecognised() {
        val kind = com.deepranjan.ai.core.assistant.Composer::kind
        for ((said, want) in listOf("make a business plan for a second shop in Patna" to "business plan", "एक नई दुकान के लिए बिज़नेस प्लान बनाओ" to "बिज़नेस प्लान", "Verma को देरी के लिए पत्र लिखो" to "पत्र",
            "write a letter to the landlord about the rent" to "letter", "कल की meeting का agenda बना दो" to "agenda", "Diwali offer ka advertisement likho" to "advertisement", "draft a proposal for Gupta Enterprises" to "proposal",
            "marketing plan banao" to "marketing plan", "आज का प्लान बनाओ" to null, "plan my day" to null, "what is the plan for today" to null, "proposal भेजना है" to null, "I need to write a letter" to null,
            "Verma ka letter aaya hai" to null, "कल का plan बना दो" to null, "post office jana hai" to null))
            assertEquals(said, want, kind(said))
    }

    @Test fun theAnswerIsSpokenInHindiNumbers() {
        assertEquals("18 प्रतिशत जीएसटी 8 हज़ार 100 है, कुल 53 हज़ार 100।", Calculator.answer("45000 पर 18% जीएसटी")!!.speechHi)
        assertEquals("साधारण ब्याज 1 लाख 20 हज़ार होगा, कुल 6 लाख 20 हज़ार।", Calculator.answer("5 लाख पर 12% ब्याज 2 साल")!!.speechHi)
        assertNull(Calculator.answer(""))
    }
}
