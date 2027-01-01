package com.deepranjan.ai.core

import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.core.device.HeatGuard
import com.deepranjan.ai.core.device.HeatPolicy
import com.deepranjan.ai.core.device.HeatReading
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeatTest {
    private class Phone(var batteryC: Float? = 30f, var level: Int = 0, var limit: Int = 42) {
        var stoppedCalls = 0
        var stuckCalls = 0
        var cooledCalls = 0
        fun guard(scope: TestScope) = HeatGuard(
            sensor = { HeatReading(batteryC, level) }, limitC = { limit }, scope = scope.backgroundScope,
            onStopped = { _, _ -> stoppedCalls++ }, onStuck = { _, _ -> stuckCalls++ }, onCooled = { cooledCalls++ })
    }

    private suspend fun tooHot(block: suspend () -> Unit): String {
        try { block() } catch (e: DeviceTooHotException) { return e.message!! }
        fail("The work was allowed to run on a phone that is too hot"); return ""
    }

    @Test fun workStopsAtTheLimitAndStaysStoppedUntilThreeDegreesCooler() {
        fun hot(t: Float?, limit: Int, stopped: Boolean, level: Int = 0) = HeatPolicy.tooHot(HeatReading(t, level), limit, stopped)
        assertFalse("just under the limit", hot(41.9f, 42, false))
        assertTrue("at the limit", hot(42.0f, 42, false))
        assertTrue("stopped, only two degrees cooler", hot(40.0f, 42, true))
        assertTrue("stopped, a little above the lower mark", hot(39.1f, 42, true))
        assertFalse("stopped, three degrees cooler", hot(39.0f, 42, true))
        assertFalse("the limit is switched off", hot(60f, HeatPolicy.OFF, false))
        assertTrue("Android says severe, limit switched off", hot(30f, HeatPolicy.OFF, false, level = 3))
        assertFalse("Android says moderate", hot(30f, 42, false, level = 2))
        assertFalse("no temperature reported", hot(null, 42, false))
        assertTrue("no temperature reported, Android says critical", hot(null, 42, true, level = 4))
        assertTrue("the default is one of the choices", HeatPolicy.DEFAULT_LIMIT_C in HeatPolicy.CHOICES)
    }

    @Test fun theMessageSaysWhatWasMeasuredAndWhenItWorksAgain() {
        val cut = HeatPolicy.message(HeatReading(43.2f), 42, cutOff = true)
        assertTrue(cut, cut.contains("43.2 °C") && cut.contains("limit is 42 °C") && cut.contains("39 °C or below") && cut.startsWith("The AI was stopped"))
        val refused = HeatPolicy.message(HeatReading(40.5f), 42, cutOff = false)
        assertTrue(refused, refused.contains("40.5 °C") && refused.contains("39 °C or below") && refused.startsWith("The phone is too hot to run the AI right now"))
        val system = HeatPolicy.message(HeatReading(35f, 3), 42, cutOff = false)
        assertTrue(system, system.contains("Android reports") && system.contains("severe") && !system.contains("35"))
        assertEquals("Battery now: 31.5 °C · Android's heat level: normal", HeatPolicy.describe(HeatReading(31.5f, 0)))
        assertTrue(HeatPolicy.describe(HeatReading(null, 2)).startsWith("This phone does not report"))
    }

    @Test fun workOnACoolPhoneRunsToTheEnd() = runTest {
        val phone = Phone()
        val g = phone.guard(this)
        var aborts = 0
        assertEquals("done", g.guard({ aborts++ }) { delay(60_000); "done" })
        assertEquals(0, aborts); assertEquals(0, phone.stoppedCalls); assertEquals(0, phone.stuckCalls)
        assertFalse(g.stopped)
    }

    @Test fun workIsNotStartedOnAHotPhone() = runTest {
        val phone = Phone(batteryC = 42.5f)
        val g = phone.guard(this)
        var ran = false
        val msg = tooHot { g.guard({}) { ran = true } }
        assertFalse("the work ran", ran)
        assertTrue(msg, msg.contains("42.5 °C"))
        assertTrue(g.stopped)
        // Two degrees cooler is not enough, three is.
        phone.batteryC = 40f
        tooHot { g.guard({}) { ran = true } }
        phone.batteryC = 39f
        assertEquals(7, g.guard({}) { 7 })
        assertFalse(g.stopped)
    }

    @Test fun workIsCutOffWhenThePhoneHeatsUpAndItsResultIsNotUsed() = runTest {
        val phone = Phone()
        val g = phone.guard(this)
        var aborted = false
        val started = currentTime
        val msg = tooHot {
            g.guard({ aborted = true }) {
                delay(20_000); phone.batteryC = 42.3f          // heats up twenty seconds in
                while (!aborted) delay(50)
                "half an answer"
            }
        }
        assertTrue(msg, msg.startsWith("The AI was stopped") && msg.contains("42.3 °C"))
        assertTrue("stopped within four seconds of the limit, took ${currentTime - started - 20_000} ms", currentTime - started - 20_000 <= 4_000)
        assertEquals(1, phone.stoppedCalls); assertEquals(0, phone.stuckCalls)
        assertTrue(g.stopped)

        // Still warm: refused. Cooled: the user is told once, and work runs again.
        phone.batteryC = 41f
        advanceTimeBy(120_000)
        assertEquals(0, phone.cooledCalls)
        tooHot { g.check() }
        phone.batteryC = 38.5f
        advanceTimeBy(31_000)
        assertEquals(1, phone.cooledCalls)
        assertFalse(g.stopped)
        assertEquals("ok", g.guard({}) { "ok" })
        advanceTimeBy(300_000)
        assertEquals("told about cooling once", 1, phone.cooledCalls)
    }

    @Test fun workMadeOfSeveralStepsIsStoppedAtEveryStep() = runTest {
        val phone = Phone()
        val g = phone.guard(this)
        var abort = false
        var stepsStarted = 0
        val t0 = currentTime
        tooHot {
            g.guard({ abort = true }) {
                phone.batteryC = 45f
                repeat(6) {                                    // like a recording transcribed piece by piece
                    abort = false; stepsStarted++              // each piece clears the stop request when it starts
                    var waited = 0
                    while (!abort && waited < 60_000) { delay(10); waited += 10 }
                }
            }
        }
        assertEquals(6, stepsStarted)
        assertTrue("all six steps were stopped quickly, took ${currentTime - t0} ms", currentTime - t0 < 3_000 + 6 * 300)
        assertEquals(0, phone.stuckCalls)
    }

    @Test fun workThatWillNotStopIsReportedAsStuckAfterTenSeconds() = runTest {
        val phone = Phone()
        val g = phone.guard(this)
        var aborts = 0
        tooHot {
            g.guard({ aborts++ }) {
                phone.batteryC = 50f
                delay(12_500)                                   // ignores every stop request: noticed at 3 s, given 10 s more
                assertEquals("not yet", 0, phone.stuckCalls)
                delay(1_000)
                assertEquals(1, phone.stuckCalls)
            }
        }
        assertTrue("stop was asked for repeatedly: $aborts", aborts >= 30)
        assertEquals(1, phone.stuckCalls)
    }

    @Test fun aFailureCausedByStoppingIsReportedAsHeat() = runTest {
        val phone = Phone()
        val g = phone.guard(this)
        var aborted = false
        val msg = tooHot { g.guard({ aborted = true }) { phone.level = 4; while (!aborted) delay(50); error("empty answer") } }
        assertTrue(msg, msg.contains("Android reports") && msg.contains("critical"))
        // An ordinary failure on a cool phone stays what it was.
        phone.level = 0
        advanceTimeBy(31_000)
        try { g.guard({}) { error("something else") }; fail("no exception") } catch (e: IllegalStateException) { assertEquals("something else", e.message) }
    }

    @Test fun aListenerThatWatchesTheHeatItselfReportsItsStop() = runTest {
        val phone = Phone(batteryC = 44f)
        val g = phone.guard(this)
        assertTrue(g.isHot())
        val e = g.reportStopped()
        assertTrue(e.message!!, e.message!!.contains("44.0 °C"))
        assertEquals(1, phone.stoppedCalls)
        phone.batteryC = 30f
        advanceTimeBy(31_000)
        assertEquals(1, phone.cooledCalls)
        assertFalse(g.isHot())
    }

    /** Writing down a spoken request is a moment's work: the battery limit does not refuse it, Android's own alarm does. */
    @Test fun aSpokenRequestIsHeardOnAWarmPhone() = runTest {
        val phone = Phone(batteryC = 43.5f, limit = 42)
        val guard = phone.guard(this)
        assertTrue("heavy work is refused at the limit", guard.isHot())
        guard.checkSystemOnly()                                   // light work is not
        phone.level = 3
        val refused = runCatching { guard.checkSystemOnly() }.exceptionOrNull()
        assertTrue("Android says severe: $refused", refused is DeviceTooHotException && refused.message!!.contains("Android reports"))
        assertTrue("the default limit leaves room for a phone that is charging on a warm day", HeatPolicy.DEFAULT_LIMIT_C >= 45)
    }
}
