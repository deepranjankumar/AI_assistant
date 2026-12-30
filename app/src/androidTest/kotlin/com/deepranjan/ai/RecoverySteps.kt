package com.deepranjan.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Task
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.LocalDateTime

/**
 * Single steps that scripts/acceptance runs one at a time around things only a script can do:
 * putting the phone into deep idle, killing the app's process, restarting the phone, and seeing
 * from outside that the app closes itself when AI work will not stop on a hot phone.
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

    /**
     * AI work that ignores every request to stop, on a phone that reports a temperature over the
     * limit. The app is expected to close its own process about thirteen seconds in, which ends
     * this test abruptly: the script checks from outside that this is what happened. Reaching the
     * end of the test means the app did not close itself.
     */
    @Test fun heatStuck() = runBlocking<Unit> {
        val limit = graph.settings.get().heatLimitC
        assumeTrue("the heat limit is switched off in Settings", limit > 0)
        val ui = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(cmd: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
        ui.grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        try {
            graph.heat.guard(abort = {}) {
                shell("dumpsys battery set temp ${(limit + 1) * 10}")
                var w = 0
                while (graph.heat.read().batteryC != (limit + 1).toFloat() && w < 25) { delay(200); w++ }
                assumeTrue("this device does not let a test change the battery temperature it reports", graph.heat.read().batteryC == (limit + 1).toFloat())
                println("ACCEPTANCE heat: work that will not stop is running at a reported ${limit + 1} °C")
                delay(60_000)
            }
        } catch (e: com.deepranjan.ai.core.device.DeviceTooHotException) {
            // Expected only if the process survived, which it must not.
        } finally {
            shell("dumpsys battery reset")
        }
        fail("The work ignored the request to stop for a minute and the app did not close itself")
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
        com.deepranjan.ai.automation.Notifications.cancel(app, com.deepranjan.ai.automation.Notifications.ID_HEAT)
    }
}
