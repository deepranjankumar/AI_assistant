package com.deepranjan.ai.automation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.deepranjan.ai.App
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.core.planning.AreaWatch
import com.deepranjan.ai.security.NetworkGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.ZonedDateTime

/**
 * Every half hour: the latest news of the user's area (traffic, disturbances, events, weather) and of their business
 * is read from Google News, the model picks what they should know now, and that is told aloud and shown. Usually
 * nothing is. Off with Settings > Keep an eye on my area.
 */
class AreaWatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        val s = graph.settings.get()
        if (!s.watchAround || !graph.ai.llmAvailable()) return Result.success()
        val area = s.watchArea.trim().ifBlank { placeNow(applicationContext) }
        if (area.isBlank()) { graph.note("keeping an eye on the area: no area known (set it in Settings, or allow location)"); return Result.success() }
        val queries = listOf("$area traffic OR jam OR protest OR accident OR rain OR closed", "$area event OR festival OR rally") +
            listOfNotNull(s.watchAbout.trim().takeIf { it.isNotBlank() })
        val store = applicationContext.getSharedPreferences("area-watch", Context.MODE_PRIVATE)
        val seen = store.getStringSet("seen", emptySet()).orEmpty()
        val stories = queries.flatMap { q -> runCatching { AreaWatch.parse(NetworkGate.readNews(AreaWatch.feedUrl(q))) }.getOrElse { graph.note("keeping an eye on the area: news not read (${it.message})"); emptyList() } }
        val fresh = AreaWatch.fresh(stories, seen, ZonedDateTime.now())
        store.edit().putStringSet("seen", (seen + fresh.map { AreaWatch.key(it) }).toList().takeLast(300).toSet()).apply()
        if (fresh.isEmpty()) return Result.success()
        val out = runCatching {
            graph.ai.withLlm("Keeping an eye on the area") { llm ->
                llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.watchSystem(s.planner.userName, s.planner.userNameHi, area, s.watchAbout, fresh.map { it.title })),
                    LlmMessage.user("What should I know now?")), maxTokens = 200, temperature = 0.2f, jsonSchema = Prompts.watchSchema)).text
            }
        }.getOrNull() ?: return Result.success()
        val o = JsonTools.firstObject(out) ?: return Result.success()
        val tell = (o["tell"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }.mapNotNull { fresh.getOrNull(it - 1) }
        val said = (o["speech_hi"] as? JsonPrimitive)?.content?.trim().orEmpty()
        graph.note("keeping an eye on $area: ${fresh.size} new stories, ${tell.size} worth telling")
        if (tell.isEmpty() || said.isBlank()) return Result.success()
        val text = tell.joinToString("\n") { "• ${it.title}" + if (it.source.isNotBlank()) " (${it.source})" else "" }
        Notifications.post(applicationContext, Notifications.ID_REMINDER_BASE + 960,
            Notifications.base(applicationContext, Notifications.CH_REMINDER, "Around you: ${tell.first().title}", text, "dashboard", 960)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$said\n\n$text")).setPriority(NotificationCompat.PRIORITY_HIGH).build())
        val hour = java.time.LocalTime.now().hour
        if (s.speakReminders && hour in 7..21) runCatching {
            applicationContext.startForegroundService(Intent(applicationContext, SpeechService::class.java).putExtra(SpeechService.EXTRA_TEXT, "${s.planner.userNameHi}, $said"))
        }
        return Result.success()
    }

    companion object {
        /** The town or area the phone is in, from its last known place, when location is allowed; empty otherwise. */
        @Suppress("DEPRECATION")
        fun placeNow(context: Context): String {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return ""
            return runCatching {
                val lm = context.getSystemService(android.location.LocationManager::class.java)
                val loc = lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time } ?: return ""
                val a = android.location.Geocoder(context).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull() ?: return ""
                listOfNotNull(a.subLocality, a.locality ?: a.subAdminArea).distinct().joinToString(" ")
            }.getOrDefault("")
        }
    }
}
