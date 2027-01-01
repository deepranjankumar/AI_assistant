package com.deepranjan.ai

import android.app.NotificationManager
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.ai.HeatProtection
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.core.device.HeatPolicy
import com.deepranjan.ai.core.device.HeatReading
import com.deepranjan.ai.data.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Heat protection against the (simulated) phone: the battery temperature Android reports and its own heat level. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class HeatProtectionTest {
    private val app get() = testApp()
    private val graph get() = app.graph
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    /** What the phone would broadcast when its battery is at [celsius]. */
    @Suppress("DEPRECATION")
    private fun battery(celsius: Double) = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_TEMPERATURE, Math.round(celsius * 10).toInt()))
    private fun androidHeatLevel(level: Int) = shadowOf(app.getSystemService(PowerManager::class.java)).setCurrentThermalStatus(level)
    private fun heatNotice() = notifications.getNotification(Notifications.ID_HEAT)?.let { shadowOf(it).contentTitle.toString() to shadowOf(it).contentText.toString() }

    private suspend fun refused(block: suspend () -> Unit): String {
        try { block() } catch (e: DeviceTooHotException) { return e.message!! }
        fail("The work was allowed to run"); return ""
    }

    @Before fun reset() = runBlocking { graph.settings.clear(); androidHeatLevel(0) }

    @Test fun theTemperatureIsReadFromWhatThePhoneReports() {
        assertEquals("before the phone has reported anything", HeatReading(null, 0), HeatProtection.reading(app))
        battery(43.1)
        assertEquals(HeatReading(43.1f, 0), HeatProtection.reading(app))
        androidHeatLevel(PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(HeatReading(43.1f, 3), HeatProtection.reading(app))
        assertEquals(HeatReading(43.1f, 3), graph.heat.read())
    }

    @Test fun theLimitIsASettingThatIsKept() = runBlocking {
        assertEquals(HeatPolicy.DEFAULT_LIMIT_C, AppSettings().heatLimitC)
        assertEquals(HeatPolicy.DEFAULT_LIMIT_C, graph.settings.get().heatLimitC)
        graph.settings.update { it.copy(heatLimitC = 44) }
        assertEquals(44, graph.settings.get().heatLimitC)
        graph.settings.update { it.copy(threads = 4) }                 // another change leaves it alone
        assertEquals(44, graph.settings.get().heatLimitC)
    }

    @Test fun aiWorkIsRefusedAboveTheChosenLimitAndAllowedBelowIt() = runBlocking {
        graph.settings.update { it.copy(heatLimitC = 42) }
        battery(41.5)
        assertEquals("ran", graph.heat.guard({}) { "ran" })
        battery(42.0)
        val msg = refused { graph.heat.guard({}) { } }
        assertTrue(msg, msg.contains("42.0 °C") && msg.contains("limit is 42 °C"))
        refused { graph.ai.heat.check() }                                // the AI runtime goes by the same guard

        // A higher limit chosen in Settings applies at once; the phone is then well under it.
        graph.settings.update { it.copy(heatLimitC = 48) }
        assertEquals("ran", graph.heat.guard({}) { "ran" })

        // Limit switched off: the battery temperature no longer stops anything, Android's own warning still does.
        graph.settings.update { it.copy(heatLimitC = HeatPolicy.OFF) }
        battery(55.0)
        assertEquals("ran", graph.heat.guard({}) { "ran" })
        androidHeatLevel(PowerManager.THERMAL_STATUS_SEVERE)
        val system = refused { graph.heat.guard({}) { } }
        assertTrue(system, system.contains("Android reports"))
    }

    @Test fun runningWorkIsStoppedAndTheUserIsToldAndToldAgainWhenItHasCooled() = runTest {
        graph.settings.update { it.copy(heatLimitC = 42) }
        battery(36.0)
        val guard = HeatProtection.create(app, graph.settings, backgroundScope)
        assertNull(heatNotice())
        var stopRequested = false
        val msg = refused {
            guard.guard({ stopRequested = true }) {
                delay(30_000); battery(42.4)                             // the phone heats up while the model is working
                while (!stopRequested) delay(50)
            }
        }
        assertTrue(msg, msg.startsWith("The AI was stopped") && msg.contains("42.4 °C"))
        val stopped = heatNotice()!!
        assertEquals("AI stopped: the phone is too hot", stopped.first)
        assertTrue(stopped.second, stopped.second.contains("42.4 °C") && stopped.second.contains("39 °C or below"))
        assertTrue(guard.stopped)

        battery(40.0); advanceTimeBy(61_000)
        assertEquals("still too warm: the notice stays", "AI stopped: the phone is too hot", heatNotice()!!.first)
        battery(38.9); advanceTimeBy(31_000)
        assertEquals("The phone has cooled down", heatNotice()!!.first)
        assertFalse(guard.stopped)
        assertEquals("ok", guard.guard({}) { "ok" })
    }
}
