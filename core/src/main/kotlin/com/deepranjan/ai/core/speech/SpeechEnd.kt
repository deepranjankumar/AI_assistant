package com.deepranjan.ai.core.speech

/**
 * How loud the room is right now: the quietest moment of the last five seconds. Speech has gaps
 * between syllables, so it does not raise this; a fan or an engine has none, so within five seconds
 * it counts as part of the room, whenever it was switched on.
 */
class RoomNoise(frameMs: Int, windowMs: Int = 5_000) {
    private val recent = FloatArray((windowMs / frameMs).coerceAtLeast(4))
    private var n = 0
    private val settled = (SETTLE_MS / frameMs).coerceAtLeast(3)

    fun reset() { n = 0 }

    /** Adds one frame's loudness (0..1) and says whether it stands out from the room. */
    fun isLoud(level: Float): Boolean {
        recent[n % recent.size] = level; n++
        // In the first moments there is nothing to compare with: judge by absolute loudness.
        var room = Float.MAX_VALUE
        for (i in 0 until minOf(n, recent.size)) room = minOf(room, recent[i])
        return level > if (n < settled) FLOOR else maxOf(FLOOR, room * RATIO)
    }

    private companion object {
        const val SETTLE_MS = 160
        const val FLOOR = 0.012f
        const val RATIO = 2.5f
    }
}

/**
 * Decides when a spoken request is over. Feed it the loudness of each frame of [frameMs].
 *
 * @param pauseMs the pause that ends a request.
 * @param thinkingMs added while only a word or two have been said ("Remind me..."), when people stop to think.
 * @param waitMs how long to wait for the first word.
 * @param longExtraMs added once somebody has been speaking for several seconds: a long sentence has longer pauses in it.
 */
class SpeechEnd(private val frameMs: Int, private val pauseMs: Int, private val thinkingMs: Int = 0, private val waitMs: Int = 8_000, private val longExtraMs: Int = 0) {
    private val room = RoomNoise(frameMs)
    /** How long it has been quiet since the last sound. */
    var quietMs = 0
        private set
    private var loudMs = 0
    private var totalMs = 0
    val heardSpeech: Boolean get() = loudMs >= MIN_SPEECH_MS

    /** @return true when recording should stop. */
    fun feed(level: Float): Boolean {
        totalMs += frameMs
        if (room.isLoud(level)) { loudMs += frameMs; quietMs = 0 } else quietMs += frameMs
        if (!heardSpeech) {
            if (quietMs >= FORGET_MS) loudMs = 0           // a click or a cough, not the start of a word
            return totalMs >= waitMs
        }
        return quietMs >= pauseMs + (if (loudMs < SHORT_SPEECH_MS) thinkingMs else 0) + (if (loudMs >= LONG_SPEECH_MS) longExtraMs else 0)
    }

    private companion object {
        const val MIN_SPEECH_MS = 200
        const val FORGET_MS = 500
        const val SHORT_SPEECH_MS = 900
        const val LONG_SPEECH_MS = 4_000
    }
}
