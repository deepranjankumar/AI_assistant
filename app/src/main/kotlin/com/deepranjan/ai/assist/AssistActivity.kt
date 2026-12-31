package com.deepranjan.ai.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.deepranjan.ai.App
import com.deepranjan.ai.MainActivity
import com.deepranjan.ai.ui.theme.AppTheme
import com.deepranjan.ai.voice.VoiceTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The assistant as it appears when called up like the phone's assistant: a small sheet at the
 * bottom of whatever is on screen. It beeps, listens for one request, does it, answers aloud, and
 * goes away. If the assistant asks something ("Send it?") it listens for the answer, and Yes / No
 * buttons are shown as well.
 *
 * The microphone is open only while this screen is listening. On a locked phone it asks for the
 * unlock first, unless the user has allowed it on the lock screen.
 */
class AssistActivity : ComponentActivity() {
    data class Ui(val phase: VoiceTurn.Phase = VoiceTurn.Phase.LISTENING, val heard: String = "", val answer: String = "", val asks: Boolean = false, val yesNo: Boolean = false, val note: String = "")

    private val ui = MutableStateFlow(Ui())
    private var job: Job? = null
    private val graph get() = (application as App).graph
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else ui.value = Ui(VoiceTurn.Phase.DONE, note = "The microphone is not allowed yet. Allow it and try again.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastStarted = System.currentTimeMillis()
        setContent {
            val settings by graph.settings.flow.collectAsState(initial = null)
            val s by ui.collectAsState()
            AppTheme(settings?.darkTheme ?: "system") { Sheet(s) }
        }
        lifecycleScope.launch {
            val s = graph.settings.get()
            val km = getSystemService(KeyguardManager::class.java)
            if (km.isKeyguardLocked && s.assistWhenLocked) { setShowWhenLocked(true); setTurnScreenOn(true); start() }
            else if (km.isKeyguardLocked) {
                // Locked, and not allowed on the lock screen: unlock first, then continue.
                ui.value = Ui(VoiceTurn.Phase.DONE, note = "Unlock the phone to continue.")
                km.requestDismissKeyguard(this@AssistActivity, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() { start() }
                    override fun onDismissCancelled() { finish() }
                    override fun onDismissError() { finish() }
                })
            } else start()
        }
    }

    /** The button was pressed (or "Hey Deep" said) again while the sheet is open: a new request, not the old one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        lastStarted = System.currentTimeMillis()
        graph.cancelQuestions()
        start()
    }

    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) micPermission.launch(Manifest.permission.RECORD_AUDIO)
        else begin(spoken = AssistBridge.take()?.ifBlank { null })
    }

    private fun chime() = runCatching {
        val t = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
        t.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
        lifecycleScope.launch { delay(400); t.release() }
    }

    /**
     * One spoken request. [typed] is used by the Yes / No buttons, which answer without the
     * microphone; [spoken] is a request that was already heard, after "Hey Deep".
     */
    private fun begin(typed: String? = null, spoken: String? = null) {
        job?.cancel()
        graph.speaker.stop()
        ui.value = Ui(if (typed == null && spoken == null) VoiceTurn.Phase.LISTENING else VoiceTurn.Phase.WORKING)
        getReady()
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            graph.note("the phone's media volume is at zero")
            ui.update { it.copy(note = "The phone's media volume is at zero: you will not hear the answer.") }
        }
        job = lifecycleScope.launch {
            if (typed == null && !graph.ai.sttAvailable()) {
                ui.value = Ui(VoiceTurn.Phase.DONE, note = "No speech recognition model is installed. Open the app: Settings > AI models."); return@launch
            }
            val turn = VoiceTurn(
                listen = listen@{ what ->
                    if (left) return@listen ""                     // the sheet is no longer on screen: nothing listens
                    val more = what == VoiceTurn.For.FOLLOW_UP
                    if (!more) { chime(); delay(180) }      // the beep must not be recorded as speech
                    // The phone's own recogniser first: it writes the words while they are spoken. When the phone has
                    // none, or not this language, the app's own models listen instead.
                    val settingsNow = graph.settings.get()
                    if (settingsNow.phoneSpeech) {
                        val tag = if (settingsNow.sttLanguage == "en") "en-IN" else "hi-IN"
                        val heard = com.deepranjan.ai.voice.MicArbiter.foreground { graph.phoneSpeech.listen(tag) { soFar -> ui.update { it.copy(heard = soFar) } } }
                        if (heard != null) {
                            graph.note("heard by the phone's own recognition: \"$heard\"")
                            if (heard.isNotBlank()) { window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM); ui.value = ui.value.copy(phase = VoiceTurn.Phase.WORKING) }
                            return@listen heard
                        }
                    }
                    // With the fast speech model the sentence is read in every pause: a complete request ends the
                    // recording after half a second, anything else is given time to go on.
                    val request = what == VoiceTurn.For.REQUEST || more
                    val quick = request && graph.ai.fastSpeech()
                    var early: String? = null
                    val pcm = graph.recorder.record(maxSeconds = 60, silenceSeconds = if (quick) com.deepranjan.ai.voice.CommandRecorder.PATIENT_SILENCE_SECONDS else com.deepranjan.ai.voice.CommandRecorder.END_SILENCE_SECONDS,
                        shortAnswer = !request, waitMs = if (more) FOLLOW_UP_MS else 8_000,
                        complete = if (!quick) null else { soFar ->
                            // Only a short order ends the recording early. A long or dictated sentence gets the long pause.
                            if (soFar.size > 16_000 * 6) false else {
                                val text = runCatching { graph.ai.transcribeCommand(soFar).text }.getOrDefault("")
                                com.deepranjan.ai.core.assistant.LongSpeech.shortAndComplete(text, java.time.LocalDateTime.now()).also { if (it) early = text }
                            }
                        })
                    if (pcm.isEmpty()) "" else {
                        window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)      // "got it", before the words are known
                        ui.value = ui.value.copy(phase = VoiceTurn.Phase.WORKING)
                        val t0 = android.os.SystemClock.elapsedRealtime()
                        (early ?: graph.ai.transcribeCommand(pcm).text).also {
                            graph.note("heard by the app's models, ${pcm.size / 16_000} s of sound written in ${android.os.SystemClock.elapsedRealtime() - t0} ms: \"$it\"")
                        }
                    }
                },
                handle = { said, sentence ->
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    graph.assistant.handle(said, viaVoice = typed == null, onSentence = sentence) { soFar -> ui.update { it.copy(answer = soFar) } }.also {
                        graph.note("answer after ${android.os.SystemClock.elapsedRealtime() - t0} ms (${graph.assistant.lastRoute}): ${it.speechHi.take(70)}")
                    }
                },
                speak = {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val ok = graph.speaker.speak(it)
                    graph.note(if (ok) "spoken in ${android.os.SystemClock.elapsedRealtime() - t0} ms" else "COULD NOT SPEAK (no voice, or the voice failed)")
                    if (!ok) ui.update { u -> u.copy(note = "I could not say this aloud. Install the Hindi voice: Settings > AI models > Hindi voice.") }
                    ok
                },
                cancelPending = { graph.cancelQuestions() },
                followUps = typed == null && graph.settings.get().followUps,
                onState = { st -> ui.value = Ui(st.phase, st.heard, st.answer, st.asksConfirmation, st.yesNo) }
            )
            val end = try { turn.run(typed ?: spoken) } catch (e: CancellationException) { throw e } catch (e: Exception) { VoiceTurn.State(VoiceTurn.Phase.DONE, answer = "Something went wrong: ${e.message ?: e.javaClass.simpleName}") }
            ui.value = Ui(VoiceTurn.Phase.DONE, end.heard, end.answer, end.asksConfirmation, end.yesNo)
            // Leave the answer readable for a moment, then get out of the way. A question that is still open keeps the sheet up.
            if (!end.asksConfirmation) { delay(if (end.answer.length > 160) 9000 else 4500); finish() }
        }
    }

    /** Everything the answer will need is started while the user is still speaking, not one after the other afterwards. */
    private fun getReady() {
        audio.requestAudioFocus(focus)                  // music pauses, so that it is neither recorded nor spoken over
        graph.scope.launch { runCatching { graph.speaker.prepare() } }
        // The language model is not made ready here any more: most requests never need it, and on a phone
        // with two fast cores loading it took those cores away from the speech model the user is waiting for.
        graph.scope.launch { graph.ai.prepareToHear() }
    }

    /** The orb always gives the user the turn: finish speaking now, or interrupt the assistant and speak. */
    private fun onOrb() {
        when (ui.value.phase) {
            VoiceTurn.Phase.LISTENING, VoiceTurn.Phase.WAITING_FOR_ANSWER, VoiceTurn.Phase.FOLLOW_UP -> { graph.recorder.stop(); graph.phoneSpeech.stop() }
            else -> start()
        }
    }

    /** Another app came to the front while an answer was being worked out or spoken; that answer is finished, but nothing listens any more. */
    @Volatile private var left = false

    override fun onStart() { super.onStart(); showing = true; left = false }

    override fun onStop() {
        super.onStop()
        showing = false
        if (isChangingConfigurations) return
        // Leaving the screen ends the listening: nothing listens in the background.
        graph.recorder.stop(); graph.phoneSpeech.stop()
        val listening = ui.value.phase.let { it == VoiceTurn.Phase.LISTENING || it == VoiceTurn.Phase.WAITING_FOR_ANSWER || it == VoiceTurn.Phase.FOLLOW_UP }
        if (isFinishing || listening || job?.isActive != true) {
            // Closed by the user, left while it was listening, or nothing is going on: everything stops.
            job?.cancel(); graph.speaker.stop(); audio.abandonAudioFocusRequest(focus)
            if (!isFinishing) finish()
        }
        // Otherwise another app has come to the front, usually the one that was asked for ("play songs on
        // YouTube"): the answer is finished and spoken to the end, then the sheet closes itself.
        else left = true
    }

    override fun onDestroy() {
        audio.abandonAudioFocusRequest(focus)
        super.onDestroy()
    }

    @androidx.compose.runtime.Composable
    private fun Sheet(s: Ui) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }, contentAlignment = Alignment.BottomCenter) {
            Surface(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {}.testTag("assist-sheet"),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp) {
                Column(Modifier.animateContentSize().navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val title = when (s.phase) {
                        VoiceTurn.Phase.LISTENING -> "Listening…"
                        VoiceTurn.Phase.WORKING -> "Working on it…"
                        VoiceTurn.Phase.SPEAKING -> "Deepranjan AI"
                        VoiceTurn.Phase.WAITING_FOR_ANSWER -> "Listening for your answer…"
                        VoiceTurn.Phase.FOLLOW_UP -> "Anything else?"
                        VoiceTurn.Phase.DONE -> "Deepranjan AI"
                    }
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("assist-title"))
                    if (s.heard.isNotBlank()) Text("\u201C${s.heard}\u201D", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.answer.isNotBlank()) Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(s.answer, style = MaterialTheme.typography.bodyLarge) }
                    if (s.note.isNotBlank()) Text(s.note, style = MaterialTheme.typography.bodyLarge)
                    if (s.yesNo && s.phase != VoiceTurn.Phase.WORKING) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { graph.recorder.stop(); begin("yes") }) { Text("Yes, go ahead") }
                        OutlinedButton(onClick = { graph.recorder.stop(); begin("no") }) { Text("No, cancel") }
                    }
                    VoiceOrb(s.phase, graph.recorder.level, ::onOrb, Modifier.align(Alignment.CenterHorizontally).testTag("assist-orb"))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { startActivity(Intent(this@AssistActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "assistant")); finish() }) { Text("Open app") }
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    companion object {
        /** How long it stays ready for the next request after an answer. */
        private const val FOLLOW_UP_MS = 5_000
        /** When the sheet was last opened; lets the acceptance run confirm that the assistant gesture reached it. */
        @Volatile var lastStarted = 0L
        /** Whether the sheet is on screen right now. */
        @Volatile var showing = false
        fun intent(context: Context) = Intent(context, AssistActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
