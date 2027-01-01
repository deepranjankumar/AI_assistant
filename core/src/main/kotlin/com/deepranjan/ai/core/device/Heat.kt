package com.deepranjan.ai.core.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** What the phone says about its own heat at one moment. */
data class HeatReading(
    /** Battery temperature in degrees Celsius, or null when the phone does not report one. */
    val batteryC: Float?,
    /** Android's own heat level: 0 none, 1 light, 2 moderate, 3 severe, 4 critical, 5 emergency, 6 shutdown. */
    val systemLevel: Int = 0
)

/** Thrown when AI work is refused, or was cut off, because the phone is too hot. */
class DeviceTooHotException(message: String) : Exception(message)

/**
 * When heavy work has to stop for heat.
 *
 * Two things are looked at: the battery temperature against the limit the user chose, and
 * Android's own heat level, which stops the work at "severe" whatever the limit is. Once stopped,
 * work stays stopped until the battery is [COOL_DOWN_C] degrees below the limit, so that it does
 * not start and stop every few seconds around the limit.
 */
object HeatPolicy {
    const val OFF = 0
    /**
     * 46: the battery of a phone that is charging, or in use on a warm day, is at 40 to 43 degrees as a matter of
     * course. With the limit at 42 the assistant refused to work for most of such a day.
     */
    const val DEFAULT_LIMIT_C = 46
    const val COOL_DOWN_C = 3
    const val SYSTEM_SEVERE = 3
    /** The limits offered in Settings. [OFF] leaves only Android's own heat level in force. */
    val CHOICES = listOf(OFF, 38, 40, 42, 44, 46, 48)

    private val LEVELS = listOf("normal", "slightly warm", "warm", "hot (severe)", "very hot (critical)", "dangerously hot", "about to shut down")
    fun levelName(level: Int): String = LEVELS.getOrElse(level) { "level $level" }

    fun tooHot(r: HeatReading, limitC: Int, stopped: Boolean): Boolean {
        if (r.systemLevel >= SYSTEM_SEVERE) return true
        val t = r.batteryC ?: return false
        if (limitC <= OFF) return false
        return if (stopped) t > limitC - COOL_DOWN_C else t >= limitC
    }

    private fun degrees(t: Float): String = "%.1f".format(java.util.Locale.ENGLISH, t)

    /** One line for the Settings screen. */
    fun describe(r: HeatReading): String =
        (r.batteryC?.let { "Battery now: ${degrees(it)} °C" } ?: "This phone does not report its battery temperature") +
            " · Android's heat level: ${levelName(r.systemLevel)}"

    /** What the user is told. [cutOff] = work that was running has been stopped; otherwise new work is being refused. */
    fun message(r: HeatReading, limitC: Int, cutOff: Boolean): String {
        val t = r.batteryC
        val byLimit = t != null && limitC > OFF && t > limitC - COOL_DOWN_C
        val resume = if (byLimit) "It will work again when the battery is at ${limitC - COOL_DOWN_C} °C or below." else "It will work again when the phone has cooled down."
        val why = when {
            byLimit && cutOff -> "the battery reached ${degrees(t!!)} °C (your limit is $limitC °C)"
            byLimit -> "the battery is at ${degrees(t!!)} °C (your limit is $limitC °C)"
            else -> "Android reports the phone is ${levelName(r.systemLevel)}"
        }
        return if (cutOff) "The AI was stopped because the phone is too hot: $why. $resume"
        else "The phone is too hot to run the AI right now: $why. $resume"
    }
}

/**
 * Keeps heavy work from running on a phone that is too hot.
 *
 * [guard] refuses to start work on a hot phone and watches the temperature while the work runs.
 * When the limit is reached it calls the work's own stop function, again and again until the work
 * has returned, and the caller gets a [DeviceTooHotException] instead of a half-finished result.
 * If the work has still not returned after [stuckAfterMs], [onStuck] is called: the app uses it to
 * close its own process, which stops everything.
 */
class HeatGuard(
    @Volatile var sensor: () -> HeatReading,
    private val limitC: suspend () -> Int,
    private val scope: CoroutineScope,
    private val checkEveryMs: Long = 3_000,
    private val stuckAfterMs: Long = 10_000,
    private val coolCheckEveryMs: Long = 30_000,
    /** Running work was cut off. Called once per cut-off. */
    private val onStopped: (HeatReading, Int) -> Unit = { _, _ -> },
    /** The work did not stop when told to. */
    private val onStuck: (HeatReading, Int) -> Unit = { _, _ -> },
    /** The phone has cooled down after a cut-off. */
    private val onCooled: (HeatReading) -> Unit = {}
) {
    /** True from the moment work is refused or cut off until the phone has cooled down. Heavy loops check it between steps. */
    @Volatile var stopped = false
        private set

    private var coolJob: Job? = null

    fun read(): HeatReading = runCatching { sensor() }.getOrDefault(HeatReading(null, 0))

    /** Whether heavy work must not run now. Remembers the answer, so cooling down is judged against the lower mark. */
    suspend fun isHot(): Boolean = evaluate().first

    private suspend fun evaluate(): Triple<Boolean, HeatReading, Int> {
        val limit = limitC()
        val r = read()
        val hot = HeatPolicy.tooHot(r, limit, stopped)
        stopped = hot
        return Triple(hot, r, limit)
    }

    /** Throws when heavy work must not start now. */
    suspend fun check() {
        val (hot, r, limit) = evaluate()
        if (hot) throw DeviceTooHotException(HeatPolicy.message(r, limit, cutOff = false))
    }

    /**
     * For light work that somebody is waiting for (writing down a spoken request: a second of work): refused only
     * when Android itself reports the phone as hot, not by the battery limit. Refusing it at the limit left the
     * assistant deaf on a warm phone, where it could still have told the time or set an alarm.
     */
    fun checkSystemOnly() {
        val r = read()
        if (r.systemLevel >= HeatPolicy.SYSTEM_SEVERE) throw DeviceTooHotException(HeatPolicy.message(r, HeatPolicy.OFF, cutOff = false))
    }

    /** For work that watches the temperature itself (the wake-word listener): records that it stopped and tells the user. */
    suspend fun reportStopped(): DeviceTooHotException {
        val limit = limitC()
        val r = read()
        cutOff(r, limit)
        return DeviceTooHotException(HeatPolicy.message(r, limit, cutOff = true))
    }

    private fun cutOff(r: HeatReading, limit: Int) {
        stopped = true
        runCatching { onStopped(r, limit) }
        synchronized(this) {
            if (coolJob?.isActive == true) return
            coolJob = scope.launch {
                while (isActive) {
                    delay(coolCheckEveryMs)
                    val (hot, now, _) = evaluate()
                    if (!hot) { runCatching { onCooled(now) }; break }
                }
            }
        }
    }

    /**
     * Runs [block] unless the phone is too hot, and stops it through [abort] if the phone becomes
     * too hot while it runs. [abort] must be safe to call repeatedly and from another thread.
     */
    suspend fun <T> guard(abort: () -> Unit, block: suspend () -> T): T {
        check()
        val limit = limitC()
        val cut = AtomicReference<HeatReading?>(null)
        val done = AtomicBoolean(false)
        val watcher = scope.launch {
            while (isActive) {
                delay(checkEveryMs)
                val r = read()
                if (!HeatPolicy.tooHot(r, limit, stopped = false)) continue
                cut.set(r)
                cutOff(r, limit)
                // Work made of several steps starts the next step after one stop, so keep telling it.
                var waited = 0L
                while (isActive && !done.get() && waited < stuckAfterMs) {
                    runCatching { abort() }
                    delay(STOP_AGAIN_MS)
                    waited += STOP_AGAIN_MS
                }
                if (isActive && !done.get()) runCatching { onStuck(r, limit) }
                break
            }
        }
        try {
            val result = block()
            cut.get()?.let { throw DeviceTooHotException(HeatPolicy.message(it, limit, cutOff = true)) }
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceTooHotException) {
            throw e
        } catch (e: Exception) {
            // Stopped work may fail in its own way (an empty answer that cannot be read); the reason is still the heat.
            throw cut.get()?.let { DeviceTooHotException(HeatPolicy.message(it, limit, cutOff = true)) } ?: e
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    companion object {
        const val STOP_AGAIN_MS = 250L
    }
}
