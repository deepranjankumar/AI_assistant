package com.deepranjan.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Task
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.LocalDateTime

/**
 * Single steps that scripts/acceptance runs one at a time around things only a script can do:
 * putting the phone into deep idle, killing the app's process, restarting the phone.
 * `arm` leaves a reminder and a marker task behind; `verify` checks what happened to them.
 */
@RunWith(AndroidJUnit4::class)
class RecoverySteps {
    private val app: App get() = ApplicationProvider.getApplicationContext()
    private val graph get() = app.graph
    private val marker = "Acceptance recovery marker"
    private val seconds: Long get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("seconds")?.toLongOrNull() ?: 90
    private val label: String get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("label") ?: "recovery"

    @Test fun arm() = runBlocking<Unit> {
        clean()
        val at = LocalDateTime.now().plusSeconds(seconds)
        graph.settings.update { it.copy(speakReminders = false) }
        graph.repo.saveReminder(Reminder(title = marker, at = at))
        graph.repo.saveTask(Task(title = marker, createdAt = LocalDateTime.now()))
        graph.scheduler.scheduleAll()
        println("ACCEPTANCE armed reminder for $at")
    }

    @Test fun verify() = runBlocking<Unit> {
        val titles = mapOf("doze" to "Reminder delivered while the phone is in deep idle", "kill" to "Data and alarms survive the app's process being killed",
            "reboot" to "Alarms restored and reminder delivered after a restart")
        val title = titles[label] ?: label
        AcceptanceReport.step(label, title) {
            val task = graph.repo.allTasks().firstOrNull { it.title == marker }
            val reminder = graph.repo.allReminders().firstOrNull { it.title == marker }
            assertNotNull("saved data is gone", task); assertNotNull("the reminder record is gone", reminder)
            val fired = reminder!!.lastFired
            assertTrue("the reminder set for ${reminder.at} has not fired (now ${LocalDateTime.now()})", fired != null)
            // lastFired holds the scheduled time; delivery delay is how long after that the check found it done.
            val checkedAfter = Duration.between(reminder.at, LocalDateTime.now()).seconds
            AcceptanceReport.record(label, title, "pass", "The marker task is intact and the reminder set for ${reminder.at.toLocalTime()} was delivered (checked ${checkedAfter} s after its time).",
                mapOf("checked_after_s" to checkedAfter))
        }
        clean()
    }

    /** Lets the script add a finding it measured itself (start-up time, crash scan) to the device report. */
    @Test fun note() {
        val a = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        AcceptanceReport.record(a.getString("id") ?: "note", (a.getString("title") ?: "Note").replace('_', ' '), a.getString("verdict") ?: "info", (a.getString("detail") ?: "").replace('_', ' '))
    }

    @Test fun render() { println(AcceptanceReport.render()) }

    @Test fun clean() = runBlocking<Unit> {
        graph.repo.allTasks().filter { it.title == marker }.forEach { graph.repo.deleteTask(it) }
        graph.repo.allReminders().filter { it.title == marker }.forEach { graph.repo.deleteReminder(it) }
        graph.scheduler.scheduleReminders()
    }
}
