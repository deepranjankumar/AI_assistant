package com.deepranjan.ai.voice

import com.deepranjan.ai.ai.AssistantReply
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Gets one answer and speaks it, without leaving the user in silence:
 *  - sentences are spoken as the model finishes them, not after the whole answer is written;
 *  - when nothing can be said after [ackAfterMs], a short "one moment" shows that the request was heard.
 */
object SpokenReply {
    /**
     * Longer than the model on the graphics chip needs for its first sentence (about two seconds on the phone): said
     * earlier, "one moment" was spoken over nearly every answer, held it back by its own two seconds, and slowed the
     * model to a third while the voice was being made (measured: an action complete after 5.3 s instead of 1.6).
     */
    const val ACK_AFTER_MS = 3_500L
    const val ACK = "एक मिनट, देख रहा हूँ।"

    /**
     * @param handle works out the answer; it passes each finished sentence to the function it is given.
     * @param onReply called as soon as the whole answer is known, while it may still be being spoken.
     */
    suspend fun run(
        speak: suspend (String) -> Unit,
        ackAfterMs: Long = ACK_AFTER_MS,
        onReply: (AssistantReply) -> Unit = {},
        handle: suspend ((String) -> Unit) -> AssistantReply
    ): AssistantReply = coroutineScope {
        val queue = Channel<String>(Channel.UNLIMITED)
        val voice = launch { for (sentence in queue) speak(sentence) }
        val ack = launch { delay(ackAfterMs); queue.trySend(ACK) }
        var streamed = false
        val reply = try {
            handle { sentence -> streamed = true; ack.cancel(); queue.trySend(sentence) }
        } finally { ack.cancel() }
        onReply(reply)
        if (!streamed && reply.speechHi.isNotBlank()) queue.trySend(reply.speechHi)
        queue.close()
        voice.join()
        reply
    }
}
