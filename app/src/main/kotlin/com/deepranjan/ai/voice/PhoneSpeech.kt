package com.deepranjan.ai.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * The phone's own speech recognition, run on the phone itself (Android's on-device recogniser, on most
 * phones Google's speech service). It is what the phone's keyboard and assistant use: it writes Hindi,
 * English and the mix of both far better than the small models this app can carry, and it gives the
 * words while they are being spoken.
 *
 * It is asked for the on-device recogniser only, which works without the network. The sound goes to
 * that system service, not through this app's own models; that is why it can be switched off.
 */
class PhoneSpeech(private val context: Context, private val showLevel: (Float) -> Unit = {}) {
    @Volatile private var current: SpeechRecognizer? = null
    /** The language the phone said it cannot recognise on the device (not installed, or not offered). Not tried again until [download]. */
    @Volatile var missing: String? = null
        private set

    fun available(): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    private fun request(language: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // A long sentence has pauses in it: wait this long after the last word before taking it as finished.
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)

    /**
     * Listens for one utterance. [onPartial] gets the words so far, while they are spoken.
     * @return what was said; "" when nothing was said; null when the phone could not do it, and the caller uses the app's own models.
     */
    suspend fun listen(language: String, onPartial: (String) -> Unit): String? {
        if (missing == language || !available()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                val rec = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
                if (rec == null) { cont.resume(null); return@suspendCancellableCoroutine }
                current = rec
                fun end(result: String?) {
                    if (current === rec) current = null
                    showLevel(0f)
                    runCatching { rec.destroy() }
                    if (cont.isActive) cont.resume(result)
                }
                fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) { showLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onPartialResults(partialResults: Bundle?) { best(partialResults)?.takeIf { it.isNotBlank() }?.let(onPartial) }
                    override fun onResults(results: Bundle?) = end(best(results).orEmpty().trim())
                    override fun onError(error: Int) = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> end("")
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> { missing = language; end(null) }
                        else -> end(null)
                    }
                })
                runCatching { rec.startListening(request(language)) }.onFailure { end(null) }
                cont.invokeOnCancellation {
                    if (current === rec) current = null
                    Handler(Looper.getMainLooper()).post { runCatching { rec.cancel(); rec.destroy() } }
                }
            }
        }
    }

    /** "I have finished speaking": the words so far become the result. */
    fun stop() { current?.let { r -> Handler(Looper.getMainLooper()).post { runCatching { r.stopListening() } } } }

    /** Asks the phone to fetch the language for on-device recognition (the phone shows its own dialog). Needs the internet once. */
    fun download(language: String): Boolean {
        missing = null
        if (Build.VERSION.SDK_INT < 33 || !available()) return false
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                rec.triggerModelDownload(request(language))
                Handler(Looper.getMainLooper()).postDelayed({ runCatching { rec.destroy() } }, 120_000)
            }
        }
        return true
    }
}
