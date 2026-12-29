package com.deepranjan.ai.ai

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmUnavailableException
import com.deepranjan.ai.data.AppSettings
import com.deepranjan.ai.data.MemoryMode
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.engine.LlamaEmbedder
import com.deepranjan.ai.engine.LlamaModel
import com.deepranjan.ai.engine.Transcription
import com.deepranjan.ai.engine.WhisperModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

data class AiStatus(
    val llmLoaded: String? = null,
    val sttLoaded: String? = null,
    val busy: String? = null,
    val lastTokensPerSecond: Double = 0.0
)

class DeviceTooHotException : Exception("The phone is too hot to run the AI model right now. Let it cool down and try again.")

/**
 * Loads models when they are needed and lets go of them when they are not.
 *
 * An 8 GB phone cannot keep a language model and a speech model resident together and stay
 * pleasant to use, so only one of the two is ever loaded; the other is released first. Models are
 * also released after a short idle period, when the system reports memory pressure, and never
 * started while the phone reports severe heat.
 */
class AiRuntime(
    private val context: Context,
    private val models: ModelManager,
    private val settings: SettingsStore,
    private val scope: CoroutineScope
) {
    private val heavy = Mutex()                 // language model or speech model, one at a time
    private val light = Mutex()                 // embedding model
    private var llm: LlamaModel? = null
    private var llmId: String? = null
    private var stt: WhisperModel? = null
    private var sttId: String? = null
    private var embedder: LlamaEmbedder? = null
    private var embedderId: String? = null
    private var idleJob: Job? = null
    private var lastUse = 0L

    private val _status = MutableStateFlow(AiStatus())
    val status: StateFlow<AiStatus> = _status

    private val nativeDir: String get() = context.applicationInfo.nativeLibraryDir.orEmpty()

    // ------------------------------------------------------------------ which model

    fun activeLlmId(s: AppSettings): String? = pick(ModelKind.LLM, s.llmId)
    fun activeEmbedId(s: AppSettings): String? = pick(ModelKind.EMBEDDING, s.embedId)

    private fun pick(kind: ModelKind, preferred: String): String? {
        val installed = models.installed(kind).map { it.first }
        return preferred.takeIf { it in installed } ?: installed.firstOrNull()
    }

    /** Hindi and Hinglish go to the Hindi-tuned model when it is installed; English and "auto" to a multilingual one. */
    fun sttIdFor(s: AppSettings, language: String): String? {
        val installed = models.installed(ModelKind.STT).map { it.first }
        if (installed.isEmpty()) return null
        if (s.sttId in installed) return s.sttId
        val hindi = installed.firstOrNull { ModelCatalog.byId(it)?.hindiTuned == true }
        val general = installed.firstOrNull { ModelCatalog.byId(it)?.hindiTuned != true }
        return if (language == "hi") hindi ?: general else general ?: hindi
    }

    suspend fun llmAvailable(): Boolean = activeLlmId(settings.get()) != null
    suspend fun sttAvailable(): Boolean = models.installed(ModelKind.STT).isNotEmpty()

    val vadModel: File get() = File(context.filesDir, "vad/ggml-silero-v6.2.0.bin")

    // ------------------------------------------------------------------ device state

    private fun threads(s: AppSettings): Int {
        val pm = context.getSystemService(PowerManager::class.java)
        val base = if (s.threads > 0) s.threads else LlamaModel.defaultThreads()
        // Warm phone: fewer threads generate less heat and avoid the system throttling everything.
        return if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) minOf(base, 2) else base
    }

    private fun checkHeat() {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) throw DeviceTooHotException()
    }

    private fun memorySaver(s: AppSettings): Boolean = when (s.memoryMode) {
        MemoryMode.SAVER -> true
        MemoryMode.FAST -> false
        MemoryMode.AUTO -> {
            val mi = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
            mi.lowMemory || mi.availMem < 3L * 1024 * 1024 * 1024
        }
    }

    // ------------------------------------------------------------------ language model

    /** Runs [block] with the language model loaded. Calls are serialised. */
    suspend fun <T> withLlm(what: String = "Thinking", block: suspend (LlmEngine) -> T): T = heavy.withLock {
        val s = settings.get()
        val id = activeLlmId(s) ?: throw LlmUnavailableException("No language model is installed. Open Settings > AI models to add one.")
        checkHeat()
        _status.update { it.copy(busy = what) }
        try {
            if (llm == null || llmId != id) {
                closeStt(); closeLlm()
                _status.update { it.copy(busy = "Loading model") }
                val file = models.primaryFile(id) ?: throw LlmUnavailableException("The language model file is missing. Reinstall it in Settings > AI models.")
                llm = LlamaModel.load(file, contextSize = s.contextSize, threads = threads(s), backendDir = nativeDir, memorySaver = memorySaver(s))
                llmId = id
                _status.update { it.copy(llmLoaded = id, busy = what) }
            }
            val result = block(llm!!)
            llm?.lastStats?.let { st -> _status.update { it.copy(lastTokensPerSecond = st.tokensPerSecond) } }
            result
        } finally {
            _status.update { it.copy(busy = null) }
            touch(s)
        }
    }

    fun cancelGeneration() { llm?.cancel(); stt?.cancel() }

    // ------------------------------------------------------------------ speech recognition

    private suspend fun <T> withStt(language: String, what: String, block: suspend (WhisperModel, AppSettings) -> T): T = heavy.withLock {
        val s = settings.get()
        val id = sttIdFor(s, language) ?: throw LlmUnavailableException("No speech recognition model is installed. Open Settings > AI models to add one.")
        checkHeat()
        _status.update { it.copy(busy = what) }
        try {
            if (stt == null || sttId != id) {
                closeLlm(); closeStt()
                val file = models.primaryFile(id) ?: throw LlmUnavailableException("The speech model file is missing. Reinstall it in Settings > AI models.")
                stt = WhisperModel.load(file)
                sttId = id
                _status.update { it.copy(sttLoaded = id) }
            }
            block(stt!!, s)
        } finally {
            _status.update { it.copy(busy = null) }
            touch(s)
        }
    }

    /** The language whisper is told to use: a Hindi-tuned model is always "hi"; otherwise the user's setting. */
    private fun languageFor(model: WhisperModel, s: AppSettings, id: String?): String =
        if (ModelCatalog.byId(id ?: "")?.hindiTuned == true) "hi" else if (!model.isMultilingual) "en" else s.sttLanguage

    /** A short spoken command. */
    suspend fun transcribeCommand(pcm: FloatArray): Transcription {
        val want = settings.get().sttLanguage.let { if (it == "auto") "hi" else it }
        return withStt(want, "Listening") { m, s -> m.transcribe(pcm, languageFor(m, s, sttId), threads(s), shortAudio = true) }
    }

    /** One window of a long recording; [offsetMs] is where the window starts in the whole recording. */
    suspend fun transcribeWindow(pcm: FloatArray, offsetMs: Long, onProgress: (Int, Int) -> Unit): Transcription {
        val want = settings.get().sttLanguage.let { if (it == "auto") "hi" else it }
        return withStt(want, "Transcribing meeting") { m, s ->
            m.transcribeLong(pcm, languageFor(m, s, sttId), threads(s), vadModel.takeIf { it.isFile }, offsetMs = offsetMs, onProgress = onProgress)
        }
    }

    // ------------------------------------------------------------------ embeddings

    /** Embedding of [text], or null when no embedding model is installed (search then uses keywords only). */
    suspend fun embed(text: String, isQuery: Boolean): FloatArray? = light.withLock {
        val s = settings.get()
        val id = activeEmbedId(s) ?: return null
        if (embedder == null || embedderId != id) {
            embedder?.close(); embedder = null
            val file = models.primaryFile(id) ?: return null
            embedder = LlamaEmbedder.load(file, threads = minOf(threads(s), 4), backendDir = nativeDir)
            embedderId = id
        }
        touch(s)
        embedder!!.embed(text, isQuery)
    }

    // ------------------------------------------------------------------ lifetime

    private fun touch(s: AppSettings) {
        lastUse = System.currentTimeMillis()
        idleJob?.cancel()
        val idleMs = s.idleUnloadSeconds.coerceIn(15, 900) * 1000L
        idleJob = scope.launch {
            delay(idleMs)
            if (System.currentTimeMillis() - lastUse >= idleMs) release()
        }
    }

    private fun closeLlm() { llm?.close(); llm = null; llmId = null; _status.update { it.copy(llmLoaded = null) } }
    private fun closeStt() { stt?.close(); stt = null; sttId = null; _status.update { it.copy(sttLoaded = null) } }

    /** Frees every model that is not in the middle of a request. */
    suspend fun release() {
        if (heavy.tryLock()) { try { closeLlm(); closeStt() } finally { heavy.unlock() } }
        if (light.tryLock()) { try { embedder?.close(); embedder = null; embedderId = null } finally { light.unlock() } }
    }

    /** Called from Application.onTrimMemory when the system is short of RAM. */
    fun onMemoryPressure() { scope.launch { release() } }

    /** Measures generation speed on this device so the user can choose threads and model knowingly. */
    suspend fun benchmark(): String = withLlm("Measuring speed") { engine ->
        val r = engine.generate(com.deepranjan.ai.core.llm.LlmRequest(
            listOf(com.deepranjan.ai.core.llm.LlmMessage.user("Write five short sentences about planning a working day.")), maxTokens = 96, temperature = 0.7f))
        val st = llm?.lastStats
        "Generated ${r.generatedTokens} tokens at ${"%.1f".format(r.tokensPerSecond)} tokens/second" +
            (st?.let { "; prompt read at ${"%.0f".format(it.promptTokensPerSecond)} tokens/second" } ?: "")
    }
}
