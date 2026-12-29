package com.deepranjan.ai

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.automation.AutomationReceiver
import com.deepranjan.ai.automation.AutomationRunner
import com.deepranjan.ai.automation.BootReceiver
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.automation.AutomationState
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.data.ReportType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Scheduling and recovery, against the Android framework as simulated by Robolectric:
 * which alarms are armed, what happens when they fire, and what is caught up after a restart.
 */
@RunWith(AndroidJUnit4::class)
class AutomationTest {
    private val app get() = testApp()
    private val graph get() = app.graph
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    private fun millis(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun alarmTimes() = alarms.scheduledAlarms.associate { shadowOf(it.operation).savedIntent.action to it.triggerAtMs }

    @Before fun reset() = runBlocking {
        graph.repo.wipe()
        graph.settings.clear()
        alarms.scheduledAlarms.toList().forEach { a -> a.operation?.let { app.getSystemService(AlarmManager::class.java).cancel(it) } }
        app.getSystemService(NotificationManager::class.java).cancelAll()
    }

    @Test fun dailyAlarmsAreArmedForTheNextBriefingReviewAndReminder() = runBlocking {
        graph.repo.saveReminder(Reminder(title = "Call bank", at = NOW.withHour(16)))
        graph.repo.saveReminder(Reminder(title = "Later", at = NOW.plusDays(2)))
        graph.scheduler.scheduleAll(NOW)                                   // 08:00: today's 06:30 briefing has passed
        val t = alarmTimes()
        assertEquals(millis(NOW.plusDays(1).withHour(6).withMinute(30)), t[AutomationReceiver.ACTION_BRIEFING])
        assertEquals(millis(NOW.withHour(20).withMinute(30)), t[AutomationReceiver.ACTION_REVIEW])
        assertEquals("the earliest reminder", millis(NOW.withHour(16)), t[AutomationReceiver.ACTION_REMINDER])
        assertEquals(3, alarms.scheduledAlarms.size)
        assertTrue("alarms must wake the phone", alarms.scheduledAlarms.all { it.type == AlarmManager.RTC_WAKEUP })

        // Changing the briefing time re-arms it; scheduling twice never duplicates alarms.
        graph.settings.update { it.copy(planner = it.planner.copy(morningBriefingTime = java.time.LocalTime.of(9, 0))) }
        graph.scheduler.scheduleAll(NOW); graph.scheduler.scheduleAll(NOW)
        assertEquals(millis(NOW.withHour(9)), alarmTimes()[AutomationReceiver.ACTION_BRIEFING])
        assertEquals(3, alarms.scheduledAlarms.size)

        // With no reminders left, the reminder alarm is removed.
        graph.repo.allReminders().forEach { graph.repo.deleteReminder(it) }
        graph.scheduler.scheduleReminders(NOW)
        assertNull(alarmTimes()[AutomationReceiver.ACTION_REMINDER])
    }

    @Test fun alarmsAreRestoredAfterTheSystemDropsThemOnReboot() {
        assertTrue(alarms.scheduledAlarms.isEmpty())                        // a reboot clears every alarm
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val deadline = System.currentTimeMillis() + 10_000
        while (alarms.scheduledAlarms.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val actions = alarms.scheduledAlarms.map { shadowOf(it.operation).savedIntent.action }
        assertTrue("alarms after boot: $actions", actions.containsAll(listOf(AutomationReceiver.ACTION_BRIEFING, AutomationReceiver.ACTION_REVIEW)))
    }

    @Test fun morningBriefingIsBuiltFromSavedDataDeliveredOnceAndRemembered() = runBlocking {
        val morning = NOW.withHour(6).withMinute(30)
        graph.repo.saveTask(Task(title = "Finish warehouse audit", due = NOW.minusDays(1), importance = 5, createdAt = NOW.minusDays(3)))
        graph.repo.saveTask(Task(title = "Pay supplier", due = NOW.toLocalDate().atStartOfDay(), createdAt = NOW.minusDays(1)))
        graph.repo.saveMeeting(Meeting(title = "Sharma ji review", start = NOW.withHour(16), attendees = "Sharma ji", createdAt = NOW))
        val runner = AutomationRunner(app, graph)
        runner.morningBriefing(late = false, maySpeak = false, now = morning)

        val report = graph.repo.latestReport(ReportType.BRIEFING, NOW.toLocalDate())!!
        assertTrue(report.body.startsWith("GOOD MORNING, DEEPRANJAN."))
        assertTrue(report.body.contains("Finish warehouse audit") && report.body.contains("16:00") && report.body.contains("Sharma ji review"))
        assertTrue(report.speechHi.startsWith("सुप्रभात दीपरंजन।") && report.speechHi.contains("Finish warehouse audit"))
        val n = notifications.getNotification(Notifications.ID_BRIEFING)
        assertNotNull("briefing notification", n)
        assertTrue(shadowOf(n).contentTitle.toString().startsWith("Good morning, Deepranjan"))
        assertEquals(NOW.toLocalDate(), graph.settings.get().automation.lastBriefingDate)

        // Firing again the same day (duplicate alarm, restart) does nothing.
        app.getSystemService(NotificationManager::class.java).cancelAll()
        runner.morningBriefing(late = false, maySpeak = false, now = morning.plusMinutes(5))
        assertNull(notifications.getNotification(Notifications.ID_BRIEFING))
    }

    @Test fun whatWasMissedWhileThePhoneWasOffIsDeliveredWhenItComesBack() = runBlocking {
        graph.settings.update { it.copy(automation = AutomationState(lastBriefingDate = NOW.toLocalDate().minusDays(1))) }
        graph.repo.saveReminder(Reminder(title = "Call bank", at = NOW.withHour(7)))          // fell due while off
        val runner = AutomationRunner(app, graph)
        runner.catchUp(maySpeak = false, now = NOW.withHour(9).withMinute(15))

        assertTrue(shadowOf(notifications.getNotification(Notifications.ID_BRIEFING)).contentTitle.toString().contains("delivered late"))
        val reminder = notifications.allNotifications.first { shadowOf(it).contentText?.toString() == "Call bank" }
        assertTrue(shadowOf(reminder).contentTitle.toString().contains("was due 07:00"))
        assertEquals(NOW.withHour(7), graph.repo.allReminders().single().lastFired)

        // Nothing is delivered twice on the next restart.
        app.getSystemService(NotificationManager::class.java).cancelAll()
        runner.catchUp(maySpeak = false, now = NOW.withHour(9).withMinute(20))
        assertTrue(notifications.allNotifications.isEmpty())

        // In the evening the review prompt appears once; not at all once the review is done.
        runner.catchUp(maySpeak = false, now = NOW.withHour(21))
        assertTrue(shadowOf(notifications.getNotification(Notifications.ID_REVIEW)).contentTitle.toString().contains("how was your day"))
        assertEquals(NOW.toLocalDate(), graph.settings.get().automation.lastReviewPromptDate)
    }

    @Test fun repeatingReminderFiresAndIsArmedForItsNextOccurrence() = runBlocking {
        graph.repo.saveReminder(Reminder(title = "Medicine", at = NOW.minusDays(5).withHour(21), repeat = Repeat.DAILY, lastFired = NOW.minusDays(1).withHour(21)))
        val at9pm = NOW.withHour(21)
        AutomationRunner(app, graph).fireDueReminders(maySpeak = false, now = at9pm)
        assertTrue(notifications.allNotifications.any { shadowOf(it).contentText?.toString() == "Medicine" })
        assertEquals(at9pm, graph.repo.allReminders().single().lastFired)
        graph.scheduler.scheduleReminders(at9pm.plusMinutes(1))
        assertEquals(millis(at9pm.plusDays(1)), alarmTimes()[AutomationReceiver.ACTION_REMINDER])
    }
}
