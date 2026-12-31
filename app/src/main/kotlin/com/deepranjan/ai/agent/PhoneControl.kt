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
    /** Has a music app play [query] (anything when empty); [app] names one, or is empty for the phone's usual one. */
    fun play(query: String, app: String): Boolean = false
    /** Shows today's news in the phone's news app or browser. */
    fun news(): Boolean = false
    /** Puts the system's own switch for this on screen. */
    fun panel(which: QuickCommand.Panel.Which): Boolean = false
    fun camera(video: Boolean): Boolean = false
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

    private val musicPackages = mapOf("YouTube" to "com.google.android.youtube", "Spotify" to "com.spotify.music", "JioSaavn" to "com.jio.media.jiobeats", "Gaana" to "com.gaana", "Wynk Music" to "com.bsbportal.music")

    override fun play(query: String, app: String): Boolean {
        val pkg = musicPackages[app]
        val onYouTube = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query.ifBlank { "songs" })))
        // YouTube has no "play this" entry; its search is the nearest thing.
        if (app == "YouTube") return start(Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, query.ifBlank { "songs" })) || start(onYouTube)
        fun fromSearch() = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, query)
        if (pkg != null && start(fromSearch().setPackage(pkg))) return true
        // Several music apps and none chosen as the usual one: Android would stop and ask which. One of them is taken instead.
        val able = context.packageManager.queryIntentActivities(fromSearch(), 0).map { it.activityInfo.packageName }
        val usual = context.packageManager.resolveActivity(fromSearch(), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val pick = if (usual != null && usual in able) usual else (listOf("com.google.android.apps.youtube.music") + musicPackages.values).firstOrNull { it in able } ?: able.firstOrNull()
        return (pick != null && start(fromSearch().setPackage(pick))) || start(fromSearch()) || (query.isNotBlank() && start(onYouTube))
    }

    override fun news(): Boolean {
        val pm = context.packageManager
        for (pkg in listOf("com.google.android.apps.magazines", "in.dailyhunt.app", "com.eterno", "com.nis.app")) pm.getLaunchIntentForPackage(pkg)?.let { if (start(it)) return true }
        return start(Intent(Intent.ACTION_VIEW, Uri.parse("https://news.google.com/topstories?hl=hi&gl=IN&ceid=IN:hi")))
    }

    override fun panel(which: QuickCommand.Panel.Which) = when (which) {
        QuickCommand.Panel.Which.WIFI -> start(Intent(android.provider.Settings.Panel.ACTION_WIFI)) || start(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
        QuickCommand.Panel.Which.INTERNET -> start(Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
        QuickCommand.Panel.Which.BLUETOOTH -> start(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        QuickCommand.Panel.Which.LOCATION -> start(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        QuickCommand.Panel.Which.HOTSPOT -> start(Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")) || start(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS))
    }

    override fun camera(video: Boolean) = start(Intent(if (video) android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA else android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))

    override fun media(key: QuickCommand.Media.Key) = runCatching {
        val code = when (key) {
            QuickCommand.Media.Key.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            QuickCommand.Media.Key.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            QuickCommand.Media.Key.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            QuickCommand.Media.Key.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        // "Play music" with nothing to resume: the key does nothing, so ask the music app to play something.
        if (key == QuickCommand.Media.Key.PLAY) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (!audio.isMusicActive) play("", "") }, 1500)
        true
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
    // The browser is opened on the results. ("Web search" as such goes to whichever app claims it, which on some phones shows nothing.)
    override fun search(query: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query)))) ||
        start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
}
