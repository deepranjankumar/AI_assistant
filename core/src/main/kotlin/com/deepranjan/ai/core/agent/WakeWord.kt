package com.deepranjan.ai.core.agent

import com.deepranjan.ai.core.speech.RoomNoise
import kotlin.math.sqrt

/**
 * Decides whether the first two seconds of an utterance were "Hey Deep".
 *
 * A very small speech model listens to the start of every utterance. It hears the phrase but
 * spells it unpredictably ("He Deep", "Head deep", "hédip", "HD"), so the decision is made on how
 * the words sound, not how they are spelled. Measured results are in docs/MODEL_SELECTION.md.
 */
object WakeGate {
    /** The wake words are "Hey Jeno" (chosen by the user on 1 January 2027 in place of "Hey Deep": "Deep" is in their own name). */
    const val PROMPT = "Hey Jeno,"
    private val targets = listOf("hejeno", "hijeno", "ejeno", "hejino", "hegeno", "hejenu")
    private val devanagari = Regex("^\\W*(हे|है|हेय|हाय|ए|अरे|हेई)\\s*(जेनो|जीनो|जिनो|जेनु|जेनू|ज़ेनो|जैनो|जेनों|जीनों|गीनो)")
    private val nameAlone = Regex("^\\W*([\\p{L}']+[\\s,]+)?(jeno|geno|gino|zeno|jino|jenno|jeeno)\\s*([,.!?]|$)", RegexOption.IGNORE_CASE)

    fun matches(transcript: String): Boolean {
        val t = transcript.trim()
        if (t.isEmpty()) return false
        if (devanagari.containsMatchIn(t)) return true
        val words = Regex("[^\\s,.!?;:\"]+").findAll(java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKD)).map { it.value }.take(3).toList()
        if (words.isEmpty()) return false
        // "H.E.No" is three pieces here: the first three are also taken together.
        val candidates = listOfNotNull(NameMatcher.key(words[0]), if (words.size >= 2) NameMatcher.key(words[0] + words[1]) else null,
            if (words.size >= 3 && words.take(3).all { it.length <= 2 }) NameMatcher.key(words[0] + words[1] + words[2]) else null)
        // The name with its comma, after one word that was "Hey" (written "and" on the phone) or with the "Hey" lost.
        if (nameAlone.containsMatchIn(t)) return true
        return candidates.any { c -> c.length >= 4 && targets.any { NameMatcher.distance(c, it) <= 2 } }
    }

    /**
     * Second opinion from the full speech model's transcript of the whole utterance: it must at
     * least start with something like the phrase. Deliberately loose, because that model also
     * misspells it ("खेत दीप", "के दीप", "हेदी"); its job is only to stop obvious false alarms.
     */
    fun plausible(fullTranscript: String): Boolean {
        val w = Translit.words(fullTranscript).take(2)
        if (w.isEmpty()) return false
        val k = w.map { NameMatcher.key(it) }
        return k[0].startsWith("he") || k[0].startsWith("hi") || k[0] in setOf("e", "ai", "a", "are", "ok") ||
            k.any { it.length <= 6 && (it.startsWith("je") || it.startsWith("ji") || it.startsWith("ge") || it.startsWith("gi")) && it.endsWith("o") }
    }
}

/**
 * What to do with an utterance the listener passed on, given what the full speech model heard.
 *
 * The first check hears "Hey Deep" well but also lets a little other speech through (about 2 in
 * 100 utterance starts in measurement), so the full transcript gets a say:
 *  - a very short utterance is the wake words alone: ask for the request;
 *  - a transcript that begins like the wake words: the rest is the request;
 *  - a transcript without them (the speech model often drops such a short opening) counts only
 *    when it is an unmistakable phone command such as "पापा को कॉल करो"; anything else is ignored,
 *    so overheard conversation cannot become a task or a question.
 */
object WakeDecision {
    sealed interface Result {
        data object Ignore : Result
        data object AskForRequest : Result
        data class Request(val text: String) : Result
    }

    fun decide(fullTranscript: String, audioSeconds: Float, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Result {
        val text = fullTranscript.trim()
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        // The wake check heard "Hey Deep" and the speech model then made out next to nothing: the request was there but
        // was not caught (seen on the phone: 6 and 8 seconds of sound written as ""). It is asked for again, with the
        // phone's own recognition, rather than dropped without a word.
        if (words <= 2) return Result.AskForRequest
        val rest = WakePhrase.stripAfterWake(text)
        return when {
            WakeGate.plausible(text) -> if (rest.isBlank()) Result.AskForRequest else Result.Request(rest)
            DeviceCommandParser.parse(rest) != null -> Result.Request(rest)
            // "Hey Deep, what time is it": the Hindi speech model often garbles the wake words, but the
            // wake check has already heard them, and what follows is unmistakably meant for an assistant.
            QuickCommandParser.parse(rest, now).let { it != null && it !is QuickCommand.SmallTalk } -> Result.Request(rest)
            else -> Result.Ignore
        }
    }
}

/**
 * Follows the microphone and returns one complete utterance when it began with the wake words.
 *
 * Feed it 20 ms frames. Speech is found by loudness against the room's own noise level. When an
 * utterance has run for [gateSeconds] (or ended sooner) its beginning is handed to [gate]; if the
 * gate says no, the rest of that utterance is ignored. If it says yes, listening continues until
 * the speaker pauses, and the whole utterance is returned.
 */
class WakeCapture(
    private val sampleRate: Int = 16_000,
    private val gateSeconds: Float = 2.2f,
    // A question has pauses in it: the request after "Hey Deep" ends after this much silence, as in the assistant sheet.
    private val endSilenceMs: Int = 1400,
    private val maxSeconds: Int = 30,
    private val gate: suspend (FloatArray) -> Boolean
) {
    private enum class State { IDLE, SPEECH, ACCEPTED, REJECTED }
    private var state = State.IDLE
    private var loudFrames = 0
    private var quietMs = 0
    private var loudMs = 0
    private var room: RoomNoise? = null
    private val pre = ArrayDeque<FloatArray>()           // the last 300 ms, so the first syllable is not cut off
    private var buf = FloatArray(sampleRate * 4)
    private var len = 0
    /** How many utterance beginnings were handed to the gate (for battery accounting and tests). */
    var gateChecks = 0; private set
    /**
     * [onBegin] when an utterance begins, with its first sound; [onMore] with every frame of it that follows, while the
     * wake words are being checked and after; [onRejected] when it was not the wake words; [onAccepted] when it was.
     * Whoever listens alongside can so start on an utterance before it is known to be for the assistant.
     */
    var onBegin: ((FloatArray) -> Unit)? = null
    var onMore: ((FloatArray) -> Unit)? = null
    var onRejected: (() -> Unit)? = null
    var onAccepted: ((FloatArray) -> Unit)? = null
    /** Whether the wake words were recognised in the utterance now being heard. */
    val accepted: Boolean get() = state == State.ACCEPTED

    /** The utterance heard so far, when the one listening has all it needs before the pause that would end it. */
    fun finish(): FloatArray { val out = buf.copyOf(len); reset(); return out }

    private fun append(f: FloatArray) {
        if (len + f.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + f.size))
        f.copyInto(buf, len); len += f.size
    }

    private fun rms(f: FloatArray): Float { var s = 0.0; for (x in f) s += x * x; return sqrt(s / f.size.coerceAtLeast(1)).toFloat() }

    fun reset() { state = State.IDLE; len = 0; loudFrames = 0; quietMs = 0; loudMs = 0; pre.clear() }

    suspend fun feed(frame: FloatArray): FloatArray? {
        val level = rms(frame)
        val ms = frame.size * 1000 / sampleRate
        val loud = (room ?: RoomNoise(ms.coerceAtLeast(1)).also { room = it }).isLoud(level)
        when (state) {
            State.IDLE -> {
                if (!loud) loudFrames = 0 else loudFrames++
                pre.addLast(frame); while (pre.size > 300 / ms.coerceAtLeast(1)) pre.removeFirst()
                if (loudFrames >= 3) {                      // 60 ms of sound: an utterance has begun
                    state = State.SPEECH; len = 0; quietMs = 0; loudMs = 3 * ms
                    pre.forEach { append(it) }; pre.clear()
                    onBegin?.invoke(buf.copyOf(len))
                }
            }
            State.SPEECH -> {
                append(frame)
                onMore?.invoke(frame)
                quietMs = if (loud) 0 else quietMs + ms
                if (loud) loudMs += ms
                val seconds = len.toFloat() / sampleRate
                // "Hey Deep" takes about half a second to say; anything with less sound than 350 ms is a click or a cough.
                if (seconds >= gateSeconds || (quietMs >= 500 && loudMs >= 350)) {
                    gateChecks++
                    val head = buf.copyOf(minOf(len, (2.4f * sampleRate).toInt()))
                    state = if (gate(head)) State.ACCEPTED else State.REJECTED
                    if (state == State.REJECTED) { len = 0; onRejected?.invoke() } else onAccepted?.invoke(buf.copyOf(len))
                } else if (quietMs >= 500) { reset(); onRejected?.invoke() }          // a click or a cough: too short to be the phrase
            }
            State.REJECTED -> {
                quietMs = if (loud) 0 else quietMs + ms
                if (quietMs >= 400) reset()
            }
            State.ACCEPTED -> {
                append(frame)
                onMore?.invoke(frame)
                quietMs = if (loud) 0 else quietMs + ms
                if (quietMs >= endSilenceMs || len >= maxSeconds * sampleRate) {
                    val out = buf.copyOf(len)
                    reset()
                    return out
                }
            }
        }
        return null
    }
}
