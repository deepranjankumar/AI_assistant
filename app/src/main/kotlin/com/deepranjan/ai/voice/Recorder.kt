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
import kotlinx.coroutines.Dispatchers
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
        const val EARLY_MS = 550
        const val PATIENT_SILENCE_SECONDS = 1.4f
        private const val FRAME_MS = 50
        private const val THINKING_SECONDS = 0.6f
    }


    private val _level = MutableStateFlow(0f)
    /** Input loudness 0..1 for the on-screen meter, so it is always visible that the mic is live. */
    val level: StateFlow<Float> = _level
    @Volatile private var stopRequested = false

    fun stop() { stopRequested = true }

    /** Lets another listener (the phone's own speech recognition) move the same on-screen meter. */
    fun showLevel(value: Float) { _level.value = value }

    @SuppressLint("MissingPermission")
    /** @param shortAnswer a yes or no is expected, so one word is a complete answer.
     *  @param waitMs how long to wait for the first word. */
    /**
     * @param complete asked once in every pause, after [EARLY_MS] of quiet, with what was recorded so far: when it
     *   answers true the request is complete and recording ends at once. With it the pause that ends a request
     *   can be long ([PATIENT_SILENCE_SECONDS]), so that a speaker who stops to think is not cut off.
     */
    suspend fun record(maxSeconds: Int = 30, silenceSeconds: Float = END_SILENCE_SECONDS, shortAnswer: Boolean = false, waitMs: Int = 8_000, complete: (suspend (FloatArray) -> Boolean)? = null): FloatArray =
        MicArbiter.foreground { capture(maxSeconds, silenceSeconds, shortAnswer, waitMs, complete) }

    @SuppressLint("MissingPermission")
    private suspend fun capture(maxSeconds: Int, silenceSeconds: Float, shortAnswer: Boolean, waitMs: Int, complete: (suspend (FloatArray) -> Boolean)?): FloatArray = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw MicrophonePermissionMissing()
        stopRequested = false
        val min = AudioRecord.getMinBufferSize(Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, Audio.SAMPLE_RATE))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not be opened" }
        val out = java.io.ByteArrayOutputStream()
        val buf = ShortArray(Audio.SAMPLE_RATE * FRAME_MS / 1000)
        val bytes = java.nio.ByteBuffer.allocate(buf.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val end = SpeechEnd(FRAME_MS, (silenceSeconds * 1000).toInt(), if (shortAnswer) 0 else (THINKING_SECONDS * 1000).toInt(), waitMs, longExtraMs = if (shortAnswer) 0 else 600)
        var totalMs = 0
        var asked = false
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
                if (end.quietMs == 0) asked = false
                else if (complete != null && !asked && end.heardSpeech && end.quietMs >= EARLY_MS) {
                    asked = true
                    if (complete(Audio.pcm16ToFloat(out.toByteArray()))) break
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            _level.value = 0f
        }
        if (!end.heardSpeech) FloatArray(0) else Audio.pcm16ToFloat(out.toByteArray())
    }
}
