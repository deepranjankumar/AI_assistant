package com.deepranjan.ai.automation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.deepranjan.ai.MainActivity
import com.deepranjan.ai.R

object Notifications {
    const val CH_BRIEFING = "briefing"
    const val CH_REMINDER = "reminder"
    const val CH_REVIEW = "review"
    const val CH_RECORDING = "recording"
    const val CH_WORK = "work"
    const val CH_LISTENING = "listening"
    const val CH_HEAT = "heat"

    const val ID_BRIEFING = 1001
    const val ID_REVIEW = 1002
    const val ID_RECORDING = 1003
    const val ID_PROCESSING = 1004
    const val ID_DOWNLOAD = 1005
    const val ID_SPEAKING = 1006
    const val ID_EMAIL_READY = 1007
    const val ID_LISTENING = 1008
    const val ID_LISTENING_OFF = 1009
    const val ID_HEAT = 1010
    const val ID_MEETING_READY = 1100
    const val ID_REMINDER_BASE = 2000

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        fun ch(id: String, name: String, importance: Int, desc: String) =
            nm.createNotificationChannel(NotificationChannel(id, name, importance).apply { description = desc })
        ch(CH_BRIEFING, "Morning briefing", NotificationManager.IMPORTANCE_DEFAULT, "Your plan for the day")
        ch(CH_REMINDER, "Reminders", NotificationManager.IMPORTANCE_HIGH, "Reminders you asked for")
        ch(CH_REVIEW, "Evening review", NotificationManager.IMPORTANCE_DEFAULT, "The daily review prompt")
        ch(CH_RECORDING, "Meeting recording", NotificationManager.IMPORTANCE_LOW, "Shown for as long as a meeting is being recorded")
        ch(CH_WORK, "Background work", NotificationManager.IMPORTANCE_LOW, "Model downloads and meeting processing")
        ch(CH_HEAT, "Heat protection", NotificationManager.IMPORTANCE_DEFAULT, "Tells you when the AI was stopped because the phone became too hot")
        ch(CH_LISTENING, "Listening for \"Hey Jeno\"", NotificationManager.IMPORTANCE_LOW, "Shown for as long as the microphone is listening for the wake words")
    }

    fun canPost(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun open(context: Context, route: String, requestCode: Int): PendingIntent = PendingIntent.getActivity(
        context, requestCode,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun base(context: Context, channel: String, title: String, text: String, route: String, requestCode: Int): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_assistant)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(context, route, requestCode))
            .setAutoCancel(true)

    @Suppress("MissingPermission")
    fun post(context: Context, id: Int, n: Notification) {
        if (canPost(context)) NotificationManagerCompat.from(context).notify(id, n)
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)

    fun progress(context: Context, title: String, text: String, percent: Int): Notification =
        NotificationCompat.Builder(context, CH_WORK)
            .setSmallIcon(R.drawable.ic_stat_assistant)
            .setContentTitle(title).setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
            .setContentIntent(open(context, "models", 30))
            .build()

    fun progressForeground(context: Context, id: Int, title: String, text: String, percent: Int): ForegroundInfo =
        ForegroundInfo(id, progress(context, title, text, percent), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}
