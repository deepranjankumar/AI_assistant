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

    @Test fun completeRequestsAndRealEnglishAreToldFromFragmentsAndNonsense() {
        val now = java.time.LocalDateTime.of(2026, 12, 29, 8, 0)
        val rules = com.deepranjan.ai.core.assistant.CommandRules; val english = com.deepranjan.ai.core.assistant.EnglishCheck
        for (said in listOf("टॉर्च जला दो", "play songs in YouTube", "Play songs on YouTube.", "open WhatsApp", "what time is it", "कल बैंक जाना है", "45000 पर 18% जीएसटी", "call papa", "make a business plan for a shop"))
            assertTrue(said, rules.recognises(said, now))
        // Half a sentence, a remark, and what the Hindi model writes for English speech: listening goes on, or the English model is asked.
        for (said in listOf("कल सुबह दस बजे", "मुझे लगता है कि", "प्लेस आदमी सहन यूट्यूब", "और अपन मो साहब", "वो तेज गतम", "", "Verma ji ne kaha"))
            assertTrue(said, !rules.recognises(said, now))
        for (t in listOf("Play songs in YouTube", "What is the capital of Australia?", "Remind me to call the bank at 4 pm.", "open whatsapp")) assertTrue(t, english.plausible(t))
        assertEquals("Play songs on YouTube.", english.tidy("Play songs on YouTube. Play songs on YouTube. Play songs on YouTube. Play songs on You"))
        assertEquals("Call papa. Then open the camera.", english.tidy("Call papa. Then open the camera."))
        // The same few words over and over without a full stop, as it was heard on the device.
        assertEquals("Rapido Book a Rappet 2", english.tidy("Rapido Book a Rappet 2 Book a Rappet 2 Book a Rappet 2 Book a Rappet 2 Book a Rappet 2 Book a Rappet"))
        assertTrue(rules.recognises(english.tidy("Rapido Book a Rappet 2 Book a Rappet 2 Book a Rappet 2 Book a Rappet"), now))
        assertEquals("go to the bank and then to the office", english.tidy("go to the bank and then to the office"))
        // Plain Hindi is never sent to the English model; what that model writes much shorter than the Hindi is not what was said.
        val hindi = com.deepranjan.ai.core.assistant.HindiCheck
        for (t in listOf("कल शाम पाँच बजे गुप्ता जी के साथ मीटिंग रख दो", "जीएसटी क्या होता है", "मुझे अपने बिज़नेस के लिए लोन चाहिए", "शाम छह बजे दवा लेने की याद दिलाना है")) assertTrue(t, hindi.plain(t))
        for (t in listOf("प्लेस आदमी सहन यूट्यूब", "ओपन व्हाट्सएप", "वट इज द टाइम", "और अपन मो साहब", "")) assertTrue(t, !hindi.plain(t))
        assertTrue(!hindi.sameLength("कल शाम पाँच बजे गुप्ता जी के साथ मीटिंग रख दो", "Call a Shaman."))
        assertTrue(hindi.sameLength("प्लेस आदमी सहन यूट्यूब", "Play songs in YouTube")); assertTrue(hindi.sameLength("ओपन व्हाट्सएप", "Open WhatsApp."))
        // Abbreviations written letter by letter are put back together; ordinary words that are also letter names are not.
        val letters = com.deepranjan.ai.core.assistant.SpokenLetters
        for ((heard, want) in listOf("नज़दीकी ए टी एम कहा है" to "नज़दीकी ATM कहा है", "शुक्रवार को जी एस टी रिटर्न फाइल करना है" to "शुक्रवार को GST रिटर्न फाइल करना है", "आई टी आर भरना है" to "ITR भरना है",
            "टीवी चालू करो" to "TV चालू करो", "जीएसटी क्या होता है" to "GST क्या होता है", "शर्मा जी के साथ मीटिंग है" to "शर्मा जी के साथ मीटिंग है", "चिट्ठी आई थी" to "चिट्ठी आई थी", "पापा को कॉल करो" to "पापा को कॉल करो",
            "यू पी आई से पैसे भेजो" to "UPI से पैसे भेजो", "what is GST" to "what is GST", "एसी बंद करो" to "AC बंद करो", "सीएम कौन है" to "सीएम कौन है"))
            assertEquals(heard, want, letters.join(heard))
        // A question that sounds finished may end the recording early; half of one, or a statement, may not.
        val long = com.deepranjan.ai.core.assistant.LongSpeech
        for (t in listOf("भारत की राजधानी क्या है", "चाय कैसे बनाते हैं", "जीएसटी में इनपुट टैक्स क्रेडिट क्या होता है", "ताजमहल कहाँ है", "नया बिज़नेस शुरू करने के लिए क्या चाहिए", "भारत के पहले प्रधानमंत्री कौन थे"))
            assertTrue(t, long.finishedQuestion(t))
        for (t in listOf("भारत की राजधानी", "क्या है", "मुझे लगता है कि", "कल बैंक जाना है", "भारत की राजधानी क्या है और", "जीएसटी क्या होता है और उसका", "क्या मुझे नया गोदाम किराए पर लेना चाहिए या"))
            assertTrue(t, !long.finishedQuestion(t))
        // After an answer: a request is taken, talk in the room is not (as the phone heard it on 31 December).
        val after = com.deepranjan.ai.core.assistant.FollowUp
        for (t in listOf("और उसकी राजधानी क्या है", "दस मिनट का टाइमर लगाओ", "धन्यवाद", "इसके बारे में और बताओ", "what about tomorrow", "टॉर्च बंद करो", "एक बिज़नेस प्लान बना दो")) assertTrue(t, after.meant(t, now, 5))
        for (t in listOf("ठीक है चल रहा है उसकी विनय है क्या रेस्ट लाइस खाने के पसंद बैठा हो रही है और वो भी आ रहा है कल", "हाँ वो तो है", "अरे यार चलो चलते हैं", "")) assertTrue(t, !after.meant(t, now, 13))
        assertTrue("talk from across the room", !after.meant("आज मौसम कैसा है", now, 4, quieter = 0.2f))
        assertEquals("3,800", Calculator.answer("पाँच हज़ार में इसे बारह सौ घटाओ")?.text?.let { Regex("3,?800").find(it)?.value?.let { _ -> "3,800" } })
        assertTrue(rules.recognises(english.tidy("Play songs on YouTube. Play songs on YouTube."), now))
        for (t in listOf("Gennla Colo", "Subhach hai bhaji ka alarm negadu", "Kalbain jana hai", "popa cook call carot", "Vortese Dha tam", "muti sa kapital root steili", "YouTube")) assertTrue(t, !english.plausible(t))
    }

    @Test fun aLongSpeechIsNeitherCutShortNorDropped() {
        val now = java.time.LocalDateTime.of(2026, 12, 29, 8, 0)
        val long = com.deepranjan.ai.core.assistant.LongSpeech
        // Recording stops early only for a short order that is finished.
        for (said in listOf("टॉर्च जला दो", "call papa", "45000 पर 18% जीएसटी", "अभी कितने बजे हैं")) assertTrue(said, long.shortAndComplete(said, now))
        for (said in listOf("कल बैंक जाना है", "टॉर्च जला दो और", "papa को message करो कि", "कल सुबह दस बजे", "याद रखना कि Verma को 45 दिन का credit मिलता है", ""))
            assertTrue(said, !long.shortAndComplete(said, now))
        // A long speech that says several things is taken apart, and every part is kept.
        val parts = long.clauses("कल सुबह दस बजे वर्मा जी से मिलना है और उसके बाद बैंक जाकर चेक जमा करना है फिर शाम को गोदाम का स्टॉक भी देखना है", now)!!
        assertEquals(3, parts.size); assertEquals("बैंक जाकर चेक जमा करना है", parts[1])
        // A long question or a request for advice goes whole to the model.
        val question = "कल Verma आया था और उसने 45 दिन का credit माँगा और कहा कि अगले महीने order बढ़ाएगा तो क्या मुझे उसको credit देना चाहिए या नहीं"
        assertNull(long.clauses(question, now)); assertEquals(com.deepranjan.ai.core.assistant.IntentType.DECISION_SUPPORT, com.deepranjan.ai.core.assistant.FastPath.parse(question, now)?.type)
        val explain = "मुझे यह समझाओ कि GST में input tax credit क्या होता है और एक छोटे दुकानदार को इससे कैसे फायदा मिलता है और इसके लिए क्या क्या कागज़ चाहिए"
        assertEquals(com.deepranjan.ai.core.assistant.IntentType.QUERY, com.deepranjan.ai.core.assistant.FastPath.parse(explain, now)?.type)
        assertNull(long.clauses("कल बैंक जाना है और Verma से मिलना है", now))                     // short: the usual rules deal with it
        // One request joined by "और": cut in two, the model planned the goal twice.
        assertNull(long.clauses("मेरे को ऑपरेटिंग सिस्टम का अच्छा खासा रोड मैप गपीटी से तैयार करो और वो मेरे गोल में सेट हो जाए ताकि हमें पता रहे", now))
        // A long sentence has longer pauses in it.
        fun endsAt(speechMs: Int, extra: Int): Int { val e = com.deepranjan.ai.core.speech.SpeechEnd(50, 1400, 600, longExtraMs = extra); var t = 0
            repeat(speechMs / 50) { i -> e.feed(if (i % 5 == 4) 0.004f else 0.2f); t += 50 }; while (!e.feed(0.004f)) t += 50; return t + 50 - speechMs }     // speech has gaps between syllables
        assertTrue("${endsAt(2_000, 600)}", endsAt(2_000, 600) in 1300..1400); assertTrue("${endsAt(6_000, 600)}", endsAt(6_000, 600) in 1900..2000)
    }

    @Test fun theAnswerIsSpokenInHindiNumbers() {
        assertEquals("18 प्रतिशत जीएसटी 8 हज़ार 100 है, कुल 53 हज़ार 100।", Calculator.answer("45000 पर 18% जीएसटी")!!.speechHi)
        assertEquals("साधारण ब्याज 1 लाख 20 हज़ार होगा, कुल 6 लाख 20 हज़ार।", Calculator.answer("5 लाख पर 12% ब्याज 2 साल")!!.speechHi)
        assertNull(Calculator.answer(""))
    }

    @Test fun aWordWrittenForAnotherIsPutRightOnlyWhereTheSentenceLeavesNoDoubt() {
        val fix = com.deepranjan.ai.core.assistant.ByEar::fix
        // A repeated word joined with a hyphen is two words; a minus between figures stays.
        assertEquals("आज मुझे क्या क्या करना है", fix("आज मुझे क्या-क्या करना है"))
        assertEquals("5000-20 से 1200 घटाओ", fix("5000-20 से 1200 घटाओ"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.WHAT_CAN_YOU_DO, com.deepranjan.ai.core.assistant.SmallTalk.kind(fix("तुम क्या-क्या कर सकते हो")))
        assertEquals("आज क्या काम है", fix("आज क्या कम है"))                  // heard on the user's phone
        assertEquals("कल क्या काम हैं?", fix("कल क्या कम हैं?"))
        assertEquals("मेरे कितने काम बाकी हैं", fix("मेरे कितने कम बाकी हैं"))
        assertEquals("मेरा कौन सा काम बाकी है", fix("मेरा कौन सा कम बाकी है"))
        assertEquals("आज का काम बताओ", fix("आज का कम बताओ"))
        // "कम" that means "less" stays.
        for (same in listOf("पेट्रोल का दाम क्या कम है", "आवाज़ कम करो", "आज बिक्री कम है", "कम से कम दस लोग आएंगे", "इसमें क्या कम है और क्या ज़्यादा", "आज क्या काम है"))
            assertEquals(same, fix(same))
    }

    @Test fun aGreetingOrThanksIsKnownAsAWholeSentenceOnly() {
        val kind = com.deepranjan.ai.core.assistant.SmallTalk::kind
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.HOW_ARE_YOU, kind("आप कैसे हैं"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.HOW_ARE_YOU, kind("आप कैसे हैं?"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.HOW_ARE_YOU, kind("कैसे हो"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.HOW_ARE_YOU, kind("how are you"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.THANKS, kind("धन्यवाद"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.THANKS, kind("बहुत बहुत धन्यवाद"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.THANKS, kind("Thank you so much"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.GREETING, kind("नमस्ते"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.GREETING, kind("गुड मॉर्निंग डीप"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.GREETING, kind("hello"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.WHO_ARE_YOU, kind("तुम कौन हो"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.WHO_ARE_YOU, kind("आपका नाम क्या है"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.WHAT_CAN_YOU_DO, kind("तुम क्या कर सकते हो"))
        assertEquals(com.deepranjan.ai.core.assistant.SmallTalk.Kind.BYE, kind("गुड नाइट"))
        // A request or a question that begins or ends politely is not small talcom.deepranjan.ai.core.assistant.SmallTalk.Kind.
        for (other in listOf("नमस्ते, कल की मीटिंग कब है", "मीटिंग कैसी रही", "शर्मा जी कैसे हैं", "धन्यवाद का मैसेज भेजो", "हेलो शर्मा जी को कॉल करो", "यह कौन है", "बिक्री कैसी है", "", "आप कैसे हैं यह बताइए कि कल क्या काम है और परसों क्या है"))
            assertEquals(other, null, kind(other))
        val (en, hi) = com.deepranjan.ai.core.assistant.SmallTalk.answer(com.deepranjan.ai.core.assistant.SmallTalk.Kind.HOW_ARE_YOU, "दीपरंजन", "नमस्ते दीपरंजन।")
        assertTrue(hi.contains("दीपरंजन") && en.isNotBlank())
    }
}
