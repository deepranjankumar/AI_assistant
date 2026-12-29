package com.deepranjan.ai.meeting

import com.deepranjan.ai.ai.ModelCatalog
import com.deepranjan.ai.ai.ModelManager
import com.deepranjan.ai.core.meeting.SpeakerTurn
import com.deepranjan.ai.core.memory.Vectors
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.Closeable
import java.io.File

/**
 * Optional "who spoke when". A long recording is processed window by window; speakers found in
 * each window are matched to speakers already seen by comparing voice embeddings, so "Speaker 1"
 * stays the same person across the meeting. It is a best effort: similar voices, people talking
 * over each other and short interjections are often labelled wrongly.
 */
class Diarizer private constructor(private val engine: OfflineSpeakerDiarization, private val embedder: SpeakerEmbeddingExtractor) : Closeable {
    private val known = ArrayList<FloatArray>()        // one averaged voice embedding per speaker seen so far

    /** @param offsetMs position of this window in the whole recording. */
    fun process(pcm: FloatArray, offsetMs: Long): List<SpeakerTurn> {
        val segs = engine.process(pcm)
        if (segs.isEmpty()) return emptyList()
        // Voice embedding per local speaker, from that speaker's longest stretches in this window.
        val local = segs.groupBy { it.speaker }
        val map = HashMap<Int, Int>()
        for ((spk, list) in local) {
            val stream = embedder.createStream()
            var fed = 0
            for (s in list.sortedByDescending { it.end - it.start }.take(4)) {
                val a = (s.start * SAMPLE_RATE).toInt().coerceIn(0, pcm.size)
                val b = (s.end * SAMPLE_RATE).toInt().coerceIn(a, pcm.size)
                if (b - a < SAMPLE_RATE / 2) continue
                stream.acceptWaveform(pcm.copyOfRange(a, b), SAMPLE_RATE)
                fed += b - a
            }
            if (fed < SAMPLE_RATE) { map[spk] = -1; stream.release(); continue }      // too little speech to recognise a voice
            stream.inputFinished()
            val v = Vectors.normalize(embedder.compute(stream))
            stream.release()
            var best = -1; var bestSim = MATCH_THRESHOLD
            known.forEachIndexed { i, k -> val sim = Vectors.dot(v, k); if (sim > bestSim) { best = i; bestSim = sim } }
            if (best >= 0) {
                known[best] = Vectors.normalize(FloatArray(v.size) { known[best][it] * 0.8f + v[it] * 0.2f })
                map[spk] = best
            } else {
                known += v
                map[spk] = known.size - 1
            }
        }
        return segs.map { SpeakerTurn(offsetMs + (it.start * 1000).toLong(), offsetMs + (it.end * 1000).toLong(), map[it.speaker] ?: -1) }
    }

    override fun close() {
        runCatching { engine.release() }
        runCatching { embedder.release() }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MATCH_THRESHOLD = 0.5f

        /** Null when the optional speaker models are not installed. */
        fun create(models: ModelManager, threads: Int = 2): Diarizer? {
            val spec = ModelCatalog.byId("speaker-diar") ?: return null
            if (!models.isInstalled(spec)) return null
            val dir = models.dir(spec)
            val seg = File(dir, "sherpa-onnx-pyannote-segmentation-3-0/model.onnx")
            val emb = File(dir, "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
            if (!seg.isFile || !emb.isFile) return null
            return runCatching {
                val embCfg = SpeakerEmbeddingExtractorConfig(emb.absolutePath, threads, false, "cpu")
                val cfg = OfflineSpeakerDiarizationConfig().apply {
                    segmentation = OfflineSpeakerSegmentationModelConfig().apply {
                        pyannote = OfflineSpeakerSegmentationPyannoteModelConfig().apply { model = seg.absolutePath }
                        numThreads = threads
                    }
                    embedding = embCfg
                    clustering = FastClusteringConfig().apply { numClusters = -1; threshold = 0.5f }
                    minDurationOn = 0.3f
                    minDurationOff = 0.5f
                }
                Diarizer(OfflineSpeakerDiarization(null, cfg), SpeakerEmbeddingExtractor(null, embCfg))
            }.getOrNull()
        }
    }
}
