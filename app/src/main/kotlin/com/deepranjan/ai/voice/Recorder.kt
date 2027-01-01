package com.deepranjan.ai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.core.speech.SpeechEnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class MicrophonePermissionMissing : Exception("Microphone permission has not been granted.")

/**
 * Captures one spoken command from the microphone: 16 kHz mono, stops by itself after the
 * speaker pauses. Runs only while the user is on the screen and has tapped the microphone.
 */
class CommandRecorder(private val context: Context) {
    companion object {
        /** The pause that ends a request. Longer feels slow, shorter cuts people off between words. */
        const val END_SILENCE_SECONDS = 0.9f
        /** After only a word or two ("Remind me...") people often stop to think: wait a little longer. */
        /** With a fast speech model the sentence is checked this soon into a pause. */
        const val EARLY_MS = 400
        const val PATIENT_SILENCE_SECONDS = 1.4f
        private const val FRAME_MS = 50
        private const val THINKING_SECONDS = 0.6f
    }


    private val _level = MutableStateFlow(0f)
    /** Input loudness 0..1 for the on-screen meter, so it is always visible that the mic is live. */
    val level: StateFlow<Float> = _level
    @Volatile private var stopRequested = false
    /** Reading in a pause is not part of the recording: when the recording ends, it does not wait for a reading that no longer matters. */
    private val beside = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Whether the last recording ended because [record]'s `complete` found the request complete in a pause. */
    @Volatile var endedEarly = false
        private set
    /** How loud the speech of the last recording was (0..1), without the quiet between the words. Somebody speaking to the phone is far louder than talk elsewhere in the room. */
    @Volatile var speechLevel = 0f
        private set

    fun stop() { stopRequested = true }

    /** Lets another listener (the phone's own speech recognition) move the same on-screen meter. */
    fun showLevel(value: Float) { _level.value = value }

    @SuppressLint("MissingPermission")
    /** @param shortAnswer a yes or no is expected, so one word is a complete answer.
     *  @param waitMs how long to wait for the first word. */
    /**
     * @param complete asked once in every pause, after [EARLY_MS] of quiet, with what was recorded so far. It answers
     *   -1 when the request is not complete, and otherwise how many more milliseconds of quiet make it certain
     *   (0 for a short order, a little more for a question, which people more often go on with). Recording then
     *   ends there, unless the speaker goes on first. With it the pause that ends everything else can be long
     *   ([PATIENT_SILENCE_SECONDS]), so that a speaker who stops to think is not cut off.
     */
    suspend fun record(maxSeconds: Int = 30, silenceSeconds: Float = END_SILENCE_SECONDS, shortAnswer: Boolean = false, waitMs: Int = 8_000, complete: (suspend (FloatArray) -> Int)? = null): FloatArray =
        MicArbiter.foreground { capture(maxSeconds, silenceSeconds, shortAnswer, waitMs, complete) }

    @SuppressLint("MissingPermission")
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun capture(maxSeconds: Int, silenceSeconds: Float, shortAnswer: Boolean, waitMs: Int, complete: (suspend (FloatArray) -> Int)?): FloatArray = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw MicrophonePermissionMissing()
        stopRequested = false
        endedEarly = false
        val min = AudioRecord.getMinBufferSize(Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Four seconds of buffer. With half a second, whatever was said while this loop was held up was thrown
        // away by the microphone: the word after a pause went missing.
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, Audio.SAMPLE_RATE * 2 * 4))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not be opened" }
        val out = java.io.ByteArrayOutputStream()
        val buf = ShortArray(Audio.SAMPLE_RATE * FRAME_MS / 1000)
        val bytes = java.nio.ByteBuffer.allocate(buf.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val end = SpeechEnd(FRAME_MS, (silenceSeconds * 1000).toInt(), if (shortAnswer) 0 else (THINKING_SECONDS * 1000).toInt(), waitMs, longExtraMs = if (shortAnswer) 0 else 600)
        var totalMs = 0
        var asked = false
        // The sentence so far is read beside the recording, never inside it: the microphone is read without a break.
        var reading: Deferred<Int>? = null
        var endAtQuietMs = -1                     // the pause at which a request that was found complete ends
        var loudSum = 0f
        var loudFrames = 0
        try {
            rec.startRecording()
            while (coroutineContext.isActive && !stopRequested && totalMs < maxSeconds * 1000) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) break
                bytes.clear(); for (i in 0 until n) bytes.putShort(buf[i])
                out.write(bytes.array(), 0, n * 2)
                val rms = Audio.rms(buf, n)
                _level.value = (rms * 6f).coerceIn(0f, 1f)
                totalMs += n * 1000 / Audio.SAMPLE_RATE
                if (end.feed(rms)) break
                if (end.quietMs == 0) { loudSum += rms; loudFrames++ }
                if (end.quietMs == 0) {
                    // The speaker went on: what was read in the pause is no longer the whole request.
                    asked = false; reading?.cancel(); reading = null; endAtQuietMs = -1
                } else if (complete != null && !asked && end.heardSpeech && end.quietMs >= EARLY_MS) {
                    asked = true
                    val soFar = Audio.pcm16ToFloat(out.toByteArray())
                    reading = beside.async { runCatching { complete(soFar) }.getOrDefault(-1) }
                }
                val r = reading
                if (r != null && r.isCompleted) {
                    reading = null
                    val more = if (r.isCancelled) -1 else r.getCompleted()
                    if (more >= 0) endAtQuietMs = EARLY_MS + more
                }
                if (endAtQuietMs >= 0 && end.quietMs >= endAtQuietMs) { endedEarly = true; break }
            }
        } finally {
            reading?.cancel()
            speechLevel = if (loudFrames > 0) loudSum / loudFrames else 0f
            runCatching { rec.stop() }
            rec.release()
            _level.value = 0f
        }
        if (!end.heardSpeech) FloatArray(0) else Audio.pcm16ToFloat(out.toByteArray())
    }
}
