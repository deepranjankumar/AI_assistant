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
    /** Whether the assistant can press the result in a music app itself (the "press play" accessibility service is on). */
    fun canPress(): Boolean = false
    /** Switches off the alarm at [hour]:[minute], or shows the alarms when no time is given; false when the clock app cannot. */
    fun alarmOff(hour: Int?, minute: Int?): Boolean = false
    /** The time of day of the next alarm set on the phone, if the phone tells. */
    fun nextAlarm(): java.time.LocalTime? = null
    /** The route from [from] (empty: where the phone is) to [to], on the map with its traffic. */
    fun route(from: String, to: String): Boolean = navigate(to)
    /** Types [place] as the destination in the ride app [app] that was just opened; false when this cannot be done. */
    fun fillPlace(app: String, place: String): Boolean = false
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

    private val musicPackages = mapOf("YouTube Music" to YT_MUSIC, "YouTube" to "com.google.android.youtube", "Spotify" to "com.spotify.music",
        "JioSaavn" to "com.jio.media.jiobeats", "Gaana" to "com.gaana", "Wynk Music" to "com.bsbportal.music", "Amazon Music" to "com.amazon.mp3")

    private fun note(line: String) = (context.applicationContext as? App)?.graph?.note(line)

    override fun canPress() = PlayTapper.instance != null

    private fun installed(pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** The app's own search for [q], the screen the result is pressed on. */
    private fun openSearch(pkg: String, q: String): Boolean = when (pkg) {
        // The results link first: with a video already playing, YouTube's search request left the video in front and searched
        // nothing (seen on the phone); the link opens the results and shrinks the video.
        "com.google.android.youtube" -> start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))).setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)) ||
            start(Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, q))
        YT_MUSIC -> start(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(q))).setPackage(pkg))
        "com.spotify.music" -> start(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(q))).setPackage(pkg))
        else -> start(Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, q)) ||
            start(Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, q))
    }

    override fun play(query: String, app: String): Boolean {
        val pkg = musicPackages.entries.firstOrNull { it.key.equals(app.trim(), ignoreCase = true) }?.value
        // With "press play" on: the app is opened on its search for the song, and the matching result is pressed, so
        // that it plays, in YouTube as in Spotify. No app named: YouTube, which plays without signing in.
        PlayTapper.instance?.let { tapper ->
            val q = query.ifBlank { "songs" }
            // What plays now is paused first: the new song is then the only sound, and whether it plays can be told.
            if (audio.isMusicActive) press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            val target = pkg?.takeIf { installed(it) } ?: listOf("com.google.android.youtube", YT_MUSIC, "com.spotify.music").firstOrNull { installed(it) }
            if (target != null && openSearch(target, q)) {
                tapper.press(target, q) { what ->
                    note("play: $what in $target")
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ note(if (audio.isMusicActive) "play: $target is playing" else "play: $target: NOTHING PLAYS after the press") }, PLAY_KEY_WAIT_MS + 1_000)
                }
                return true
            }
        }
        fun fromSearch() = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, query)
        val able = context.packageManager.queryIntentActivities(fromSearch(), 0).map { it.activityInfo.packageName }
        val onYouTube = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query.ifBlank { "songs" })))
        if (pkg == "com.google.android.youtube") {
            // YouTube itself has no "play this" entry: asked, it only shows search results and nothing plays (reported
            // from the phone). YouTube Music is the same service and plays what is asked for, so it is used when it is there.
            if (YT_MUSIC in able && start(fromSearch().setPackage(YT_MUSIC))) { makeSurePlaying("YouTube Music"); return true }
            note("play: YouTube can only show search results for \"$query\"; nothing starts by itself")
            return start(Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, query.ifBlank { "songs" })) || start(onYouTube)
        }
        if (pkg != null && pkg in able && start(fromSearch().setPackage(pkg))) { makeSurePlaying(app); return true }
        // Several music apps and none chosen as the usual one: Android would stop and ask which. One of them is taken instead.
        val usual = context.packageManager.resolveActivity(fromSearch(), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val pick = if (usual != null && usual in able) usual else (listOf(YT_MUSIC) + musicPackages.values).firstOrNull { it in able } ?: able.firstOrNull()
        if (pick != null && start(fromSearch().setPackage(pick))) { makeSurePlaying(pick); return true }
        note("play: no music app on this phone takes a \"play this\" request; YouTube search is shown instead")
        return start(fromSearch()) || (query.isNotBlank() && start(onYouTube))
    }

    /**
     * A music app asked to play is sometimes only opened: it shows its screen and waits (reported from the phone). A
     * few seconds later, when nothing is playing, it is given the play key, the same as the button on earphones; what
     * happened goes in the app's record.
     */
    private fun makeSurePlaying(player: String) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.postDelayed({
            if (audio.isMusicActive) { note("play: $player is playing"); return@postDelayed }
            // Seen on the phone: YouTube Music loaded the songs and stayed paused, and the play key did not reach it. With
            // notification access (given for reading messages) the player's own session is asked to play instead.
            val how = if (playSession()) "asked its session to play" else { press(KeyEvent.KEYCODE_MEDIA_PLAY); "pressed the play key" }
            main.postDelayed({ note(if (audio.isMusicActive) "play: $player only opened; it plays after this app $how" else "play: $player opened but NOTHING PLAYS, even after this app $how") }, PLAY_KEY_WAIT_MS)
        }, PLAY_CHECK_MS)
    }

    /** The newest media session that is not playing is told to play. False without notification access. */
    private fun playSession(): Boolean = runCatching {
        val msm = context.getSystemService(android.media.session.MediaSessionManager::class.java)
        val sessions = msm.getActiveSessions(android.content.ComponentName(context, MessageListener::class.java))
        val c = sessions.firstOrNull { it.packageName != context.packageName && it.playbackState?.state != android.media.session.PlaybackState.STATE_PLAYING } ?: return false
        c.transportControls.play(); true
    }.getOrDefault(false)

    private fun press(code: Int) { audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }

    private companion object {
        const val YT_MUSIC = "com.google.android.apps.youtube.music"
        const val APPS_KEPT_MS = 5 * 60_000L
        /** Long enough for the assistant's own short sentence ("… चला रहा हूँ") to end, which also counts as music. */
        const val PLAY_CHECK_MS = 7_000L
        const val PLAY_KEY_WAIT_MS = 3_000L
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
        press(code)
        // "Play music" with nothing to resume: the key does nothing, so ask the music app to play something.
        if (key == QuickCommand.Media.Key.PLAY) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (!audio.isMusicActive) play("", "") }, 1500)
        true
    }.getOrDefault(false)

    /** Android lets an app open another app's screen only while it is on screen itself; otherwise it silently does nothing. */
    private fun start(intent: Intent): Boolean {
        // Android lets an app whose accessibility service is switched on ("Press play") open screens from the background too,
        // as when getting the user ready for a plan.
        if ((context.applicationContext as? App)?.inForeground != true && PlayTapper.instance == null) return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    override fun nextAlarm(): java.time.LocalTime? = runCatching {
        context.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock?.triggerTime?.let {
            java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        }
    }.getOrNull()

    override fun alarmOff(hour: Int?, minute: Int?): Boolean =
        if (hour == null) start(Intent(AlarmClock.ACTION_SHOW_ALARMS))
        else start(Intent(AlarmClock.ACTION_DISMISS_ALARM).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute ?: 0).putExtra(AlarmClock.EXTRA_SKIP_UI, true))

    override fun alarm(hour: Int, minute: Int) = start(Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true))

    override fun timer(seconds: Int) = start(Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))

    /**
     * The phone's apps by their names, read once and kept for a few minutes: reading every app's name took about 1.5 s
     * on the phone, before every "open ..." request.
     */
    @Volatile private var appList: Pair<Long, Map<String, String>>? = null
    private fun launchers(): Map<String, String> {
        appList?.takeIf { android.os.SystemClock.elapsedRealtime() - it.first < APPS_KEPT_MS }?.let { return it.second }
        val pm = context.packageManager
        val m = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .associate { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        appList = android.os.SystemClock.elapsedRealtime() to m
        return m
    }
    /** Reads the list ahead of the first request, beside everything else. */
    fun warmUp() { Thread { runCatching { launchers() } }.start() }

    override fun apps(): List<String> = launchers().keys.toList()

    override fun open(app: String): Boolean {
        val pkg = launchers()[app] ?: run { appList = null; launchers()[app] } ?: return false
        return start(context.packageManager.getLaunchIntentForPackage(pkg) ?: return false)
    }

    override fun navigate(place: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))))

    override fun route(from: String, to: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1" +
        (if (from.isNotBlank()) "&origin=" + Uri.encode(from) else "") + "&destination=" + Uri.encode(to) + "&travelmode=driving"))) || navigate(to)

    // The browser does the searching; this app itself still opens no connection.
    // The browser is opened on the results. ("Web search" as such goes to whichever app claims it, which on some phones shows nothing.)
    override fun search(query: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query)))) ||
        start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
}
