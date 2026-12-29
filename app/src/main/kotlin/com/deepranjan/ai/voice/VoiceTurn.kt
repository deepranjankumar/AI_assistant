package com.deepranjan.ai.voice

import com.deepranjan.ai.ai.AssistantReply

/**
 * One spoken exchange with the assistant, from the request to the last answer: the request is
 * handled, the answer is spoken, and when the assistant asked something ("Send it?") it listens
 * again for the reply, a few times at most.
 *
 * Used when the assistant is opened like the phone's assistant (button, gesture, tile) and by the
 * optional "Hey Deep" listener. Hearing, answering and speaking are passed in, so the same rules
 * hold wherever it runs, and tests can script a conversation.
 */
class VoiceTurn(
    /** Records one utterance and returns what was said; "" when nothing was heard. */
    private val listen: suspend () -> String,
    private val handle: suspend (String) -> AssistantReply,
    private val speak: suspend (String) -> Unit,
    /** Drops whatever question is still open: no answer must never count as a yes. */
    private val cancelPending: () -> Unit,
    private val onState: (State) -> Unit = {}
) {
    enum class Phase { LISTENING, WORKING, SPEAKING, WAITING_FOR_ANSWER, DONE }
    data class State(val phase: Phase, val heard: String = "", val answer: String = "", val asksConfirmation: Boolean = false)

    /** @param first the request if it is already known (it followed the wake words); otherwise it is listened for. */
    suspend fun run(first: String? = null): State {
        var said = first?.trim().orEmpty()
        if (said.isEmpty()) {
            onState(State(Phase.LISTENING))
            said = listen().trim()
            if (said.isEmpty()) return done(State(Phase.DONE, answer = "I did not hear anything."))
        }
        var rounds = 0
        var last: State
        while (true) {
            onState(State(Phase.WORKING, heard = said))
            val reply = handle(said)
            last = State(Phase.SPEAKING, said, reply.text, reply.needsConfirmation)
            onState(last)
            if (reply.speechHi.isNotBlank()) speak(reply.speechHi)
            if (!reply.needsConfirmation) break
            if (rounds++ >= MAX_ROUNDS) { cancelPending(); break }
            onState(last.copy(phase = Phase.WAITING_FOR_ANSWER))
            val answer = listen().trim()
            if (answer.isEmpty()) {
                cancelPending()
                speak("कोई जवाब नहीं मिला, इसलिए मैंने कुछ नहीं किया।")
                last = last.copy(answer = last.answer + "\n\nNo answer was heard, so nothing was done.", asksConfirmation = false)
                break
            }
            said = answer
        }
        return done(last.copy(phase = Phase.DONE))
    }

    private fun done(s: State): State { onState(s); return s }

    companion object { const val MAX_ROUNDS = 4 }
}
