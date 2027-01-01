package com.deepranjan.ai.core

import com.deepranjan.ai.core.agent.Confirmation
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.NameMatcher
import com.deepranjan.ai.core.agent.Translit
import com.deepranjan.ai.core.agent.WakeCapture
import com.deepranjan.ai.core.agent.WakeDecision
import com.deepranjan.ai.core.agent.WakeGate
import com.deepranjan.ai.core.agent.WakePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    private fun cmd(s: String) = DeviceCommandParser.parse(s)

    @Test fun hindiIsReadAsLatinForMatching() {
        assertEquals("papa ko kol karo", Translit.toLatin("पापा को कॉल करो"))
        assertEquals("dip", Translit.toLatin("दीप"))
        assertEquals("sharma ji", Translit.toLatin("शर्मा जी"))
        assertEquals("fon", Translit.toLatin("फ़ोन"))
        assertEquals("riplai", Translit.toLatin("रिप्लाई"))
        assertEquals("rahne do", Translit.toLatin("रहने दो"))
        assertEquals("isko", Translit.toLatin("इसको"))
        assertEquals("samjhao", Translit.toLatin("समझाओ"))
        assertEquals("kamal", Translit.toLatin("कमल"))
        assertEquals("dipak", Translit.toLatin("दीपक"))
        assertEquals("Verma Traders", Translit.toLatin("Verma Traders"))
    }

    @Test fun wakePhraseIsRecognisedAndRemoved() {
        assertEquals(true to "call papa", WakePhrase.strip("Hey Deep, call papa"))
        assertEquals(true to "पापा को कॉल करो", WakePhrase.strip("हे दीप पापा को कॉल करो"))
        assertEquals(true to "पापा को कॉल करो", WakePhrase.strip("है डीप, पापा को कॉल करो"))
        assertEquals(true to "", WakePhrase.strip("hey deep"))
        assertEquals(true to "", WakePhrase.strip("हे दीप।"))
        assertEquals(false to "deep cleaning of the warehouse is pending", WakePhrase.strip("deep cleaning of the warehouse is pending"))
        assertEquals(false to "call papa", WakePhrase.strip("call papa"))
        assertEquals(false to "he is deep in debt", WakePhrase.strip("he is deep in debt"))
    }

    @Test fun wakeWordsAreRemovedFromWhatTheSpeechModelHeardHoweverItSpelledThem() {
        // Real outputs of the Hindi speech model for "हे दीप, ..." (see tools/speech-eval/results/wakeword.md).
        for (heard in listOf("हे दीप पापा को कॉल करो", "खेत दीप पापा को कॉल करो", "दीप पापा को कॉल करो", "के दीप पापा को कॉल करो", "हेदी पापा को कॉल करो", "हे दी पापा को कॉल करो", "हेदीप पापा को कॉल करो"))
            assertEquals(heard, "पापा को कॉल करो", WakePhrase.stripAfterWake(heard))
        assertEquals("आज मेरे कौन से काम बाकी है", WakePhrase.stripAfterWake("यह दीपा आज मेरे कौन से काम बाकी है"))
        assertEquals("इसको रिप्लाई करो", WakePhrase.stripAfterWake("हे इसको रिप्लाई करो"))
        assertEquals("call papa", WakePhrase.stripAfterWake("Hey Deep, call papa"))
        assertEquals("पापा को कॉल करो", WakePhrase.stripAfterWake("पापा को कॉल करो"))
        assertEquals("", WakePhrase.stripAfterWake("हे दीप"))
    }

    @Test fun callCommandsInThreeLanguages() {
        for (s in listOf("call papa", "Call my papa", "call to my papa", "please call papa now", "Hey Deep call to my papa", "papa ko call karo", "papa ko phone lagao",
            "पापा को कॉल करो", "पापा को फोन लगाओ", "हे दीप, पापा को कॉल करो।", "mere papa ko call kar do", "call karo papa ko", "can you call papa"))
            assertEquals(s, "papa", (cmd(s) as? DeviceCommand.Call)?.who?.let { Translit.toLatin(it).lowercase() })
        assertEquals("Sharma ji", (cmd("call Sharma ji") as DeviceCommand.Call).who)
        assertEquals("शर्मा जी", (cmd("शर्मा जी को फोन लगाओ") as DeviceCommand.Call).who)
        assertEquals("Verma Traders", (cmd("Verma Traders ko call karo") as DeviceCommand.Call).who)
    }

    @Test fun planningACallIsNotAnOrderToCallNow() {
        for (s in listOf("Remind me to call the bank at 4 pm tomorrow", "आज शाम चार बजे बैंक को कॉल करने की याद दिलाना।", "bank ko call karna hai", "kal papa ko call karo",
            "papa ko 5 baje call karo", "I have to call the supplier", "did papa call", "my phone is slow", "papa ka phone aaya tha", "call with Sharma ji went well",
            "what is planned tomorrow", "आज मेरे कौन से काम बाकी हैं?", "शुक्रवार को सप्लायर का पेमेंट करना है"))
            assertNull(s, cmd(s))
    }

    @Test fun replyCommands() {
        for (s in listOf("reply him", "reply to him", "Hey Deep reply him", "isko reply karo", "isko reply kar do", "इसको रिप्लाई करो", "जवाब दो", "reply karo", "reply to this message", "is message ka reply karo"))
            assertEquals(s, DeviceCommand.Reply("", ""), cmd(s))
        assertEquals(DeviceCommand.Reply("", "I will come at five"), cmd("reply him that I will come at five"))
        assertEquals(DeviceCommand.Reply("", "I will come at five"), cmd("reply him I will come at five"))
        assertEquals(DeviceCommand.Reply("", "main paanch baje aaunga"), cmd("isko reply karo ki main paanch baje aaunga"))
        assertEquals(DeviceCommand.Reply("", "मैं पाँच बजे आऊँगा"), cmd("इसको रिप्लाई करो कि मैं पाँच बजे आऊँगा"))
        assertEquals(DeviceCommand.Reply("papa", ""), cmd("reply to papa"))
        assertEquals(DeviceCommand.Reply("papa", "I am on the way"), cmd("reply to papa that I am on the way"))
        assertEquals(DeviceCommand.Reply("पापा", ""), cmd("पापा को रिप्लाई करो"))
        assertNull(cmd("did he reply"))
        assertNull(cmd("remind me to reply to Verma ji tomorrow"))
    }

    @Test fun messageCommands() {
        for (s in listOf("analyse my last message", "analysis my last message", "Hey Deep analyze the last message", "last message ka analysis karo", "आखिरी मैसेज का विश्लेषण करो", "is message ka matlab samjhao", "what does this message mean"))
            assertEquals(s, DeviceCommand.AnalyzeLastMessage, cmd(s))
        for (s in listOf("read my last message", "last message padho", "आखिरी मैसेज पढ़ो", "kiska message aaya", "naya message sunao", "show the latest whatsapp message"))
            assertEquals(s, DeviceCommand.ReadLastMessage, cmd(s))
        assertEquals("a subject is not the text", DeviceCommand.Message("supplier", ""), cmd("send a message to the supplier about the payment"))
        assertNull(cmd("Remember that the message from the bank said the limit is 5 lakh and what we discussed in the meeting about it matters"))
    }

    @Test fun emailCommands() {
        assertEquals(DeviceCommand.Email("Verma ji", "the quotation will come on Friday"), cmd("mail to Verma ji that the quotation will come on Friday"))
        assertEquals(DeviceCommand.Email("Rakesh", "the new rate card"), cmd("send an email to Rakesh about the new rate card"))
        assertEquals(DeviceCommand.Email("Verma ji", "quotation Friday ko aayega"), cmd("Verma ji ko mail karo ki quotation Friday ko aayega"))
        assertEquals(DeviceCommand.Email("वर्मा जी", "कोटेशन शुक्रवार को आएगा"), cmd("वर्मा जी को मेल करो कि कोटेशन शुक्रवार को आएगा"))
        assertEquals(DeviceCommand.Email("Amit", ""), cmd("Hey Deep, email Amit"))
        assertNull(cmd("check my mail"))
        assertNull(cmd("remind me to mail the invoice tomorrow"))
        assertNull(cmd("what is the email id of Verma ji"))
    }

    @Test fun yesAndNoInBothLanguages() {
        for (s in listOf("yes", "ok", "Okay.", "haan", "हाँ", "जी हाँ", "ठीक है", "भेज दो", "ओके", "send it", "haan bhej do", "Yes, send it", "ok send")) assertEquals(s, true, Confirmation.parse(s))
        for (s in listOf("no", "nahi", "नहीं", "मत भेजो", "cancel", "don't send", "rehne do", "रहने दो", "Don't send it.")) assertEquals(s, false, Confirmation.parse(s))
        for (s in listOf("make it shorter", "add that I will call tomorrow", "थोड़ा विनम्र बनाओ", "")) assertNull(s, Confirmation.parse(s))
        // Said with a word more, as the phone's own recognition writes it. Anything that asks for something else is neither.
        for (s in listOf("हां कर दो", "हाँ कर दो", "जी हाँ ठीक है", "हाँ जी भेज दो", "ओके कर दीजिए", "haan kar do", "yes please")) assertEquals(s, true, Confirmation.parse(s))
        for (s in listOf("नहीं रहने दो", "जी नहीं", "नहीं मत करो", "नहीं जी रहने दीजिए", "नहीं अभी नहीं", "no dont send")) assertEquals(s, false, Confirmation.parse(s))
        for (s in listOf("हाँ लेकिन कल भेजना", "हाँ और पापा को भी बता दो", "नहीं शर्मा जी को भेजो", "ठीक है पर थोड़ा छोटा करो")) assertNull(s, Confirmation.parse(s))
    }

    private val contacts = listOf(
        ContactEntry("Papa", listOf("+911111111111")), ContactEntry("Mummy", listOf("+912222222222")), ContactEntry("Sharma Ji", listOf("+913333333333")),
        ContactEntry("Ramesh Sharma Plumber", listOf("+914444444444")), ContactEntry("Verma Traders", listOf("+915555555555"), listOf("accounts@example.com")),
        ContactEntry("दीपक भैया", listOf("+916666666666")), ContactEntry("Amit Kumar", listOf("+917777777777")), ContactEntry("Amit Singh", listOf("+918888888888")),
        ContactEntry("Pooja", listOf("+919999999999")), ContactEntry("Papaya Fruit Shop", listOf("+910000000000"))
    )
    private fun who(s: String) = NameMatcher.unique(NameMatcher.rank(s, contacts))?.contact?.name

    @Test fun spokenNamesFindContactsAcrossScripts() {
        assertEquals("Papa", who("papa"))
        assertEquals("Papa", who("पापा"))
        assertEquals("Papa", who("father"))
        assertEquals("Papa", who("dad"))
        assertEquals("Mummy", who("mom"))
        assertEquals("Mummy", who("मम्मी"))
        assertEquals("Sharma Ji", who("शर्मा जी"))
        assertEquals("Sharma Ji", who("sharma"))
        assertEquals("Verma Traders", who("वर्मा ट्रेडर्स"))
        assertEquals("Verma Traders", who("verma traders"))
        assertEquals("दीपक भैया", who("deepak"))
        assertEquals("Pooja", who("puja"))
        assertEquals("Amit Kumar", who("amit kumar"))
    }

    @Test fun anAmbiguousOrUnknownNameIsNotGuessed() {
        assertNull("two Amits: must ask", who("amit"))
        assertEquals(2, NameMatcher.rank("amit", contacts).size)
        assertNull(who("rahul"))
        assertTrue(NameMatcher.rank("rahul", contacts).isEmpty())
        assertNull(who("boss"))
        assertNotNull(NameMatcher.rank("ramesh", contacts).firstOrNull { it.contact.name.startsWith("Ramesh") })
    }

    @Test fun theFirstCheckGoesBySoundNotSpelling() {
        // "Hey Jeno" as the small model may write it; which of these it really writes on the phone is in its record ("wake check: ...").
        for (heard in listOf("Hey Jeno", "Hey Geno", "Hey Gino", "He Jeno", "Hey, Jeno.", "Hey Juno", "Hey Jenu", "हे जेनो", "हे जीनो", "Hey Jeno, papa ko call karo", "Jeno, battery kitni hai", "Geno.", "and Jeno, battery kidney", "H.E.No, battery can't be"))
            assertTrue(heard, WakeGate.matches(heard))
        // Not the wake words: the old ones are "Deep", which is in the user's own name.
        for (heard in listOf("", "Hello, how are you", "The meeting is at five", "Today my work", "He said it was fine", "Hey Deep", "Deep, Vagy can be hit.", "Deepranjan ji aaye the",
            "आज मेरे कौन से काम बाकी हैं", "Thank you"))
            assertTrue(heard, !WakeGate.matches(heard))
    }

    @Test fun overheardSpeechIsIgnoredUnlessItIsAnUnmistakablePhoneCommand() {
        val long = 6f
        assertEquals(WakeDecision.Result.Request("पापा को कॉल करो"), WakeDecision.decide("खेत दीप पापा को कॉल करो", long))
        assertEquals(WakeDecision.Result.Request("आज मेरे कौन से काम बाकी है"), WakeDecision.decide("हे दीप आज मेरे कौन से काम बाकी है", long))
        assertEquals(WakeDecision.Result.Request("बैटरी कितनी है"), WakeDecision.decide("हे जेनो बैटरी कितनी है", long))
        assertEquals(WakeDecision.Result.Request("बैटरी कितनी है"), WakeDecision.decide("जीनो बैटरी कितनी है", long))
        assertEquals(WakeDecision.Result.Request("YouTube kholo"), WakeDecision.decide("Hey Jeno, YouTube kholo", long))
        // What is left of "जेनो" in the phone's writing is not part of the request.
        assertEquals("बैटरी कितनी है", com.deepranjan.ai.core.agent.WakePhrase.stripAfterWake("हे जी बैटरी कितनी है"))
        assertEquals("", com.deepranjan.ai.core.agent.WakePhrase.stripAfterWake("जी"))
        // The speech model dropped the wake words: a clear phone command still counts...
        assertEquals(WakeDecision.Result.Request("इसको रिप्लाई करो"), WakeDecision.decide("इसको रिप्लाई करो", long))
        assertEquals(WakeDecision.Result.Request("आखिरी मैसेज पढ़ो"), WakeDecision.decide("आखिरी मैसेज पढ़ो", long))
        // ...ordinary talk does not.
        assertEquals(WakeDecision.Result.Ignore, WakeDecision.decide("कल मुझे डिस्ट्रीब्यूटर से मिलना है", long))
        assertEquals(WakeDecision.Result.Ignore, WakeDecision.decide("सर पटना में पिछले महीने सेल्स बारह प्रतिशत गिरी है", long))
        // The wake words alone, however they were spelled: ask what is wanted.
        assertEquals("an everyday request after garbled wake words", WakeDecision.Result.Request("अभी कितने बजे हैं"), WakeDecision.decide("डी अभी कितने बजे हैं", 3.2f))
        assertEquals(WakeDecision.Result.Request("अभी कितने बचे हैं"), WakeDecision.decide("खे डी अभी कितने बचे हैं", 3.6f))
        for (heard in listOf("हे दीप", "दी", "थे", "हेदी", "यदि")) assertEquals(heard, WakeDecision.Result.AskForRequest, WakeDecision.decide(heard, 2.6f))
        // Found on the phone: "Hey Deep" was heard, and the request after it came out as nothing. It is asked for again, not dropped.
        for (seconds in listOf(6f, 8f)) assertEquals(WakeDecision.Result.AskForRequest, WakeDecision.decide("", seconds))
        assertEquals(WakeDecision.Result.AskForRequest, WakeDecision.decide("हे दी", 7f))
    }

    @Test fun theListenerReturnsOnlyUtterancesThatPassTheFirstCheck() = kotlinx.coroutines.runBlocking {
        fun tone(seconds: Float, level: Float) = FloatArray((seconds * 16000).toInt()) { i -> level * kotlin.math.sin(i * 0.2f) }
        suspend fun run(capture: WakeCapture, pcm: FloatArray): List<FloatArray> {
            val out = ArrayList<FloatArray>(); var i = 0
            while (i + 320 <= pcm.size) { capture.feed(pcm.copyOfRange(i, i + 320))?.let { out += it }; i += 320 }
            return out
        }
        val audio = tone(1f, 0.001f) + tone(3f, 0.2f) + tone(2f, 0.001f) + tone(0.2f, 0.2f) + tone(1.5f, 0.001f) + tone(4f, 0.2f) + tone(2f, 0.001f)
        var heads = 0
        val yes = WakeCapture { head -> heads++; assertTrue("the check sees at most 2.4 s", head.size <= 2.4f * 16000 + 1); true }
        val got = run(yes, audio)
        assertEquals("two utterances; the 0.2 s click is not one", 2, got.size)
        assertEquals(2, heads)
        assertTrue("the whole utterance is returned, with its start", got[0].size in (3.0f * 16000).toInt()..(5.1f * 16000).toInt())
        val no = WakeCapture { false }
        assertTrue(run(no, audio).isEmpty())
        assertEquals("each utterance is checked once, not continuously", 2, no.gateChecks)
        // Silence costs nothing.
        val quiet = WakeCapture { error("must not be called") }
        assertTrue(run(quiet, tone(20f, 0.001f)).isEmpty())
    }
}
