package com.deepranjan.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.deepranjan.ai.core.speech.EnglishInHindi
import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelKind
import com.deepranjan.ai.ai.ModelManager
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.data.TtsEngineChoice
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID

data class TtsStatus(val systemHindiOffline: Boolean, val bundledVoice: String?, val using: String)

/**
 * Speaks Hindi without the network, by one of two routes:
 *  - the phone's own text-to-speech engine, but only with a Hindi voice that is installed on the
 *    device and does not need a connection;
 *  - the built-in Piper Hindi voice (run locally through sherpa-onnx) when the phone has none.
 */
class HindiSpeaker(private val context: Context, private val models: ModelManager, private val settings: SettingsStore) {
    private val lock = Mutex()
    private var system: TextToSpeech? = null
    private var systemReady = false
    private var bundled: OfflineTts? = null
    private var bundledId: String? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stopFlag = false

    private suspend fun systemEngine(): TextToSpeech? {
        system?.let { return if (systemReady) it else null }
        val ready = CompletableDeferred<Boolean>()
        val tts = withContext(Dispatchers.Main) { TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) } }
        system = tts
        systemReady = withTimeoutOrNull(5000) { ready.await() } ?: false
        return if (systemReady) tts else null
    }

    /** A Hindi voice of the phone's engine that is installed and works with the network off, if any. */
    private suspend fun offlineHindiVoice(tts: TextToSpeech): android.speech.tts.Voice? = withContext(Dispatchers.Default) {
        runCatching {
            tts.voices.orEmpty().filter { v ->
                v.locale.language == "hi" && !v.isNetworkConnectionRequired &&
                    v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
            }.maxByOrNull { it.quality }
        }.getOrNull()
    }

    private fun bundledVoiceId(preferred: String): String? {
        val installed = models.installed(ModelKind.TTS).map { it.first }
        return preferred.takeIf { it in installed } ?: installed.firstOrNull()
    }

    suspend fun status(): TtsStatus {
        val s = settings.get()
        val sys = systemEngine()?.let { offlineHindiVoice(it) } != null
        val b = bundledVoiceId(s.ttsVoiceId)
        val using = when (route(s.ttsEngine, sys, b != null)) {
            Route.SYSTEM -> "Phone's offline Hindi voice"
            Route.BUNDLED -> ModelCatalog.byId(b!!)?.title ?: "Built-in Hindi voice"
            Route.NONE -> "No offline Hindi voice available"
        }
        return TtsStatus(sys, b, using)
    }

    private enum class Route { SYSTEM, BUNDLED, NONE }

    private fun route(choice: TtsEngineChoice, systemOk: Boolean, bundledOk: Boolean): Route = when (choice) {
        TtsEngineChoice.SYSTEM -> if (systemOk) Route.SYSTEM else if (bundledOk) Route.BUNDLED else Route.NONE
        TtsEngineChoice.BUNDLED -> if (bundledOk) Route.BUNDLED else if (systemOk) Route.SYSTEM else Route.NONE
        TtsEngineChoice.AUTO -> if (systemOk) Route.SYSTEM else if (bundledOk) Route.BUNDLED else Route.NONE
    }

    /** Starts the voice ahead of the first answer; starting it takes up to a second. */
    suspend fun prepare() {
        lock.withLock {
            val s = settings.get()
            val sys = systemEngine()?.let { offlineHindiVoice(it) } != null
            val b = bundledVoiceId(s.ttsVoiceId)
            if (route(s.ttsEngine, sys, b != null) == Route.BUNDLED) withContext(Dispatchers.Default) { bundledEngine(b!!); EnglishInHindi.prepare() }
        }
    }

    /** Speaks [textHi] and returns when it has finished. @return false if no offline Hindi voice exists. */
    /** Which voice said the last answer and how long after it was asked the first sound came, for the app's record. */
    @Volatile var how: String = ""
        private set
    @Volatile private var askedAt = 0L
    private fun began(voice: String) { if (how.isEmpty()) how = "$voice voice, first sound after ${android.os.SystemClock.elapsedRealtime() - askedAt} ms" }

    suspend fun speak(textHi: String): Boolean = lock.withLock {
        if (textHi.isBlank()) return true
        stopFlag = false
        how = ""; askedAt = android.os.SystemClock.elapsedRealtime()
        val s = settings.get()
        val tts = systemEngine()
        val voice = tts?.let { offlineHindiVoice(it) }
        val bundledId = bundledVoiceId(s.ttsVoiceId)
        MicArbiter.speaking = true          // the wake-word listener must not listen to the assistant's own voice
        try {
            when (route(s.ttsEngine, voice != null, bundledId != null)) {
                Route.SYSTEM -> speakSystem(tts!!, voice!!, textHi)
                // A voice that fails must not leave the user in silence: the phone's own engine is tried next.
                Route.BUNDLED -> speakBundled(bundledId!!, textHi) || (tts != null && speakSystem(tts, voice, textHi))
                // No Hindi voice is installed anywhere: the phone's engine says it as well as it can.
                Route.NONE -> tts != null && speakSystem(tts, null, textHi)
            }
        } finally { MicArbiter.speaking = false }
    }

    private suspend fun speakSystem(tts: TextToSpeech, voice: android.speech.tts.Voice?, text: String): Boolean {
        val done = CompletableDeferred<Boolean>()
        val id = UUID.randomUUID().toString()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { began("the phone's") }
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(false) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) done.complete(false) }
        })
        runCatching { tts.language = Locale("hi", "IN") }
        if (voice != null) tts.voice = voice
        tts.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        // Long texts are split into sentences so the engine's input limit is never hit.
        val parts = text.split(Regex("(?<=[।.!?])\\s+")).filter { it.isNotBlank() }
        parts.forEachIndexed { i, p ->
            tts.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), if (i == parts.lastIndex) id else "$id-$i")
        }
        return withTimeoutOrNull(120_000) { done.await() } ?: false
    }

    private suspend fun speakBundled(id: String, text: String): Boolean = withContext(Dispatchers.Default) {
        val engine = bundledEngine(id) ?: return@withContext false
        val sr = engine.sampleRate()
        val at = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), sr * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setSessionId(AudioManager.AUDIO_SESSION_ID_GENERATE)
            .build()
        track = at
        try {
            var written = 0L
            at.play()
            // Sentence by sentence, so speech starts quickly instead of after the whole text is synthesised.
            // This voice says English words written in Latin letters badly and the same words in Devanagari well,
            // so they are rewritten for it; what is on the screen stays as it is.
            // Split at commas too: the first sound comes when the first piece is made, and a whole sentence took 1.2 s on the phone.
            for (sentence in EnglishInHindi.forVoice(text).split(Regex("(?<=[।.!?,])\\s+")).filter { it.isNotBlank() }) {
                if (stopFlag) break
                val audio = engine.generate(sentence, 0, 1.0f)
                if (audio.samples.isEmpty()) continue
                began("the bundled")
                written += at.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING).coerceAtLeast(0)
            }
            // Up to a second of speech is still waiting in the buffer when the last sentence has been handed over: it
            // is played to its end before the track is closed, or the end of the answer is cut off. The track is
            // stopped only afterwards. A stopped track reports its position as zero, so waiting on a stopped one
            // lasted the full limit: six silent seconds after every answer.
            if (!stopFlag) {
                var waited = 0
                var head = at.playbackHeadPosition.toLong()
                var stuck = 0
                val limit = ((written - head).coerceAtLeast(0) * 1000 / sr).toInt() + 600
                while (!stopFlag && head < written && waited < limit && stuck < 500) {
                    kotlinx.coroutines.delay(20); waited += 20
                    val now = at.playbackHeadPosition.toLong()
                    if (now == head) stuck += 20 else { stuck = 0; head = now }
                }
                kotlinx.coroutines.delay(60)
                runCatching { at.stop() }
                how += ", ${written * 1000 / sr} ms of speech, waited $waited ms for it to play out"
            }
            true
        } catch (e: Exception) {
            false
        } finally {
            runCatching { at.release() }
            track = null
        }
    }

    private fun bundledEngine(id: String): OfflineTts? {
        if (bundled != null && bundledId == id) return bundled
        bundled?.release(); bundled = null
        val spec = ModelCatalog.byId(id) ?: return null
        val root = models.dir(spec).listFiles { f -> f.isDirectory && f.name.startsWith("vits-piper") }?.firstOrNull() ?: return null
        val onnx = root.listFiles { f -> f.name.endsWith(".onnx") }?.firstOrNull() ?: return null
        val vits = OfflineTtsVitsModelConfig().apply {
            model = onnx.absolutePath
            tokens = File(root, "tokens.txt").absolutePath
            dataDir = File(root, "espeak-ng-data").absolutePath
        }
        val cfg = OfflineTtsConfig().apply { model = OfflineTtsModelConfig().apply { this.vits = vits; numThreads = 2 } }
        return runCatching { OfflineTts(null, cfg) }.getOrNull()?.also { bundled = it; bundledId = id }
    }

    fun stop() {
        stopFlag = true
        runCatching { system?.stop() }
        runCatching { track?.pause(); track?.flush() }
    }

    fun shutdown() {
        stop()
        runCatching { system?.shutdown() }; system = null; systemReady = false
        runCatching { bundled?.release() }; bundled = null
    }
}
