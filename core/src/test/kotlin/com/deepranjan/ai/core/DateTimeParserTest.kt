package com.deepranjan.ai.core

import com.deepranjan.ai.core.nlp.DateTimeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class DateTimeParserTest {
    private fun d(s: String) = DateTimeParser.parse(s, NOW).date
    private fun t(s: String) = DateTimeParser.parse(s, NOW).time
    private fun date(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)

    @Test fun relativeDaysInHindiEnglishAndHinglish() {
        assertEquals(TODAY.plusDays(1), d("कल मुझे distributor से मिलना है।"))
        assertEquals(TODAY.plusDays(1), d("Kal shaam 6 baje Sharma ji ke saath meeting rakh do."))
        assertEquals(TODAY.plusDays(1), d("tomorrow morning"))
        assertEquals(TODAY.plusDays(2), d("परसों सुबह दस बजे डॉक्टर के पास जाना है।"))
        assertEquals(TODAY.plusDays(2), d("parso bank jana hai"))
        assertEquals(TODAY.plusDays(2), d("day after tomorrow"))
        assertEquals(TODAY, d("आज रात नौ बजे मुझे दवाई लेने की याद दिलाना।"))
        assertEquals(TODAY, d("aaj shaam ko"))
        assertEquals(TODAY, d("Remind me to call the bank at 4 pm today."))
        assertEquals(null, d("मुझे चाय बिना चीनी के पसंद है"))
    }

    @Test fun kalMeansYesterdayOnlyWithPastTense() {
        assertEquals(TODAY.minusDays(1), d("कल मैं बैंक गया था"))
        assertEquals(TODAY.minusDays(1), d("kal payment kar diya"))
        assertEquals(TODAY.plusDays(1), d("kal payment karna hai"))
    }

    @Test fun weekdays() {
        // NOW is Tuesday 29 Dec 2026.
        assertEquals(date(2027, 1, 1), d("Friday ko supplier ka payment karna hai"))
        assertEquals(date(2027, 1, 4), d("अगले सोमवार को टीम के साथ sales review करना है।"))
        assertEquals(date(2027, 1, 8), d("next Friday"))
        assertEquals(date(2026, 12, 31), d("गुरुवार तक quotation भेज दूँगा"))
        assertEquals(date(2027, 1, 5), d("agle mangalwar ko review meeting"))
        assertEquals(date(2027, 1, 5), d("Tuesday"))
        assertEquals(date(2027, 1, 3), d("ravivar ko"))
    }

    @Test fun explicitDates() {
        assertEquals(date(2027, 1, 5), d("5 January tak deposit follow up karo"))
        assertEquals(date(2027, 1, 5), d("Jan 5"))
        assertEquals(date(2027, 1, 5), d("5 जनवरी को"))
        assertEquals(date(2026, 12, 31), d("31st December"))
        assertEquals(date(2027, 3, 15), d("15 march 2027"))
        assertEquals(date(2027, 2, 10), d("2027-02-10"))
        assertEquals(date(2027, 1, 15), d("15/01/2027"))
        assertEquals(date(2027, 1, 5), d("5 tarikh ko rent dena hai"))
        assertEquals(date(2026, 12, 30), d("30 तारीख"))
        assertEquals(null, d("31 february"))
    }

    @Test fun offsets() {
        assertEquals(TODAY.plusDays(3), d("3 din baad"))
        assertEquals(TODAY.plusDays(2), d("दो दिन बाद"))
        assertEquals(TODAY.plusDays(10), d("in 10 days"))
        assertEquals(TODAY.plusWeeks(1), d("agle hafte"))
        assertEquals(TODAY.plusWeeks(1), d("next week"))
        assertEquals(TODAY.plusMonths(1), d("अगले महीने"))
        assertEquals(TODAY.plusWeeks(2), d("2 hafte baad"))
    }

    @Test fun times() {
        assertEquals(LocalTime.of(16, 0), t("Remind me to call the bank at 4 pm today."))
        assertEquals(LocalTime.of(10, 0), t("परसों सुबह दस बजे डॉक्टर के पास जाना है।"))
        assertEquals(LocalTime.of(18, 0), t("Kal shaam 6 baje Sharma ji ke saath meeting rakh do."))
        assertEquals(LocalTime.of(21, 0), t("आज रात नौ बजे मुझे दवाई लेने की याद दिलाना।"))
        assertEquals(LocalTime.of(16, 30), t("साढ़े 4 बजे"))
        assertEquals(LocalTime.of(17, 15), t("sava paanch baje"))
        assertEquals(LocalTime.of(17, 45), t("paune 6 baje"))
        assertEquals(LocalTime.of(6, 45), t("wake me up at quarter to seven tomorrow morning"))
        assertEquals(LocalTime.of(16, 30), t("half past 4"))
        assertEquals(LocalTime.of(9, 15), t("quarter past nine"))
        assertEquals(LocalTime.of(13, 30), t("डेढ़ बजे lunch"))
        assertEquals(LocalTime.of(14, 30), t("dhai baje"))
        assertEquals(LocalTime.of(9, 30), t("9:30 am"))
        assertEquals(LocalTime.of(15, 45), t("15:45"))
        assertEquals(LocalTime.of(9, 5), t("09:05"))
        assertEquals(LocalTime.of(11, 0), t("11 baje"))
        assertEquals(LocalTime.of(15, 0), t("3 baje"))
        assertEquals(LocalTime.of(16, 20), t("4 बजकर 20 मिनट"))
        assertEquals(LocalTime.of(12, 0), t("at noon"))
        assertEquals(LocalTime.of(14, 0), t("dopahar 2 baje"))
        assertEquals(LocalTime.of(7, 0), t("subah 7 baje walk"))
        assertEquals(LocalTime.of(10, 0), t("meet at 10"))
        assertEquals(null, t("कल मुझे distributor से मिलना है।"))
        assertEquals(null, t("15/01/2027"))
    }

    @Test fun devanagariDigits() {
        assertEquals(LocalTime.of(17, 0), t("शाम ५ बजे"))
        assertEquals(date(2027, 1, 12), d("१२ जनवरी"))
    }

    @Test fun timeWithoutDateResolvesToNextOccurrence() {
        assertEquals(TODAY.atTime(16, 0), DateTimeParser.parse("4 pm", NOW).resolve(NOW))
        assertEquals(TODAY.plusDays(1).atTime(7, 0), DateTimeParser.parse("subah 7 baje", NOW).resolve(NOW))
    }
}

class SpokenFormsTest {
    private fun d(s: String) = com.deepranjan.ai.core.nlp.DateTimeParser.parse(s, NOW).date
    private fun t(s: String) = com.deepranjan.ai.core.nlp.DateTimeParser.parse(s, NOW).time

    /** What a Hindi speech recogniser actually writes: number words and English words in Devanagari. */
    @Test fun recognisedSpeechIsParsedLikeTypedText() {
        assertEquals(java.time.LocalDate.of(2027, 1, 5), d("पाँच जनवरी तक फॉलो अप कीजिए"))
        assertEquals(java.time.LocalDate.of(2027, 1, 15), d("पंद्रह तारीख को rent देना है"))
        assertEquals(java.time.LocalDate.of(2027, 1, 25), d("पच्चीस जनवरी"))
        assertEquals(java.time.LocalDate.of(2027, 1, 1), d("फ्राइडे को सप्लायर का पेमेंट करना है"))
        assertEquals(TODAY.plusDays(1), d("टुमॉरो मीटिंग है"))
        assertEquals(TODAY.plusWeeks(1), d("नेक्स्ट वीक"))
        assertEquals(java.time.LocalDate.of(2027, 1, 4), d("नेक्स्ट मंडे को review"))
        assertEquals(java.time.LocalTime.of(16, 0), t("आज शाम चार बजे बैंक को कॉल करने की याद दिलाना"))
        assertEquals(java.time.LocalTime.of(17, 0), t("5 पीएम पर कॉल"))
        assertEquals(java.time.LocalTime.of(11, 0), t("ग्यारह बजे"))
        assertEquals(TODAY.plusDays(20), d("बीस दिन बाद"))
        // "दो" as a verb ("रख दो") must not turn into a number that changes the meaning.
        assertEquals(java.time.LocalTime.of(18, 0), t("कल शाम 6 बजे मीटिंग रख दो"))
        assertEquals(null, t("यह फाइल मुझे दे दो"))
    }
}

class ChunkPlannerTest {
    private val sr = com.deepranjan.ai.core.speech.Audio.SAMPLE_RATE
    private fun tone(seconds: Double, level: Float) = FloatArray((seconds * sr).toInt()) { if (it % 2 == 0) level else -level }

    @Test fun speechRegionsBecomeUtteranceSizedChunks() {
        val pcm = FloatArray(120 * sr)
        val P = com.deepranjan.ai.core.speech.ChunkPlanner
        fun r(a: Double, b: Double) = com.deepranjan.ai.core.speech.SampleRange((a * sr).toInt(), (b * sr).toInt())
        // Regions 0.1 s apart are one utterance; a real pause starts a new chunk; a 0.1 s blip is dropped.
        val chunks = P.plan(pcm, listOf(r(1.0, 4.0), r(4.1, 9.0), r(9.5, 12.0), r(14.0, 20.0), r(30.0, 30.1)))
        assertEquals(listOf(r(1.0, 9.0), r(9.5, 12.0), r(14.0, 20.0)), chunks)
        // Joining never exceeds the maximum length, and an explicit wider gap joins more.
        val many = (0 until 20).map { r(it * 5.0, it * 5.0 + 4.7) }
        assertTrue(P.plan(pcm, many, joinGapSeconds = 0.5f).all { it.length <= 12 * sr })
        assertEquals(10, P.plan(pcm, many, joinGapSeconds = 0.5f).size)
        assertEquals(20, P.plan(pcm, many).size)
    }

    @Test fun overLongSpeechIsCutAtTheQuietestMoment() {
        // 60 s of speech with a short pause at 21.0-21.4 s: the first cut must land inside that pause.
        val pcm = tone(21.0, 0.2f) + tone(0.4, 0.0005f) + tone(38.6, 0.2f)   // a pause at 21.0-21.4 s
        val P = com.deepranjan.ai.core.speech.ChunkPlanner
        val chunks = P.plan(pcm, listOf(com.deepranjan.ai.core.speech.SampleRange(0, pcm.size)))
        assertTrue(chunks.size >= 5)
        assertTrue(chunks.all { it.length <= 12 * sr })
        val cuts = chunks.map { it.end / sr.toDouble() }
        assertTrue("cuts at $cuts", cuts.any { it in 21.0..21.4 })
        assertEquals(pcm.size, chunks.sumOf { it.length })
        // Without a voice-activity model, speech is found by loudness: three utterances over room noise.
        val noise = 0.001f
        val withPauses = tone(1.0, noise) + tone(4.0, 0.2f) + tone(0.8, noise) + tone(6.0, 0.15f) + tone(30.0, noise) + tone(3.0, 0.2f) + tone(1.0, noise)
        val byEnergy = P.planByEnergy(withPauses)
        assertEquals(3, byEnergy.size)
        assertEquals(listOf(1.0, 5.8, 41.8), byEnergy.map { Math.round(it.start / sr.toDouble() * 10 + 1) / 10.0 })
        assertTrue(byEnergy.sumOf { it.length } < 15 * sr)
        assertTrue(P.planByEnergy(tone(20.0, noise)).isEmpty())
    }
}
