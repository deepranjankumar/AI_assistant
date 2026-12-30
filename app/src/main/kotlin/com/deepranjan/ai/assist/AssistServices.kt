package com.deepranjan.ai.assist

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService

/**
 * What makes the app selectable as the phone's assistant (Settings > Apps > Default apps >
 * Digital assistant app). Once chosen, the phone's assistant gesture, usually press and hold the
 * power button or a swipe from a bottom corner, opens [AssistActivity], which listens for one
 * request. Nothing listens in between: the microphone is open only while that screen is up.
 */
class DeepVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() { super.onReady(); AssistBridge.service = this }
    override fun onShutdown() { AssistBridge.service = null; super.onShutdown() }
    override fun onDestroy() { AssistBridge.service = null; super.onDestroy() }
}

class DeepSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = DeepSession(this)
}

private class DeepSession(context: Context) : VoiceInteractionSession(context) {
    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setUiEnabled(false)                 // no overlay of our own: the request is taken by a normal screen
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Started through the session, the screen may appear over whatever is open, including the lock screen.
        runCatching { startAssistantActivity(AssistActivity.intent(context)) }
            .onFailure { runCatching { context.startActivity(AssistActivity.intent(context)) } }
        hide()
    }
}

/**
 * Android requires an assistant app to name a speech recognition service. Speech is recognised
 * inside the app by its own offline model, so this one offers nothing to other apps.
 */
class DeepRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) { runCatching { listener?.error(android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY) } }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}

/** A quick-settings tile ("Ask Deep") for phones or moments where the assistant gesture is not convenient. */
class AskTileService : TileService() {
    override fun onClick() {
        val intent = AssistActivity.intent(this)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 7300, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(intent)
    }
}
