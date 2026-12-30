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
    private val listen: suspend (For) -> String,
    /** Works out the answer; each finished sentence of it may be passed on early, to be spoken at once. */
    private val handle: suspend (String, (String) -> Unit) -> AssistantReply,
    private val speak: suspend (String) -> Unit,
    /** Drops whatever question is still open: no answer must never count as a yes. */
    private val cancelPending: () -> Unit,
    /** How long the user waits in silence before a short "one moment". */
    private val ackAfterMs: Long = SpokenReply.ACK_AFTER_MS,
    /** Whether to listen once more after an answer, so that the next request needs no button and no wake words. */
    private val followUps: Boolean = false,
    private val onState: (State) -> Unit = {}
) {
    enum class Phase { LISTENING, WORKING, SPEAKING, WAITING_FOR_ANSWER, FOLLOW_UP, DONE }
    /** What is being listened for. */
    enum class For { REQUEST, YES_OR_NO, DETAILS, FOLLOW_UP }
    /** @param yesNo the open question can be answered with yes or no (so buttons make sense). */
    data class State(val phase: Phase, val heard: String = "", val answer: String = "", val asksConfirmation: Boolean = false, val yesNo: Boolean = asksConfirmation)

    /** @param first the request if it is already known (it followed the wake words); otherwise it is listened for. */
    suspend fun run(first: String? = null): State {
        var said = first?.trim().orEmpty()
        if (said.isEmpty()) {
            onState(State(Phase.LISTENING))
            said = listen(For.REQUEST).trim()
            if (said.isEmpty()) return done(State(Phase.DONE, answer = "I did not hear anything."))
        }
        var rounds = 0
        var turns = 0
        var last: State
        while (true) {
            onState(State(Phase.WORKING, heard = said))
            var spoken = State(Phase.SPEAKING, said)
            val request = said
            val reply = SpokenReply.run(speak, ackAfterMs, onReply = { r ->
                spoken = State(Phase.SPEAKING, request, r.text, r.needsConfirmation, r.needsConfirmation && !r.wantsWords)
                onState(spoken)
            }) { sentence -> handle(request, sentence) }
            last = spoken
            if (!reply.needsConfirmation) {
                if (!followUps || reply.endsTurn || turns++ >= MAX_FOLLOW_UPS) break
                onState(last.copy(phase = Phase.FOLLOW_UP))
                said = listen(For.FOLLOW_UP).trim()
                if (said.isEmpty()) break                       // nothing more: the user is done
                rounds = 0
                continue
            }
            if (rounds++ >= MAX_ROUNDS) { cancelPending(); break }
            onState(last.copy(phase = Phase.WAITING_FOR_ANSWER))
            val answer = listen(if (reply.wantsWords) For.DETAILS else For.YES_OR_NO).trim()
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

    companion object { const val MAX_ROUNDS = 4; const val MAX_FOLLOW_UPS = 12 }
}
