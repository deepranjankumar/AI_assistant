package com.deepranjan.ai

import android.Manifest
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.model.Task
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.data.AppDatabase
import com.deepranjan.ai.engine.LlamaModel
import com.deepranjan.ai.engine.LlamaRuntime
import com.deepranjan.ai.engine.VoiceActivity
import com.deepranjan.ai.engine.WhisperModel
import com.deepranjan.ai.security.DatabaseKey
import com.deepranjan.ai.security.KeystoreCrypto
import com.deepranjan.ai.security.NetworkIsolation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Runs on a real Android system (emulator or phone): the things that cannot be checked on a
 * desktop JVM. Hardware-backed keys, the encrypted database file, the native AI libraries
 * loading under Android, system alarms, and the app actually starting.
 *
 * Tests named with "IfPresent" need model files pushed to the device first and are skipped otherwise.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DeviceTest {
    private val app: App get() = ApplicationProvider.getApplicationContext()
    private val graph get() = app.graph
    @get:Rule val compose = createEmptyComposeRule()

    private fun shell(cmd: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test fun a_keystoreEncryptionProtectsDataAndSurvivesTruncation() {
        val secret = "Verma Traders gets 45 days credit".toByteArray()
        val blob = KeystoreCrypto.encrypt(secret)
        assertArrayEquals(secret, KeystoreCrypto.decrypt(blob))
        assertFalse(String(blob, Charsets.ISO_8859_1).contains("Verma"))
        assertFalse("each encryption uses a fresh nonce", blob.contentEquals(KeystoreCrypto.encrypt(secret)))

        // Recording-style stream: 300 KB in 64 KB authenticated chunks.
        val data = Random(1).nextBytes(300_000)
        val out = ByteArrayOutputStream()
        KeystoreCrypto.recordingOutput(out).use { it.write(data, 0, 100_000); it.flush(); it.write(data, 100_000, 200_000) }
        val file = out.toByteArray()
        assertFalse("audio must not be stored in the clear", file.toList().windowed(64, 4096).any { w -> data.toList().windowed(64, 4096).contains(w) })
        assertArrayEquals(data, KeystoreCrypto.recordingInput(ByteArrayInputStream(file)).use { it.readBytes() })
        // A file cut off mid-write (battery died) still yields every complete chunk before the cut.
        val cut = KeystoreCrypto.recordingInput(ByteArrayInputStream(file.copyOf(file.size - 5000))).use { it.readBytes() }
        assertTrue(cut.size in 100_000 until data.size)
        assertArrayEquals(data.copyOf(cut.size), cut)

        // The database key is stable across calls and never stored in the clear.
        val k1 = DatabaseKey.get(app); val k2 = DatabaseKey.get(app)
        assertArrayEquals(k1, k2); assertEquals(32, k1.size)
        val stored = File(app.filesDir, "db.key").readBytes()
        assertFalse(stored.toList().windowed(32).any { it.toByteArray().contentEquals(k1) })
    }

    @Test fun b_databaseFileOnDiskIsEncrypted() = runBlocking<Unit> {
        val marker = "ZEBRA-SECRET-${System.nanoTime()}"
        val id = graph.repo.saveTask(Task(title = marker, notes = "confidential note $marker", createdAt = LocalDateTime.now()))
        assertEquals(marker, graph.repo.task(id)!!.title)
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val dbFile = app.getDatabasePath(AppDatabase.FILE_NAME)
        assertTrue(dbFile.length() > 0)
        for (f in listOf(dbFile, File(dbFile.path + "-wal")).filter { it.isFile }) {
            val bytes = FileInputStream(f).use { it.readBytes() }
            val text = String(bytes, Charsets.ISO_8859_1)
            assertFalse("${f.name} must not contain the task in clear text", text.contains(marker))
            assertFalse("${f.name} must not be a plain SQLite file", text.startsWith("SQLite format 3"))
            assertFalse(text.contains("CREATE TABLE"))
        }
        graph.repo.deleteTask(graph.repo.task(id)!!)
    }

    @Test fun c_nativeAiLibrariesLoadOnAndroid() = runBlocking<Unit> {
        LlamaRuntime.ensureInit(app.applicationInfo.nativeLibraryDir)
        val info = LlamaRuntime.systemInfo()
        println("DEVICE-TEST system info: $info")
        assertTrue("a CPU backend must have been loaded: $info", info.contains("CPU"))
        // Speech library + bundled voice-activity model: one second of tone between silences.
        graph.installBundledAssets()
        assertTrue(graph.ai.vadModel.isFile)
        val sr = Audio.SAMPLE_RATE
        val pcm = FloatArray(sr * 3) { i -> if (i in sr until 2 * sr) (0.3 * sin(2 * PI * 220 * i / sr)).toFloat() else 0f }
        val regions = VoiceActivity.segments(graph.ai.vadModel, pcm, threads = 2)
        println("DEVICE-TEST voice activity regions: ${regions.size}")
        assertTrue(regions.all { it.start >= 0 && it.end <= pcm.size })
    }

    @Test fun d_alarmsAreRegisteredWithTheSystem() = runBlocking<Unit> {
        graph.scheduler.scheduleAll()
        val dump = shell("dumpsys alarm")
        assertTrue("briefing alarm", dump.contains("com.deepranjan.ai.action.BRIEFING"))
        assertTrue("review alarm", dump.contains("com.deepranjan.ai.action.REVIEW"))
        println("DEVICE-TEST exact alarms allowed: ${graph.scheduler.canUseExactAlarms()}")
    }

    @Test fun e_assistantAndIsolationSelfTestWorkWithNoNetworkUse() = runBlocking<Unit> {
        graph.settings.update { it.copy(offlineLock = true) }
        // With no model installed this is understood by rules and must become a reminder. With a model installed
        // the model decides (its accuracy is judged in the acceptance run); here it only has to produce a record.
        val hadModel = graph.ai.llmAvailable()
        val tasksBefore = graph.repo.allTasks().map { it.id }.toSet()
        val remindersBefore = graph.repo.allReminders().map { it.id }.toSet()
        val r = graph.assistant.handle("Remind me to call the bank at 4 pm tomorrow", viaVoice = false)
        val newReminders = graph.repo.allReminders().filter { it.id !in remindersBefore }
        val newTasks = graph.repo.allTasks().filter { it.id !in tasksBefore }
        if (hadModel) assertTrue(r.text, newReminders.isNotEmpty() || newTasks.isNotEmpty())
        else { assertTrue(r.text, r.text.startsWith("I will remind you")); assertTrue(newReminders.any { it.title.contains("bank", true) }) }
        newReminders.forEach { graph.repo.deleteReminder(it) }
        newTasks.forEach { graph.repo.deleteTask(it) }
        val result = NetworkIsolation.run(graph)
        println("DEVICE-TEST isolation:\n${result.text()}")
        assertTrue(result.text(), result.passed)
        assertEquals(0L, result.bytesSent); assertEquals(0L, result.bytesReceived)
    }

    @Test fun f_appStartsAndShowsTheDashboard() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { graph.settings.update { it.copy(onboarded = true, speakReplies = false) } }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(120_000) { runCatching { compose.onNodeWithText("TODAY'S PRIORITIES").assertIsDisplayed() }.isSuccess }
            compose.onNodeWithText("Hear today's plan").assertIsDisplayed()
            // "Tasks" is both a bottom-bar tab and an entry in the (closed) side menu; tap the visible tab.
            compose.onAllNodesWithText("Tasks")[0].performClick()
            compose.waitUntil(60_000) { runCatching { compose.onNodeWithText("Commitments").assertIsDisplayed() }.isSuccess }
        }
    }

    @Test fun f2_backupIsEncryptedAndCanBeOpenedOnlyWithThePassword() = runBlocking<Unit> {
        val marker = "BACKUP-MARKER-${System.nanoTime()}"
        val id = graph.repo.saveTask(Task(title = marker, createdAt = LocalDateTime.now()))
        val out = File(app.cacheDir, "test-backup.drbk").apply { delete() }
        val password = "correct horse battery".toCharArray()
        graph.backup.export(graph.db, graph.databasePassphrase(), android.net.Uri.fromFile(out), password)
        val file = out.readBytes()
        assertTrue(file.size > 1000)
        assertFalse("backup must not contain the data in clear text", String(file, Charsets.ISO_8859_1).contains(marker))

        // A wrong password opens nothing.
        val wrong = runCatching { graph.backup.open(ByteArrayInputStream(file), "wrong password".toCharArray()) }
        assertTrue(wrong.exceptionOrNull() is com.deepranjan.ai.core.security.WrongPasswordException)

        // With the password: the database inside is still encrypted on its own, and opens with the key
        // that travels with it. This is exactly what a restore on another phone does.
        val contents = graph.backup.open(ByteArrayInputStream(file), password)
        assertFalse(String(contents.database, Charsets.ISO_8859_1).startsWith("SQLite format 3"))
        assertFalse(String(contents.database, Charsets.ISO_8859_1).contains(marker))
        val restored = File(app.cacheDir, "restored-check.db").apply { writeBytes(contents.database) }
        val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(restored.path, contents.databasePassphrase, null,
            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY, null, null)
        val found = db.rawQuery("SELECT COUNT(*) FROM tasks WHERE title = ?", arrayOf(marker)).use { c -> c.moveToFirst(); c.getInt(0) }
        db.close()
        assertEquals("the task saved before the backup is in the restored database", 1, found)

        // The app's own database is untouched and still works.
        assertEquals(marker, graph.repo.task(id)!!.title)
        graph.repo.deleteTask(graph.repo.task(id)!!); out.delete(); restored.delete()
        File(restored.path + "-wal").delete(); File(restored.path + "-shm").delete()
    }

    // ------------------------------------------------------------------ with model files on the device

    private fun pushed(name: String): File? = app.getExternalFilesDir("import")?.let { File(it, name) }?.takeIf { it.isFile }

    @Test fun g_languageModelRunsOnAndroidIfPresent() = runBlocking<Unit> {
        val file = pushed("test-llm.gguf")
        assumeTrue("push a small GGUF as test-llm.gguf to run this", file != null)
        LlamaModel.load(file!!, contextSize = 1024, threads = 4, backendDir = app.applicationInfo.nativeLibraryDir, memorySaver = true).use { m ->
            val pieces = ArrayList<String>()
            val r = m.generate(LlmRequest(listOf(LlmMessage.user("Say hello in one short sentence.")), maxTokens = 12, temperature = 0.2f)) { pieces += it }
            println("DEVICE-TEST generated: '${r.text}' ${r.generatedTokens} tokens at ${"%.2f".format(r.tokensPerSecond)} tok/s")
            assertTrue(r.generatedTokens > 0 && r.text.isNotBlank() && pieces.isNotEmpty())
            // Constrained output works on the device too.
            val j = m.generate(LlmRequest(listOf(LlmMessage.user("Give a JSON object with key ok set to true.")), maxTokens = 16, temperature = 0f,
                jsonSchema = """{"type":"object","properties":{"ok":{"type":"boolean"}},"required":["ok"]}"""))
            assertNotNull(com.deepranjan.ai.core.llm.JsonTools.firstObject(j.text))
        }
    }

    @Test fun h_speechRecognitionRunsOnAndroidIfPresent() = runBlocking<Unit> {
        val model = pushed("test-stt.bin"); val wav = pushed("test-audio.wav")
        assumeTrue("push a whisper model as test-stt.bin and a 16 kHz WAV as test-audio.wav to run this", model != null && wav != null)
        WhisperModel.load(model!!).use { m ->
            val t = m.transcribe(Audio.readWav(wav!!), language = "en", threads = 4)
            println("DEVICE-TEST heard: [${t.language}] ${t.text}")
            assertTrue(t.text.isNotBlank())
        }
    }
}
