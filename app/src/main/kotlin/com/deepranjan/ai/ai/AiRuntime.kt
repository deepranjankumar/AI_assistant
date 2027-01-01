package com.deepranjan.ai.ai

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.core.device.HeatGuard
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmUnavailableException
import com.deepranjan.ai.data.AppSettings
import com.deepranjan.ai.data.MemoryMode
import com.deepranjan.ai.core.speech.CommandVocabulary
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.engine.LlamaEmbedder
import com.deepranjan.ai.engine.LlamaModel
import com.deepranjan.ai.engine.Transcription
import com.deepranjan.ai.engine.VoiceActivity
import com.deepranjan.ai.core.meeting.TranscriptSegment
import com.deepranjan.ai.core.speech.ChunkPlanner
import com.deepranjan.ai.core.assistant.CommandRules
import com.deepranjan.ai.core.assistant.EnglishCheck
import com.deepranjan.ai.core.assistant.HindiCheck
import com.deepranjan.ai.engine.WhisperModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class AiStatus(
    val llmLoaded: String? = null,
    val sttLoaded: String? = null,
    val busy: String? = null,
    val lastTokensPerSecond: Double = 0.0
)

/**
 * Loads models when they are needed and lets go of them when they are not.
 *
 * A spoken request needs both the speech model and the language model, and loading either takes
 * seconds, so the usual small speech model stays loaded beside the language model. When memory is
 * short, or the speech model is a large one, only one of the two is kept, as is the case for long
 * recordings. Models are also released after an idle period and when the system is short of memory.
 *
 * All heavy work runs under the heat guard: it is not started on a phone that is too hot, and if
 * the phone reaches the limit while it runs, it is stopped and every model is unloaded.
 */
class AiRuntime(
    private val context: Context,
    private val models: ModelManager,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    val heat: HeatGuard
) {
    /** Where a line for the app's own record of the last requests goes (Settings shows it). */
    @Volatile var note: (String) -> Unit = {}
    private val heavy = Mutex()                 // language model
    private val speech = Mutex()                // speech model
    private val light = Mutex()                 // embedding model
    private var llm: LlmEngine? = null
    private var llmId: String? = null
    private var stt: WhisperModel? = null
    private var sttId: String? = null
    private var embedder: LlamaEmbedder? = null
    private var embedderId: String? = null
    /** The language model is only being made ready: nobody waits for it, so a spoken request may interrupt it. */
    @Volatile private var warming = false
    @Volatile private var hearing = false
    /** While "Hey Jeno" is on, the speech model stays loaded: the next request may come at any moment. */
    @Volatile var alwaysHearing = false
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
        // The streaming model is not a Whisper model; it has its own path (withFast).
        val installed = models.installed(ModelKind.STT).map { it.first }.filter { it != FAST_STT_ID }
        if (installed.isEmpty()) return null
        if (s.sttId in installed) return s.sttId
        val hindi = installed.firstOrNull { ModelCatalog.byId(it)?.hindiTuned == true }
        val general = installed.firstOrNull { ModelCatalog.byId(it)?.hindiTuned != true }
        return if (language == "hi") hindi ?: general else general ?: hindi
    }

    /**
     * A model that stands in for the installed one. Only tests set it: they hand the assistant a model's reply to
     * see what the assistant does with it, without a model file.
     */
    @Volatile var standIn: LlmEngine? = null

    suspend fun llmAvailable(): Boolean = standIn != null || activeLlmId(settings.get()) != null
    suspend fun sttAvailable(): Boolean = models.installed(ModelKind.STT).isNotEmpty()

    val vadModel: File get() = File(context.filesDir, "vad/ggml-silero-v6.2.0.bin")

    // ------------------------------------------------------------------ device state

    private fun threads(s: AppSettings): Int {
        val pm = context.getSystemService(PowerManager::class.java)
        val base = if (s.threads > 0) s.threads else LlamaModel.defaultThreads()
        // Warm phone: fewer threads generate less heat and avoid the system throttling everything.
        return if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) minOf(base, 2) else base
    }

    /**
     * Runs heavy work under the heat guard. Call with the heavy lock held. When the phone is too
     * hot, before or during the work, every model is unloaded so that nothing keeps computing and
     * the memory is given back, and the caller gets a [DeviceTooHotException].
     */
    private suspend fun <T> guarded(closeOwn: () -> Unit, block: suspend () -> T): T = try {
        heat.guard(abort = ::cancelGeneration, block = block)
    } catch (e: DeviceTooHotException) {
        closeOwn()
        // The other one may be in use; its own guard stops and closes it then.
        if (heavy.tryLock()) { try { closeLlm() } finally { heavy.unlock() } }
        if (speech.tryLock()) { try { closeStt() } finally { speech.unlock() } }
        if (light.tryLock()) { try { embedder?.close(); embedder = null; embedderId = null } finally { light.unlock() } }
        throw e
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

    private fun freeMemory(): ActivityManager.MemoryInfo =
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    /** Whether the speech model [file] and the language model may be in memory at the same time. */
    private suspend fun canShare(file: File?): Boolean {
        if (settings.get().memoryMode == MemoryMode.SAVER || file == null || file.length() > SHARED_STT_MAX_BYTES) return false
        val mi = freeMemory()
        return !mi.lowMemory && mi.availMem > SHARE_MIN_FREE_BYTES
    }

    /** Closes the model behind [lock], waiting a moment for a request that is still using it. */
    private suspend fun closeOther(lock: Mutex, close: () -> Unit) {
        var held = false
        try {
            withTimeoutOrNull(OTHER_WAIT_MS) { lock.lock(); held = true }
            if (held) close()
        } finally { if (held) lock.unlock() }
    }

    // ------------------------------------------------------------------ language model

    /** Runs [block] with the language model loaded. Calls are serialised. */
    suspend fun <T> withLlm(what: String = "Thinking", block: suspend (LlmEngine) -> T): T = standIn?.let { block(it) } ?: withLlm(what, keepsInstructions = false, block)

    /**
     * [withLlm] for a prompt that begins with the fixed instructions [fixed]: they are put back from their saved copy
     * when the model does not have them (it was unloaded, or answered something else in between), so that only the
     * question itself is left to read.
     */
    suspend fun <T> withLlmKnowing(what: String, fixed: String, block: suspend (LlmEngine) -> T): T = standIn?.let { block(it) } ?: withLlm(what, keepsInstructions = true) { engine ->
        putBack(engine, fixed)
        block(engine).also { known = copyOf(fixed).name }
    }

    /** Which fixed instructions the model's memory begins with right now (the name of their saved copy). Only touched while the model is held. */
    private var known: String? = null

    private suspend fun copyOf(fixed: String): File {
        val s = settings.get()
        val id = activeLlmId(s).orEmpty()
        val dir = File(context.cacheDir, "instructions-read").apply { mkdirs() }
        return File(dir, "$id-${models.primaryFile(id)?.length() ?: 0}-${s.contextSize}-${fixed.hashCode().toUInt().toString(16)}.bin")
    }

    private suspend fun putBack(engine: LlmEngine, fixed: String) {
        val file = copyOf(fixed)
        if (known == file.name || engine !is LlamaModel || !file.isFile) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        if (withContext(Dispatchers.IO) { engine.loadState(file) }) { known = file.name; note("model: its instructions were put back from the saved copy in ${android.os.SystemClock.elapsedRealtime() - t0} ms") }
        else { known = null; file.delete() }
    }

    /**
     * Has the model read [request], which is the fixed instructions [fixed] with a neutral word after them, and keeps a
     * copy of that on the phone. Done once; afterwards the copy is put back in a moment. Gives way to a spoken request.
     */
    suspend fun learn(fixed: String, request: LlmRequest) {
        if (stt != null && !canShare(sttId?.let(models::primaryFile))) return
        runCatching {
            withLlm("Getting ready", keepsInstructions = true) { engine ->
                if (engine is LiteRtModel) {
                    // This runtime has a conversation read the instructions and wait for the request. It reads on the
                    // graphics chip, a few seconds, so it does not give way to hearing: while the user is still
                    // speaking is exactly when it should happen.
                    val ms = engine.prepare(request.messages.firstOrNull { it.role == "system" }?.content.orEmpty(), request.temperature)
                    if (ms > 0) note("model: read its instructions in $ms ms, ready for the request")
                    return@withLlm
                }
                val file = copyOf(fixed)
                if (known == file.name || engine !is LlamaModel) return@withLlm
                putBack(engine, fixed)
                if (known == file.name) return@withLlm
                warming = true
                try {
                    if (hearing) return@withLlm
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val read = engine.generate(request)
                    // Given up half way (somebody spoke): what was read stays in the model, and the rest is read next time.
                    if (read.generatedTokens < 1) return@withLlm
                    file.parentFile?.listFiles()?.filter { it.name != file.name }?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
                    if (withContext(Dispatchers.IO) { engine.saveState(file) }) {
                        known = file.name
                        note("model: read its instructions in ${android.os.SystemClock.elapsedRealtime() - t0} ms and kept a copy (${file.length() / 1_048_576} MB)")
                    }
                } finally { warming = false }
            }
        }
    }

    /** How the last piece of work of the loaded model went. */
    private fun stats() = (llm as? com.deepranjan.ai.engine.ReportsWork)?.lastStats

    /** Where the loaded model does its work, for the record. */
    private fun runsOn(s: AppSettings): String = when (val m = llm) {
        is LiteRtModel -> if (m.onGpu) "on the graphics chip" else "on the processor (LiteRT), ${threads(s)} threads"
        else -> "${threads(s)} threads${if (memorySaver(s)) ", memory saver" else ""}"
    }

    /** Where the graphics chip's own form of a model is kept, so that only the first load takes long. Not in the cache folder: the system empties that when storage is short. */
    private val preparedDir: File get() = File(context.filesDir, "litert-prepared")

    /**
     * Loads the language model in [file] with the runtime it is made for: LiteRT-LM (the graphics chip) for a
     * .litertlm file, llama.cpp (the fast cores) for a GGUF file.
     */
    private fun open(file: File, s: AppSettings, threads: Int): LlmEngine {
        if (!LiteRtRules.isFor(file)) return LlamaModel.load(file, contextSize = s.contextSize, threads = threads, backendDir = nativeDir, memorySaver = memorySaver(s))
        // The first load on a phone has the graphics chip prepare the model, which takes about a minute; it is kept for every later load.
        val first = preparedDir.listFiles().isNullOrEmpty()
        if (first) { _status.update { it.copy(busy = "Preparing the model for this phone (once, about a minute)") }; note("model: being prepared for this phone's graphics chip, once") }
        return LiteRtModel.load(file, preparedDir, contextSize = s.contextSize.coerceAtMost(LITERT_MAX_CONTEXT), threads = threads, tell = note).also {
            if (first || it.loadMillis > 20_000) note("model: prepared for the ${if (it.onGpu) "graphics chip" else "processor"} in ${it.loadMillis} ms")
        }
    }

    /** [learn], later and beside whatever is going on. */
    fun learnLater(fixed: String, request: LlmRequest) { scope.launch { delay(1500); if (!hearing) learn(fixed, request) } }

    /** Whether a saved copy of the instructions [fixed] exists. */
    suspend fun knows(fixed: String): Boolean = standIn != null || llm is LiteRtModel || copyOf(fixed).isFile

    private suspend fun <T> withLlm(what: String, keepsInstructions: Boolean, block: suspend (LlmEngine) -> T): T = android.os.SystemClock.elapsedRealtime().let { asked -> heavy.withLock {
        val waited = android.os.SystemClock.elapsedRealtime() - asked
        var loadedIn = -1L
        val s = settings.get()
        val id = activeLlmId(s) ?: throw LlmUnavailableException("No language model is installed. Open Settings > AI models to add one.")
        _status.update { it.copy(busy = what) }
        try {
            guarded(::closeLlm) {
                if (llm == null || llmId != id) {
                    if (stt != null && !canShare(sttId?.let(models::primaryFile))) closeOther(speech, ::closeStt)
                    closeLlm()
                    _status.update { it.copy(busy = "Loading model") }
                    val file = models.primaryFile(id) ?: throw LlmUnavailableException("The language model file is missing. Reinstall it in Settings > AI models.")
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    llm = open(file, s, threads(s))
                    loadedIn = android.os.SystemClock.elapsedRealtime() - t0
                    llmId = id
                    _status.update { it.copy(llmLoaded = id, busy = what) }
                }
                (llm as? LlamaModel)?.let { m ->
                    // Applied on every request, so a change of setting or a warm phone takes effect at once.
                    m.setThreads(threads(s))
                    // On its own choice of threads the model stays on the fast cores; a number set by hand is left to the system.
                    m.setCores(if (s.threads > 0) 0L else com.deepranjan.ai.engine.FastCores.mask)
                }
                // Any other prompt overwrites the instructions the model had read.
                if (!keepsInstructions) known = null
                val before = stats()
                val result = block(llm!!)
                // Only what this piece of work did is written down: work that gave way at once left the numbers of the one before.
                stats()?.takeIf { it !== before }?.let { st ->
                    _status.update { it.copy(lastTokensPerSecond = st.tokensPerSecond) }
                    note("model ($what, $id): " + (if (waited > 200) "waited $waited ms for the one before; " else "") + (if (loadedIn >= 0) "loaded in $loadedIn ms; " else "") +
                        "read ${st.promptTokens - st.reusedTokens} of ${st.promptTokens} prompt tokens in ${st.promptMillis.toLong()} ms, wrote ${st.generatedTokens} in ${st.generationMillis.toLong()} ms " +
                        "(${"%.1f".format(st.tokensPerSecond)} a second); ${runsOn(s)}, ${freeMemory().availMem / 1_048_576} MB free")
                }
                result
            }
        } finally {
            if (loadedIn >= 0 && stats() == null) note("model ($what, $id): loaded in $loadedIn ms")
            _status.update { if (it.busy == what || it.busy == "Loading model") it.copy(busy = null) else it }
            touch(s)
        }
    } }

    fun cancelGeneration() { llm?.cancel(); stt?.abort() }

    // ------------------------------------------------------------------ speech recognition

    /** @param alone the language model is released first: for long work, which should have the memory to itself. */
    private suspend fun <T> withStt(language: String, what: String, alone: Boolean, block: suspend (WhisperModel, AppSettings) -> T): T = speech.withLock {
        val s = settings.get()
        val id = sttIdFor(s, language) ?: throw LlmUnavailableException("No speech recognition model is installed. Open Settings > AI models to add one.")
        _status.update { it.copy(busy = what) }
        try {
            val work: suspend () -> T = {
                if (llm != null && (alone || (stt == null && !canShare(models.primaryFile(id))))) closeOther(heavy, ::closeLlm)
                if (stt == null || sttId != id) {
                    closeStt()
                    val file = models.primaryFile(id) ?: throw LlmUnavailableException("The speech model file is missing. Reinstall it in Settings > AI models.")
                    stt = WhisperModel.load(file)
                    sttId = id
                    _status.update { it.copy(sttLoaded = id) }
                }
                block(stt!!, s)
            }
            // A long recording is heavy work and stops at the heat limit. A spoken request is a moment's work: it is
            // written down on a warm phone too, and only Android's own alarm stops it.
            if (alone) guarded(::closeStt, work) else { heat.checkSystemOnly(); work() }
        } finally {
            _status.update { if (it.busy == what) it.copy(busy = null) else it }
            touch(s)
        }
    }

    /** The language whisper is told to use: a Hindi-tuned model is always "hi"; otherwise the user's setting. */
    private fun languageFor(model: WhisperModel, s: AppSettings, id: String?): String =
        if (ModelCatalog.byId(id ?: "")?.hindiTuned == true) "hi" else if (!model.isMultilingual) "en" else s.sttLanguage

    private suspend fun spokenLanguage() = settings.get().sttLanguage.let { if (it == "auto") "hi" else it }

    // ------------------------------------------------------------------ the fast streaming speech model

    private var fast: StreamingStt? = null

    /** The small streaming model is used for spoken requests when it is installed, the user speaks Hindi or Hinglish, and no other model was chosen by hand. */
    private suspend fun usesFast(s: AppSettings): Boolean =
        models.isInstalled(FAST_STT_ID) && ((spokenLanguage() == "hi" && (s.sttId.isBlank() || s.sttId == FAST_STT_ID || !models.isInstalled(s.sttId))) || sttIdFor(s, spokenLanguage()) == null)

    private suspend fun <T> withFast(what: String, long: Boolean = false, block: suspend (StreamingStt) -> T): T = speech.withLock {
        _status.update { it.copy(busy = what) }
        try {
            // Only a long recording counts as heavy work for the heat limit; a spoken request is always heard.
            if (long) heat.check() else heat.checkSystemOnly()
            val engine = fast ?: StreamingStt.load(models.dir(ModelCatalog.byId(FAST_STT_ID)!!), threads = 2).also { e -> fast = e; _status.update { it.copy(sttLoaded = FAST_STT_ID) } }
            block(engine)
        } finally {
            _status.update { if (it.busy == what) it.copy(busy = null) else it }
            touch(settings.get())
        }
    }

    /** Whether spoken requests are written by the fast streaming model. */
    suspend fun fastSpeech(): Boolean = usesFast(settings.get())

    /** The small Whisper model (also the wake-word model): it tells English from Hindi and writes English. */
    private var english: WhisperModel? = null

    private suspend fun fastCommand(pcm: FloatArray): Transcription? {
        if (!usesFast(settings.get())) return null
        return withFast("Listening") { engine ->
            val spoken = onlySpeech(pcm)
            if (spoken.isEmpty()) return@withFast Transcription("hi", emptyList())
            fun one(lang: String, text: String) = Transcription(lang, if (text.isBlank()) emptyList() else listOf(TranscriptSegment(0, spoken.size * 1000L / StreamingStt.SAMPLE_RATE, text.trim())))
            val hindi = engine.transcribe(spoken)
            // The streaming model knows Hindi only: an English sentence comes out as Hindi-looking nonsense.
            // When the rules do not understand what it wrote, the small model is asked whether that was English.
            // Plain Hindi is not checked for English at all: that check costs a second, and it once turned a Hindi
            // sentence it could not read into "Call a Shaman".
            if (CommandRules.recognises(hindi, java.time.LocalDateTime.now()) || HindiCheck.plain(hindi)) return@withFast one("hi", hindi)
            val file = models.primaryFile(ENGLISH_STT_ID) ?: return@withFast one("hi", hindi)
            val heard = runCatching {
                (english ?: WhisperModel.load(file).also { english = it }).transcribe(spoken, language = "auto", threads = 2, shortAudio = true, prompt = CommandVocabulary.ENGLISH, maxTokens = 48)
            }.getOrNull()
            val said = heard?.takeIf { it.language == "en" }?.let { EnglishCheck.tidy(it.text) }
            if (said != null && EnglishCheck.plausible(said) && HindiCheck.sameLength(hindi, said)) one("en", said) else one("hi", hindi)
        }
    }

    /**
     * What has been said so far, read in a pause while the microphone is still open. Only the streaming model
     * reads it: this is asked while the speaker may be about to go on, so it has to cost next to nothing.
     * Blank when that model is not the one in use.
     */
    suspend fun glance(pcm: FloatArray): String {
        if (!usesFast(settings.get())) return ""
        // The speaker has paused: getting the language model ready gives up the fast cores to the words.
        if (warming) llm?.cancel()
        return withFast("Listening") { engine -> onlySpeech(pcm).let { if (it.isEmpty()) "" else engine.transcribe(it) } }
    }

    /** A meeting recording when only the streaming model is installed: the same pieces Whisper would get, one after the other. */
    private suspend fun fastWindow(pcm: FloatArray, offsetMs: Long, onProgress: (Int, Int) -> Unit): Transcription = withFast("Transcribing meeting", long = true) { engine ->
        val speechParts = vadModel.takeIf { it.isFile }?.let { runCatching { VoiceActivity.segments(it, pcm) }.getOrNull() }
        val chunks = if (speechParts != null) ChunkPlanner.plan(pcm, speechParts) else ChunkPlanner.planByEnergy(pcm)
        val out = ArrayList<TranscriptSegment>()
        for ((i, c) in chunks.withIndex()) {
            if (heat.stopped) break
            onProgress(i, chunks.size)
            val text = engine.transcribe(pcm.copyOfRange(c.start, c.end))
            if (text.isNotBlank()) out += TranscriptSegment(offsetMs + c.start * 1000L / StreamingStt.SAMPLE_RATE, offsetMs + c.end * 1000L / StreamingStt.SAMPLE_RATE, text)
        }
        onProgress(chunks.size, chunks.size)
        Transcription("hi", out)
    }

    /** Loads the speech model while the user is still speaking, so that the words are there soon after the last one. */
    suspend fun prepareToHear() {
        if (usesFast(settings.get())) { runCatchingWork { withFast("Getting ready") { } }; return }
        if (sttAvailable()) runCatchingWork { withStt(spokenLanguage(), "Getting ready", alone = false) { _, _ -> } }
    }

    /** A short spoken command. */
    suspend fun transcribeCommand(pcm: FloatArray): Transcription {
        hearing = true
        try {
            // Somebody is waiting for these words; getting the language model ready is not urgent.
            if (warming) llm?.cancel()
            fastCommand(pcm)?.let { return it }
            return withStt(spokenLanguage(), "Listening", alone = false) { m, s ->
                val spoken = onlySpeech(pcm)
                // A speech model given noise "hears" words in it. Nobody spoke, so nothing was said.
                if (spoken.isEmpty()) Transcription("", emptyList()) else m.transcribe(spoken, languageFor(m, s, sttId), threads(s), shortAudio = true, prompt = CommandVocabulary.PROMPT)
            }
        } finally { hearing = false }
    }

    private suspend fun onlySpeech(pcm: FloatArray): FloatArray = VoiceActivity.speechOnly(vadModel, pcm) ?: pcm

    /** Preparation may fail (too hot, no memory); the request itself will then say why. Being cancelled is not a failure. */
    private suspend fun runCatchingWork(block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** One window of a long recording; [offsetMs] is where the window starts in the whole recording. */
    suspend fun transcribeWindow(pcm: FloatArray, offsetMs: Long, onProgress: (Int, Int) -> Unit): Transcription {
        val want = spokenLanguage()
        if (sttIdFor(settings.get(), want) == null && models.isInstalled(FAST_STT_ID)) return fastWindow(pcm, offsetMs, onProgress)
        return withStt(want, "Transcribing meeting", alone = true) { m, s ->
            m.transcribeLong(pcm, languageFor(m, s, sttId), threads(s), vadModel.takeIf { it.isFile }, offsetMs = offsetMs, shouldStop = { heat.stopped }, onProgress = onProgress)
        }
    }

    // ------------------------------------------------------------------ embeddings

    /** Embedding of [text], or null when no embedding model is installed (search then uses keywords only). */
    suspend fun embed(text: String, isQuery: Boolean): FloatArray? = light.withLock {
        val s = settings.get()
        val id = activeEmbedId(s) ?: return null
        if (heat.isHot()) return null               // too hot: search falls back to keywords until the phone has cooled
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
            if (System.currentTimeMillis() - lastUse < idleMs) return@launch
            // While "Hey Jeno" listens, the language model on the graphics chip stays loaded: loading it again and reading
            // its instructions took 16 s on the phone, before every answer after a pause. Android's own call for memory
            // (onMemoryPressure) still frees it.
            if (alwaysHearing && llm is LiteRtModel) {
                if (light.tryLock()) { try { embedder?.close(); embedder = null; embedderId = null } finally { light.unlock() } }
                return@launch
            }
            release(keepSpeech = alwaysHearing && canShare(sttId?.let(models::primaryFile)))
        }
    }

    private fun closeLlm() { known = null; (llm as? java.io.Closeable)?.close(); llm = null; llmId = null; _status.update { it.copy(llmLoaded = null) } }
    private fun closeStt() { stt?.close(); stt = null; sttId = null; fast?.close(); fast = null; english?.close(); english = null; _status.update { it.copy(sttLoaded = null) } }

    /** Frees every model that is not in the middle of a request. */
    suspend fun release(keepSpeech: Boolean = false) {
        if (heavy.tryLock()) { try { closeLlm() } finally { heavy.unlock() } }
        if (!keepSpeech && speech.tryLock()) { try { closeStt() } finally { speech.unlock() } }
        if (light.tryLock()) { try { embedder?.close(); embedder = null; embedderId = null } finally { light.unlock() } }
    }

    /** Called from Application.onTrimMemory when the system is short of RAM. */
    fun onMemoryPressure() { scope.launch { release() } }

    /**
     * The app has left the screen. The assistant is often called up again within moments, so its
     * models stay until the idle time is over, unless the phone needs the memory now. (Android can
     * also end a background app at any time to get its memory back.)
     */
    fun onLeftScreen() {
        val mi = freeMemory()
        if (mi.lowMemory || mi.availMem < SHARE_MIN_FREE_BYTES) onMemoryPressure()
    }

    /** Measures generation speed on this device so the user can choose threads and model knowingly. */
    suspend fun benchmark(): String = withLlm("Measuring speed") { engine ->
        val r = engine.generate(LlmRequest(listOf(LlmMessage.user(BENCH_PROMPT)), maxTokens = 96, temperature = 0.7f))
        val st = stats()
        "Generated ${r.generatedTokens} tokens at ${"%.1f".format(r.tokensPerSecond)} tokens/second" +
            (st?.let { "; prompt read at ${"%.0f".format(it.promptTokensPerSecond)} tokens/second" } ?: "")
    }

    /**
     * Finds the settings that make the language model fastest on this particular phone and saves
     * them. Phones mix fast and slow cores, so the best thread count cannot be known in advance:
     * each candidate is measured on the loaded model. When two counts are within 8% of each other
     * the smaller one wins, because it costs less battery and heat.
     */
    suspend fun tune(onProgress: (String) -> Unit = {}): TuneResult {
        val cores = Runtime.getRuntime().availableProcessors()
        val candidates = listOf(2, 3, 4, 6, 8).filter { it <= cores }.ifEmpty { listOf(cores.coerceAtLeast(1)) }
        val speeds = LinkedHashMap<Int, Double>()
        var promptSpeed = 0.0
        heavy.withLock {
            val s = settings.get()
            val id = activeLlmId(s) ?: throw LlmUnavailableException("No language model is installed. Open Settings > AI models to add one.")
            _status.update { it.copy(busy = "Tuning for this phone") }
            try { guarded(::closeLlm) {
                closeOther(speech, ::closeStt)                  // measured on its own
                if (llm == null || llmId != id) {
                    closeLlm()
                    val file = models.primaryFile(id) ?: throw LlmUnavailableException("The language model file is missing.")
                    llm = open(file, s, candidates.first())
                    llmId = id
                    _status.update { it.copy(llmLoaded = id) }
                }
                val m = llm!!
                // One untimed run so the model file is in memory before anything is measured.
                m.generate(LlmRequest(listOf(LlmMessage.user(BENCH_PROMPT)), maxTokens = 8, temperature = 0f))
                // On the graphics chip there are no threads to choose: it is measured as it is, under the number in use.
                for (t in if (m is LlamaModel) candidates else listOf(threads(s))) {
                    onProgress(if (m is LlamaModel) "Measuring with $t threads" else "Measuring")
                    (m as? LlamaModel)?.setThreads(t)
                    val r = m.generate(LlmRequest(listOf(LlmMessage.user("$BENCH_PROMPT ($t)")), maxTokens = TUNE_TOKENS, temperature = 0f))
                    speeds[t] = r.tokensPerSecond
                    if (speeds.size == 1) promptSpeed = stats()?.promptTokensPerSecond ?: 0.0
                    if (heat.stopped) break                 // too hot: the guard reports it as soon as this returns
                }
            } } finally {
                _status.update { it.copy(busy = null) }
                touch(s)
            }
        }
        val best = speeds.maxByOrNull { it.value } ?: throw IllegalStateException("No measurement could be taken")
        val chosen = speeds.entries.first { it.value >= best.value * 0.92 }.key           // smallest count within 8% of the best
        val mi = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val saver = mi.lowMemory || mi.availMem < 2L * 1024 * 1024 * 1024               // measured with the model loaded
        // Threads and the way the file is held in memory are llama.cpp's; the graphics chip's runtime has neither to set.
        if (llm is LlamaModel) settings.update { it.copy(threads = chosen, memoryMode = if (saver) MemoryMode.SAVER else it.memoryMode) }
        (llm as? LlamaModel)?.setThreads(chosen)
        return TuneResult(chosen, speeds.getValue(chosen), speeds, promptSpeed, saver, mi.availMem / (1024 * 1024))
    }

    companion object {
        /** The longest prompt the graphics chip's form of the model takes. */
        private const val LITERT_MAX_CONTEXT = 4096
        private const val BENCH_PROMPT = "Write five short sentences about planning a working day."
        const val TUNE_TOKENS = 40
        /** The recommended Hindi speech model is 190 MB; the large one is 574 MB. */
        private const val SHARED_STT_MAX_BYTES = 300L * 1024 * 1024
        /** Below this much free memory the two models are not kept together, nor kept in the background. */
        private const val SHARE_MIN_FREE_BYTES = 1536L * 1024 * 1024
        private const val OTHER_WAIT_MS = 10_000L
        /** The streaming Hindi model: see [StreamingStt]. */
        const val FAST_STT_ID = "stt-hi-stream"
        /** Whisper tiny: the wake-word model, also used for English requests. */
        const val ENGLISH_STT_ID = "wake-tiny"
    }
}

data class TuneResult(
    val threads: Int,
    val tokensPerSecond: Double,
    val byThreads: Map<Int, Double>,
    val promptTokensPerSecond: Double,
    val memorySaver: Boolean,
    val freeMemoryMb: Long
) {
    /** A plain-language verdict on how the assistant will feel with this model on this phone. */
    val verdict: String get() = when {
        tokensPerSecond >= 8 -> "Fast. Replies should feel prompt."
        tokensPerSecond >= 4 -> "Usable. Short replies take a few seconds, long reports up to a minute or two."
        tokensPerSecond >= 2 -> "Slow. Commands work but answers take a while; consider the smaller language model."
        else -> "Too slow for comfortable use with this model. Install the smaller language model."
    }

    fun text(): String = "Best setting: $threads threads at ${"%.1f".format(tokensPerSecond)} tokens/second. $verdict\n" +
        "Measured: " + byThreads.entries.joinToString(", ") { "${it.key} threads ${"%.1f".format(it.value)}" } +
        (if (memorySaver) "\nFree memory was low with the model loaded (${freeMemoryMb} MB), so memory saver was switched on." else "")
}
