package com.deepranjan.ai.agent

import android.content.Context
import android.content.Intent
import com.deepranjan.ai.MainActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Asks ChatGPT or Gemini, in their own apps on the phone, the way the user would: the app is opened, the question is
 * typed and sent, and the answer is read off the screen ([PlayTapper]). No key or account of this app is needed,
 * because the user is already signed in there. Those apps use the internet; this app itself still does not.
 */
class OtherAi(private val context: Context) {
    fun installed(pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** Whether [pkg] can be asked now: it is installed and "press play" (the accessibility service) is on. */
    fun canAsk(pkg: String) = PlayTapper.instance != null && installed(pkg)

    /** The first of ChatGPT and Gemini that can be asked, preferring [first]. */
    fun anyApp(first: String? = null): String? =
        (listOfNotNull(first) + com.deepranjan.ai.core.agent.OtherAiAnswer.apps.values).firstOrNull { canAsk(it) }

    /** Its answer to [question]; null when it could not be asked or gave none within 90 seconds. Afterwards this app comes back to the front. */
    suspend fun ask(pkg: String, question: String): String? {
        val tapper = PlayTapper.instance ?: return null
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return null
        // Started through the accessibility service: Android lets it open an app even when this app is not on screen.
        runCatching { tapper.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { return null }
        val answer = withTimeoutOrNull(100_000) { suspendCancellableCoroutine<String?> { c -> tapper.askApp(pkg, question) { if (c.isActive) c.resume(it) } } }
        runCatching { tapper.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
        return answer
    }

    fun label(pkg: String) = if (pkg.contains("openai")) "ChatGPT" else "Gemini"
}
