package com.deepranjan.ai.agent

import android.app.KeyguardManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.view.KeyEvent
import com.deepranjan.ai.App
import com.deepranjan.ai.core.agent.QuickCommand

/** The phone's own functions the assistant can use. Each returns false when the phone did not do it. */
interface PhoneControl {
    /** Whether the phone is locked, so that private things must wait for the unlock. */
    fun locked(): Boolean
    /** Percent and whether it is charging; null when unknown. */
    fun battery(): Pair<Int, Boolean>?
    fun torch(on: Boolean): Boolean
    fun volume(change: QuickCommand.Volume.Change): Boolean
    fun media(key: QuickCommand.Media.Key): Boolean
    fun alarm(hour: Int, minute: Int): Boolean
    fun timer(seconds: Int): Boolean
    /** Names of the installed apps that can be opened. */
    fun apps(): List<String>
    fun open(app: String): Boolean
    fun navigate(place: String): Boolean
    fun search(query: String): Boolean
}

class AndroidPhoneControl(private val context: Context) : PhoneControl {
    private val audio get() = context.getSystemService(AudioManager::class.java)

    override fun locked() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun battery(): Pair<Int, Boolean>? {
        val bm = context.getSystemService(BatteryManager::class.java)
        val p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (p in 0..100) p to bm.isCharging else null
    }

    override fun torch(on: Boolean) = runCatching {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return false
        cm.setTorchMode(id, on); true
    }.getOrDefault(false)

    override fun volume(change: QuickCommand.Volume.Change) = runCatching {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val step = (max / 5).coerceAtLeast(1)
        val to = when (change) {
            QuickCommand.Volume.Change.UP -> now + step
            QuickCommand.Volume.Change.DOWN -> now - step
            QuickCommand.Volume.Change.MUTE -> 0
            QuickCommand.Volume.Change.MAX -> max
        }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, to.coerceIn(0, max), AudioManager.FLAG_SHOW_UI); true
    }.getOrDefault(false)

    override fun media(key: QuickCommand.Media.Key) = runCatching {
        val code = when (key) {
            QuickCommand.Media.Key.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            QuickCommand.Media.Key.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            QuickCommand.Media.Key.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            QuickCommand.Media.Key.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); true
    }.getOrDefault(false)

    /** Android lets an app open another app's screen only while it is on screen itself; otherwise it silently does nothing. */
    private fun start(intent: Intent): Boolean {
        if ((context.applicationContext as? App)?.inForeground != true) return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    override fun alarm(hour: Int, minute: Int) = start(Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true))

    override fun timer(seconds: Int) = start(Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))

    private fun launchers() = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    override fun apps(): List<String> = launchers().map { it.loadLabel(context.packageManager).toString() }.distinct()

    override fun open(app: String): Boolean {
        val r = launchers().firstOrNull { it.loadLabel(context.packageManager).toString() == app } ?: return false
        return start(context.packageManager.getLaunchIntentForPackage(r.activityInfo.packageName) ?: return false)
    }

    override fun navigate(place: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))))

    // The browser does the searching; this app itself still opens no connection.
    override fun search(query: String) = start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)) ||
        start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
}
