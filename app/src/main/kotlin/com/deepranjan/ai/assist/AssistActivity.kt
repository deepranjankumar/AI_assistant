package com.deepranjan.ai.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.LinearProgressIndicator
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
    data class Ui(val phase: VoiceTurn.Phase = VoiceTurn.Phase.LISTENING, val heard: String = "", val answer: String = "", val asks: Boolean = false, val note: String = "")

    private val ui = MutableStateFlow(Ui())
    private var job: Job? = null
    private val graph get() = (application as App).graph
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

    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) micPermission.launch(Manifest.permission.RECORD_AUDIO)
        else begin()
    }

    private fun chime() = runCatching {
        val t = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
        t.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
        lifecycleScope.launch { delay(400); t.release() }
    }

    /** One spoken request. [typed] is used by the Yes / No buttons, which answer without the microphone. */
    private fun begin(typed: String? = null) {
        job?.cancel()
        job = lifecycleScope.launch {
            if (typed == null && !graph.ai.sttAvailable()) {
                ui.value = Ui(VoiceTurn.Phase.DONE, note = "No speech recognition model is installed. Open the app: Settings > AI models."); return@launch
            }
            val turn = VoiceTurn(
                listen = {
                    chime(); delay(180)                     // the beep must not be recorded as speech
                    val pcm = graph.recorder.record(maxSeconds = 20, silenceSeconds = 1.4f)
                    if (pcm.isEmpty()) "" else graph.ai.transcribeCommand(pcm).text
                },
                handle = { graph.assistant.handle(it, viaVoice = typed == null) },
                speak = { graph.speaker.speak(it) },
                cancelPending = { graph.deviceAgent.cancelPending() },
                onState = { st -> ui.value = Ui(st.phase, st.heard, st.answer, st.asksConfirmation) }
            )
            val end = runCatching { turn.run(typed) }.getOrElse { e -> VoiceTurn.State(VoiceTurn.Phase.DONE, answer = "Something went wrong: ${e.message ?: e.javaClass.simpleName}") }
            ui.value = Ui(VoiceTurn.Phase.DONE, end.heard, end.answer, end.asksConfirmation)
            // Leave the answer readable for a moment, then get out of the way. A question that is still open keeps the sheet up.
            if (!end.asksConfirmation) { delay(if (end.answer.length > 160) 9000 else 4500); finish() }
        }
    }

    override fun onStart() { super.onStart(); showing = true }

    override fun onStop() {
        super.onStop()
        showing = false
        // Leaving the screen ends the exchange: nothing keeps listening in the background.
        if (!isChangingConfigurations) { graph.recorder.stop(); job?.cancel(); graph.speaker.stop(); if (!isFinishing) finish() }
    }

    @androidx.compose.runtime.Composable
    private fun Sheet(s: Ui) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }, contentAlignment = Alignment.BottomCenter) {
            Surface(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {}.testTag("assist-sheet"),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp) {
                Column(Modifier.navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val title = when (s.phase) {
                        VoiceTurn.Phase.LISTENING -> "Listening…"
                        VoiceTurn.Phase.WORKING -> "Working on it…"
                        VoiceTurn.Phase.SPEAKING -> "Deepranjan AI"
                        VoiceTurn.Phase.WAITING_FOR_ANSWER -> "Listening for your answer…"
                        VoiceTurn.Phase.DONE -> "Deepranjan AI"
                    }
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("assist-title"))
                    if (s.phase == VoiceTurn.Phase.LISTENING || s.phase == VoiceTurn.Phase.WAITING_FOR_ANSWER || s.phase == VoiceTurn.Phase.WORKING) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (s.heard.isNotBlank()) Text("\u201C${s.heard}\u201D", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.answer.isNotBlank()) Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(s.answer, style = MaterialTheme.typography.bodyLarge) }
                    if (s.note.isNotBlank()) Text(s.note, style = MaterialTheme.typography.bodyLarge)
                    if (s.asks && s.phase != VoiceTurn.Phase.WORKING) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { graph.recorder.stop(); begin("yes") }) { Text("Yes, go ahead") }
                        OutlinedButton(onClick = { graph.recorder.stop(); begin("no") }) { Text("No, cancel") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (s.phase == VoiceTurn.Phase.DONE && !s.asks) TextButton(onClick = { begin() }) { Text("Speak again") }
                        TextButton(onClick = { startActivity(Intent(this@AssistActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "assistant")); finish() }) { Text("Open app") }
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    companion object {
        /** When the sheet was last opened; lets the acceptance run confirm that the assistant gesture reached it. */
        @Volatile var lastStarted = 0L
        /** Whether the sheet is on screen right now. */
        @Volatile var showing = false
        fun intent(context: Context) = Intent(context, AssistActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
