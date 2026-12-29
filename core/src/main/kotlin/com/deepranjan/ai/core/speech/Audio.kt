package com.deepranjan.ai.core.speech

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Audio helpers. Everything in the app is 16 kHz, mono, 16-bit PCM: what the speech model expects. */
object Audio {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2

    fun pcm16ToFloat(bytes: ByteArray, length: Int = bytes.size): FloatArray {
        val bb = ByteBuffer.wrap(bytes, 0, length - length % 2).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(length / 2) { bb.getShort() / 32768f }
    }

    fun floatToPcm16(samples: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        return bb.array()
    }

    /** Root-mean-square level 0..1, used for the recording level meter and for end-of-speech detection. */
    fun rms(samples: ShortArray, n: Int): Float {
        if (n <= 0) return 0f
        var sum = 0.0
        for (i in 0 until n) { val v = samples[i] / 32768.0; sum += v * v }
        return sqrt(sum / n).toFloat()
    }

    fun rms(samples: FloatArray, from: Int, to: Int): Float {
        if (to <= from) return 0f
        var sum = 0.0
        for (i in from until to) sum += samples[i] * samples[i]
        return sqrt(sum / (to - from)).toFloat()
    }

    /** Writes a 44-byte WAV header for 16 kHz mono 16-bit audio of [dataBytes] bytes. */
    fun writeWavHeader(out: OutputStream, dataBytes: Long) {
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt((36 + dataBytes).toInt()); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(SAMPLE_RATE); bb.putInt(BYTES_PER_SECOND); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(dataBytes.toInt())
        out.write(bb.array())
    }

    /** Reads a 16-bit PCM WAV file. Only 16 kHz mono is accepted, so nothing is silently resampled wrongly. */
    fun readWav(file: File): FloatArray = file.inputStream().buffered().use(::readWav)

    fun readWav(input: InputStream): FloatArray {
        val d = DataInputStream(input)
        val header = ByteArray(12).also(d::readFully)
        require(String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WAVE") { "Not a WAV file" }
        var channels = 0; var rate = 0; var bits = 0
        while (true) {
            val h = ByteArray(8).also(d::readFully)
            val id = String(h, 0, 4)
            val size = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "fmt ") {
                val f = ByteArray(size).also(d::readFully)
                val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                bb.short; channels = bb.short.toInt(); rate = bb.int; bb.int; bb.short; bits = bb.short.toInt()
            } else if (id == "data") {
                require(channels == 1 && rate == SAMPLE_RATE && bits == 16) { "Expected 16 kHz mono 16-bit WAV, got $rate Hz, $channels channel(s), $bits bit" }
                val data = if (size > 0) ByteArray(size).also(d::readFully) else d.readBytes()
                return pcm16ToFloat(data)
            } else {
                d.skipBytes(size + (size and 1))
            }
        }
    }
}

/** A stretch of a recording, in samples: [start, end). */
data class SampleRange(val start: Int, val end: Int) {
    val length: Int get() = end - start
}

/**
 * Turns detected speech regions into the pieces handed to the recogniser, one at a time.
 *
 * Each piece is one utterance of at most [maxSeconds]. The limit is deliberately short: the
 * recogniser can only write about 220 tokens per piece, which Hindi in Devanagari reaches after
 * roughly 15-20 seconds of speech, and Hindi-tuned models stop after the first sentence they hear.
 * Regions closer together than [joinGapSeconds] are joined, and an over-long region is cut at
 * its quietest moment rather than in the middle of a word.
 */
object ChunkPlanner {

    fun plan(
        pcm: FloatArray,
        speech: List<SampleRange>,
        maxSeconds: Int = 12,
        joinGapSeconds: Float = 0.15f,
        minSeconds: Float = 0.25f
    ): List<SampleRange> {
        val max = maxSeconds * Audio.SAMPLE_RATE
        val joinGap = (joinGapSeconds * Audio.SAMPLE_RATE).toInt()
        val min = (minSeconds * Audio.SAMPLE_RATE).toInt()
        val out = ArrayList<SampleRange>()
        var cur: SampleRange? = null
        fun flush() { cur?.let { if (it.length >= min) out += it }; cur = null }

        for (raw in speech.sortedBy { it.start }) {
            val r = SampleRange(raw.start.coerceIn(0, pcm.size), raw.end.coerceIn(0, pcm.size))
            if (r.length <= 0) continue
            for (piece in split(pcm, r, max)) {
                val c = cur
                if (c != null && piece.start - c.end <= joinGap && piece.end - c.start <= max) cur = SampleRange(c.start, piece.end)
                else { flush(); cur = piece }
            }
        }
        flush()
        return out
    }

    /** Fallback when no voice-activity model is available: speech is found by loudness alone. */
    fun planByEnergy(pcm: FloatArray, maxSeconds: Int = 12): List<SampleRange> = plan(pcm, EnergyVad.segments(pcm), maxSeconds)

    private fun split(pcm: FloatArray, r: SampleRange, max: Int): List<SampleRange> {
        if (r.length <= max) return listOf(r)
        val out = ArrayList<SampleRange>()
        val window = Audio.SAMPLE_RATE / 5                // 200 ms
        val search = 5 * Audio.SAMPLE_RATE                // look for a pause in the last 5 s
        var start = r.start
        while (r.end - start > max) {
            val hi = start + max
            var best = hi - window; var bestE = Float.MAX_VALUE
            var p = hi - search
            while (p + window <= hi) {
                val e = Audio.rms(pcm, p, p + window)
                if (e < bestE) { bestE = e; best = p }
                p += window / 2
            }
            val cut = best + window / 2
            out += SampleRange(start, cut)
            start = cut
        }
        if (r.end > start) out += SampleRange(start, r.end)
        return out
    }
}

/**
 * Loudness-based speech detector: a stand-in for the neural voice-activity model when that file is
 * not installed. It adapts to the room's noise floor, but unlike the neural model it cannot tell
 * speech from other loud sounds.
 */
object EnergyVad {
    fun segments(pcm: FloatArray, frameMs: Int = 30, hangoverMs: Int = 350, minSpeechMs: Int = 200): List<SampleRange> {
        val frame = Audio.SAMPLE_RATE * frameMs / 1000
        val n = pcm.size / frame
        if (n == 0) return emptyList()
        val level = FloatArray(n) { Audio.rms(pcm, it * frame, (it + 1) * frame) }
        // Noise floor: the quiet tenth of the recording. Speech must stand clearly above it.
        val floor = level.sortedArray()[n / 10]
        val threshold = maxOf(0.004f, floor * 3.5f)
        val hangover = hangoverMs / frameMs
        val out = ArrayList<SampleRange>()
        var start = -1; var quiet = 0
        for (i in 0 until n) {
            if (level[i] >= threshold) {
                if (start < 0) start = i
                quiet = 0
            } else if (start >= 0 && ++quiet > hangover) {
                out += SampleRange(start * frame, (i - quiet + 1) * frame)
                start = -1; quiet = 0
            }
        }
        if (start >= 0) out += SampleRange(start * frame, (n - quiet) * frame)
        val pad = Audio.SAMPLE_RATE / 10
        return out.filter { it.length >= Audio.SAMPLE_RATE * minSpeechMs / 1000 }
            .map { SampleRange(maxOf(0, it.start - pad), minOf(pcm.size, it.end + pad)) }
    }
}
