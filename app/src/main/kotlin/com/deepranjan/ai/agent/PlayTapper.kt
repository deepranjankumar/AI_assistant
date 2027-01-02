package com.deepranjan.ai.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.deepranjan.ai.core.agent.ResultPick

/**
 * Presses the search result that was asked for in a music or video app, so that it plays: YouTube offers other
 * apps no way to say "play this", and Spotify or YouTube Music often only open.
 *
 * It is an accessibility service because that is the only way Android lets one app press a button in another.
 * The user switches it on once in the system settings. It looks only at the music apps listed in its
 * configuration (res/xml/play_tapper.xml), acts only for [WINDOW_MS] after a request, presses one result and
 * stops. What it reads of the screen is used for that choice only and kept nowhere.
 */
class PlayTapper : AccessibilityService() {
    companion object {
        @Volatile var instance: PlayTapper? = null
            private set
        private const val WINDOW_MS = 10_000L
        /** How long another assistant may take over its answer. */
        private const val ASK_WINDOW_MS = 60_000L
        private const val ASK_EVERY_MS = 700L
        /** An answer that has not changed for this long, with no "stop" button on screen, is complete. */
        private const val ANSWER_STILL_MS = 3_000L
        private const val LOOK_EVERY_MS = 400L
        /** After pressing a result, how long before looking whether it plays. */
        private const val CHECK_AFTER_MS = 2_500L
        /** Words an advertisement's card carries; its result is never pressed. */
        private val adMarks = listOf("sponsored", "ad ·", "ad •", "प्रायोजित", "विज्ञापन")
    }

    /** [pressed]: the result was pressed; what is left is the play button of the playlist or album it opened, if nothing plays. */
    /** [tried]: results already pressed that did not play (a channel's page opened, say); the next best one is pressed instead. */
    private class Job(val pkg: String, val query: String, var until: Long, val report: (String) -> Unit, var pressed: String? = null, var checkAt: Long = 0,
                      val tried: MutableList<String> = ArrayList())

    /** A play button's words: after a playlist or an album is opened (Spotify), this starts it. */
    private val playButton = Regex("^\\s*(play|shuffle play|play all|shuffle|प्ले|चलाएं|सभी चलाएं)\\b", RegexOption.IGNORE_CASE)
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }

    @Volatile private var job: Job? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { if (job != null) main.post { look() } }

    // ------------------------------------------------------------------ a place in a ride app

    /** [seen]: the short labels of buttons on the screen, for the record when no box is found (addresses and longer text are left out). */
    private class Fill(val pkg: String, val place: String, val until: Long, val report: (String) -> Unit, var stage: Int = 0, var typedAt: Long = 0,
                       var seen: List<String> = emptyList(), var tries: Int = 0)
    @Volatile private var fill: Fill? = null
    /** The box a ride app asks the destination in. */
    private val whereBox = Regex("(where to|where are you going|drop|destination|search|कहाँ|कहां|ड्रॉप)", RegexOption.IGNORE_CASE)

    /** Types [place] as the destination in the ride app [pkg] (already opened) and picks the suggestion that matches it. The ride itself is booked by the user. */
    fun fillPlace(pkg: String, place: String, report: (String) -> Unit) {
        main.post { fill = Fill(pkg, place, SystemClock.elapsedRealtime() + 15_000, report); fillTick() }
    }

    private fun fillTick() {
        val f = fill ?: return
        if (SystemClock.elapsedRealtime() > f.until) {
            fill = null
            f.report(if (f.stage == 0) "no box for the destination was found; its buttons said: ${f.seen.take(12).joinToString(" | ")}" else "typed \"${f.place}\"; no suggestion matched it")
            return
        }
        runCatching { fillLook(f) }
        if (fill != null) main.postDelayed({ fillTick() }, ASK_EVERY_MS)
    }

    private fun fillLook(f: Fill) {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != f.pkg) return
        val nodes = ArrayList<AccessibilityNodeInfo>(); collect(root, nodes, 0)
        when (f.stage) {
            0 -> {
                val field = editable(root)
                if (field == null) {
                    f.tries++
                    f.seen = nodes.filter { it.isClickable || clickable(it) != null }.map { label(it) }.filter { it.length <= 25 }.distinct()
                    val box = nodes.firstOrNull { whereBox.containsMatchIn(label(it)) && label(it).length <= 40 }
                    // No box by its words after a few looks: the topmost clickable thing that asks something ("…?") is tried.
                        ?: nodes.takeIf { f.tries >= 4 }?.filter { label(it).trim().endsWith("?") && label(it).length <= 40 }?.minByOrNull { val r = Rect(); it.getBoundsInScreen(r); r.top }
                    box?.let { (clickable(it) ?: it).let { c -> c.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tap(c) } }
                    return
                }
                field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, f.place) }
                if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { f.stage = 1; f.typedAt = SystemClock.elapsedRealtime() }
            }
            else -> {
                if (SystemClock.elapsedRealtime() - f.typedAt < 1_500) return
                val r = Rect()
                val items = nodes.map { n -> n.getBoundsInScreen(r); ResultPick.Item(label(n), r.top, editable = n.isEditable) }
                val i = ResultPick.best(f.place, items) ?: return
                val ok = clickable(nodes[i])?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || tap(nodes[i])
                if (ok) { fill = null; f.report("chose \"${items[i].text.take(60)}\"") }
            }
        }
    }

    // ------------------------------------------------------------------ asking ChatGPT or Gemini

    /** [stage]: 0 the question is to be typed, 1 it is to be sent, 2 the answer is awaited. */
    private class Ask(val pkg: String, val question: String, val until: Long, val report: (String?) -> Unit,
                      var stage: Int = 0, var answer: String = "", var sameSince: Long = 0, var sentAt: Long = 0)
    @Volatile private var ask: Ask? = null
    private val sendButton = Regex("^\\s*(send|submit|भेजें|भेजो)", RegexOption.IGNORE_CASE)
    /** Shown while an answer is still being written. */
    private val stopButton = Regex("^\\s*(stop|रोकें)", RegexOption.IGNORE_CASE)

    /** Types [question] into the assistant app [pkg] (already opened), sends it, and gives [report] the answer when it has stopped growing; null when none came. */
    fun askApp(pkg: String, question: String, report: (String?) -> Unit) {
        main.post { ask = Ask(pkg, question, SystemClock.elapsedRealtime() + ASK_WINDOW_MS, report); askTick() }
    }

    private fun askTick() {
        val a = ask ?: return
        if (SystemClock.elapsedRealtime() > a.until) { ask = null; a.report(a.answer.ifBlank { null }); return }
        runCatching { askLook(a) }
        if (ask != null) main.postDelayed({ askTick() }, ASK_EVERY_MS)
    }

    private fun editable(n: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (n.isEditable && n.isVisibleToUser) return n
        if (depth > 40) return null
        for (k in 0 until n.childCount) n.getChild(k)?.let { c -> editable(c, depth + 1)?.let { return it } }
        return null
    }

    /** Gemini's app opens inside the Google app on many phones (seen on the user's): either is where the answer is. */
    private fun sameApp(shown: String?, asked: String) = shown == asked || (asked == "com.google.android.apps.bard" && shown == "com.google.android.googlequicksearchbox")

    private fun askLook(a: Ask) {
        val root = rootInActiveWindow ?: return
        if (!sameApp(root.packageName?.toString(), a.pkg)) return
        val now = SystemClock.elapsedRealtime()
        when (a.stage) {
            0 -> {
                val field = editable(root) ?: return
                field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.question) }
                if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) a.stage = 1
            }
            1 -> {
                val nodes = ArrayList<AccessibilityNodeInfo>(); collect(root, nodes, 0)
                val send = nodes.firstOrNull { sendButton.containsMatchIn(label(it)) && label(it).length <= 30 }?.let { clickable(it) ?: it }
                val sent = (send != null && (send.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tap(send))) ||
                    editable(root)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
                if (sent) { a.stage = 2; a.sentAt = now; a.sameSince = now }
            }
            else -> {
                if (now - a.sentAt < 2_000) return
                val nodes = ArrayList<AccessibilityNodeInfo>(); collect(root, nodes, 0)
                val r = Rect()
                val texts = nodes.filter { !it.isEditable }.sortedBy { it.getBoundsInScreen(r); r.top }.map { label(it) }
                val answer = com.deepranjan.ai.core.agent.OtherAiAnswer.extract(texts, a.question)
                val writing = nodes.any { stopButton.containsMatchIn(label(it)) && label(it).length <= 30 }
                if (answer != a.answer) { a.answer = answer; a.sameSince = now }
                // A short line alone ("Gemini is AI and can make mistakes", read once while Gemini was still thinking) is not taken
                // for the answer unless it stays the only thing for a good while.
                else if (answer.isNotBlank() && !writing && now - a.sameSince >= (if (answer.length >= 60) ANSWER_STILL_MS else ANSWER_STILL_MS * 4)) { ask = null; a.report(answer) }
            }
        }
    }

    /** Waits for the search results of [pkg] to be on screen and presses the one that matches [query]; [report] says what happened. */
    fun press(pkg: String, query: String, report: (String) -> Unit) {
        main.post {
            job = Job(pkg, query, SystemClock.elapsedRealtime() + WINDOW_MS, report)
            tick()
        }
    }

    private fun tick() {
        val j = job ?: return
        if (SystemClock.elapsedRealtime() > j.until) {
            job = null
            j.report(j.pressed?.let { "pressed \"$it\"; no play button was needed or found" } ?: "no result to press was found within ${WINDOW_MS / 1000} s")
            return
        }
        look()
        if (job != null) main.postDelayed({ tick() }, LOOK_EVERY_MS)
    }

    private fun look() {
        val j = job ?: return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != j.pkg) return
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collect(root, nodes, 0)
        if (nodes.isEmpty()) return
        j.pressed?.let { what ->
            if (SystemClock.elapsedRealtime() < j.checkAt) return
            if (audio.isMusicActive) { job = null; j.report("pressed \"$what\""); return }
            // A playlist or an album opened instead of a song: its play button starts it.
            // The topmost one: the page's own. The small player at the bottom of the screen would only resume what played last.
            val r = Rect()
            // Never the small player at the bottom: it resumes what played before (a channel's page once "played" the last song).
            val low = resources.displayMetrics.heightPixels * 0.82
            val play = nodes.filter { playButton.containsMatchIn(label(it)) && label(it).length <= 40 && run { it.getBoundsInScreen(r); r.top < low } }
                .minByOrNull { it.getBoundsInScreen(r); r.top }?.let { clickable(it) ?: it }
            if (play == null) {
                // Nothing plays and there is nothing to start it with: that was no song (YouTube's "Kumar Sanu, Official Artist
                // Channel" was pressed once). Back to the results, and the next best one.
                if (j.tried.size < 2 && SystemClock.elapsedRealtime() > j.checkAt + 1_500) {
                    j.tried += what; j.pressed = null
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    j.until = maxOf(j.until, SystemClock.elapsedRealtime() + 8_000)
                }
                return
            }
            val ok = (play.isClickable && play.performAction(AccessibilityNodeInfo.ACTION_CLICK)) || tap(play)
            if (ok) { job = null; j.report("pressed \"$what\", then its play button") }
            return
        }
        val r = Rect()
        val items = nodes.map { n ->
            n.getBoundsInScreen(r)
            val card = clickable(n)
            val cardText = card?.let { everything(it) }.orEmpty().lowercase()
            ResultPick.Item(label(n), r.top, editable = n.isEditable, sponsored = adMarks.any { it in cardText })
        }
        // The bottom of the screen holds the small player and the app's tabs, never a search result: pressing the small
        // player resumed whatever played last (seen in Spotify).
        val bottom = resources.displayMetrics.heightPixels * 0.82
        val i = ResultPick.best(j.query, items.map { if (it.top > bottom || it.text.take(60) in j.tried) it.copy(sponsored = true) else it }) ?: return
        val target = nodes[i]
        val ok = clickable(target)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || tap(target)
        if (ok) { j.pressed = items[i].text.take(60); j.checkAt = SystemClock.elapsedRealtime() + CHECK_AFTER_MS; j.until = maxOf(j.until, j.checkAt + 5_000) }
    }

    private fun label(n: AccessibilityNodeInfo): String = (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()).orEmpty()

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || out.size > 400) return
        if (n.isVisibleToUser && label(n).isNotBlank()) out += n
        for (k in 0 until n.childCount) n.getChild(k)?.let { collect(it, out, depth + 1) }
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        var steps = 0
        while (c != null && !c.isClickable && steps < 8) { c = c.parent; steps++ }
        return c?.takeIf { it.isClickable }
    }

    private fun everything(n: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 6) return ""
        val sb = StringBuilder(label(n))
        for (k in 0 until n.childCount) n.getChild(k)?.let { sb.append(' ').append(everything(it, depth + 1)) }
        return sb.toString()
    }

    /** When nothing around the text can be clicked, a finger's tap in its middle. */
    private fun tap(n: AccessibilityNodeInfo): Boolean {
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val p = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }
}
