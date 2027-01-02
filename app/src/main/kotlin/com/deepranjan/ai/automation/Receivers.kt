package com.deepranjan.ai.automation

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.deepranjan.ai.App
import com.deepranjan.ai.AppGraph
import com.deepranjan.ai.core.automation.AutomationEvent
import com.deepranjan.ai.core.automation.AutomationPlanner
import com.deepranjan.ai.core.automation.ReminderPlanner
import com.deepranjan.ai.core.speech.HindiSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/** Receives the alarms armed by [AutomationScheduler]. */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as App).graph
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val runner = AutomationRunner(context.applicationContext, graph)
                when (intent.action) {
                    ACTION_BRIEFING -> runner.morningBriefing(late = false, maySpeak = true)
                    ACTION_REVIEW -> runner.eveningReviewPrompt(maySpeak = true)
                    ACTION_REMINDER -> runner.fireDueReminders(maySpeak = true)
                    ACTION_PREPARE -> runner.prepare()
                }
                graph.scheduler.scheduleAll()
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        const val ACTION_BRIEFING = "com.deepranjan.ai.action.BRIEFING"
        const val ACTION_REVIEW = "com.deepranjan.ai.action.REVIEW"
        const val ACTION_REMINDER = "com.deepranjan.ai.action.REMINDER"
        const val ACTION_PREPARE = "com.deepranjan.ai.action.PREPARE"
    }
}

/** Re-arms everything after a reboot, an app update or a clock change, and catches up on what was missed. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as App).graph
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                graph.scheduler.scheduleAll()
                // After boot the system does not let an app start audio playback from the background,
                // so missed items are delivered as notifications only.
                AutomationRunner(context.applicationContext, graph).catchUp(maySpeak = false)
                graph.resumeUnfinishedMeetings()
                // Android does not let a microphone service start by itself after a restart.
                if (graph.settings.get().wakeWord && intent.action == Intent.ACTION_BOOT_COMPLETED) com.deepranjan.ai.voice.askToReopen(context.applicationContext)
            } finally {
                result.finish()
            }
        }
    }
}

/** The actions behind each automation event. Shared by alarms, boot recovery, app start and tests. */
class AutomationRunner(private val context: Context, private val graph: AppGraph) {

    suspend fun morningBriefing(late: Boolean, maySpeak: Boolean, now: LocalDateTime = LocalDateTime.now()) {
        val s = graph.settings.get()
        if (s.automation.lastBriefingDate == now.toLocalDate()) return
        val report = graph.planner.generateAndSave(now.toLocalDate(), now)
        graph.settings.update { it.copy(automation = it.automation.copy(lastBriefingDate = now.toLocalDate())) }
        val firstLines = report.body.lines().filter { it.isNotBlank() }.drop(2).take(5).joinToString("\n")
        Notifications.post(context, Notifications.ID_BRIEFING,
            Notifications.base(context, Notifications.CH_BRIEFING,
                if (late) "Your plan for today (delivered late)" else "Good morning, ${s.planner.userName}. Here is your plan for today.",
                firstLines.ifBlank { "Nothing is saved for today yet." }, "dashboard", 11)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT).build())
        if (maySpeak && s.speakBriefing) speak(report.speechHi)
        // Model-written advice is added afterwards by background work; the briefing never waits for it.
        if (s.aiRecommendations) WorkManager.getInstance(context).enqueueUniqueWork(
            "briefing-recommendations", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RecommendationWorker>().build())
    }

    suspend fun eveningReviewPrompt(maySpeak: Boolean, now: LocalDateTime = LocalDateTime.now()) {
        val s = graph.settings.get()
        val today = now.toLocalDate()
        if (s.automation.lastReviewDoneDate == today || s.automation.lastReviewPromptDate == today) return
        graph.settings.update { it.copy(automation = it.automation.copy(lastReviewPromptDate = today)) }
        Notifications.post(context, Notifications.ID_REVIEW,
            Notifications.base(context, Notifications.CH_REVIEW, "${s.planner.userName}, how was your day?",
                "Tap to review today and prepare tomorrow's plan.", "review", 12).build())
        if (maySpeak && s.speakBriefing) speak(HindiSpeech.eveningOpening(s.planner.userNameHi))
    }

    suspend fun fireDueReminders(maySpeak: Boolean, now: LocalDateTime = LocalDateTime.now()) {
        val s = graph.settings.get()
        val due = ReminderPlanner.due(graph.repo.allReminders(), now)
        val spoken = ArrayList<String>()
        for (f in due) {
            graph.repo.saveReminder(f.reminder.copy(lastFired = f.scheduledFor))
            Notifications.post(context, Notifications.ID_REMINDER_BASE + (f.reminder.id % 1000).toInt(),
                Notifications.base(context, Notifications.CH_REMINDER, if (f.late) "Reminder (was due ${f.scheduledFor.toLocalTime()})" else "Reminder",
                    f.reminder.title, "dashboard", 40 + (f.reminder.id % 1000).toInt())
                    .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER).build())
            spoken += HindiSpeech.reminder(s.planner.userNameHi, f.reminder.title)
        }
        if (maySpeak && s.speakReminders && spoken.isNotEmpty()) speak(spoken.joinToString(" "))
    }

    /**
     * Gets the user ready for what is planned in the next half hour: the model decides what helps (look up the weather,
     * traffic or news on the way; book the ride the plan asks for; advice), it is done, and the result is said aloud.
     */
    suspend fun prepare(now: LocalDateTime = LocalDateTime.now()) {
        val s = graph.settings.get()
        val items = planned(now)
        val done = prepared(now)
        for (item in com.deepranjan.ai.core.planning.Preparation.due(items, done, now)) {
            markPrepared(item.key, now)
            val at = item.at.toLocalTime().toString()
            val out = runCatching {
                graph.ai.withLlm("Getting ready for the plan") { llm ->
                    llm.generate(com.deepranjan.ai.core.llm.LlmRequest(listOf(
                        com.deepranjan.ai.core.llm.LlmMessage.system(com.deepranjan.ai.core.llm.Prompts.prepareSystem(s.planner.userName, s.planner.userNameHi, now, item.title, at)),
                        com.deepranjan.ai.core.llm.LlmMessage.user(item.title)), maxTokens = 220, temperature = 0.3f, jsonSchema = com.deepranjan.ai.core.llm.Prompts.prepareSchema)).text
                }
            }.getOrNull()
            val o = out?.let { com.deepranjan.ai.core.llm.JsonTools.firstObject(it) }
            fun f(k: String) = (o?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
            val parts = ArrayList<String>()
            f("advice_hi").takeIf { it.isNotBlank() }?.let { parts += it }
            val check = f("check")
            if (check.isNotBlank()) graph.otherAi.anyApp(com.deepranjan.ai.core.agent.OtherAiAnswer.apps.getValue("gemini"))?.let { app ->
                graph.otherAi.ask(app, "$check\n(Answer in 2-3 short sentences in simple Hinglish. Say clearly if there is rain, extreme heat or any incident.)")?.let { parts += com.deepranjan.ai.core.agent.OtherAiAnswer.forSpeech(it).take(500) }
            }
            val rideApp = f("ride_service"); val rideTo = f("ride_to")
            if (rideApp.isNotBlank() || rideTo.isNotBlank()) parts += graph.quickAgent.run(com.deepranjan.ai.core.agent.QuickCommand.Ride(rideApp, rideTo), now).speechHi
            // Going somewhere by oneself: the route is put on the map, with its traffic, ready to start.
            else f("route_to").takeIf { it.isNotBlank() }?.let { to ->
                val from = f("route_from")
                if (graph.quickAgent.phone.route(from, to)) parts += "$to का रास्ता ट्रैफ़िक के साथ मैप में खोल दिया है।"
            }
            val said = "${s.planner.userNameHi}, $at पर ${item.title}। " + parts.joinToString(" ").ifBlank { "तैयार हो जाइए।" }
            graph.note("getting ready for \"${item.title}\" at $at: ${said.take(200)}")
            Notifications.post(context, Notifications.ID_REMINDER_BASE + 900 + (item.key.hashCode() and 0x3f),
                Notifications.base(context, Notifications.CH_REMINDER, "Getting ready: ${item.title} at $at", said, "dashboard", 900 + (item.key.hashCode() and 0x3f))
                    .setStyle(NotificationCompat.BigTextStyle().bigText(said)).setPriority(NotificationCompat.PRIORITY_HIGH).build())
            if (s.speakReminders) speak(said)
        }
    }

    /** Today's open tasks and meetings that have a time of day. */
    suspend fun planned(now: LocalDateTime): List<com.deepranjan.ai.core.planning.Preparation.Item> {
        val today = now.toLocalDate()
        val tasks = graph.repo.allTasks().filter { it.isOpen && it.dueHasTime && it.due?.toLocalDate() == today }
            .map { com.deepranjan.ai.core.planning.Preparation.Item("task:${it.id}@${it.due}", it.title, it.due!!) }
        val meetings = graph.repo.allMeetings().filter { it.start.toLocalDate() == today }
            .map { com.deepranjan.ai.core.planning.Preparation.Item("meeting:${it.id}@${it.start}", it.title + if (it.location.isNotBlank()) " (${it.location})" else "", it.start) }
        return tasks + meetings
    }

    private val store get() = context.getSharedPreferences("prepared", Context.MODE_PRIVATE)
    fun prepared(now: LocalDateTime): Set<String> = store.getStringSet(now.toLocalDate().toString(), emptySet()).orEmpty()
    private fun markPrepared(key: String, now: LocalDateTime) {
        val day = now.toLocalDate().toString()
        store.edit().clear().putStringSet(day, prepared(now) + key).apply()      // only today's are kept
    }

    /** Delivers whatever should already have happened today but did not (phone was off, process was killed). */
    suspend fun catchUp(maySpeak: Boolean, now: LocalDateTime = LocalDateTime.now()) {
        val s = graph.settings.get()
        for (m in AutomationPlanner.missed(s.planner, s.automation, now)) when (m.event) {
            AutomationEvent.MORNING_BRIEFING -> morningBriefing(late = m.late, maySpeak = maySpeak, now = now)
            AutomationEvent.EVENING_REVIEW -> eveningReviewPrompt(maySpeak = maySpeak, now = now)
        }
        fireDueReminders(maySpeak = maySpeak, now = now)
        prepare(now)
    }

    private fun speak(textHi: String) {
        if (textHi.isBlank()) return
        try {
            context.startForegroundService(Intent(context, SpeechService::class.java).putExtra(SpeechService.EXTRA_TEXT, textHi))
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // The system refused background audio at this moment; the notification is already shown.
        } catch (e: IllegalStateException) {
        } catch (e: SecurityException) {
        }
    }
}

/** Safety net: re-arms alarms and catches up a few times a day even if an alarm was lost. */
class HeartbeatWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        val now = graph.clock()
        graph.scheduler.scheduleAll(now)
        AutomationRunner(applicationContext, graph).catchUp(maySpeak = false, now = now)
        graph.resumeUnfinishedMeetings()
        return Result.success()
    }
}

/** Adds the model's recommendations to today's briefing, when a model is installed and the phone is not hot. */
class RecommendationWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        val report = graph.repo.latestReport(com.deepranjan.ai.data.ReportType.BRIEFING, java.time.LocalDate.now()) ?: return Result.success()
        return try {
            graph.planner.addRecommendations(report)
            graph.ai.release()
            Result.success()
        } catch (e: Exception) {
            Result.success()          // advice is optional; the briefing itself is already delivered
        }
    }
}
