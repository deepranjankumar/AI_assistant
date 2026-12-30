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
 * Listens for "Hey Deep" while it runs, then takes one spoken request, answers aloud, and listens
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
        const val WAKE_MODEL_ID = "wake-tiny"
        private const val HEAT_CHECK_MS = 15_000L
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
            ServiceCompat.startForeground(this, Notifications.ID_LISTENING, notification("Say \"Hey Deep\""),
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        }.isSuccess
        if (!started) {
            // Android refuses a microphone service that is not started from the open app (for example after a restart).
            askToReopen(this)
            stopSelf()
            return START_NOT_STICKY
        }
        blocker(this, graph)?.let { why -> state.update { it.copy(running = false, status = why) }; stopSelf(); return START_NOT_STICKY }
        Notifications.cancel(this, Notifications.ID_LISTENING_OFF)
        if (job?.isActive != true) job = scope.launch { runCatching { run(graph) }.onFailure { e -> state.update { it.copy(running = false, status = "Stopped: ${e.message ?: e.javaClass.simpleName}") } }; stopSelf() }
        return START_STICKY
    }

    override fun onDestroy() {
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
        graph.heat.check()                  // not started on a phone that is too hot
        val file = graph.models.primaryFile(WAKE_MODEL_ID) ?: error("The wake-word model is missing")
        val gateModel = withContext(Dispatchers.IO) { WhisperModel.load(file) }
        val capture = WakeCapture { head ->
            val heard = gateModel.transcribe(head, language = "en", threads = 2, shortAudio = true, prompt = WakeGate.PROMPT, maxTokens = 12).text
            state.update { it.copy(checks = it.checks + 1) }
            WakeGate.matches(heard)
        }
        // The next request may come at any moment: the speech model is loaded now and stays.
        graph.ai.alwaysHearing = true
        scope.launch { graph.ai.prepareToHear() }
        try {
            status("Say \"Hey Deep\"")
            while (scope.isActive) {
                if (MicArbiter.neededElsewhere || MicArbiter.speaking || MeetingRecordingService.state.value.recording) { delay(400); continue }
                val audio = listen(graph, capture) ?: continue
                state.update { it.copy(wakes = it.wakes + 1) }
                runCatching { turn(graph, audio) }.onFailure { e -> state.update { it.copy(lastHeard = "Problem: ${e.message ?: e.javaClass.simpleName}") } }
                status("Say \"Hey Deep\"")
            }
        } finally {
            graph.ai.alwaysHearing = false
            gateModel.close()
        }
    }

    /** Holds the microphone until an utterance that began with the wake words has ended. Null when the microphone is needed elsewhere. */
    @SuppressLint("MissingPermission")
    private suspend fun listen(graph: AppGraph, capture: WakeCapture): FloatArray? = withContext(Dispatchers.IO) {
        val min = AudioRecord.getMinBufferSize(Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Four seconds of buffer: the microphone keeps filling it while the wake words are being checked.
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, Audio.SAMPLE_RATE * 2 * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); delay(2000); return@withContext null }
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
                    if (graph.heat.isHot()) throw graph.heat.reportStopped()
                }
                if (MicArbiter.neededElsewhere || MicArbiter.speaking || MeetingRecordingService.state.value.recording) return@withContext null
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) { delay(200); return@withContext null }
                for (i in 0 until n) f[i] = frame[i] / 32768f
                capture.feed(if (n == f.size) f.copyOf() else f.copyOf(n))?.let { return@withContext it }
            }
            null
        } finally {
            runCatching { rec.stop() }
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

    /** One request and its answer, including the yes/no the assistant may ask for. */
    private suspend fun turn(graph: AppGraph, audio: FloatArray) {
        status("Listening to you")
        scope.launch { runCatching { graph.speaker.prepare() } }
        val heard = graph.ai.transcribeCommand(audio).text.trim()
        val said = when (val d = WakeDecision.decide(heard, audio.size.toFloat() / Audio.SAMPLE_RATE)) {
            // The full speech model did not hear anything meant for the assistant: a false alarm, nothing happens.
            WakeDecision.Result.Ignore -> { state.update { it.copy(lastHeard = "Ignored (not for me): $heard") }; return }
            is WakeDecision.Result.Request -> d.text
            WakeDecision.Result.AskForRequest -> {
                if (inSheet("")) return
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
        .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("\"Hey Deep\" is paused")
        .setContentText("Android stops microphone listening after a restart. Tap to turn it back on.")
        .setContentIntent(PendingIntent.getActivity(context, 7102, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setAutoCancel(true).build()
    Notifications.post(context, Notifications.ID_LISTENING_OFF, n)
}
