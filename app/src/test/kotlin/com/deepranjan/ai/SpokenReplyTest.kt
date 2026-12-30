package com.deepranjan.ai

import com.deepranjan.ai.ai.AssistantReply
import com.deepranjan.ai.voice.SpokenReply
import com.deepranjan.ai.voice.VoiceTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpokenReplyTest {
    @Test fun aQuickAnswerIsSpokenOnceWithNoFiller() = runTest {
        val spoken = ArrayList<String>()
        SpokenReply.run({ spoken += it }) { delay(300); AssistantReply("Done", "हो गया।") }
        assertEquals(listOf("हो गया।"), spoken)
    }

    @Test fun aSlowAnswerIsAcknowledgedFirst() = runTest {
        val spoken = ArrayList<Pair<String, Long>>()
        SpokenReply.run({ spoken += it to currentTime }) { delay(9_000); AssistantReply("Done", "हो गया।") }
        assertEquals(listOf(SpokenReply.ACK to SpokenReply.ACK_AFTER_MS, "हो गया।" to 9_000L), spoken)
    }

    @Test fun sentencesAreSpokenInOrderWhileTheRestIsWrittenAndNeverTwice() = runTest {
        val spoken = ArrayList<Pair<String, Long>>()
        SpokenReply.run({ spoken += it to currentTime; delay(2_000) }) { sentence ->
            delay(1_000); sentence("पहला।"); delay(4_000); sentence("दूसरा।"); delay(4_000)
            AssistantReply("One. Two.", "पहला। दूसरा।")
        }
        assertEquals(listOf("पहला।" to 1_000L, "दूसरा।" to 5_000L), spoken)
    }

    @Test fun aFailureReachesTheCallerAndNothingMoreIsSaid() = runTest {
        val spoken = ArrayList<String>()
        try { SpokenReply.run({ spoken += it }) { delay(100); error("broken") }; fail("the failure was swallowed") }
        catch (e: IllegalStateException) { assertEquals("broken", e.message) }
        delay(5_000)
        assertTrue(spoken.isEmpty())
    }

    @Test fun interruptingStopsTheAnswerAndTheVoice() = runTest {
        val spoken = ArrayList<String>(); var cancelled = false
        val job = launch {
            VoiceTurn(listen = { "question" }, speak = { spoken += it; delay(3_000) }, cancelPending = {}, handle = { _, sentence ->
                try { sentence("पहला।"); delay(5_000); sentence("दूसरा।"); AssistantReply("x", "पहला। दूसरा।") } catch (e: CancellationException) { cancelled = true; throw e }
            }).run()
        }
        delay(1_000); job.cancel(); delay(20_000)
        assertEquals(listOf("पहला।"), spoken); assertTrue(cancelled)
    }
}
