package com.deepranjan.ai

import com.deepranjan.ai.ai.LiteRtRules
import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.core.llm.Prompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/** What the graphics chip's runtime decides before it touches its library: which files are its own, and what of a prompt is read only once. */
class LiteRtRulesTest {
    private val now = LocalDateTime.of(2026, 12, 31, 17, 5)

    @Test fun theFixedInstructionsAreKeptAndTheRestGoesWithTheQuestion() {
        val system = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, "Task: call the bank", false)
        val fixed = LiteRtRules.fixedPartOf(system)
        assertTrue(fixed.startsWith("You are Deepranjan's personal assistant"))
        assertFalse(Prompts.CHANGING_FROM in fixed)
        val changing = LiteRtRules.changingPartOf(system)
        assertTrue(changing.startsWith(Prompts.CHANGING_FROM))
        assertTrue("Task: call the bank" in changing)
        // Nothing of the prompt is lost between the two.
        assertEquals(system.filterNot { it.isWhitespace() }, (fixed + changing).filterNot { it.isWhitespace() })
        // A minute later, and with other saved information, the kept part is the same: it is not read again.
        assertEquals(fixed, LiteRtRules.fixedPartOf(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now.plusMinutes(1), "Meeting: Sharma, 5 pm", false)))
    }

    @Test fun aShortBeginningIsNotWorthKeepingAndAPromptWithoutADateIsKeptWhole() {
        val short = "You help with one thing. ${Prompts.nowLine(now)} The rest of the rules follow here."
        assertEquals("", LiteRtRules.fixedPartOf(short))
        assertEquals("", LiteRtRules.changingPartOf(short))
        val intent = Prompts.intentSystem("Deepranjan")
        assertEquals(intent.trimEnd(), LiteRtRules.fixedPartOf(intent))
        assertEquals("", LiteRtRules.changingPartOf(intent))
    }

    @Test fun itsOwnFilesAreKnownByTheirName() {
        assertTrue(LiteRtRules.isFor(File("gemma-4-E2B-it.litertlm")))
        assertFalse(LiteRtRules.isFor(File("gemma-4-E2B-it-Q4_K_M.gguf")))
        // The catalog's entry for it is a language model with exactly such a file, and it stands before the others: it is the one used when installed.
        val spec = ModelCatalog.byId(ModelCatalog.LITERT_LLM_ID)!!
        assertEquals(ModelKind.LLM, spec.kind)
        assertTrue(LiteRtRules.isFor(File(spec.files.single().name)))
        assertEquals(ModelCatalog.LITERT_LLM_ID, ModelCatalog.all.first { it.kind == ModelKind.LLM }.id)
    }

    @Test fun tokensAreEstimatedNearTheMeasuredNumbers() {
        // Measured on the phone: the fixed spoken-answer instructions, with the list of the phone's actions, and an example beside each, are about 1,650 tokens (more as actions are added).
        val fixed = LiteRtRules.fixedPartOf(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, "", false))
        assertTrue(LiteRtRules.estimateTokens(fixed).toString(), LiteRtRules.estimateTokens(fixed) in 1500..2300)
        assertTrue(LiteRtRules.estimateTokens("भारत की राजधानी क्या है") in 8..18)
        assertEquals(4, LiteRtRules.estimateTokens(""))
    }
}
