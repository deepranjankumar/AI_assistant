package com.deepranjan.ai.meeting

import com.deepranjan.ai.voice.MicArbiter
import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.deepranjan.ai.App
import com.deepranjan.ai.R
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.security.KeystoreCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.LocalDateTime

data class RecordingState(val meetingId: Long = 0, val recording: Boolean = false, val seconds: Int = 0, val level: Float = 0f, val error: String? = null)

/**
 * Records a meeting. It only ever starts from the user tapping "Record" and confirming that the
 * participants know; while it runs there is a permanent notification (and the system's own
 * microphone indicator), and audio is encrypted as it is written.
 */
class MeetingRecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var stopRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopRequested = true; return START_NOT_STICKY }
            ACTION_START -> {
                val meetingId = intent.getLongExtra(EXTRA_MEETING_ID, 0)
                if (meetingId == 0L || job?.isActive == true) return START_NOT_STICKY
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    _state.value = RecordingState(error = "Microphone permission is missing")
                    stopSelf(); return START_NOT_STICKY
                }
                try {
                    ServiceCompat.startForeground(this, Notifications.ID_RECORDING, notification(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } catch (e: Exception) {
                    _state.value = RecordingState(error = "Recording could not start: ${e.message}")
                    stopSelf(); return START_NOT_STICKY
                }
                stopRequested = false
                job = scope.launch { record(meetingId) }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(seconds: Int) = NotificationCompat.Builder(this, Notifications.CH_RECORDING)
        .setSmallIcon(R.drawable.ic_stat_recording)
        .setContentTitle("Recording meeting  %d:%02d".format(seconds / 60, seconds % 60))
        .setContentText("Everyone present should know this meeting is being recorded.")
        .setOngoing(true).setOnlyAlertOnce(true)
        .setColor(0xFFD32F2F.toInt()).setColorized(true)
        .setContentIntent(Notifications.open(this, "meetings", 20))
        .addAction(0, "Stop recording", PendingIntent.getService(this, 21, Intent(this, MeetingRecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        .build()

    @SuppressLint("MissingPermission")
    private suspend fun record(meetingId: Long) {
        val graph = (application as App).graph
        val dir = File(filesDir, "recordings").apply { mkdirs() }
        val file = File(dir, "meeting-$meetingId.pcm.enc")
        val started = LocalDateTime.now()
        val startTick = SystemClock.elapsedRealtime()
        var error: String? = null
        MicArbiter.claim()                  // the wake-word listener lets go of the microphone first
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(AudioRecord.getMinBufferSize(Audio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), Audio.SAMPLE_RATE * 2))
        try {
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "The microphone could not be opened" }
            graph.repo.meeting(meetingId)?.let { graph.repo.saveMeeting(it.copy(status = MeetingStatus.RECORDING, audioPath = file.path, start = started), "Recording") }
            KeystoreCrypto.recordingOutput(file.outputStream().buffered()).use { out ->
                rec.startRecording()
                val buf = ShortArray(Audio.SAMPLE_RATE / 10)
                val bytes = ByteBuffer.allocate(buf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                var lastSecond = -1
                var sinceFlush = 0
                while (scope.isActive && !stopRequested) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) { error = "The microphone stopped delivering audio"; break }
                    bytes.clear(); for (i in 0 until n) bytes.putShort(buf[i])
                    out.write(bytes.array(), 0, n * 2)
                    sinceFlush += n
                    if (sinceFlush >= Audio.SAMPLE_RATE * 10) { out.flush(); sinceFlush = 0 }      // at most 10 s lost on a crash
                    val seconds = ((SystemClock.elapsedRealtime() - startTick) / 1000).toInt()
                    _state.value = RecordingState(meetingId, true, seconds, (Audio.rms(buf, n) * 6f).coerceIn(0f, 1f))
                    if (seconds != lastSecond && seconds % 5 == 0) {
                        lastSecond = seconds
                        Notifications.post(this@MeetingRecordingService, Notifications.ID_RECORDING, notification(seconds))
                    }
                    if (filesDir.usableSpace < 50L * 1024 * 1024) { error = "Storage is almost full; recording was stopped"; break }
                }
            }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            runCatching { rec.stop() }
            rec.release()
            MicArbiter.release()
            val minutes = Duration.ofMillis(SystemClock.elapsedRealtime() - startTick).toMinutes().toInt().coerceAtLeast(1)
            val hasAudio = file.isFile && file.length() > 1024
            graph.repo.meeting(meetingId)?.let { m ->
                graph.repo.saveMeeting(
                    m.copy(status = if (hasAudio) MeetingStatus.RECORDED else MeetingStatus.FAILED, durationMinutes = minutes, audioPath = if (hasAudio) file.path else null),
                    error ?: if (hasAudio) "Recorded. Processing has not started." else "Nothing was recorded.")
            }
            _state.value = RecordingState(meetingId, false, 0, 0f, error)
            if (hasAudio) MeetingProcessor.enqueue(applicationContext, meetingId)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopRequested = true
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.deepranjan.ai.action.RECORD_START"
        const val ACTION_STOP = "com.deepranjan.ai.action.RECORD_STOP"
        const val EXTRA_MEETING_ID = "meetingId"
        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state

        fun start(context: Context, meetingId: Long) {
            context.startForegroundService(Intent(context, MeetingRecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_MEETING_ID, meetingId))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MeetingRecordingService::class.java).setAction(ACTION_STOP))
        }
    }
}
