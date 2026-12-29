package com.deepranjan.ai.automation

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.deepranjan.ai.App
import com.deepranjan.ai.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Speaks a Hindi text aloud when the app is not on screen (morning briefing, reminders). It is a
 * foreground service with a visible notification for exactly as long as it is speaking.
 */
class SpeechService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        val n = NotificationCompat.Builder(this, Notifications.CH_BRIEFING)
            .setSmallIcon(R.drawable.ic_stat_assistant)
            .setContentTitle("Speaking").setContentText("Tap to open the assistant")
            .setContentIntent(Notifications.open(this, "dashboard", 13))
            .setOngoing(true).setSilent(true).build()
        try {
            ServiceCompat.startForeground(this, Notifications.ID_SPEAKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: Exception) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        scope.launch {
            try {
                (application as App).graph.speaker.speak(text)
            } finally {
                ServiceCompat.stopForeground(this@SpeechService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TEXT = "text"
    }
}
