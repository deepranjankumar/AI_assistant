package com.deepranjan.ai.ai

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.deepranjan.ai.App
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.security.Checksums
import com.deepranjan.ai.security.NetworkGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

sealed interface InstallState {
    data object NotInstalled : InstallState
    data class Working(val what: String, val percent: Int) : InstallState
    data object Installed : InstallState
    data class Failed(val reason: String) : InstallState
}

/** A model file the user brought themselves; it has no published checksum to compare with. */
data class CustomModel(val kind: ModelKind, val file: File, val sha256: String) {
    val id: String get() = "custom:${kind.name}:${file.name}"
}

/**
 * Owns the model files: where they live, whether they are complete, downloading, verifying,
 * importing and deleting them. Nothing is ever fetched unless the user asks for it.
 */
class ModelManager(private val context: Context) {
    val root: File = File(context.filesDir, "models").apply { mkdirs() }
    private val customRoot: File = File(root, "custom").apply { mkdirs() }

    /** Where files pushed from a computer with `adb push` land (see scripts/install-models). */
    val importDir: File? get() = context.getExternalFilesDir("import")

    private val _states = MutableStateFlow<Map<String, InstallState>>(emptyMap())
    val states: StateFlow<Map<String, InstallState>> = _states
    private val _custom = MutableStateFlow<List<CustomModel>>(emptyList())
    val custom: StateFlow<List<CustomModel>> = _custom

    init { refresh() }

    fun dir(spec: ModelSpec) = File(root, spec.id)
    private fun marker(spec: ModelSpec) = File(dir(spec), ".installed")
    fun isInstalled(spec: ModelSpec) = marker(spec).isFile
    fun isInstalled(id: String) = ModelCatalog.byId(id)?.let(::isInstalled) ?: (customById(id) != null)

    fun refresh() {
        _states.update { old ->
            ModelCatalog.all.associate { s ->
                val prev = old[s.id]
                s.id to when {
                    isInstalled(s) -> InstallState.Installed
                    prev is InstallState.Working || prev is InstallState.Failed -> prev
                    else -> InstallState.NotInstalled
                }
            }
        }
        _custom.value = ModelKind.entries.flatMap { k ->
            File(customRoot, k.name).listFiles { f -> f.isFile && !f.name.endsWith(".sha256") }.orEmpty().map { f ->
                CustomModel(k, f, File(f.path + ".sha256").takeIf { it.isFile }?.readText()?.trim().orEmpty())
            }
        }
    }

    internal fun setState(id: String, s: InstallState) = _states.update { it + (id to s) }

    fun customById(id: String): CustomModel? = _custom.value.firstOrNull { it.id == id }

    /** Installed models of a kind, catalog ones first, as (id, title). */
    fun installed(kind: ModelKind): List<Pair<String, String>> =
        ModelCatalog.all.filter { it.kind == kind && isInstalled(it) }.map { it.id to it.title } +
            _custom.value.filter { it.kind == kind }.map { it.id to "${it.file.name} (imported)" }

    /** The single model file for LLM / embedding / STT models. */
    fun primaryFile(id: String): File? {
        customById(id)?.let { return it.file }
        val spec = ModelCatalog.byId(id) ?: return null
        if (!isInstalled(spec)) return null
        return File(dir(spec), spec.files.first().name).takeIf { it.isFile }
    }

    fun freeBytes(): Long = StatFs(context.filesDir.path).availableBytes
    fun usedBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ------------------------------------------------------------------ download

    fun download(spec: ModelSpec, wifiOnly: Boolean) {
        setState(spec.id, InstallState.Working("Waiting for network", 0))
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf("id" to spec.id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .addTag("model-download")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("download-${spec.id}", ExistingWorkPolicy.KEEP, req)
    }

    fun cancelDownload(spec: ModelSpec) {
        WorkManager.getInstance(context).cancelUniqueWork("download-${spec.id}")
        setState(spec.id, if (isInstalled(spec)) InstallState.Installed else InstallState.NotInstalled)
    }

    /** Downloads, verifies and unpacks every file of [spec]. Resumes partial files. */
    suspend fun fetch(spec: ModelSpec, onProgress: (String, Int) -> Unit) = withContext(Dispatchers.IO) {
        val need = spec.totalBytes + spec.files.filter { it.archive }.sumOf { it.bytes * 3 }
        if (freeBytes() < need + 200L * 1024 * 1024) throw IOException("Not enough free storage: ${need / 1_000_000} MB needed")
        val dir = dir(spec).apply { mkdirs() }
        val total = spec.totalBytes
        var before = 0L
        for (f in spec.files) {
            val target = File(dir, f.name)
            val done = File(dir, f.name + ".ok")
            if (!done.isFile) {
                val part = File(dir, f.name + ".part")
                downloadTo(f, part) { got -> onProgress("Downloading", (((before + got) * 100) / total).toInt().coerceIn(0, 99)) }
                onProgress("Verifying", 99)
                val actual = part.inputStream().use { Checksums.sha256(it) }
                if (!actual.equals(f.sha256, ignoreCase = true)) {
                    part.delete()
                    throw IOException("${f.name} failed verification (checksum mismatch). The download was discarded.")
                }
                if (f.archive) {
                    onProgress("Unpacking", 99)
                    part.inputStream().use { untarBz2(it, dir) }
                    part.delete()
                } else if (!part.renameTo(target)) throw IOException("Could not store ${f.name}")
                done.writeText(f.sha256)
            }
            before += f.bytes
        }
        marker(spec).writeText(spec.files.joinToString("\n") { "${it.name} ${it.sha256}" })
    }

    private fun downloadTo(f: ModelFile, part: File, onBytes: (Long) -> Unit) {
        var have = if (part.isFile) part.length() else 0L
        if (have > f.bytes) { part.delete(); have = 0 }
        if (have == f.bytes) return
        val c = NetworkGate.open(f.url, rangeFrom = have)
        try {
            val code = c.responseCode
            if (code == 200) have = 0 else if (code != 206) throw IOException("Server answered $code for ${f.name}")
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(have); raf.seek(have)
                c.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        raf.write(buf, 0, n)
                        have += n
                        if (have - last > 4L * 1024 * 1024) { last = have; onBytes(have) }
                    }
                }
            }
            if (have != f.bytes) throw IOException("Download of ${f.name} ended early ($have of ${f.bytes} bytes). It will resume next time.")
        } finally {
            c.disconnect()
        }
    }

    internal fun untarBz2(input: InputStream, into: File) {
        val base = into.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(input.buffered())).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val out = File(base, e.name).canonicalFile
                // Refuse entries that would be written outside the model folder.
                if (!out.path.startsWith(base.path + File.separator)) throw IOException("Unsafe path in archive: ${e.name}")
                if (e.isDirectory) out.mkdirs()
                else if (e.isFile) { out.parentFile?.mkdirs(); out.outputStream().use { tar.copyTo(it) } }
            }
        }
    }

    // ------------------------------------------------------------------ import without network

    /**
     * Installs files that were copied to the phone (for example by scripts/install-models, which
     * pushes them over USB). Known files are verified against the catalog checksum before use.
     * @return human-readable result per file
     */
    suspend fun importPushedFiles(): List<String> = withContext(Dispatchers.IO) {
        val dir = importDir ?: return@withContext listOf("No import folder available")
        val results = ArrayList<String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile }) {
            val known = ModelCatalog.byFileName(file.name)
            if (known == null) { results += "${file.name}: not a catalog file; use \"Import from file\" instead"; continue }
            results += file.inputStream().use { installKnown(known.first, known.second, it) }
            file.delete()
        }
        refresh()
        if (results.isEmpty()) results += "No files found in ${dir.path}"
        results
    }

    private fun installKnown(spec: ModelSpec, f: ModelFile, input: InputStream): String {
        val dir = dir(spec).apply { mkdirs() }
        val part = File(dir, f.name + ".part")
        part.outputStream().use { input.copyTo(it, 1 shl 20) }
        val actual = part.inputStream().use { Checksums.sha256(it) }
        if (!actual.equals(f.sha256, ignoreCase = true)) { part.delete(); return "${f.name}: checksum mismatch, rejected" }
        if (f.archive) { part.inputStream().use { untarBz2(it, dir) }; part.delete() }
        else if (!part.renameTo(File(dir, f.name))) return "${f.name}: could not be stored"
        File(dir, f.name + ".ok").writeText(f.sha256)
        if (spec.files.all { File(dir, it.name + ".ok").isFile }) marker(spec).writeText(spec.files.joinToString("\n") { "${it.name} ${it.sha256}" })
        return "${f.name}: verified and installed"
    }

    /**
     * Installs every catalog file found in a folder the user picked (for example
     * Download/DeepranjanAI, where scripts/phone.sh puts the models it downloaded and verified in
     * Termux). Each file is verified against the catalog checksum again before use; files with
     * other names are left alone. Nothing in the folder is changed or deleted.
     */
    suspend fun importFromFolder(tree: Uri): List<String> = withContext(Dispatchers.IO) {
        val results = ArrayList<String>()
        val children = runCatching {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val found = ArrayList<Pair<String, Uri>>()
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) found += (c.getString(1) ?: "") to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
            found
        }.getOrElse { return@withContext listOf("Could not read that folder: ${it.message}") }
        var skipped = 0
        for ((name, doc) in children.sortedBy { it.first }) {
            val known = ModelCatalog.byFileName(name)
            if (known == null) { skipped++; continue }
            if (File(dir(known.first), known.second.name + ".ok").isFile) { results += "$name: already installed"; continue }
            results += runCatching {
                context.contentResolver.openInputStream(doc)?.use { installKnown(known.first, known.second, it) } ?: "$name: could not be opened"
            }.getOrElse { "$name: ${it.message}" }
        }
        refresh()
        if (results.isEmpty()) results += "No model files found in that folder" + if (skipped > 0) " ($skipped other file(s) ignored)" else ""
        results
    }

    /** Imports a file picked by the user. Catalog files are verified; anything else is stored as a custom model. */
    suspend fun importFromUri(uri: Uri, kind: ModelKind): String = withContext(Dispatchers.IO) {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "model-${System.currentTimeMillis()}"
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val input = context.contentResolver.openInputStream(uri) ?: return@withContext "Could not open the file"
        val result = input.use {
            val known = ModelCatalog.byFileName(safe)
            if (known != null) installKnown(known.first, known.second, it)
            else {
                val dir = File(customRoot, kind.name).apply { mkdirs() }
                val out = File(dir, safe)
                out.outputStream().use { o -> it.copyTo(o, 1 shl 20) }
                val sha = out.inputStream().use { s -> Checksums.sha256(s) }
                File(out.path + ".sha256").writeText(sha)
                "$safe: imported as a custom model. It has no published checksum to compare with; SHA-256 $sha"
            }
        }
        refresh()
        result
    }

    fun delete(id: String) {
        customById(id)?.let { it.file.delete(); File(it.file.path + ".sha256").delete() }
        ModelCatalog.byId(id)?.let { dir(it).deleteRecursively() }
        refresh()
    }

    fun deleteAll() { root.deleteRecursively(); root.mkdirs(); customRoot.mkdirs(); refresh() }
}

/** Runs a model download as background work that survives the app being closed. */
class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        val spec = ModelCatalog.byId(inputData.getString("id") ?: return Result.failure()) ?: return Result.failure()
        return try {
            setForeground(foreground(spec.title, 0))
            graph.models.fetch(spec) { what, pct ->
                graph.models.setState(spec.id, InstallState.Working(what, pct))
                setForegroundAsync(foreground("${spec.title}: $what", pct))
            }
            graph.models.refresh()
            Result.success()
        } catch (e: Exception) {
            graph.models.setState(spec.id, InstallState.Failed(e.message ?: e.javaClass.simpleName))
            Result.failure()
        }
    }

    private fun foreground(text: String, pct: Int): ForegroundInfo =
        Notifications.progressForeground(applicationContext, Notifications.ID_DOWNLOAD, "Downloading model", text, pct)
}
