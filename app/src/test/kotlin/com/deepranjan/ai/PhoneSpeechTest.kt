package com.deepranjan.ai

import com.deepranjan.ai.voice.PhoneSpeech
import com.deepranjan.ai.voice.PhoneSpeech.Has
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the phone says about its own speech recognition, read into the four cases the app acts on. */
class PhoneSpeechTest {
    @Test fun thePhonesAnswerAboutALanguageIsReadRight() {
        val offered = listOf("en-US", "en-IN", "hi-IN", "ta-IN")
        assertEquals("offered, not fetched: the case of a new phone", Has.CAN_BE_FETCHED, PhoneSpeech.state("hi-IN", listOf("en-US"), emptyList(), offered))
        assertEquals(Has.COMING, PhoneSpeech.state("hi-IN", listOf("en-US"), listOf("hi-IN"), offered))
        assertEquals(Has.INSTALLED, PhoneSpeech.state("hi-IN", listOf("en-US", "hi-IN"), emptyList(), offered))
        assertEquals("some phones name the language without the country", Has.INSTALLED, PhoneSpeech.state("hi-IN", listOf("hi"), emptyList(), emptyList()))
        assertEquals(Has.NOT_OFFERED, PhoneSpeech.state("hi-IN", listOf("en-US"), emptyList(), listOf("en-US", "en-IN")))
        assertEquals("English of another country is not Indian English", Has.CAN_BE_FETCHED, PhoneSpeech.state("en-IN", listOf("en-US"), emptyList(), offered))
        assertEquals(Has.NOT_OFFERED, PhoneSpeech.state("hi-IN", emptyList(), emptyList(), emptyList()))
    }

    private fun written(vararg whileSpeaking: String) = PhoneSpeech.Written().apply { whileSpeaking.forEach(::now) }

    @Test fun whatThePhoneWroteInPiecesIsKeptTogether() {
        // The ordinary case: each time a little more, and the last word on it is the whole sentence.
        assertEquals("अभी कितने बजे हैं", written("अभी", "अभी कितने", "अभी कितने बजे").whole("अभी कितने बजे हैं"))
        // A correction of what was written is not a new piece.
        assertEquals("भारत की राजधानी क्या है", written("आरती", "आरती की", "भारत की राजधानी", "भारत की राजधानी क्या").whole("भारत की राजधानी क्या है"))
        // Heard on the user's phone: the first half was closed, and the last word on it was the second half alone.
        val gst = written("जीएसटी", "जीएसटी में", "जीएसटी में इनपुट टैक्स", "जीएसटी में इनपुट टैक्स क्रेडिट", "क्या", "क्या होता", "क्या होता है")
        assertEquals("जीएसटी में इनपुट टैक्स क्रेडिट क्या होता है", gst.soFar())
        assertEquals("जीएसटी में इनपुट टैक्स क्रेडिट क्या होता है", gst.whole("क्या होता है"))
        // ... and when the phone gives the whole sentence after all, nothing is said twice.
        assertEquals("जीएसटी में इनपुट टैक्स क्रेडिट क्या होता है", written("जीएसटी में इनपुट टैक्स क्रेडिट", "क्या होता है").whole("जीएसटी में इनपुट टैक्स क्रेडिट क्या होता है"))
        // Seen on the user's phone, with the times: two words stood, a second passed, and two other words stood in their place.
        val gap = PhoneSpeech.Written().apply { now("ग", 2900); now("जीएसटी", 3100); now("जीएसटी में", 3400); now("क्रेडिट क्या", 4900); now("क्रेडिट क्या होता है", 5400) }
        assertEquals("जीएसटी में क्रेडिट क्या होता है", gap.whole("क्रेडिट क्या होता है"))
        // The same change written at once is a correction, and so is one that keeps a word.
        val corrected = PhoneSpeech.Written().apply { now("व्हेयर कैन", 3000); now("मेरा कौन सा", 3300); now("मेरा कौन सा काम", 3600) }
        assertEquals("मेरा कौन सा काम बाकी है", corrected.whole("मेरा कौन सा काम बाकी है"))
        val kept = PhoneSpeech.Written().apply { now("आरती की", 3000); now("भारत की राजधानी", 4200) }
        assertEquals("भारत की राजधानी क्या है", kept.whole("भारत की राजधानी क्या है"))
        // An empty last word does not undo what was written; nothing written and nothing said stays nothing.
        assertEquals("अभी कितने", written("अभी", "अभी कितने").whole(""))
        assertEquals("", written().whole(""))
        assertEquals("टॉर्च जला दो", written().whole("टॉर्च जला दो"))
    }
}
