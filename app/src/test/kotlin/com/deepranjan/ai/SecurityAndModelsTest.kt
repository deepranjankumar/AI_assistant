package com.deepranjan.ai

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.ai.InstallState
import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.core.security.Checksums
import com.deepranjan.ai.data.MemoryMode
import com.deepranjan.ai.data.TtsEngineChoice
import com.deepranjan.ai.security.NetworkGate
import com.deepranjan.ai.security.OfflineLockException
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
class SecurityAndModelsTest {
    private val app get() = testApp()
    private val models get() = app.graph.models

    // ------------------------------------------------------------------ network

    private fun awaitLock(value: Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (NetworkGate.offlineLock != value && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("the gate follows the Offline lock setting", value, NetworkGate.offlineLock)
    }

    @Test fun offlineLockRefusesEveryConnectionAndDownloadsAreRestrictedToKnownHttpsHosts() = runBlocking<Unit> {
        val store = app.graph.settings
        store.update { it.copy(offlineLock = true) }; awaitLock(true)
        assertThrows(OfflineLockException::class.java) { NetworkGate.open("https://huggingface.co/x") }
        // With the lock switched off in Settings, anything that is not HTTPS to a model host is still refused before a socket is opened.
        store.update { it.copy(offlineLock = false) }; awaitLock(false)
        try {
            assertTrue(assertThrows(IOException::class.java) { NetworkGate.open("http://huggingface.co/x") }.message!!.contains("HTTPS"))
            assertTrue(assertThrows(IOException::class.java) { NetworkGate.open("https://example.com/model.gguf") }.message!!.contains("not allowed"))
            assertTrue(assertThrows(IOException::class.java) { NetworkGate.open("https://huggingface.co.evil.example/x") }.message!!.contains("not allowed"))
        } finally {
            store.update { it.copy(offlineLock = true) }; awaitLock(true)
        }
        assertTrue(NetworkGate.isAllowedHost("cas-bridge.xethub.hf.co") && NetworkGate.isAllowedHost("objects.githubusercontent.com"))
        assertFalse(NetworkGate.isAllowedHost("nothuggingface.co"))
    }

    /** The promise "the only network use is model download" is enforced by reading the source, not by trust. */
    @Test fun noSourceFileOtherThanTheNetworkGateUsesNetworkingClasses() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val forbidden = Regex("java\\.net\\.(URL|HttpURLConnection|Socket|ServerSocket|URLConnection|DatagramSocket)|javax\\.net\\.|okhttp3|HttpClient|" +
            "android\\.net\\.http|WebView|android\\.webkit|DownloadManager|Retrofit|ktor")
        val offenders = listOf("app/src/main", "core/src/main", "engine/src/main/kotlin").flatMap { dir ->
            File(root, dir).walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        }.filter { it.name != "NetworkGate.kt" && forbidden.containsMatchIn(it.readText()) }
        assertTrue("networking outside NetworkGate: ${offenders.map { it.name }}", offenders.isEmpty())

        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\"") && manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("no analytics or advertising components", listOf("firebase", "crashlytics", "analytics", "gms", "facebook", "sentry", "appcenter").none { manifest.contains(it, true) })
        val deps = File(root, "gradle/libs.versions.toml").readText() + File(root, "app/build.gradle.kts").readText()
        assertTrue("no telemetry or cloud SDK in the build", listOf("firebase", "crashlytics", "play-services", "sentry", "amplitude", "mixpanel", "openai", "anthropic", "generativeai").none { deps.contains(it, true) })
        val rules = File(root, "app/src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(rules.contains("<cloud-backup>") && rules.contains("exclude domain=\"database\""))
    }

    // ------------------------------------------------------------------ models

    @Test fun catalogIsWellFormedAndEveryFileIsPinnedToAChecksum() {
        assertEquals(ModelCatalog.all.size, ModelCatalog.all.map { it.id }.toSet().size)
        for (s in ModelCatalog.all) for (f in s.files) {
            assertTrue("${f.name} sha", Regex("[0-9a-f]{64}").matches(f.sha256))
            assertTrue("${f.name} https", f.url.startsWith("https://"))
            assertTrue("${f.name} host", NetworkGate.isAllowedHost(java.net.URI(f.url).host))
            assertTrue("${f.name} size", f.bytes > 10_000)          // the smallest real file is a 20 kB word list
            assertEquals(f.name.endsWith(".tar.bz2"), f.archive)
        }
        for (k in listOf(ModelKind.EMBEDDING, ModelKind.STT, ModelKind.TTS)) assertEquals("one recommended $k", 1, ModelCatalog.all.count { it.kind == k && it.recommended })
        // Two language models are recommended: the one for the graphics chip, which is used when it is there, and the
        // GGUF file that runs where that one cannot (and on the laptop, for the tests with real models).
        assertEquals(listOf(ModelCatalog.LITERT_LLM_ID, "llm-gemma4-e2b"), ModelCatalog.all.filter { it.kind == ModelKind.LLM && it.recommended }.map { it.id })
        assertTrue("nothing is installed straight after installation", ModelCatalog.all.none { models.isInstalled(it) })
    }

    @Test fun aFileThatDoesNotMatchItsPublishedChecksumIsRejected() = runBlocking {
        val dir = models.importDir!!.apply { mkdirs() }
        val spec = ModelCatalog.byId("embed-gemma2")!!
        File(dir, spec.files.first().name).writeText("this is not the real model")
        File(dir, "random-notes.txt").writeText("x")
        val results = models.importPushedFiles()
        assertTrue(results.any { it.contains("checksum mismatch, rejected") })
        assertTrue(results.any { it.contains("not a catalog file") })
        assertFalse(models.isInstalled(spec))
        assertNull(models.primaryFile(spec.id))
        assertTrue(models.states.value[spec.id] is InstallState.NotInstalled)
        assertTrue("rejected data is not left behind", models.dir(spec).listFiles().orEmpty().none { it.length() > 0 })
    }

    @Test fun aFolderPickedOnThePhoneIsScannedVerifiedAndLeftUntouched() = runBlocking {
        // The folder scripts/phone.sh downloads into, as the system's folder picker would hand it over.
        val folder = File(app.cacheDir, "DeepranjanAI").apply { deleteRecursively(); mkdirs() }
        val spec = ModelCatalog.byId("embed-gemma2")!!
        File(folder, spec.files.first().name).writeText("damaged download")
        File(folder, "notes.txt").writeText("x")
        FolderProvider.root = folder
        Robolectric.setupContentProvider(FolderProvider::class.java, FolderProvider.AUTHORITY)
        val tree = DocumentsContract.buildTreeDocumentUri(FolderProvider.AUTHORITY, "root")

        val results = models.importFromFolder(tree)
        assertEquals("only the catalog file is considered: $results", 1, results.size)
        assertTrue(results.single().contains("checksum mismatch, rejected"))
        assertFalse(models.isInstalled(spec))
        assertEquals("the picked folder is not changed", setOf(spec.files.first().name, "notes.txt"), folder.list()!!.toSet())

        folder.listFiles()!!.forEach { it.delete() }
        assertTrue(models.importFromFolder(tree).single().contains("No model files found"))
    }

    @Test fun aModelBroughtByTheUserIsStoredWithItsChecksumAndCanBeRemoved() = runBlocking {
        val src = File(app.cacheDir, "my-model.gguf").apply { writeBytes(ByteArray(4096) { (it % 251).toByte() }) }
        val msg = models.importFromUri(Uri.fromFile(src), ModelKind.LLM)
        val expected = src.inputStream().use { Checksums.sha256(it) }
        assertTrue(msg.contains("no published checksum") && msg.contains(expected))
        val c = models.custom.value.single()
        assertEquals(expected, c.sha256); assertEquals(ModelKind.LLM, c.kind)
        assertEquals(c.file, models.primaryFile(c.id))
        assertEquals(listOf(c.id), models.installed(ModelKind.LLM).map { it.first })
        assertEquals(c.id, app.graph.ai.activeLlmId(app.graph.settings.get()))
        models.delete(c.id)
        assertTrue(models.custom.value.isEmpty() && !c.file.exists())
        assertNull(app.graph.ai.activeLlmId(app.graph.settings.get()))
    }

    @Test fun anArchiveCannotWriteOutsideItsModelFolder() {
        fun archive(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
            TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
                for ((name, content) in entries) {
                    val data = content.toByteArray()
                    tar.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong() }); tar.write(data); tar.closeArchiveEntry()
                }
            }
        }.toByteArray()
        val into = File(app.cacheDir, "untar-${System.nanoTime()}").apply { mkdirs() }
        models.untarBz2(ByteArrayInputStream(archive("voice/tokens.txt" to "a b c", "voice/data/hi_dict" to "x")), into)
        assertEquals("a b c", File(into, "voice/tokens.txt").readText()); assertTrue(File(into, "voice/data/hi_dict").isFile)
        assertThrows(IOException::class.java) { models.untarBz2(ByteArrayInputStream(archive("../../escaped.txt" to "bad")), into) }
        assertFalse(File(into.parentFile!!.parentFile, "escaped.txt").exists())
    }

    // ------------------------------------------------------------------ settings

    @Test fun settingsSurviveARestartAndStartFromPrivateDefaults() = runBlocking {
        val store = app.graph.settings
        store.clear()
        val d = store.get()
        assertTrue("offline by default", d.offlineLock)
        assertFalse(d.onboarded); assertEquals(LocalTime.of(6, 30), d.planner.morningBriefingTime); assertEquals("Deepranjan", d.planner.userName)
        store.update { it.copy(onboarded = true, offlineLock = false, threads = 4, memoryMode = MemoryMode.SAVER, ttsEngine = TtsEngineChoice.BUNDLED, sttLanguage = "hi",
            planner = it.planner.copy(userName = "Ranjan", userNameHi = "रंजन", morningBriefingTime = LocalTime.of(5, 45), workEnd = LocalTime.of(20, 0)),
            automation = it.automation.copy(lastBriefingDate = NOW.toLocalDate())) }
        val s = com.deepranjan.ai.data.SettingsStore(app).get()            // a fresh reader, as after a process restart
        assertTrue(s.onboarded); assertFalse(s.offlineLock); assertEquals(4, s.threads); assertEquals(MemoryMode.SAVER, s.memoryMode)
        assertEquals(TtsEngineChoice.BUNDLED, s.ttsEngine); assertEquals("hi", s.sttLanguage)
        assertEquals("रंजन", s.planner.userNameHi); assertEquals(LocalTime.of(5, 45), s.planner.morningBriefingTime); assertEquals(LocalTime.of(20, 0), s.planner.workEnd)
        assertEquals(NOW.toLocalDate(), s.automation.lastBriefingDate); assertNull(s.automation.lastReviewDoneDate)
        store.clear()
    }
}

/** A stand-in for the system's storage provider: one folder, listed and opened through document URIs. */
class FolderProvider : ContentProvider() {
    companion object { const val AUTHORITY = "com.deepranjan.ai.test.documents"; lateinit var root: File }
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME))
        if (uri.path.orEmpty().endsWith("/children")) root.listFiles().orEmpty().forEach { c.addRow(arrayOf("root/${it.name}", it.name)) }
        return c
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(root, DocumentsContract.getDocumentId(uri).substringAfter("root/")), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

/** The download scripts read tools/models.json; it must describe exactly the files the app expects. */
class CatalogManifestTest {
    @Test fun scriptManifestMatchesTheAppCatalog() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val json = kotlinx.serialization.json.Json.parseToJsonElement(File(root, "tools/models.json").readText())
        val fromJson = (json as kotlinx.serialization.json.JsonObject)["models"]!!.let { it as kotlinx.serialization.json.JsonArray }.flatMap { m ->
            m as kotlinx.serialization.json.JsonObject
            val id = (m["id"] as kotlinx.serialization.json.JsonPrimitive).content
            val rec = (m["recommended"] as kotlinx.serialization.json.JsonPrimitive).content
            val kind = (m["kind"] as kotlinx.serialization.json.JsonPrimitive).content
            (m["files"] as kotlinx.serialization.json.JsonArray).map { f ->
                f as kotlinx.serialization.json.JsonObject
                fun s(k: String) = (f[k] as kotlinx.serialization.json.JsonPrimitive).content
                listOf(id, kind, rec, s("name"), s("url"), s("sha256"), s("bytes"))
            }
        }.toSet()
        val fromApp = ModelCatalog.all.flatMap { s -> s.files.map { f -> listOf(s.id, s.kind.name, s.recommended.toString(), f.name, f.url, f.sha256, f.bytes.toString()) } }.toSet()
        assertEquals(fromApp, fromJson)
    }
}
