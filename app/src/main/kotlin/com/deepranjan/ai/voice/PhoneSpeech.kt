package com.deepranjan.ai.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    /** Why [listen] last gave up, in words, for the app's record of the last requests. */
    @Volatile var why: String = ""
        private set
    /** How the last [listen] went, for the same record: when the phone was ready, whether it noticed speech, how it ended. */
    @Volatile var how: String = ""
        private set

    fun available(): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /**
     * Nothing is asked about how long a pause may be. The two "silence length" wishes Android offers for that were
     * tried on the user's phone (Google's speech service, 2026): with 1800 ms in them the phone ended every request
     * 1.8 seconds after it began to listen, in the middle of the first words, and gave back nothing.
     */
    private fun request(language: String, source: android.os.ParcelFileDescriptor? = null) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        .also { i ->
            // Sound this app already has (what followed "Hey Jeno"), 16 kHz mono 16-bit, instead of the microphone (Android 13).
            // The wake words are unusual; told to expect them, the phone writes "हे जेनो" instead of "यू कनऊ" (Android 13).
            if (android.os.Build.VERSION.SDK_INT >= 33) i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf("हे जेनो", "Hey Jeno", "जेनो"))
            if (source != null && android.os.Build.VERSION.SDK_INT >= 33) i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
        }

    /**
     * Listens for one utterance. [onPartial] gets the words so far, while they are spoken. [onReady] is called at the
     * moment sound really reaches the phone's recognition. On the user's phone that is a full second after it was asked
     * to listen (it says "ready" after a third of a second, but what is said before the second is over is lost), so the
     * "speak now" sound belongs here and not before.
     * @param quietLimitMs when no word has been written after this long, listening ends (0: the phone decides). The phone
     * takes the hum of a room for speech and then keeps the microphone open for ten seconds.
     * @return what was said; "" when nothing was said; null when the phone could not do it, and the caller uses the app's own models.
     */
    suspend fun listen(language: String, quietLimitMs: Long = 0, onReady: () -> Unit = {}, source: android.os.ParcelFileDescriptor? = null, onPartial: (String) -> Unit): String? {
        if (!available()) { why = "this phone has no speech recognition that works on the device"; return null }
        if (missing == language) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        if (source != null) return once(language, quietLimitMs, onReady, onPartial, source).words         // the sound cannot be given twice
        var heard = once(language, quietLimitMs, onReady, onPartial)
        // Asked in the moment another session of it ended (a new request right after the last one), the phone's
        // recognition is not there yet and refuses. It is asked again a moment later: giving the request to the
        // app's own, weaker listening for that would be the worse answer.
        var again = 0
        while (heard.words == null && heard.refusedAtOnce && again < 2) { again++; delay(350L * again); heard = once(language, quietLimitMs, onReady, onPartial) }
        if (heard.words != null && again > 0) how += "; asked ${again + 1} times, the phone's recognition was not there at first"
        return heard.words
    }

    /** @param refusedAtOnce the phone's recognition gave up before it heard anything, with an error that passes by itself. */
    private class Heard(val words: String?, val refusedAtOnce: Boolean = false)

    private suspend fun once(language: String, quietLimitMs: Long, onReady: () -> Unit, onPartial: (String) -> Unit, source: android.os.ParcelFileDescriptor? = null): Heard =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                val rec = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
                if (rec == null) { cont.resume(Heard(null)); return@suspendCancellableCoroutine }
                current = rec
                stopAsked = false
                val t0 = android.os.SystemClock.elapsedRealtime()
                fun now() = android.os.SystemClock.elapsedRealtime() - t0
                var ready = -1L
                var began = -1L
                var over = -1L
                var sound = -1L
                var told = false
                var rejected = false
                var passing = false
                var parts = 0
                var ended = false
                val written = Written()
                val trail = ArrayList<String>()         // what it wrote while the words were spoken, for the record of a request that went wrong
                fun end(result: String?, by: String = "its words") {
                    if (ended) return
                    ended = true
                    if (current === rec) current = null
                    showLevel(0f)
                    val at = now()
                    // When the phone itself says there were no words in it, what it tried on the way is not taken either
                    // (a clipped "धन्यवाद" was once kept as "आउटलुक" that way).
                    val words = result?.let { if (rejected) "" else written.whole(it) }
                    how = (if (ready >= 0) "ready after $ready ms" else "never ready") + (if (sound >= 0) ", sound from $sound ms" else ", no sound") +
                        (if (began >= 0) ", speech noticed at $began ms" else ", no speech noticed") + (if (over >= 0) ", its end at $over ms" else "") +
                        ", $parts times words while speaking, ended at $at ms by $by" + (if (stopAsked) " after this app said stop" else "") +
                        (if (words != null && words != result) ", its last word on it was only \"$result\"" else "") +
                        (if (trail.size > 1) "; it wrote: " + trail.joinToString(" | ") else "")
                    runCatching { rec.destroy() }
                    if (cont.isActive) cont.resume(Heard(words, refusedAtOnce = words == null && passing && parts == 0 && began < 0))
                }
                if (quietLimitMs > 0) Handler(Looper.getMainLooper()).postDelayed({ if (parts == 0) end("", "this app: no word in $quietLimitMs ms") }, quietLimitMs)
                fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        ready = now()
                        // A phone that never reports the loudness is taken to listen a moment after it says it is ready.
                        Handler(Looper.getMainLooper()).postDelayed({ if (!told && !ended) { told = true; onReady() } }, 1_200L)
                    }
                    override fun onBeginningOfSpeech() { if (began < 0) began = now() }
                    override fun onRmsChanged(rmsdB: Float) {
                        if (sound < 0) sound = now()
                        if (!told) { told = true; onReady() }
                        showLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                    }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { over = now() }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onPartialResults(partialResults: Bundle?) { best(partialResults)?.takeIf { it.isNotBlank() }?.let { parts++; written.now(it, now()); if (trail.lastOrNull()?.substringBeforeLast(" @") != it.trim() && trail.size < 16) trail += it.trim() + " @" + now(); onPartial(written.soFar()) } }
                    override fun onResults(results: Bundle?) = best(results).orEmpty().trim().let { end(it, if (it.isEmpty()) "a result with no words (it held: ${results?.keySet()?.joinToString(" ").orEmpty()})" else "its words") }
                    override fun onError(error: Int) = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> { rejected = true; end("", "\"no words in it\" (error 7)") }
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> end("", "\"nobody spoke\" (error 6)")
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> { missing = language; why = "the phone's recognition does not have $language on the device (error $error)"; end(null, "error $error") }
                        else -> {
                            passing = error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT
                            why = "the phone's recognition failed (error $error)"; end(null, "error $error")
                        }
                    }
                })
                runCatching { rec.startListening(request(language, source)) }.onFailure { end(null, "a failure to start") }
                cont.invokeOnCancellation {
                    if (current === rec) current = null
                    Handler(Looper.getMainLooper()).post { runCatching { rec.cancel(); rec.destroy() } }
                }
            }
        }

    @Volatile private var stopAsked = false

    /** "I have finished speaking": the words so far become the result. */
    fun stop() { current?.let { r -> stopAsked = true; Handler(Looper.getMainLooper()).post { runCatching { r.stopListening() } } } }

    /** What the phone has of one language for recognition on the device. */
    enum class Has(val words: String) {
        INSTALLED("is installed"), COMING("is being fetched"), CAN_BE_FETCHED("is offered and not yet fetched"), NOT_OFFERED("is not offered by this phone"), NOT_KNOWN("could not be asked")
    }

    /** Asks the phone itself what it has of [language] (Android 13 and later). When it is installed, it is tried again. */
    suspend fun has(language: String): Has {
        if (Build.VERSION.SDK_INT < 33 || !available()) return Has.NOT_KNOWN
        return withContext(Dispatchers.Main.immediate) {
            withTimeoutOrNull(5_000) {
                suspendCancellableCoroutine { cont ->
                    val rec = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
                    if (rec == null) { cont.resume(Has.NOT_KNOWN); return@suspendCancellableCoroutine }
                    fun end(h: Has) { runCatching { rec.destroy() }; if (cont.isActive) cont.resume(h) }
                    runCatching {
                        rec.checkRecognitionSupport(request(language), context.mainExecutor, object : RecognitionSupportCallback {
                            override fun onSupportResult(support: RecognitionSupport) {
                                installed = support.installedOnDeviceLanguages.joinToString(", ").ifEmpty { "none" }
                                end(state(language, support.installedOnDeviceLanguages, support.pendingOnDeviceLanguages, support.supportedOnDeviceLanguages))
                            }
                            override fun onError(error: Int) = end(Has.NOT_KNOWN)
                        })
                    }.onFailure { end(Has.NOT_KNOWN) }
                    cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { runCatching { rec.destroy() } } }
                }
            } ?: Has.NOT_KNOWN
        }.also { if (it == Has.INSTALLED && missing == language) missing = null }
    }

    /** What the phone last said it has, for the Settings screen. Null until it has been asked. */
    @Volatile var known: Has? = null
        private set
    /** The languages the phone said are installed for recognition on the device. */
    @Volatile private var installed = ""
    @Volatile private var asked = false

    /**
     * Looks at what the phone has of [language] and, when the phone offers it and has not fetched it, asks the phone
     * to fetch it: once for each start of the app. [fetch] is false while somebody is speaking to the assistant: the
     * phone may put its own question on the screen, and that would end the request.
     */
    suspend fun makeSure(language: String, fetch: Boolean, tell: (String) -> Unit): Has {
        val h = has(language)
        if (h != known) tell("the phone's own recognition: $language ${h.words}" + if (h == Has.INSTALLED || installed.isEmpty()) "" else " (installed: $installed)")
        known = h
        if (fetch && !asked && (h == Has.CAN_BE_FETCHED || (h == Has.NOT_KNOWN && missing == language))) {
            asked = true
            download(language) { tell("the phone's own recognition, fetching $language: $it") }
            // The phone does not always say how the fetching goes. It is asked again for a while, so that the
            // record shows when the language arrived and the next request is heard by the phone.
            repeat(30) {
                delay(20_000)
                val now = has(language)
                if (now != known) { known = now; tell("the phone's own recognition: $language ${now.words}") }
                if (now == Has.INSTALLED) return now
            }
        }
        return known ?: h
    }

    /**
     * Asks the phone to fetch the language for on-device recognition. Needs the internet once; the phone may show
     * its own question first. [tell] hears how it goes (Android 14 and later), in words for the app's record.
     */
    fun download(language: String, tell: (String) -> Unit = {}): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !available()) return false
        ask(language, tell, attempt = 1)
        return true
    }

    private fun ask(language: String, tell: (String) -> Unit, attempt: Int) {
        val main = Handler(Looper.getMainLooper())
        // A moment after any other use of the phone's recognition: asked in the same instant as that one is let go,
        // the phone answers "disconnected" (error 11) and does nothing.
        main.postDelayed({
            runCatching {
                val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                fun done() = runCatching { rec.destroy() }
                // The plain request is the one the phone answers with its own "download this language?" question.
                fun plainly() = runCatching { rec.triggerModelDownload(request(language)); tell("the phone was asked; it may show its own question") }
                if (Build.VERSION.SDK_INT >= 34) {
                    var told = -1
                    var answered = false
                    rec.triggerModelDownload(request(language), context.mainExecutor, object : ModelDownloadListener {
                        override fun onProgress(completedPercent: Int) { answered = true; (completedPercent / 25).takeIf { it > told }?.let { told = it; tell("$completedPercent% fetched") } }
                        override fun onSuccess() { answered = true; missing = null; known = Has.INSTALLED; tell("installed"); done() }
                        override fun onScheduled() { answered = true; tell("the phone will fetch it when it can") }
                        override fun onError(error: Int) {
                            answered = true
                            tell("the phone did not start fetching it (error $error)")
                            if (error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED && attempt < 3) { done(); ask(language, tell, attempt + 1) }
                            else if (error == SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS || attempt >= 3) plainly()
                            else done()
                        }
                    })
                    // Some phones say nothing at all to a request that wants to be told how it goes.
                    main.postDelayed({ if (!answered) plainly() }, 8_000L)
                } else plainly()
                main.postDelayed({ done() }, 30 * 60_000L)
            }.onFailure { tell("the phone could not be asked: ${it.message}") }
        }, 1_500L * attempt)
    }

    /**
     * The screen of the phone's speech service where its languages are managed, when the service names one. It is the
     * way that always works: the user adds Hindi there by hand.
     */
    fun settingsScreen(): Intent? = runCatching {
        val pm = context.packageManager
        pm.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)
            .sortedByDescending { it.serviceInfo.packageName == "com.google.android.tts" }       // Google's speech service is the on-device one on most phones
            .firstNotNullOfOrNull { found ->
                val service = found.serviceInfo
                val screen = service.loadXmlMetaData(pm, android.speech.RecognitionService.SERVICE_META_DATA)?.use { xml ->
                    var name: String? = null
                    var event = xml.eventType
                    while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT && name == null) {
                        if (event == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "recognition-service") name = xml.getAttributeValue("http://schemas.android.com/apk/res/android", "settingsActivity")
                        event = xml.next()
                    }
                    name
                } ?: return@firstNotNullOfOrNull null
                Intent(Intent.ACTION_MAIN).setClassName(service.packageName, if (screen.startsWith(".")) service.packageName + screen else screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .takeIf { pm.resolveActivity(it, 0) != null }
            }
    }.getOrNull()

    /**
     * What the phone writes while somebody speaks, kept together. In a long sentence the phone sometimes closes what
     * it has written and starts afresh ("जीएसटी में इनपुट टैक्स क्रेडिट", then only "क्या होता है"), and its last word on the
     * whole is then the last piece alone. Here the closed pieces are kept and put in front again.
     */
    class Written {
        private val closed = ArrayList<String>()
        private var last = ""
        private var lastAt = 0L

        /** @param atMs when this was written, on any clock that only goes forward */
        fun now(text: String, atMs: Long = 0L) {
            val t = text.trim()
            if (startsAfresh(last, t) || startsAfreshAfterAGap(last, t, atMs - lastAt)) closed += last
            if (t != last) lastAt = atMs
            last = t
        }

        fun soFar(): String = (closed + last).filter { it.isNotBlank() }.joinToString(" ")

        /** The whole sentence, given the phone's last word on it. */
        fun whole(result: String): String {
            val r = result.trim()
            if (r.isEmpty()) return soFar()                                  // an empty last word does not undo what was written
            // The phone gave the whole sentence after all: nothing is put in front of it twice.
            if (closed.isNotEmpty() && (r.contains(closed.joinToString(" ")) || r.split(' ').size >= soFar().split(' ').size)) return r
            if (startsAfresh(last, r)) closed += last
            return (closed + r).filter { it.isNotBlank() }.joinToString(" ")
        }

        /**
         * Words that have nothing in common with what stood there, written after the phone had been silent for longer
         * than it ever is while it follows a speaker: it gave up on the words in between and began a new piece.
         * A correction ("आरती की" to "भारत की राजधानी") comes at once and keeps some of the words.
         */
        private fun startsAfreshAfterAGap(before: String, now: String, gapMs: Long): Boolean {
            if (gapMs < GAP_MS || before.isBlank() || now.isBlank()) return false
            val a = before.split(' '); val b = now.split(' ')
            return a.size >= 2 && a.none { it in b }
        }

        private fun startsAfresh(before: String, now: String): Boolean {
            if (before.isBlank() || now.isBlank()) return false
            val a = before.split(' '); val b = now.split(' ')
            // Much shorter, and not the same beginning: a new piece, not a correction of the old one.
            return b.size <= a.size - 2 && a.first() != b.first() && !before.contains(now)
        }
    }

    companion object {
        /** While it follows a speaker the phone writes several times a second. */
        const val GAP_MS = 700L

        /** "hi-IN" is there when the phone lists "hi-IN", or plain "hi". Another country's form of the language does not count. */
        fun state(language: String, installed: List<String>, coming: List<String>, offered: List<String>): Has {
            fun List<String>.has() = any { it.equals(language, ignoreCase = true) || it.equals(language.substringBefore('-'), ignoreCase = true) }
            return when {
                installed.has() -> Has.INSTALLED
                coming.has() -> Has.COMING
                offered.has() -> Has.CAN_BE_FETCHED
                else -> Has.NOT_OFFERED
            }
        }
    }
}
