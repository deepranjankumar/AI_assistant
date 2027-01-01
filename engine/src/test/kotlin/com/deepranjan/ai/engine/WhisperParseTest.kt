package com.deepranjan.ai.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class WhisperParseTest {
    @Test fun parsesSegmentsDropsNoiseAndDuplicateFragments() {
        val raw = "lang=hi\n" +
            "30\t6490\tचलिए शुरू करते हैं\n" +
            "13730\t13830\tठीक है, तो ताइ करते हैं कि अब से डिस्पै\uFFFD\n" +
            "13730\t17730\tठीक है, तो ताइ करते हैं कि अब से डिस्पैच हर सोमवार को होगा।\n" +
            "18000\t19000\t[BLANK_AUDIO]\n" +
            "28070\t28170\t\uFFFD\n" +
            "28070\t34310\tठीक है, सर।\n" +
            "garbage line\n"
        val t = WhisperModel.parse(raw)
        assertEquals("hi", t.language)
        assertEquals(listOf(30L, 13730L, 28070L), t.segments.map { it.startMs })
        assertEquals("ठीक है, तो ताइ करते हैं कि अब से डिस्पैच हर सोमवार को होगा।", t.segments[1].text)
        assertEquals("चलिए शुरू करते हैं ठीक है, तो ताइ करते हैं कि अब से डिस्पैच हर सोमवार को होगा। ठीक है, सर।", t.text)
        assertEquals(0, WhisperModel.parse("lang=\n").segments.size)
        assertEquals("", WhisperModel.parse("").language)
    }

    /** The fast cores are found from each core's top speed, as on the phones this runs on. */
    @Test fun theFastCoresOfAPhoneAreFound() {
        fun cores(vararg speeds: Long) = FastCores.pick(speeds.mapIndexed { n, s -> n to s })
        // Dimensity 7350: six cores at 2.0 GHz, two at 3.0 GHz (cores 6 and 7).
        assertEquals(2 to 0xC0L, cores(2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 3_000_000, 3_000_000))
        // One prime core, three big, four small: the prime and the big ones.
        assertEquals(4 to 0xF0L, cores(2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_800_000, 2_800_000, 2_800_000, 3_200_000))
        assertEquals(4 to 0xF0L, cores(1_800_000, 1_800_000, 1_800_000, 1_800_000, 2_200_000, 2_200_000, 2_200_000, 3_000_000))
        // All alike, or not known: no choice is made.
        assertEquals(0 to 0L, cores(2_400_000, 2_400_000, 2_400_000, 2_400_000))
        assertEquals(0 to 0L, cores())
    }
}
