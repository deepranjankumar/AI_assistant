package com.deepranjan.ai.engine

import com.deepranjan.ai.core.meeting.TranscriptSegment
import com.deepranjan.ai.core.speech.ChunkPlanner
import com.deepranjan.ai.core.speech.SampleRange
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class Transcription(val language: String, val segments: List<TranscriptSegment>) {
    val text: String get() = segments.joinToString(" ") { it.text.trim() }.trim()
}

/** A whisper.cpp speech model loaded in memory. Audio is 16 kHz mono float PCM in [-1, 1]. */
class WhisperModel private constructor(
    handle: Long,
    private val dispatcher: CoroutineDispatcher
) : Closeable {

    private val handle = AtomicLong(handle)
    val isMultilingual: Boolean = WhisperNative.nativeIsMultilingual(handle)

    /**
     * @param language "hi", "en", or "auto" (chooses between Hindi and English only).
     * @param shortAudio true for spoken commands: one segment, faster encoder window.
     * @param vadModel optional voice-activity model so silence in long recordings is skipped.
     * @param prompt optional words to bias recognition towards (names, business terms).
     * @param beamSize 1 = greedy (fastest); 2-5 = beam search, slower and steadier on small models.
     */
    suspend fun transcribe(
        pcm: FloatArray, language: String = "auto", threads: Int = LlamaModel.defaultThreads(), shortAudio: Boolean = false,
        vadModel: File? = null, prompt: String = "", beamSize: Int = 1, maxTokens: Int = 0, onProgress: ((Int) -> Unit)? = null
    ): Transcription = withContext(dispatcher) {
        val h = handle.get().also { check(it != 0L) { "Speech model has been unloaded" } }
        val cb = onProgress?.let { f -> WhisperNative.ProgressCallback { f(it) } }
        // The native code knows nothing about coroutines: when the caller gives up (the assistant was closed,
        // or the button pressed again), it has to be told, or the next request waits for all of the
        // abandoned one. whisper.cpp looks at this between its stages, so the one it is in is still finished.
        var done = false
        val watch = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { if (!done) abort() } }
        val raw = try { WhisperNative.nativeTranscribe(
            h, pcm, language.toByteArray(Charsets.UTF_8), threads, prompt.toByteArray(Charsets.UTF_8),
            (vadModel?.takeIf { it.isFile }?.absolutePath ?: "").toByteArray(Charsets.UTF_8), shortAudio, beamSize.coerceIn(1, 8), maxTokens.coerceAtLeast(0), cb
        ) ?: ByteArray(0) } finally { done = true; watch.cancel() }
        ensureActive()
        parse(String(raw, Charsets.UTF_8))
    }

    /**
     * Transcribes a longer recording piece by piece: speech regions are found first (with the
     * voice-activity model when given, by loudness otherwise), grouped into utterance-sized chunks
     * and recognised one at a time. Works for models trained with or without timestamps and never
     * feeds silence to the recogniser.
     *
     * @param offsetMs added to every timestamp, for callers that feed a recording in windows.
     * @param shouldStop asked before every chunk; when it answers true the rest is left out.
     */
    suspend fun transcribeLong(
        pcm: FloatArray, language: String = "hi", threads: Int = LlamaModel.defaultThreads(), vadModel: File? = null,
        prompt: String = "", beamSize: Int = 1, offsetMs: Long = 0, shouldStop: (() -> Boolean)? = null,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): Transcription {
        val speech = if (vadModel != null && vadModel.isFile) VoiceActivity.segments(vadModel, pcm, threads, dispatcher) else null
        val chunks = if (speech != null) ChunkPlanner.plan(pcm, speech) else ChunkPlanner.planByEnergy(pcm)
        val out = ArrayList<TranscriptSegment>()
        var lang = language
        for ((i, c) in chunks.withIndex()) {
            if (shouldStop?.invoke() == true) break
            onProgress?.invoke(i, chunks.size)
            val t = transcribe(pcm.copyOfRange(c.start, c.end), lang, threads, shortAudio = true, prompt = prompt, beamSize = beamSize)
            if (lang == "auto" && t.language.isNotEmpty()) lang = t.language      // decide once, then stay consistent
            val text = t.text
            if (text.isNotEmpty()) out += TranscriptSegment(offsetMs + c.start * 1000L / SAMPLE_RATE, offsetMs + c.end * 1000L / SAMPLE_RATE, text)
        }
        onProgress?.invoke(chunks.size, chunks.size)
        return Transcription(if (lang == "auto") "" else lang, out)
    }

    /** Stops the recognition that is running now, after the stage it is in. */
    fun abort() { handle.get().takeIf { it != 0L }?.let(WhisperNative::nativeAbort) }

    override fun close() { handle.getAndSet(0L).takeIf { it != 0L }?.let(WhisperNative::nativeFree) }

    companion object {
        const val SAMPLE_RATE = 16_000

        fun load(file: File, dispatcher: CoroutineDispatcher = Dispatchers.Default): WhisperModel {
            require(file.isFile) { "Speech model file not found: ${file.path}" }
            LlamaRuntime.ensureInit()            // registers the CPU backend that whisper.cpp also runs on
            NativeLibs.load("deepranjan_stt")
            val handle = WhisperNative.nativeLoad(file.absolutePath.toByteArray(Charsets.UTF_8))
            check(handle != 0L) { "Speech model could not be loaded" }
            return WhisperModel(handle, dispatcher)
        }

        internal fun parse(raw: String): Transcription {
            val lines = raw.lines()
            val lang = lines.firstOrNull()?.removePrefix("lang=").orEmpty()
            val segs = lines.drop(1).mapNotNull { line ->
                val p = line.split('\t', limit = 3)
                if (p.size < 3) return@mapNotNull null
                // A segment cut in the middle of a character leaves a broken byte; drop the marker.
                val text = p[2].replace("\uFFFD", "").trim()
                if (text.isEmpty() || isNoise(text)) null
                else TranscriptSegment(p[0].toLongOrNull() ?: 0, p[1].toLongOrNull() ?: 0, text)
            }
            // The decoder sometimes emits a short fragment and then the full sentence from the same
            // start time. Keep the full one.
            val out = ArrayList<TranscriptSegment>()
            for (s in segs) {
                val prev = out.lastOrNull()
                if (prev != null && prev.startMs == s.startMs && s.text.length >= prev.text.length) out[out.size - 1] = s
                else if (prev != null && prev.startMs == s.startMs) continue
                else out += s
            }
            return Transcription(lang, out)
        }

        /** Whisper marks non-speech as bracketed tags; they are not something the user said. */
        private fun isNoise(text: String): Boolean {
            val t = text.trim()
            return (t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")")) || t == "♪" || t.all { it == '.' || it == ' ' }
        }
    }
}

/** Finds where people are speaking in a recording, using the Silero voice-activity model through whisper.cpp. */
object VoiceActivity {
    /**
     * The part of [pcm] from the first to the last word; empty when nobody spoke. A speech model given
     * only noise "hears" words in it, so a command is checked with this first. Null when it cannot be told.
     */
    suspend fun speechOnly(vadModel: File, pcm: FloatArray): FloatArray? {
        if (!vadModel.isFile) return null
        val parts = runCatching { segments(vadModel, pcm) }.getOrNull() ?: return null
        if (parts.isEmpty()) return FloatArray(0)
        val from = (parts.first().start - LEAD).coerceAtLeast(0)
        val to = (parts.last().end + TAIL).coerceAtMost(pcm.size)
        return if (from == 0 && to == pcm.size) pcm else pcm.copyOfRange(from, to)
    }
    private const val LEAD = WhisperModel.SAMPLE_RATE / 4
    private const val TAIL = WhisperModel.SAMPLE_RATE / 4

    suspend fun segments(vadModel: File, pcm: FloatArray, threads: Int = 2, dispatcher: CoroutineDispatcher = Dispatchers.Default): List<SampleRange> =
        withContext(dispatcher) {
            LlamaRuntime.ensureInit()
            NativeLibs.load("deepranjan_stt")
            val raw = WhisperNative.nativeVadSegments(vadModel.absolutePath.toByteArray(Charsets.UTF_8), pcm, threads) ?: FloatArray(0)
            (0 until raw.size / 2).map { i ->
                SampleRange((raw[2 * i] * WhisperModel.SAMPLE_RATE).toInt(), (raw[2 * i + 1] * WhisperModel.SAMPLE_RATE).toInt())
            }.filter { it.length > 0 }
        }
}
