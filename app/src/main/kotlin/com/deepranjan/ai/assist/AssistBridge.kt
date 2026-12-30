package com.deepranjan.ai.assist

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.voice.VoiceInteractionService

/**
 * Lets "Hey Deep" open the assistant sheet over whatever is on screen. Android allows that only
 * through the service of the phone's chosen assistant app, so it works once Deepranjan AI is that app.
 *
 * What was said is handed over inside the app, never through the screen's intent: other apps can
 * start the sheet too, and they must not be able to put words into the user's mouth.
 */
object AssistBridge {
    @Volatile internal var service: VoiceInteractionService? = null
    /** Whether Android has started the assistant service, which it does for the phone's chosen assistant app. */
    val connected: Boolean get() = service != null
    private var request: String? = null
    private var since = 0L

    /** Asks Android to show the sheet, which then handles [said], or listens when it is empty. False when this app is not the phone's assistant. */
    fun open(said: String): Boolean {
        val s = service ?: return false
        synchronized(this) { request = said; since = SystemClock.elapsedRealtime() }
        Handler(Looper.getMainLooper()).post { runCatching { s.showSession(Bundle(), 0) } }
        return true
    }

    /** The waiting request, once; null when there is none or it is old. */
    fun take(): String? = synchronized(this) {
        request?.takeIf { SystemClock.elapsedRealtime() - since < 8_000 }.also { request = null }
    }
}
