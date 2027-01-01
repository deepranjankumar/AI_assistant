package com.deepranjan.ai.ai

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.device.HeatGuard
import com.deepranjan.ai.core.device.HeatPolicy
import com.deepranjan.ai.core.device.HeatReading
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.meeting.MeetingRecordingService
import kotlinx.coroutines.CoroutineScope

/**
 * The phone's side of heat protection: where the temperature comes from and what happens when the
 * limit is reached.
 *
 * The temperature is the battery's, which every Android phone reports to every app without any
 * permission. The processor's own temperature is not readable by an ordinary app, so the limit is
 * a battery temperature; Android's overall heat level is used as well.
 */
object HeatProtection {

    fun reading(context: Context): HeatReading {
        // The battery state is a "sticky" broadcast: asking for it with no receiver returns the latest one at once.
        val battery = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val celsius = if (tenths == Int.MIN_VALUE) null else (tenths / 10f).takeIf { it > -40f && it < 150f }
        val level = runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(0)
        return HeatReading(celsius, level)
    }

    fun create(context: Context, settings: SettingsStore, scope: CoroutineScope): HeatGuard = HeatGuard(
        sensor = { reading(context) },
        limitC = { settings.get().heatLimitC },
        scope = scope,
        onStopped = { r, limit ->
            // The wake-word listener pauses itself and comes back when the phone has cooled. It used to be stopped
            // here, and Android does not let it start again by itself: "Hey Jeno" stayed off until the app was opened.
            notify(context, "AI stopped: the phone is too hot", HeatPolicy.message(r, limit, cutOff = true))
        },
        onStuck = { r, limit ->
            // The work ignored the request to stop. Closing the process stops it for certain. Reminders and
            // briefings are system alarms and are not affected. A meeting being recorded is never cut off for this.
            if (!MeetingRecordingService.state.value.recording) {
                notify(context, "Deepranjan AI was closed: the phone is too hot",
                    HeatPolicy.message(r, limit, cutOff = true) + " The AI work did not stop by itself, so the app closed itself. Reminders and briefings still arrive.")
                Process.killProcess(Process.myPid())
            }
        },
        onCooled = { r ->
            notify(context, "The phone has cooled down", "The AI is available again. " + HeatPolicy.describe(r) + ".")
        }
    )

    private fun notify(context: Context, title: String, text: String) = runCatching {
        Notifications.post(context, Notifications.ID_HEAT, Notifications.base(context, Notifications.CH_HEAT, title, text, "settings", 31).build())
    }
}
