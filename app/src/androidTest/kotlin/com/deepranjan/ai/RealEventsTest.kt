package com.deepranjan.ai

import android.app.AlarmManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

/**
 * Requests carried out for real on an Android device, and checked by asking Android itself: is the alarm set,
 * is that app in front, did the volume change, is the record in the encrypted database. Nothing is replaced.
 */
@RunWith(AndroidJUnit4::class)
class RealEventsTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph
    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }
    private fun front(): String = shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") }.orEmpty()
    private suspend fun until(ms: Long = 7_000, test: () -> Boolean): Boolean { var waited = 0L; while (waited < ms) { if (test()) return true; delay(250); waited += 250 }; return test() }
    /** Brings the app back to the front and makes sure it stays there: the app that was just opened may still be starting up and take the screen again. */
    private suspend fun toFront() {
        repeat(4) {
            shell("am start -n ${app.packageName}/.MainActivity"); until { app.inForeground }; delay(900)
            if (app.inForeground && front().contains(app.packageName)) return
        }
    }

    /** Installs the model files copied to the device's import folder, checking each against its published checksum, as the Models screen does. */
    @Test fun installCopiedModels() = runBlocking<Unit> {
        assumeTrue(Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        graph.models.importPushedFiles().forEach { Log.i("REAL", "model: $it") }
        graph.models.refresh()
    }

    @Test fun whatIsAskedForReallyHappens() = runBlocking<Unit> {
        assumeTrue("it changes alarms, volume and records: an emulator only", Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        graph.settings.update { it.copy(phoneActions = true) }
        graph.cancelQuestions()
        val lines = ArrayList<String>(); var bad = 0
        fun note(what: String, ok: Boolean, detail: String = "") { if (!ok) bad++; ("${if (ok) "ok  " else "FAIL"} $what ${detail.take(110)}").let { lines += it; Log.i("REAL", it) } }
        suspend fun say(text: String): com.deepranjan.ai.ai.AssistantReply { val t0 = System.nanoTime(); return graph.assistant.handle(text, viaVoice = true).also { Log.i("REAL", "     \"$text\" answered in ${(System.nanoTime() - t0) / 1_000_000} ms: ${it.text.take(70)}") } }
        val alarms = app.getSystemService(AlarmManager::class.java); val audio = app.getSystemService(AudioManager::class.java)
        fun nextAlarm() = alarms.nextAlarmClock?.triggerTime?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime() }

        ActivityScenario.launch(MainActivity::class.java).use {
            toFront()
            // The clock
            say("सुबह 5 बजे का अलार्म लगा दो"); note("an alarm for 5:00 exists in Android", until { nextAlarm()?.let { t -> t.hour == 5 && t.minute == 0 } == true }, "next alarm ${nextAlarm()}")
            toFront(); say("5 मिनट का टाइमर लगाओ"); note("the clock app has a timer running", until { shell("dumpsys alarm").contains("TIMER_EXPIRED") })
            // Volume
            toFront(); val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC); audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
            say("आवाज़ बढ़ाओ"); note("the volume went up", audio.getStreamVolume(AudioManager.STREAM_MUSIC) > max / 2, "now ${audio.getStreamVolume(AudioManager.STREAM_MUSIC)} of $max")
            val up = audio.getStreamVolume(AudioManager.STREAM_MUSIC); say("volume kam karo"); note("the volume went down", audio.getStreamVolume(AudioManager.STREAM_MUSIC) < up)
            say("वॉल्यूम फुल कर दो"); note("the volume is at its highest", audio.getStreamVolume(AudioManager.STREAM_MUSIC) == max); audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
            // Other apps
            for ((said, pkg) in listOf("कैमरा खोलो" to "camera", "open settings" to "settings", "chrome kholo" to "chrome", "यूट्यूब खोलो" to "youtube", "maps kholo" to "maps", "open gmail" to ".gm", "आज की टॉप न्यूज़" to "chrome",
                "अरिजीत के गाने बजाओ" to "youtube", "यूट्यूब पर हनुमान चालीसा चलाओ" to "youtube", "nearest ATM" to "maps")) {
                toFront(); val r = say(said); val ok = until { front().contains(pkg, ignoreCase = true) }
                note("\"$said\" puts $pkg in front", ok, if (ok) "" else "in front: ${front().trim().takeLast(70)} | ${r.text}")
            }
            toFront(); say("आज सोने का भाव क्या है"); note("the gold price is looked up in another app", until { front().let { f -> listOf("chrome", "quicksearchbox", "browser").any { f.contains(it, true) } } }, front().trim().takeLast(70))
            // Records, in the real encrypted database
            toFront()
            val tasks = graph.repo.allTasks().size; val meetings = graph.repo.allMeetings().size; val reminders = graph.repo.allReminders().size
            say("कल बैंक जाना है, बहुत ज़रूरी है"); note("a dictated task is in the database", graph.repo.allTasks().size == tasks + 1)
            say("Sharma ji से कल 5 बजे मिलना है"); note("a dictated meeting is in the database", graph.repo.allMeetings().size == meetings + 1)
            say("10 मिनट बाद दवा लेने की याद दिलाना"); note("a reminder is in the database", graph.repo.allReminders().size == reminders + 1)
            note("Android has an alarm set for this app's reminder", until { shell("dumpsys alarm").contains(app.packageName) })
            say("आज क्या काम हैं").let { note("the plan is answered from the records", it.text.isNotBlank() && !it.text.contains("AI model"), it.text) }
            say("45000 पर 18% जीएसटी").let { note("a sum is exact", it.text.contains("8,100") && it.text.contains("53,100"), it.text) }
            say("call papa").let { note("an unknown name is asked about, not dialled", it.needsConfirmation || it.text.contains("permission", true) || it.text.contains("do not know", true), it.text) }
            graph.cancelQuestions()
            say("कल papa को call करना है").let { note("a plan to call places no call", !it.text.startsWith("Calling"), it.text) }
            shell("input keyevent KEYCODE_HOME")
        }
        Log.i("REAL", "REAL ${lines.size - bad} of ${lines.size} happened")
        assertTrue(lines.filter { it.startsWith("FAIL") }.joinToString("\n"), bad == 0)
    }
}
