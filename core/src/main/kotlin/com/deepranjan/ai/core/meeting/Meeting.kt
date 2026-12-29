package com.deepranjan.ai.core.meeting

import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.objList
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.JsonTools.strList
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.core.nlp.DateTimeParser
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One recognised stretch of speech. Times are milliseconds from the start of the recording. */
data class TranscriptSegment(val startMs: Long, val endMs: Long, val text: String, val speaker: Int = -1)

/** A stretch of audio attributed to one speaker by diarization. */
data class SpeakerTurn(val startMs: Long, val endMs: Long, val speaker: Int)

/** Compact text form of transcript segments, for saving progress part-way through a long recording. */
object TranscriptCodec {
    fun encode(segments: List<TranscriptSegment>): String =
        segments.joinToString("\n") { "${it.startMs}\t${it.endMs}\t${it.speaker}\t${it.text.replace('\n', ' ').replace('\t', ' ')}" }

    fun decode(text: String): List<TranscriptSegment> = text.lines().mapNotNull { line ->
        val p = line.split('\t', limit = 4)
        if (p.size < 4) null
        else TranscriptSegment(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: return@mapNotNull null, p[3], p[2].toIntOrNull() ?: -1)
    }
}

object SpeakerAssigner {
    /** Gives each transcript segment the speaker whose turn overlaps it most. Unmatched segments keep -1. */
    fun assign(segments: List<TranscriptSegment>, turns: List<SpeakerTurn>): List<TranscriptSegment> {
        if (turns.isEmpty()) return segments
        return segments.map { s ->
            var best = -1; var bestOverlap = 0L
            val bySpeaker = HashMap<Int, Long>()
            for (t in turns) {
                val o = minOf(s.endMs, t.endMs) - maxOf(s.startMs, t.startMs)
                if (o > 0) bySpeaker.merge(t.speaker, o, Long::plus)
            }
            for ((sp, o) in bySpeaker) if (o > bestOverlap) { best = sp; bestOverlap = o }
            s.copy(speaker = best)
        }
    }

    /** Transcript text with speaker labels, merging consecutive segments from the same speaker. */
    fun render(segments: List<TranscriptSegment>): String {
        val sb = StringBuilder()
        var last = Int.MIN_VALUE
        val anySpeaker = segments.any { it.speaker >= 0 }
        for (s in segments) {
            val text = s.text.trim()
            if (text.isEmpty()) continue
            if (!anySpeaker) { sb.append(text).append('\n'); continue }
            if (s.speaker != last) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(if (s.speaker >= 0) "Speaker ${s.speaker + 1}: " else "Speaker ?: ")
                last = s.speaker
            } else sb.append(' ')
            sb.append(text)
        }
        return sb.toString().trim()
    }
}

@Serializable
data class ActionItem(val task: String, val owner: String = "Not stated", val deadline: String = "Not stated")

@Serializable
data class MeetingReport(
    val objective: String = "",
    val summary: String = "",
    val decisions: List<String> = emptyList(),
    val actionItems: List<ActionItem> = emptyList(),
    val risks: List<String> = emptyList(),
    val followUp: List<String> = emptyList(),
    /** How the report was produced, shown at the bottom so the reader knows what to trust. */
    val provenance: String = ""
) {
    val responsiblePersons: List<String>
        get() = actionItems.map { it.owner }.filter { it.isNotBlank() && !it.equals("Not stated", true) }.distinct()

    val deadlines: List<String>
        get() = actionItems.filter { !it.deadline.equals("Not stated", true) && it.deadline.isNotBlank() }.map { "${it.task}: ${it.deadline}" }

    fun toJson(): String = JsonTools.json.encodeToString(this)

    fun english(title: String, start: LocalDateTime, durationMinutes: Int, attendees: String): String = buildString {
        appendLine("MEETING REPORT")
        appendLine(title)
        appendLine("${start.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH))} ($durationMinutes min)")
        if (attendees.isNotBlank()) appendLine("Attendees: $attendees")
        appendLine()
        appendLine("Meeting Objective:")
        appendLine("  ${objective.ifBlank { "Not stated in the recording." }}")
        appendLine()
        appendLine("Discussion Summary:")
        appendLine("  ${summary.ifBlank { "No summary available." }}")
        list("Important Decisions:", decisions)
        appendLine()
        appendLine("Action Items:")
        if (actionItems.isEmpty()) appendLine("  None recorded.")
        actionItems.forEachIndexed { i, a -> appendLine("  ${i + 1}. ${a.task} - Owner: ${a.owner}; Deadline: ${a.deadline}") }
        list("Responsible Persons:", responsiblePersons)
        list("Deadlines:", deadlines)
        list("Risks:", risks)
        list("Follow-up Required:", followUp)
        if (provenance.isNotBlank()) { appendLine(); appendLine(provenance) }
    }.trimEnd()

    private fun StringBuilder.list(title: String, items: List<String>) {
        appendLine()
        appendLine(title)
        if (items.isEmpty()) appendLine("  None recorded.") else items.forEach { appendLine("  - $it") }
    }

    companion object {
        fun fromJson(s: String): MeetingReport? = try { JsonTools.json.decodeFromString<MeetingReport>(s) } catch (_: Exception) { null }

        fun fromModelOutput(text: String): MeetingReport? {
            val o = JsonTools.firstObject(text) ?: return null
            return MeetingReport(
                objective = o.str("objective"),
                summary = o.str("summary"),
                decisions = o.strList("decisions"),
                actionItems = parseActions(o.objList("action_items")),
                risks = o.strList("risks"),
                followUp = o.strList("follow_up")
            )
        }

        internal fun parseActions(list: List<kotlinx.serialization.json.JsonObject>): List<ActionItem> = list.mapNotNull { a ->
            val task = a.str("task")
            if (task.isEmpty() || JsonTools.isPlaceholder(task)) null
            else ActionItem(task, a.str("owner").ifEmpty { "Not stated" }, a.str("deadline").ifEmpty { "Not stated" })
        }
    }
}

/** A deadline as spoken in a meeting ("Friday", "5 January"), resolved to a date when possible. */
fun ActionItem.deadlineDate(meetingTime: LocalDateTime): LocalDate? =
    if (deadline.equals("Not stated", true)) null else DateTimeParser.parse(deadline, meetingTime).date

/**
 * Produces a [MeetingReport] from a transcript with the local model.
 *
 * A phone-sized context window cannot hold a long meeting, so long transcripts are processed in
 * parts: notes are taken from each part, then the report is written from the combined notes.
 */
class MeetingSummarizer(private val llm: LlmEngine) {

    suspend fun summarize(transcript: String, meetingTime: LocalDateTime, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): MeetingReport {
        val clean = transcript.trim()
        require(clean.isNotEmpty()) { "The transcript is empty" }

        // Leave room for the instructions and for the answer.
        val budget = (llm.contextSize - REPORT_TOKENS - PROMPT_OVERHEAD).coerceAtLeast(600)
        if (llm.countTokens(clean) <= budget) {
            onProgress(0, 1)
            val r = llm.generate(LlmRequest(
                listOf(LlmMessage.system(Prompts.meetingReportSystem(meetingTime, fromNotes = false)), LlmMessage.user("Transcript:\n$clean")),
                maxTokens = REPORT_TOKENS, temperature = 0.2f, jsonSchema = Prompts.meetingReportSchema))
            onProgress(1, 1)
            return (MeetingReport.fromModelOutput(r.text) ?: throw IllegalStateException("The model did not return a readable report"))
                .copy(provenance = PROVENANCE)
        }

        val chunkBudget = (llm.contextSize - NOTES_TOKENS - PROMPT_OVERHEAD).coerceAtLeast(500)
        val chunks = TranscriptChunker.split(clean, chunkBudget, llm::countTokens)
        val notes = ArrayList<String>()
        chunks.forEachIndexed { i, chunk ->
            onProgress(i, chunks.size + 1)
            val r = llm.generate(LlmRequest(
                listOf(LlmMessage.system(Prompts.meetingNotesSystem(meetingTime, i + 1, chunks.size)), LlmMessage.user("Transcript part ${i + 1}:\n$chunk")),
                maxTokens = NOTES_TOKENS, temperature = 0.2f, jsonSchema = Prompts.meetingNotesSchema))
            JsonTools.firstObject(r.text)?.let { o ->
                notes += buildString {
                    appendLine("PART ${i + 1}")
                    o.strList("points").forEach { appendLine("Point: $it") }
                    o.strList("decisions").forEach { appendLine("Decision: $it") }
                    MeetingReport.parseActions(o.objList("action_items")).forEach { appendLine("Action: ${it.task} | Owner: ${it.owner} | Deadline: ${it.deadline}") }
                    o.strList("risks").forEach { appendLine("Risk: $it") }
                }
            }
        }
        check(notes.isNotEmpty()) { "The model did not return readable notes for any part of the meeting" }
        onProgress(chunks.size, chunks.size + 1)
        var combined = notes.joinToString("\n")
        // If even the notes overflow, keep the earliest and latest parts, which carry the objective and the conclusions.
        while (llm.countTokens(combined) > budget && notes.size > 2) {
            notes.removeAt(notes.size / 2)
            combined = notes.joinToString("\n")
        }
        val r = llm.generate(LlmRequest(
            listOf(LlmMessage.system(Prompts.meetingReportSystem(meetingTime, fromNotes = true)), LlmMessage.user("Notes:\n$combined")),
            maxTokens = REPORT_TOKENS, temperature = 0.2f, jsonSchema = Prompts.meetingReportSchema))
        onProgress(chunks.size + 1, chunks.size + 1)
        return (MeetingReport.fromModelOutput(r.text) ?: throw IllegalStateException("The model did not return a readable report"))
            .copy(provenance = "$PROVENANCE The recording was long and was summarised in ${chunks.size} parts.")
    }

    companion object {
        const val REPORT_TOKENS = 900
        const val NOTES_TOKENS = 500
        const val PROMPT_OVERHEAD = 350
        const val PROVENANCE =
            "Generated on this device from an automatic transcript. Names, numbers and dates can be misheard; check them against the recording."
    }
}

object TranscriptChunker {
    /** Splits on line boundaries (falling back to sentences) so each part fits in [maxTokens]. */
    fun split(text: String, maxTokens: Int, countTokens: (String) -> Int): List<String> {
        val units = text.lines().flatMap { line ->
            if (countTokens(line) <= maxTokens) listOf(line)
            else line.split(Regex("(?<=[.!?।])\\s+")).flatMap { s -> if (countTokens(s) <= maxTokens) listOf(s) else s.chunked(maxTokens * 2) }
        }.filter { it.isNotBlank() }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var curTokens = 0
        for (u in units) {
            val n = countTokens(u) + 1
            if (curTokens + n > maxTokens && cur.isNotEmpty()) { out += cur.toString().trim(); cur.clear(); curTokens = 0 }
            cur.append(u).append('\n'); curTokens += n
        }
        if (cur.isNotBlank()) out += cur.toString().trim()
        return out
    }
}
