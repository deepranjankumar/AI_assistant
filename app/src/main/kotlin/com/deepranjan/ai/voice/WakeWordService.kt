package com.deepranjan.ai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.deepranjan.ai.App
import com.deepranjan.ai.AppGraph
import com.deepranjan.ai.MainActivity
import com.deepranjan.ai.assist.AssistActivity
import com.deepranjan.ai.assist.AssistBridge
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.agent.WakeCapture
import com.deepranjan.ai.core.agent.WakeGate
import com.deepranjan.ai.core.agent.WakeDecision
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.engine.WhisperModel
import com.deepranjan.ai.meeting.MeetingRecordingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One microphone, several users: the wake-word listener holds it most of the time and must let go
 * at once when the user presses the microphone button or starts a meeting recording, and must not
 * listen to the assistant's own voice.
 */
object MicArbiter {
    @Volatile private var wanted = 0
    @Volatile var heldByWakeWord = false
    @Volatile var speaking = false
    val neededElsewhere: Boolean get() = wanted > 0

    /** Runs [block] with the microphone, after the wake-word listener has released it. */
    suspend fun <T> foreground(block: suspend () -> T): T {
        synchronized(this) { wanted++ }
        try {
            var waited = 0
            while (heldByWakeWord && waited < 60) { delay(25); waited++ }
            return block()
        } finally { synchronized(this) { wanted-- } }
    }

    /** For code that is not a coroutine (the meeting recorder's thread). */
    fun claim() { synchronized(this) { wanted++ }; var waited = 0; while (heldByWakeWord && waited < 60) { Thread.sleep(25); waited++ } }
    fun release() { synchronized(this) { wanted = (wanted - 1).coerceAtLeast(0) } }
}

/**
 * Listens for "Hey Jeno" while it runs, then takes one spoken request, answers aloud, and listens
 * for a yes or no when the assistant asks one.
 *
 * It is a foreground service: its notification is on screen for as long as the microphone is
 * open, with a Stop button, and Android shows its own microphone indicator. Sound is examined in
 * memory and discarded; nothing is recorded to storage. It runs only after the user switches it
 * on, and Android does not allow it to start by itself after a restart: the app asks to be opened.
 */
class WakeWordService : Service() {
    data class State(val running: Boolean = false, val status: String = "Off", val lastHeard: String = "", val checks: Int = 0, val wakes: Int = 0)

    companion object {
        const val ACTION_STOP = "com.deepranjan.ai.action.STOP_LISTENING"
        /** After this app's own pause has ended the sentence, how long the phone's recognition may still take to write it. */
        private const val PHONE_AFTER_END_MS = 2_500L
        /** A complete short request with no new words for this long is taken as finished. */
        private const val COMPLETE_QUIET_MS = 350L
        const val WAKE_MODEL_ID = "wake-tiny"
        private const val HEAT_CHECK_MS = 5_000L
        val state = MutableStateFlow(State())

        /** Why listening cannot start, or null when it can. */
        fun blocker(context: Context, graph: AppGraph): String? = when {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "Allow the microphone first."
            graph.models.primaryFile(WAKE_MODEL_ID) == null -> "Install the \"Wake words\" model first (Settings > AI models)."
            graph.models.installed(ModelKind.STT).isEmpty() -> "Install a speech recognition model first (Settings > AI models)."
            else -> null
        }

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java)) }
                .onFailure { state.update { s -> s.copy(running = false, status = "Could not start: ${it.message}") } }
        }

        fun stop(context: Context) { context.stopService(Intent(context, WakeWordService::class.java)) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** When the wake words were last recognised, for the record of how long each step takes. */
    @Volatile private var wokeAt = 0L
    /** How much sound the wake check had: under its full 2.2 s, the speaker paused right after the wake words. */
    @Volatile private var wakeSoundMs = 0L
    /** What the phone's own recognition has written so far of the utterance being heard. */
    @Volatile private var partialNow = ""
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as App).graph
        if (intent?.action == ACTION_STOP) {
            // "Stop" on the notification switches the feature off, so it does not come back by itself.
            scope.launch { graph.settings.update { it.copy(wakeWord = false) }; stopSelf() }
            return START_NOT_STICKY
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, Notifications.ID_LISTENING, notification("Say \"Hey Jeno\""),
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        }.isSuccess
        if (!started) {
            // Android refuses a microphone service that is not started from the open app (for example after a restart).
            graph.note("\"Hey Jeno\" could not start: Android allows the microphone only when the app is opened")
            askToReopen(this)
            stopSelf()
            return START_NOT_STICKY
        }
        blocker(this, graph)?.let { why -> state.update { it.copy(running = false, status = why) }; stopSelf(); return START_NOT_STICKY }
        Notifications.cancel(this, Notifications.ID_LISTENING_OFF)
        if (job?.isActive != true) job = scope.launch {
            runCatching { run(graph) }.onFailure { e ->
                graph.note("\"Hey Jeno\" STOPPED: ${e.message ?: e.javaClass.simpleName}")
                state.update { it.copy(running = false, status = "Stopped: ${e.message ?: e.javaClass.simpleName}") }
            }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        (application as App).graph.note("\"Hey Jeno\" listener ended")
        scope.cancel()
        MicArbiter.heldByWakeWord = false
        state.update { it.copy(running = false, status = if (it.status.startsWith("Stopped") || it.status.startsWith("Install") || it.status.startsWith("Allow")) it.status else "Off") }
        super.onDestroy()
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, Notifications.CH_LISTENING)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Deepranjan AI is listening").setContentText(text).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 7100, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Stop listening", PendingIntent.getService(this, 7101, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .setPriority(NotificationCompat.PRIORITY_LOW).build()

    private fun status(text: String) {
        state.update { it.copy(running = true, status = text) }
        runCatching { Notifications.post(this, Notifications.ID_LISTENING, notification(text)) }
    }

    private suspend fun run(graph: AppGraph) {
        val file = graph.models.primaryFile(WAKE_MODEL_ID) ?: error("The wake-word model is missing")
        val gateModel = withContext(Dispatchers.IO) { WhisperModel.load(file) }
        val capture = WakeCapture { head ->
            val t0 = SystemClock.elapsedRealtime()
            val heard = gateModel.transcribe(head, language = "en", threads = 2, shortAudio = true, prompt = WakeGate.PROMPT, maxTokens = 12).text
            state.update { it.copy(checks = it.checks + 1) }
            // Second opinion from the phone's own recognition, which hears the same utterance from its start and has been
            // told to expect "हे जेनो": the small model missed the wake words in about one try in three on the phone.
            val phoneSoFar = partialNow
            (WakeGate.matches(heard) || WakeGate.matches(phoneSoFar)).also { yes ->
                // Words are written down only when the wake words were heard: other talk in the room stays out of the record.
                // Words are written down only when the wake words were heard: other talk in the room stays out of the record.
                val shown = yes
                graph.note("wake check: ${if (shown) "\"${heard.trim().take(24)}\"${if (phoneSoFar.isNotBlank()) " / phone: \"${phoneSoFar.take(16)}\"" else ""} -> " else ""}${if (yes) "HEY JENO" else "no"} (${head.size * 1000 / Audio.SAMPLE_RATE} ms of sound, checked in ${SystemClock.elapsedRealtime() - t0} ms)")
                if (yes) { wokeAt = SystemClock.elapsedRealtime(); wakeSoundMs = head.size * 1000L / Audio.SAMPLE_RATE; scope.launch { runCatching { graph.assistant.getReadyToAnswer() } } }
            }
        }
        // The next request may come at any moment: the speech model is loaded now and stays.
        graph.ai.alwaysHearing = true
        // The language model is loaded now and kept (see AiRuntime): the first question after a pause is answered as fast as any.
        (graph.quickAgent.phone as? com.deepranjan.ai.agent.AndroidPhoneControl)?.warmUp()
        scope.launch { graph.ai.prepareToHear(); delay(3_000); runCatching { graph.assistant.getReadyToAnswer() } }
        var paused = false
        try {
            status("Say \"Hey Jeno\""); graph.note("\"Hey Jeno\" is listening")
            while (scope.isActive) {
                if (MicArbiter.neededElsewhere || MicArbiter.speaking || MeetingRecordingService.state.value.recording) { delay(400); continue }
                // Too hot: the microphone is let go and listening waits, then goes on by itself. The service stays, because
                // Android would not let it start again from the background.
                if (graph.heat.isHot()) {
                    if (!paused) { paused = true; status("Paused: the phone is hot. It comes back by itself."); graph.note("\"Hey Jeno\" is paused: the phone is hot") }
                    delay(20_000); continue
                }
                if (paused) { paused = false; status("Say \"Hey Jeno\""); graph.note("\"Hey Jeno\" is listening again") }
                val audio = listen(graph, capture) ?: continue
                state.update { it.copy(wakes = it.wakes + 1) }
                runCatching { turn(graph, audio.sound, audio.heard, audio.phoneTried) }.onFailure { e -> state.update { it.copy(lastHeard = "Problem: ${e.message ?: e.javaClass.simpleName}") } }
                status("Say \"Hey Jeno\"")
            }
        } finally {
            graph.ai.alwaysHearing = false
            gateModel.close()
        }
    }

    /** Holds the microphone until an utterance that began with the wake words has ended. Null when the microphone is needed elsewhere. */
    /** One utterance that began with the wake words; [heard] is what the phone's own recognition made of it, null when it did not. */
    private class Utterance(val sound: FloatArray, val heard: String?, val phoneTried: Boolean = false)

    @SuppressLint("MissingPermission")
    private suspend fun listen(graph: AppGraph, capture: WakeCapture): Utterance? = withContext(Dispatchers.IO) {
        // From the moment "Hey Jeno" is recognised, the sound goes on, live, to the phone's own recognition: it writes
        // the words while they are spoken and knows at once when the sentence is over. The app's own small model and
        // its long wait for a pause were slower and heard "हे जेनो, बैटरी कितनी है" as "प्रतीपेटरी कितनी है".
        val s = graph.settings.get()
        val viaPhone = s.phoneSpeech && Build.VERSION.SDK_INT >= 33 && graph.phoneSpeech.available()
        val language = if (s.sttLanguage == "en") "en-IN" else "hi-IN"
        var toPhone: Channel<ByteArray>? = null
        var phone: kotlinx.coroutines.Deferred<String?>? = null
        var readEnd: android.os.ParcelFileDescriptor? = null
        var lastPartial = ""
        var lastPartialAt = 0L
        var stopSent = false
        fun pcm(f: FloatArray) = ByteArray(f.size * 2).also { b -> for (i in f.indices) { val v = (f[i].coerceIn(-1f, 1f) * 32767).toInt(); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() } }
        fun closePhone() { toPhone?.close(); toPhone = null }
        var given = 0L
        // The phone's recognition starts with the utterance itself, while the wake words are still being checked: it has
        // then written most of the sentence by the time it ends. An utterance that is not for the assistant is dropped
        // at once, unwritten, and nothing of it is kept.
        capture.onBegin = { soFar ->
            phone?.cancel(); closePhone(); runCatching { readEnd?.close() }
            phone = null; lastPartial = ""; partialNow = ""; stopSent = false
            if (viaPhone) runCatching {
                val (r, w) = android.os.ParcelFileDescriptor.createPipe()
                readEnd = r
                val ch = Channel<ByteArray>(Channel.UNLIMITED).also { toPhone = it }
                ch.trySend(pcm(soFar))
                // Written apart from the microphone loop, so that a reader that does not keep up can never hold the microphone.
                scope.launch(Dispatchers.IO) { android.os.ParcelFileDescriptor.AutoCloseOutputStream(w).use { o -> runCatching { for (b in ch) o.write(b) } } }
                given = SystemClock.elapsedRealtime()
                phone = scope.async { graph.phoneSpeech.listen(language, source = r) { soFar2 -> lastPartial = soFar2; partialNow = soFar2; lastPartialAt = SystemClock.elapsedRealtime() } }
            }.onFailure { graph.note("the phone's own recognition could not take the sound: ${it.message}") }
        }
        capture.onRejected = { phone?.cancel(); phone = null; closePhone(); runCatching { readEnd?.close() }; readEnd = null }
        // Music playing: it is paused the moment the wake words are heard, so that the request after them is heard
        // clearly ("आवाज़ कम करो" over a song). It goes on by itself when the exchange is over, unless it was stopped.
        capture.onAccepted = { hush(true) }
        capture.onMore = { f -> toPhone?.trySend(pcm(f)) }
        fun done(sound: FloatArray, heard: String?): Utterance { closePhone(); runCatching { readEnd?.close() }; return Utterance(sound, heard, viaPhone) }
        val min = AudioRecord.getMinBufferSize(Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Four seconds of buffer: the microphone keeps filling it while the wake words are being checked.
        // Music playing on the phone itself drowned "Hey Jeno" (eight tries missed over a song on the user's phone). While it
        // plays, the microphone is opened the way a video call opens it, where Android takes the phone's own sound out.
        val overMusic = getSystemService(AudioManager::class.java)?.isMusicActive == true && !hushed
        if (overMusic != lastOverMusic) { lastOverMusic = overMusic; graph.note(if (overMusic) "\"Hey Jeno\": listening over the music playing on the phone" else "\"Hey Jeno\": listening normally") }
        fun open(source: Int) = AudioRecord(source, Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, Audio.SAMPLE_RATE * 2 * 4))
        var rec = open(if (overMusic) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION)
        if (overMusic && rec.state != AudioRecord.STATE_INITIALIZED) {
            graph.note("\"Hey Jeno\": the call-mode microphone could not be opened; listening normally")
            rec.release(); rec = open(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); delay(2000); return@withContext null }
        var loudest = 0f
        var levelAt = SystemClock.elapsedRealtime()
        // The phone's own sound (music, the assistant's voice) taken out of what the microphone hears, where the phone can.
        val echo = runCatching { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
        val frame = ShortArray(Audio.SAMPLE_RATE / 50)          // 20 ms
        val f = FloatArray(frame.size)
        capture.reset()
        MicArbiter.heldByWakeWord = true
        var nextHeatCheck = SystemClock.elapsedRealtime() + HEAT_CHECK_MS
        try {
            rec.startRecording()
            while (scope.isActive) {
                // Listening checks every sound with a speech model. On a phone that is too hot it stops, and says so.
                if (SystemClock.elapsedRealtime() >= nextHeatCheck) {
                    nextHeatCheck = SystemClock.elapsedRealtime() + HEAT_CHECK_MS
                    if (graph.heat.isHot()) return@withContext null          // the loop above waits until it has cooled
                    // Music started or stopped: the microphone is opened again in the way that suits it.
                    if (!capture.accepted && !hushed && (getSystemService(AudioManager::class.java)?.isMusicActive == true) != overMusic) return@withContext null
                }
                if (MicArbiter.neededElsewhere || MicArbiter.speaking || MeetingRecordingService.state.value.recording) return@withContext null
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) { delay(200); return@withContext null }
                for (i in 0 until n) f[i] = frame[i] / 32768f
                if (overMusic) {
                    for (i in 0 until n) if (kotlin.math.abs(f[i]) > loudest) loudest = kotlin.math.abs(f[i])
                    if (SystemClock.elapsedRealtime() - levelAt > 10_000) { graph.note("\"Hey Jeno\" over music: loudest sound in 10 s ${"%.3f".format(loudest)}"); loudest = 0f; levelAt = SystemClock.elapsedRealtime() }
                }
                capture.feed(if (n == f.size) f.copyOf() else f.copyOf(n))?.let { whole ->
                    // The pause that ends the sentence for this app: the phone is told the sound is over and has a moment to finish.
                    closePhone()
                    val heard = phone?.let { p -> withTimeoutOrNull(PHONE_AFTER_END_MS) { p.await() } }?.takeIf { it.isNotBlank() } ?: lastPartial.takeIf { capture.accepted || it.isNotBlank() }?.takeIf { it.isNotBlank() }
                    if (viaPhone && heard.isNullOrBlank()) graph.note("the phone's own recognition gave nothing for it: ${if (phone == null) "it was not running" else graph.phoneSpeech.why.ifBlank { "no words" }} (${graph.phoneSpeech.how})")
                    return@withContext done(whole, heard)
                }
                // A short, complete request ("…बैटरी कितनी है", "टॉर्च जला दो") and nothing new for a moment: the phone is told
                // it has the whole sentence, instead of waiting a second more for the end by itself.
                if (capture.accepted && phone != null && !stopSent && lastPartial.isNotBlank() && SystemClock.elapsedRealtime() - lastPartialAt >= COMPLETE_QUIET_MS &&
                    com.deepranjan.ai.core.assistant.LongSpeech.shortAndComplete(com.deepranjan.ai.core.agent.WakePhrase.stripAfterWake(lastPartial), java.time.LocalDateTime.now())) {
                    stopSent = true; graph.phoneSpeech.stop(); closePhone()
                }
                // The phone's recognition has the sentence: no need to wait for this app's own, longer pause.
                phone?.takeIf { it.isCompleted && capture.accepted }?.let { p ->
                    // Told "that is the whole sentence", the phone sometimes answers "no words in it" (error 7) although it
                    // had written them while they were spoken (seen: "अरीजीत सिंह के गने चलाओ" thrown away): those are the words.
                    val heard = runCatching { p.getCompleted() }.getOrNull()?.takeIf { it.isNotBlank() } ?: lastPartial.takeIf { stopSent && it.isNotBlank() }
                    graph.note("the phone's own recognition had the sentence ${SystemClock.elapsedRealtime() - given} ms after the utterance began (${graph.phoneSpeech.how})")
                    if (heard != null && heard.isNotBlank()) return@withContext done(capture.finish(), heard)
                    phone = null; closePhone()                  // it failed or wrote nothing: this app's own listening carries on
                }
            }
            null
        } finally {
            closePhone(); runCatching { readEnd?.close() }
            phone?.cancel()
            capture.onAccepted = null; capture.onMore = null; capture.onBegin = null; capture.onRejected = null
            runCatching { rec.stop() }
            runCatching { echo?.release() }
            rec.release()
            MicArbiter.heldByWakeWord = false
        }
    }

    private fun chime() = runCatching {
        val t = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
        t.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
        scope.launch { delay(400); t.release() }
    }

    /**
     * Hands the exchange to the assistant sheet, like pressing the assistant button, and waits until
     * it is over. False when that is not possible (phone locked or screen off, or this app is not the
     * phone's assistant): the exchange is then by voice alone.
     */
    private suspend fun inSheet(said: String): Boolean {
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked || !getSystemService(android.os.PowerManager::class.java).isInteractive) return false
        val before = AssistActivity.lastStarted
        if (!AssistBridge.open(said)) return false
        var waited = 0
        while (AssistActivity.lastStarted == before && waited < 3_000) { delay(50); waited += 50 }
        // Did not appear: take the request back, so that it is not carried out a second time later.
        if (AssistActivity.lastStarted == before && AssistBridge.take() != null) return false
        status("Talking to you")
        delay(500)
        while (AssistActivity.showing) delay(200)
        return true
    }

    private val focus by lazy {
        android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }
    @Volatile private var hushed = false
    @Volatile private var lastOverMusic = false
    /** Other sound paused ([on]) while a request is heard and answered, or let go on. */
    private fun hush(on: Boolean) {
        val am = getSystemService(AudioManager::class.java) ?: return
        if (on && !hushed && am.isMusicActive) { hushed = am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
        else if (!on && hushed) { hushed = false; am.abandonAudioFocusRequest(focus) }
    }

    /** One request and its answer, including the yes/no the assistant may ask for. */
    private suspend fun turn(graph: AppGraph, audio: FloatArray, byPhone: String?, phoneTried: Boolean) = try { turnInner(graph, audio, byPhone, phoneTried) } finally { hush(false) }

    private suspend fun turnInner(graph: AppGraph, audio: FloatArray, byPhone: String?, phoneTried: Boolean) {
        graph.cancelQuestions()                 // "Hey Jeno" begins a new request
        status("Listening to you")
        scope.launch { runCatching { graph.speaker.prepare() } }
        val t0 = SystemClock.elapsedRealtime()
        // The phone's recognition heard the sound and made nothing of it: the app's own, slower and weaker model would not
        // do better (it took 9 s over a song once). The request is asked for again at once, in the sheet.
        if (phoneTried && byPhone.isNullOrBlank() && !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
            graph.note("the request after the wake words was not heard: asked again")
            if (inSheet("")) return
        }
        val heard = byPhone?.trim()?.takeIf { it.isNotEmpty() }?.also { graph.note("after the wake words, heard by the phone's own recognition ${SystemClock.elapsedRealtime() - wokeAt} ms after the wake check: \"$it\"") }
            ?: graph.ai.transcribeCommand(audio).text.trim().also { heard -> graph.note("after the wake words, ${audio.size / 16_000} s of sound (the speaker stopped ${t0 - wokeAt} ms after the wake check), written in ${SystemClock.elapsedRealtime() - t0} ms: \"$heard\"") }
        // Heard by the phone's recognition from the sound the wake check already accepted: all of it was said to the
        // assistant. The phone often leaves the wake words out ("यहां कुछ दिख नहीं रहा जरा उजाला कर दो"), and that
        // was taken for talk in the room and dropped.
        val fromPhone = byPhone?.trim()?.takeIf { it.isNotEmpty() }?.let { com.deepranjan.ai.core.agent.WakePhrase.stripAfterWake(it) }
        // A single short word left over ("जी" from "जेनो", reported by the user) is what is left of the wake words, not a
        // request: the request is listened for, instead of "जी" being answered and the turn ending.
        // Or the whole utterance was too short to hold more than "Hey Jeno" ("हे यू कनऊ" was answered with a greeting).
        // Or the speaker paused right after the wake words (the check ran on less than its full 2.2 s) and the phone wrote only a
        // few words: that is how it writes "Hey Jeno" ("एज यू कनऊ" was answered with a greeting). The request is listened for.
        val words = fromPhone?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
        val leftOver = fromPhone != null && ((wakeSoundMs in 1 until 2_100 && words.size <= 3) || (words.size <= 1 && words.sumOf { it.length } <= 4))
        val decision = if (fromPhone != null) (if (fromPhone.isBlank() || leftOver) WakeDecision.Result.AskForRequest else WakeDecision.Result.Request(fromPhone))
            else WakeDecision.decide(heard, audio.size.toFloat() / Audio.SAMPLE_RATE)
        val said = when (val d = decision) {
            // The full speech model did not hear anything meant for the assistant: a false alarm, nothing happens.
            // "Hey Jeno" was recognised, but what came after it was not made out: it is asked for again in the sheet, never dropped in silence.
            WakeDecision.Result.Ignore -> {
                graph.note("the request after the wake words was not made out (\"$heard\"): asked again")
                if (inSheet("")) return
                chime()
                val more = graph.recorder.record(maxSeconds = 15)
                if (more.isEmpty()) return
                graph.ai.transcribeCommand(more).text.trim().ifBlank { return }
            }
            is WakeDecision.Result.Request -> d.text
            WakeDecision.Result.AskForRequest -> {
                graph.note("only the wake words were heard: the sheet listens for the request")
                if (inSheet("")) return
                graph.note("the sheet did not open (phone locked or screen off?): listening here")
                // Only the wake words were spoken: signal, then take the request.
                chime()
                val more = graph.recorder.record(maxSeconds = 15)
                if (more.isEmpty()) return
                graph.ai.transcribeCommand(more).text.trim().ifBlank { return }
            }
        }
        state.update { it.copy(lastHeard = said) }
        if (inSheet(said)) return
        VoiceTurn(
            listen = {
                status("Waiting for your answer")
                chime(); delay(180)
                val pcm = graph.recorder.record(maxSeconds = 15, shortAnswer = true)
                (if (pcm.isEmpty()) "" else graph.ai.transcribeCommand(pcm).text.trim()).also { t -> if (t.isNotBlank()) state.update { it.copy(lastHeard = t) } }
            },
            handle = { said, sentence -> status("Working on: ${said.take(40)}"); graph.assistant.handle(said, viaVoice = true, onSentence = sentence) },
            speak = { graph.speaker.speak(it) },
            cancelPending = { graph.cancelQuestions() }
        ).run(said)
    }
}

/** After a restart (or if Android stopped the service) listening can only resume from the open app. */
fun askToReopen(context: Context) {
    val n = NotificationCompat.Builder(context, Notifications.CH_LISTENING)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("\"Hey Jeno\" is paused")
        .setContentText("Android stops microphone listening after a restart. Tap to turn it back on.")
        .setContentIntent(PendingIntent.getActivity(context, 7102, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setAutoCancel(true).build()
    Notifications.post(context, Notifications.ID_LISTENING_OFF, n)
}
