package com.deepranjan.ai.ai

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.Closeable
import java.io.File

/**
 * The small streaming speech model (a Zipformer transducer run by sherpa-onnx). It was built for
 * phones with few fast cores: a spoken request is written in a fraction of a second, where Whisper
 * needs several. It writes Hindi script only, English words included ("टॉर्च", "मीटिंग").
 */
class StreamingStt private constructor(private val recognizer: OnlineRecognizer) : Closeable {
    private var closed = false

    /** What was said in [pcm] (16 kHz mono, -1..1). */
    @Synchronized fun transcribe(pcm: FloatArray): String {
        check(!closed) { "Speech model has been unloaded" }
        val stream = recognizer.createStream("")
        try {
            stream.acceptWaveform(pcm, SAMPLE_RATE)
            stream.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)       // lets the last word through
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            return recognizer.getResult(stream).text.replace(LANGUAGE_TAG, "").replace(Regex("\\s+"), " ").trim()
        } finally { stream.release() }
    }

    @Synchronized override fun close() { if (!closed) { closed = true; recognizer.release() } }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val ENCODER = "lekhan-hi-encoder.int8.onnx"
        const val DECODER = "lekhan-hi-decoder.int8.onnx"
        const val JOINER = "lekhan-hi-joiner.int8.onnx"
        const val TOKENS = "lekhan-hi-tokens.txt"
        private val LANGUAGE_TAG = Regex("<(hi|ta|te|ur)>")

        fun load(dir: File, threads: Int): StreamingStt {
            for (f in listOf(ENCODER, DECODER, JOINER, TOKENS)) require(File(dir, f).isFile) { "Speech model file not found: $f" }
            val model = OnlineModelConfig().apply {
                transducer = OnlineTransducerModelConfig().apply { encoder = File(dir, ENCODER).path; decoder = File(dir, DECODER).path; joiner = File(dir, JOINER).path }
                tokens = File(dir, TOKENS).path
                numThreads = threads
                provider = "cpu"
            }
            val config = OnlineRecognizerConfig().apply {
                featConfig = FeatureConfig().apply { sampleRate = SAMPLE_RATE; featureDim = 80 }
                modelConfig = model
                enableEndpoint = false
                decodingMethod = "greedy_search"
            }
            return StreamingStt(OnlineRecognizer(null, config))
        }
    }
}
