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
}
