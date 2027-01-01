package com.deepranjan.ai.core

import com.deepranjan.ai.core.speech.EnglishInHindi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishInHindiTest {
    private fun voice(text: String) = EnglishInHindi.forVoice(text)

    @Test fun theTableIsThereAndEveryWordInItIsFound() {
        assertTrue("words in the table: ${EnglishInHindi.size}", EnglishInHindi.size > 25_000)
        val lines = javaClass.getResourceAsStream("/english-in-hindi.tsv")!!.bufferedReader(Charsets.UTF_8).readLines()
        var checked = 0
        for ((i, line) in lines.withIndex()) {
            val (english, hindi) = line.split('\t')
            assertTrue("line ${i + 1}: $line", english.matches(Regex("[a-z']+")) && hindi.isNotBlank())
            assertFalse("Latin letters left in line ${i + 1}: $line", hindi.any { it in 'a'..'z' || it in 'A'..'Z' })
            if (i % 7 == 0) { assertEquals(line, hindi, EnglishInHindi.said(english)); checked++ }
        }
        assertTrue(checked > 3_000)
    }

    @Test fun hindiIsLeftExactlyAsItIs() {
        val hindi = "आज आपकी 3 बैठकें हैं, पहली सुबह 10 बजे।"
        assertSame(hindi, voice(hindi))
    }

    @Test fun englishWordsInAHindiSentenceAreWrittenAsTheySound() {
        assertEquals("आज आपकी कोई मीटिंग नहीं है।", voice("आज आपकी कोई meeting नहीं है।"))
        assertEquals("मार्केटिंग का बजट और कैपिटल", voice("marketing का budget और capital"))
        assertEquals("सूरज ईस्ट दिशा में उगता है", voice("सूरज east दिशा में उगता है"))
        assertEquals("पेमेंट कल तक क्लियर करना है", voice("Payment कल तक clear करना है"))
        assertEquals("ऑफ़िस का नया प्रोजेक्ट", voice("Office का नया PROJECT"))
    }

    @Test fun shortFormsInCapitalsAreSpelledOut() {
        assertEquals("जी एस टी और यू पी आई", voice("GST और UPI"))
        assertEquals("एच डी एफ़ सी बैंक", voice("HDFC bank"))
        assertEquals("आई टी और ए आई", voice("IT और AI"))
        assertEquals("पैन कार्ड और सिम", voice("PAN card और SIM"))
        assertEquals("ओके", voice("OK"))
    }

    @Test fun timesAndDottedLettersAreSaidLetterByLetter() {
        assertEquals("शाम 5 पी एम", voice("शाम 5 PM"))
        assertEquals("सुबह 9 ए एम", voice("सुबह 9 am"))
        assertEquals("सुबह 9 ए एम पर", voice("सुबह 9 a.m. पर"))
        assertEquals("4जी और 5जी", voice("4G और 5G"))
    }

    @Test fun namesOfAppsAndJoinedWords() {
        assertEquals("व्हाट्सऐप पर भेजो", voice("WhatsApp पर भेजो"))
        assertEquals("यूट्यूब और ज़ोमैटो", voice("YouTube और Zomato"))
        assertEquals("पे नाउ", voice("PayNow"))
    }

    @Test fun endingsAndShortForms() {
        assertEquals("कंपनीज़ प्रॉफ़िट", voice("company's profit"))
        assertEquals("डोंट वरी", voice("don't worry"))
        assertEquals("डॉक्टर शर्मा से मिलना है।", voice("Dr. Sharma से मिलना है।"))
    }

    @Test fun indianNamesAreSaidTheIndianWay() {
        assertEquals("राहुल शर्मा को कॉल कर रहा हूँ", voice("Rahul Sharma को call कर रहा हूँ"))
        assertEquals("अमित कुमार गुप्ता", voice("Amit Kumar Gupta"))
        assertEquals("दीपक सिंह, पटना", voice("Deepak Singh, Patna"))
        assertEquals("प्रिया जी", voice("Priya ji"))
    }

    @Test fun aWordInNoListIsReadAsHindiInLatinLetters() {
        assertEquals("मल्विया", EnglishInHindi.bySpelling("malviya"))
        assertEquals("संजय", EnglishInHindi.bySpelling("sanjay"))
        assertEquals("रंजीत", EnglishInHindi.bySpelling("ranjeet"))
        assertEquals("चौबे", EnglishInHindi.bySpelling("choubey"))
        assertEquals("भूपेंद्रा", EnglishInHindi.bySpelling("bhoopendra"))
        assertEquals("मित्तल", EnglishInHindi.bySpelling("mittal"))
        assertEquals("लड्डू", EnglishInHindi.bySpelling("laddu"))
        assertEquals("बज़ार", EnglishInHindi.bySpelling("bazar"))
        // Nothing in Latin letters is ever handed to the voice.
        for (w in listOf("Xyzzyq", "Qwertyuiop", "Lokhandwala", "Thiruvananthapuram", "Vishwakarma", "O'Brien")) {
            val said = voice(w)
            assertTrue("$w -> $said", said.isNotBlank() && said.none { it in 'a'..'z' || it in 'A'..'Z' })
        }
    }
}
