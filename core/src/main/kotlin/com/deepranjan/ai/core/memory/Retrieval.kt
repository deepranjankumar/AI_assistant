package com.deepranjan.ai.core.memory

import com.deepranjan.ai.core.assistant.TextMatch
import com.deepranjan.ai.core.model.Decision
import com.deepranjan.ai.core.model.Goal
import com.deepranjan.ai.core.model.Meeting
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.core.model.Project
import com.deepranjan.ai.core.model.Task
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.ln
import kotlin.math.sqrt

object Vectors {
    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat()
        if (n == 0f) return v
        return FloatArray(v.size) { v[it] / n }
    }

    /** Cosine similarity for unit vectors. */
    fun dot(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun toBytes(v: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { bb.putFloat(it) }
        return bb.array()
    }

    fun fromBytes(b: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.size / 4) { bb.getFloat() }
    }
}

/** Something searchable: its text and, when an embedding model is installed, its vector. */
data class Indexed<T>(val item: T, val text: String, val vector: FloatArray?)

data class Hit<T>(val item: T, val score: Double, val semantic: Double, val keyword: Double)

/**
 * Local retrieval over the user's records. Exact search over unit vectors (a personal store holds
 * thousands of items, not millions, so no approximate index is needed), blended with keyword
 * overlap so names and numbers that embeddings blur still match.
 */
object HybridRetriever {

    fun <T> search(
        queryText: String,
        queryVector: FloatArray?,
        items: List<Indexed<T>>,
        k: Int = 6,
        minScore: Double = DEFAULT_MIN_SCORE
    ): List<Hit<T>> {
        if (items.isEmpty()) return emptyList()
        val qTokens = TextMatch.tokens(queryText)
        // Inverse document frequency so rare words (names, amounts) count for more than common ones.
        val df = HashMap<String, Int>()
        val docTokens = items.map { TextMatch.tokens(it.text).also { ts -> ts.forEach { t -> df.merge(t, 1, Int::plus) } } }
        val n = items.size.toDouble()
        fun idf(t: String) = ln(1.0 + (n - (df[t] ?: 0) + 0.5) / ((df[t] ?: 0) + 0.5))
        val qWeight = qTokens.sumOf { idf(it) }.takeIf { it > 0 } ?: 1.0

        val scored = items.mapIndexed { i, it ->
            val kw = if (qTokens.isEmpty()) 0.0 else qTokens.filter { t -> t in docTokens[i] }.sumOf { t -> idf(t) } / qWeight
            val sem = if (queryVector != null && it.vector != null) rescale(Vectors.dot(queryVector, it.vector).toDouble()) else -1.0
            val score = if (sem >= 0) SEMANTIC_WEIGHT * sem + (1 - SEMANTIC_WEIGHT) * kw else kw * KEYWORD_ONLY_SCALE
            Hit(it.item, score, maxOf(sem, 0.0), kw)
        }.filter { it.score >= minScore }.sortedByDescending { it.score }
        // Drop the long tail: anything far behind the best match is noise, not a second answer.
        val top = scored.firstOrNull()?.score ?: return emptyList()
        return scored.filter { it.score >= top * RELATIVE_CUTOFF }.take(k)
    }

    /**
     * Embedding models do not use the whole 0..1 range: with EmbeddingGemma, unrelated texts still
     * score around 0.6-0.7 and a correct match around 0.76-0.9 (measured in tools/model-eval/eval_embed.py).
     * The raw cosine is stretched over that band so "unrelated" lands near 0 and "right" near 1.
     */
    fun rescale(cosine: Double): Double = ((cosine - SEMANTIC_FLOOR) / (SEMANTIC_CEILING - SEMANTIC_FLOOR)).coerceIn(0.0, 1.0)

    const val SEMANTIC_FLOOR = 0.62
    const val SEMANTIC_CEILING = 0.90
    const val SEMANTIC_WEIGHT = 0.7
    const val KEYWORD_ONLY_SCALE = 0.8
    const val DEFAULT_MIN_SCORE = 0.30
    const val RELATIVE_CUTOFF = 0.6
}

/**
 * Builds the "saved information" block handed to the model for questions and decision support.
 * Only real records go in, each tagged with where it came from, within a token budget.
 */
object ContextBuilder {

    fun build(
        now: LocalDateTime,
        memories: List<Hit<MemoryItem>>,
        tasks: List<Task>,
        meetings: List<Meeting>,
        goals: List<Goal>,
        decisions: List<Decision>,
        projects: List<Project>,
        maxTokens: Int,
        countTokens: (String) -> Int
    ): String {
        val today = now.toLocalDate()
        val sections = ArrayList<String>()
        val projectName = projects.associate { it.id to it.name }

        if (memories.isNotEmpty()) sections += "Remembered facts:\n" + memories.joinToString("\n") { h ->
            val m = h.item
            "- ${m.text} [${m.kind.label}; ${if (m.confirmed) "confirmed" else "unconfirmed"}; saved ${m.updatedAt.toLocalDate()}]"
        }
        val open = tasks.filter { it.isOpen }.sortedBy { it.due ?: LocalDateTime.MAX }
        if (open.isNotEmpty()) sections += "Open tasks:\n" + open.take(25).joinToString("\n") { t ->
            buildString {
                append("- ${t.title}")
                t.due?.let { append(" | due ${describe(it.toLocalDate(), today)}${if (t.dueHasTime) " %02d:%02d".format(it.hour, it.minute) else ""}") }
                t.plannedFor?.let { append(" | planned ${describe(it, today)}") }
                if (t.isCommitment) append(" | commitment${if (t.committedTo.isNotBlank()) " to ${t.committedTo}" else ""}")
                t.projectId?.let { pid -> projectName[pid]?.let { append(" | project $it") } }
            }
        }
        val upcoming = meetings.filter { !it.start.toLocalDate().isBefore(today.minusDays(7)) }.sortedBy { it.start }
        if (upcoming.isNotEmpty()) sections += "Meetings:\n" + upcoming.take(15).joinToString("\n") { m ->
            "- ${m.title} | ${describe(m.start.toLocalDate(), today)} %02d:%02d".format(m.start.hour, m.start.minute) +
                (if (m.attendees.isNotBlank()) " | with ${m.attendees}" else "")
        }
        val activeGoals = goals.filter { it.active }
        if (activeGoals.isNotEmpty()) sections += "Goals:\n" + activeGoals.take(10).joinToString("\n") { g ->
            "- ${g.title} [${g.horizon.label}${g.targetDate?.let { "; target $it" } ?: ""}; ${g.progressPercent}% done]"
        }
        if (decisions.isNotEmpty()) sections += "Decisions:\n" + decisions.sortedByDescending { it.decidedAt }.take(10).joinToString("\n") { d ->
            "- ${d.title} [${d.decidedAt.toLocalDate()}; ${d.source.label.lowercase()}]"
        }
        if (sections.isEmpty()) return "(nothing is saved yet)"

        // Keep whole sections in order of usefulness; trim the last one line by line if needed.
        val out = StringBuilder()
        for (s in sections) {
            if (countTokens(out.toString() + s) <= maxTokens) { out.append(s).append("\n\n"); continue }
            for (line in s.lines()) {
                if (countTokens(out.toString() + line) > maxTokens) break
                out.append(line).append('\n')
            }
            break
        }
        return out.toString().trim().ifEmpty { "(nothing is saved yet)" }
    }

    private fun describe(d: LocalDate, today: LocalDate): String = when (d.toEpochDay() - today.toEpochDay()) {
        0L -> "today ($d)"
        1L -> "tomorrow ($d)"
        -1L -> "yesterday ($d)"
        else -> "$d (${d.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }})"
    }
}
