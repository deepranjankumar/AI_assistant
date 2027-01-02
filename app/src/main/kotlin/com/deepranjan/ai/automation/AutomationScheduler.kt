package com.deepranjan.ai.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.deepranjan.ai.core.automation.AutomationEvent
import com.deepranjan.ai.core.automation.AutomationPlanner
import com.deepranjan.ai.core.automation.ReminderPlanner
import com.deepranjan.ai.data.Repository
import com.deepranjan.ai.data.SettingsStore
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Arms the system alarms that drive the day: morning briefing, evening review and the next
 * reminder. Alarms are re-armed after every firing, after a reboot, after an app update, when the
 * clock or time zone changes, whenever the app is opened and by a periodic safety job, because
 * Android clears alarms on reboot and may delay or drop work from apps it considers idle.
 *
 * This is the most reliable scheduling Android offers to an ordinary app. It is not a guarantee:
 * a phone that is switched off, or an app the user has force-stopped, cannot run anything.
 */
class AutomationScheduler(private val context: Context, private val repo: Repository, private val settings: SettingsStore) {
    private val alarms: AlarmManager = context.getSystemService(AlarmManager::class.java)

    fun canUseExactAlarms(): Boolean = alarms.canScheduleExactAlarms()

    suspend fun scheduleAll(now: LocalDateTime = LocalDateTime.now()) {
        val s = settings.get()
        arm(AutomationReceiver.ACTION_BRIEFING, 1, AutomationPlanner.next(AutomationEvent.MORNING_BRIEFING, s.planner, now))
        arm(AutomationReceiver.ACTION_REVIEW, 2, AutomationPlanner.next(AutomationEvent.EVENING_REVIEW, s.planner, now))
        scheduleReminders(now)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "automation-heartbeat", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<HeartbeatWorker>(6, TimeUnit.HOURS).build()
        )
        // Keeping an eye on the area and the business, every half hour, only with a connection.
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "area-watch", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AreaWatchWorker>(30, TimeUnit.MINUTES)
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build()
        )
    }

    suspend fun scheduleReminders(now: LocalDateTime = LocalDateTime.now()) {
        val next = ReminderPlanner.nextAlarm(repo.allReminders(), now)
        if (next == null) alarms.cancel(pending(AutomationReceiver.ACTION_REMINDER, 3)) else arm(AutomationReceiver.ACTION_REMINDER, 3, next)
        schedulePreparation(now)
    }

    /** The next time to get ready for something planned today (half an hour before it). */
    suspend fun schedulePreparation(now: LocalDateTime = LocalDateTime.now()) {
        val runner = AutomationRunner(context, (context.applicationContext as com.deepranjan.ai.App).graph)
        val at = com.deepranjan.ai.core.planning.Preparation.nextAt(runner.planned(now), runner.prepared(now), now)
        if (at == null) alarms.cancel(pending(AutomationReceiver.ACTION_PREPARE, 4)) else arm(AutomationReceiver.ACTION_PREPARE, 4, at)
    }

    private fun pending(action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(context, AutomationReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun arm(action: String, code: Int, at: LocalDateTime) {
        val millis = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pi = pending(action, code)
        try {
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)      // may fire some minutes late
        } catch (e: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        }
    }
}
