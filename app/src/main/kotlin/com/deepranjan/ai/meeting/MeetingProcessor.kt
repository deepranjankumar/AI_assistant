package com.deepranjan.ai.meeting

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.deepranjan.ai.App
import com.deepranjan.ai.AppGraph
import com.deepranjan.ai.core.device.DeviceTooHotException
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.llm.LlmUnavailableException
import com.deepranjan.ai.core.meeting.MeetingReport
import com.deepranjan.ai.core.meeting.MeetingSummarizer
import com.deepranjan.ai.core.meeting.SpeakerAssigner
import com.deepranjan.ai.core.meeting.TranscriptCodec
import com.deepranjan.ai.core.meeting.TranscriptSegment
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.data.ReportType
import com.deepranjan.ai.security.KeystoreCrypto
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime

/**
 * Turns a finished recording into a transcript and a report, in the background:
 * decrypt in five-minute windows (the whole recording is never held in memory or written to disk
 * unencrypted) -> find speech -> transcribe -> optionally label speakers -> summarise.
 *
 * Progress is saved after every window and again when the transcript is complete, so if Android
 * stops the work part-way the next attempt continues from there instead of starting over.
 */
class MeetingProcessor(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        val id = inputData.getLong("id", 0)
        val meeting = graph.repo.meeting(id) ?: return Result.failure()
        runCatching { setForeground(info("Preparing", 0)) }
        return try {
            process(graph, id)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceTooHotException) {
            graph.repo.setMeetingProgress(id, MeetingStatus.RECORDED, "Paused: the phone is too hot. It will continue automatically.")
            Result.retry()
        } catch (e: LlmUnavailableException) {
            // Transcript may exist; keep it and say what is missing.
            val m = graph.repo.meeting(id)
            graph.repo.setMeetingProgress(id, if (m?.transcript.isNullOrBlank()) MeetingStatus.RECORDED else MeetingStatus.FAILED, e.message ?: "A required model is not installed.")
            Result.failure()
        } catch (e: Exception) {
            graph.repo.setMeetingProgress(id, MeetingStatus.FAILED, "Processing failed: ${e.message ?: e.javaClass.simpleName}")
            Result.failure()
        } finally {
            runCatching { graph.ai.release() }
            if (meeting.id != 0L) Notifications.cancel(applicationContext, Notifications.ID_PROCESSING)
        }
    }

    private fun info(text: String, pct: Int) = ForegroundInfo(Notifications.ID_PROCESSING,
        Notifications.progress(applicationContext, "Preparing meeting report", text, pct), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    private suspend fun note(graph: AppGraph, id: Long, text: String, pct: Int) {
        graph.repo.setMeetingProgress(id, MeetingStatus.PROCESSING, text)
        runCatching { setForeground(info(text, pct)) }
    }

    private suspend fun process(graph: AppGraph, id: Long) {
        var m = graph.repo.meeting(id) ?: return
        val settings = graph.settings.get()

        // ---- 1. transcript (skipped when a previous attempt already produced it)
        if (m.transcript.isBlank()) {
            val path = m.audioPath ?: throw IllegalStateException("The recording file is missing")
            val file = File(path)
            if (!file.isFile) throw IllegalStateException("The recording file is missing")
            val totalSeconds = (m.durationMinutes * 60).coerceAtLeast(1)
            // Progress is saved after every window. If Android stops this work part-way (it limits how
            // long background work may run), the next attempt continues from the last finished window.
            val (doneSamples, saved) = graph.repo.meetingProgress(id)
            val segments = ArrayList(TranscriptCodec.decode(saved))
            val diarizer = if (settings.speakerLabels) Diarizer.create(graph.models) else null
            try {
                KeystoreCrypto.recordingInput(file.inputStream().buffered()).use { input ->
                    var offsetSamples = 0L
                    val windows = WindowReader(input)
                    if (doneSamples > 0) { windows.skip(doneSamples); offsetSamples = doneSamples }
                    while (true) {
                        val pcm = windows.next() ?: break
                        val offsetMs = offsetSamples * 1000 / Audio.SAMPLE_RATE
                        val donePct = ((offsetSamples / Audio.SAMPLE_RATE) * 80 / totalSeconds).toInt().coerceIn(0, 80)
                        note(graph, id, "Transcribing (${offsetMs / 60000} of ${m.durationMinutes} min)", donePct)
                        val heard = graph.ai.transcribeWindow(pcm, offsetMs) { _, _ -> }.segments
                        if (diarizer != null) graph.heat.check()      // speaker labelling is heavy work too
                        val turns = if (diarizer != null) runCatching { diarizer.process(pcm, offsetMs) }.getOrDefault(emptyList()) else emptyList()
                        segments += SpeakerAssigner.assign(heard, turns)
                        offsetSamples += pcm.size
                        graph.repo.setMeetingTranscriptionProgress(id, offsetSamples, TranscriptCodec.encode(segments))
                    }
                }
            } finally {
                diarizer?.close()
            }
            if (segments.isEmpty()) {
                graph.repo.saveMeeting(m.copy(status = MeetingStatus.FAILED), "No speech was recognised in the recording.")
                return
            }
            val transcript = SpeakerAssigner.render(segments)
            m = m.copy(transcript = transcript)
            graph.repo.saveMeeting(m.copy(status = MeetingStatus.PROCESSING), "Transcript ready. Writing the report.")
        }

        // ---- 2. report
        note(graph, id, "Writing the report", 85)
        val report: MeetingReport = graph.ai.withLlm("Writing meeting report") { llm ->
            MeetingSummarizer(llm).summarize(m.transcript, m.start)
        }
        val now = LocalDateTime.now()
        val keepAudio = settings.keepRecordings
        if (!keepAudio) m.audioPath?.let { File(it).delete() }
        graph.repo.saveMeeting(m.copy(status = MeetingStatus.COMPLETED, reportJson = report.toJson(), audioPath = if (keepAudio) m.audioPath else null), "")
        graph.repo.saveReport(ReportType.MEETING, m.start.toLocalDate(), m.title, report.english(m.title, m.start, m.durationMinutes, m.attendees), refId = m.id, now = now)
        Notifications.post(applicationContext, Notifications.ID_MEETING_READY + (id % 100).toInt(),
            Notifications.base(applicationContext, Notifications.CH_BRIEFING, "Meeting report ready", m.title, "meeting/$id", 50 + (id % 100).toInt()).build())
    }

    /** Reads the decrypted recording in windows of about five minutes, each ending at a quiet moment. */
    private class WindowReader(private val input: InputStream) {
        private var carry = FloatArray(0)
        private var eof = false
        private val target = 300 * Audio.SAMPLE_RATE
        private val search = 10 * Audio.SAMPLE_RATE

        /** Discards audio that an earlier attempt already transcribed. */
        fun skip(samples: Long) {
            var left = samples * 2
            val buf = ByteArray(1 shl 16)
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) { eof = true; break }
                left -= n
            }
        }

        fun next(): FloatArray? {
            if (eof && carry.isEmpty()) return null
            val want = target + search
            val buf = ByteArray(1 shl 16)
            val acc = java.io.ByteArrayOutputStream()
            var have = carry.size
            while (!eof && have < want) {
                val n = input.read(buf)
                if (n < 0) { eof = true; break }
                acc.write(buf, 0, n - n % 2)
                have += n / 2
            }
            val all = carry + Audio.pcm16ToFloat(acc.toByteArray())
            if (eof || all.size <= target) { carry = FloatArray(0); return all.takeIf { it.isNotEmpty() } }
            // Cut at the quietest 200 ms within the last ten seconds so no word is split.
            val window = Audio.SAMPLE_RATE / 5
            var best = target; var bestE = Float.MAX_VALUE
            var p = target - search
            while (p + window <= all.size && p <= target + search - window) {
                val e = Audio.rms(all, p, p + window)
                if (e < bestE) { bestE = e; best = p + window / 2 }
                p += window / 2
            }
            carry = all.copyOfRange(best, all.size)
            return all.copyOfRange(0, best)
        }
    }

    companion object {
        fun enqueue(context: Context, meetingId: Long) {
            val req = OneTimeWorkRequestBuilder<MeetingProcessor>().setInputData(workDataOf("id" to meetingId)).addTag("meeting").build()
            WorkManager.getInstance(context).enqueueUniqueWork("meeting-$meetingId", ExistingWorkPolicy.KEEP, req)
        }

        fun batteryPercent(context: Context): Int =
            context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }
}
