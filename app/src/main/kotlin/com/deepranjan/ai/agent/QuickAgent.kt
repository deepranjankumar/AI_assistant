package com.deepranjan.ai.agent

import com.deepranjan.ai.ai.AssistantReply
import com.deepranjan.ai.core.agent.AppNames
import com.deepranjan.ai.core.agent.Confirmation
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.agent.QuickCommandParser
import com.deepranjan.ai.core.nlp.DateTimeParser
import com.deepranjan.ai.core.speech.HindiSpeech
import com.deepranjan.ai.data.AppSettings
import com.deepranjan.ai.data.SettingsStore
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Answers the small everyday requests ([QuickCommand]) at once, without any AI model. */
class QuickAgent(var phone: PhoneControl, private val settings: SettingsStore) {
    /** An alarm or timer was asked for without saying when. */
    private var asking: QuickCommand? = null
    private var askedAt = 0L
    val hasPending: Boolean get() = asking != null && System.currentTimeMillis() - askedAt < 60_000
    fun cancelPending() { asking = null }

    /** @param rules whether a new request may be read by the rules at all; false leaves it to the model, and only an answer to this agent's own question is taken */
    /** @param lightOnly only what does no harm is taken by the rules ([QuickCommandParser.light]); the rest is left to the model */
    suspend fun handle(said: String, now: LocalDateTime, rules: Boolean = true, lightOnly: Boolean = false): AssistantReply? {
        val s = settings.get()
        val open = asking.takeIf { hasPending }
        if (open == null && !rules) return null
        val fresh = (if (rules) QuickCommandParser.parse(said, now) else null)?.takeIf { !lightOnly || QuickCommandParser.light(it) || open != null }
        if (open == null && fresh == null) return null
        asking = null
        if (open != null && Confirmation.parse(said) == false) return AssistantReply("Okay, nothing was set.", "ठीक है, रहने दिया।")
        if (open != null && fresh == null) {
            // The answer to "for when?".
            val cmd = if (open is QuickCommand.Timer) DateTimeParser.durationSeconds(said)?.let { QuickCommand.Timer(it) }
                else DateTimeParser.parse(said, now).time?.let { QuickCommand.Alarm(it) }
            return cmd?.let { run(it, s, now) }
        }
        // What the rules read but the phone does not have ("यू कनऊ यूट्यूब" as an app's name, misheard) is not answered
        // with "not found": the model reads the sentence and works out what was meant.
        if (fresh is QuickCommand.OpenApp && AppNames.find(fresh.name, phone.apps()) == null) return null
        return fresh?.let { run(it, s, now) }
    }

    /** Carries out a command that was understood elsewhere: the model chose it for a request no rule knows. */
    /** Today's news read out, when the app can get it (set by the app; null in tests). */
    var news: (suspend () -> AssistantReply?)? = null
    /** The answer to something looked up, read out, when the app can get it (set by the app; null in tests). */
    var lookUp: (suspend (String) -> AssistantReply?)? = null

    suspend fun run(cmd: QuickCommand, now: LocalDateTime): AssistantReply { asking = null; return run(cmd, settings.get(), now) }

    private fun ask(cmd: QuickCommand, en: String, hi: String): AssistantReply {
        asking = cmd; askedAt = System.currentTimeMillis()
        return AssistantReply(en, hi, needsConfirmation = true, wantsWords = true)
    }

    private suspend fun run(cmd: QuickCommand, s: AppSettings, now: LocalDateTime): AssistantReply {
        val name = s.planner.userName; val hi = s.planner.userNameHi
        // Opening other apps is acting on the phone; it follows the same switch as calls and messages.
        if (cmd is QuickCommand.OpenApp || cmd is QuickCommand.Navigate || cmd is QuickCommand.WebSearch || cmd is QuickCommand.Play || cmd is QuickCommand.Ride || cmd is QuickCommand.News ||
            cmd is QuickCommand.Panel || cmd is QuickCommand.Photo) {
            if (!s.phoneActions) return AssistantReply("Phone actions are switched off. Turn them on in Settings > Phone actions to let me open apps.", "$hi, फ़ोन एक्शन अभी बंद हैं। सेटिंग्स में चालू कीजिए।")
            if (phone.locked()) return AssistantReply("Unlock the phone first.", "$hi, पहले फ़ोन अनलॉक कीजिए।")
        }
        return when (cmd) {
            QuickCommand.TellTime -> AssistantReply("It is ${now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))}.", "अभी ${HindiSpeech.time(now.toLocalTime()).removeSuffix(" पर")} हुए हैं।")
            QuickCommand.TellDate -> AssistantReply("Today is ${now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))}.", "आज ${HindiSpeech.weekday(now.toLocalDate())}, ${HindiSpeech.date(now.toLocalDate())} है।")
            QuickCommand.Battery -> phone.battery()?.let { (p, charging) ->
                AssistantReply("The battery is at $p%${if (charging) " and charging" else ""}.", "बैटरी $p प्रतिशत है${if (charging) " और चार्ज हो रही है" else ""}।")
            } ?: AssistantReply("The phone does not report its battery level.", "$hi, बैटरी का पता नहीं चल पाया।")
            is QuickCommand.Alarm -> {
                val t = cmd.time ?: return ask(cmd, "For what time?", "कितने बजे का अलार्म लगाऊँ?")
                val shown = t.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))
                if (phone.alarm(t.hour, t.minute)) AssistantReply("Alarm set for $shown.", "${HindiSpeech.time(t).removeSuffix(" पर")} का अलार्म लगा दिया।") else notOnScreen("set the alarm", hi)
            }
            is QuickCommand.AlarmOff -> {
                // "5 बजे वाला": whichever of 5:00 and 17:00 is the alarm that is set; with "शाम"/"सुबह" said, exactly that one.
                val t = cmd.time?.let { w -> if (cmd.dayPartSaid) w else phone.nextAlarm()?.takeIf { it.hour % 12 == w.hour % 12 && it.minute == w.minute }?.withSecond(0) ?: w }
                if (phone.alarmOff(t?.hour, t?.minute)) AssistantReply(if (t == null) "Here are your alarms." else "Switched off the ${t.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))} alarm.",
                    if (t == null) "अलार्म दिखा रहा हूँ।" else "${HindiSpeech.time(t).removeSuffix(" पर")} का अलार्म बंद कर दिया।", endsTurn = true)
                else notOnScreen("switch the alarm off", hi)
            }
            is QuickCommand.Timer -> {
                val sec = cmd.seconds ?: return ask(cmd, "For how long?", "कितनी देर का टाइमर लगाऊँ?")
                if (phone.timer(sec)) AssistantReply("Timer set for ${lengthEn(sec)}.", "${lengthHi(sec)} का टाइमर शुरू कर दिया।") else notOnScreen("set the timer", hi)
            }
            is QuickCommand.Torch -> if (phone.torch(cmd.on)) AssistantReply("Torch ${if (cmd.on) "on" else "off"}.", if (cmd.on) "टॉर्च जला दी।" else "टॉर्च बंद कर दी।")
                else AssistantReply("The torch could not be switched. Another app may be using the camera.", "$hi, टॉर्च नहीं चल पाई।")
            is QuickCommand.Volume -> if (phone.volume(cmd.change)) when (cmd.change) {
                QuickCommand.Volume.Change.UP -> AssistantReply("Volume up.", "आवाज़ बढ़ा दी।")
                QuickCommand.Volume.Change.DOWN -> AssistantReply("Volume down.", "आवाज़ कम कर दी।")
                QuickCommand.Volume.Change.MUTE -> AssistantReply("Media sound off.", "आवाज़ बंद कर दी।")
                QuickCommand.Volume.Change.MAX -> AssistantReply("Volume at maximum.", "आवाज़ पूरी कर दी।")
            } else AssistantReply("The volume could not be changed (Do Not Disturb may be on).", "$hi, आवाज़ नहीं बदल पाई।")
            is QuickCommand.Media -> { phone.media(cmd.key); AssistantReply(when (cmd.key) {
                QuickCommand.Media.Key.PLAY -> "Playing."; QuickCommand.Media.Key.PAUSE -> "Paused."; QuickCommand.Media.Key.NEXT -> "Next song."; QuickCommand.Media.Key.PREVIOUS -> "Previous song." }, "ठीक है।", endsTurn = true) }
            is QuickCommand.OpenApp -> {
                val app = AppNames.find(cmd.name, phone.apps()) ?: return AssistantReply("I could not find an app called \"${cmd.name}\".", "$hi, ${cmd.name} नाम का ऐप नहीं मिला।")
                if (phone.open(app)) AssistantReply("Opening $app.", "$app खोल रहा हूँ।", endsTurn = true) else notOnScreen("open $app", hi)
            }
            is QuickCommand.Navigate -> if (phone.navigate(cmd.place)) AssistantReply("Showing the way to ${cmd.place}.", "${cmd.place} का रास्ता दिखा रहा हूँ।", endsTurn = true) else notOnScreen("open the map", hi)
            // Asked, not only looked up: the answer is got from Gemini or ChatGPT and read out ("आज गोल्ड का क्या प्राइस है"),
            // and the browser is opened only when that cannot be done.
            is QuickCommand.WebSearch -> lookUp?.invoke(cmd.query) ?: if (phone.search(cmd.query)) AssistantReply("Searching the web for \"${cmd.query}\" in your browser.", "ब्राउज़र में खोज रहा हूँ।", endsTurn = true) else notOnScreen("open the browser", hi)
            is QuickCommand.Play -> {
                val what = cmd.query.ifBlank { "music" } + if (cmd.app.isNotBlank()) " on ${cmd.app}" else ""
                if (phone.play(cmd.query, cmd.app)) {
                    if (phone.canPress()) AssistantReply("Playing $what.", "${cmd.query.ifBlank { "गाना" }} चला रहा हूँ।", endsTurn = true)
                    // Without "press play" the app can only be opened on the song: say how to have it played too.
                    else AssistantReply("Opened $what. To have the song start by itself, switch on \"press play\" once: Settings > Phone actions.",
                        "${cmd.query.ifBlank { "गाना" }} खोल दिया। गाना अपने-आप चले, इसके लिए सेटिंग्स में Press play एक बार चालू कीजिए।", endsTurn = true)
                }
                else AssistantReply("I could not start $what. No music app on this phone took it, or the assistant is not on screen.", "$hi, यह गाना नहीं चला पाया।")
            }
            is QuickCommand.Ride -> {
                val apps = phone.apps()
                // The ride app that was named. A name that is no ride app at all (the model wrote "any" once) counts as none named,
                // and then whichever ride app is on the phone is used; a ride app that was named and is missing is said to be missing.
                val rideApps = listOf("Rapido", "Ola", "Uber", "Namma Yatri", "inDrive")
                val named = cmd.service.takeIf { n -> n.isNotBlank() && (AppNames.find(n, apps) != null || AppNames.find(n, rideApps) != null) }.orEmpty()
                val app = (if (named.isNotBlank()) listOf(named) else rideApps).firstNotNullOfOrNull { AppNames.find(it, apps) }
                    ?: return AssistantReply("I could not find ${named.ifBlank { "a ride app (Rapido, Ola or Uber)" }} on this phone.", "$hi, ${named.ifBlank { "कैब का ऐप" }} इस फ़ोन में नहीं मिला।")
                if (phone.open(app)) {
                    // The destination is typed in for the user; pressing Book, which orders and pays for the ride, is left to them.
                    if (cmd.to.isNotBlank() && phone.fillPlace(app, cmd.to))
                        AssistantReply("Opening $app with ${cmd.to} as the destination${if (cmd.from.isNotBlank()) " (pickup: ${cmd.from}; check it there)" else ""}. Choose the ride and press Book.",
                            "$app में ${cmd.to} तक की राइड भर रहा हूँ। गाड़ी चुनकर Book दबाइए।", endsTurn = true)
                    else AssistantReply("Opening $app. Choose where to go and confirm the ride there; I cannot press Book for you.", "$app खोल रहा हूँ। जगह चुनकर बुकिंग वहीं कन्फ़र्म कीजिए।", endsTurn = true)
                }
                else notOnScreen("open $app", hi)
            }
            // Read out: asked of Gemini or ChatGPT in their apps, when that can be done; otherwise the news is opened.
            QuickCommand.News -> news?.invoke() ?: if (phone.news()) AssistantReply("Opening today's news. It comes from the news app or the browser, over the internet.", "आज की ख़बरें खोल रहा हूँ।", endsTurn = true)
                else notOnScreen("open the news", hi)
            is QuickCommand.Panel -> {
                val name = when (cmd.which) { QuickCommand.Panel.Which.WIFI -> "Wi-Fi"; QuickCommand.Panel.Which.BLUETOOTH -> "Bluetooth"; QuickCommand.Panel.Which.HOTSPOT -> "hotspot"
                    QuickCommand.Panel.Which.INTERNET -> "mobile data"; QuickCommand.Panel.Which.LOCATION -> "location" }
                if (phone.panel(cmd.which)) AssistantReply("Here is the $name switch. Android lets only you switch it.", "$name का स्विच खोल दिया है, आप बदल दीजिए।", endsTurn = true) else notOnScreen("open the $name settings", hi)
            }
            is QuickCommand.Photo -> if (phone.camera(cmd.video)) AssistantReply(if (cmd.video) "Camera is ready for video." else "Camera is ready.", "कैमरा खोल दिया।", endsTurn = true) else notOnScreen("open the camera", hi)
            is QuickCommand.SmallTalk -> when (cmd.kind) {
                QuickCommand.SmallTalk.Kind.HELLO -> AssistantReply("Hello $name. What can I do for you?", HindiSpeech.greeting(now.toLocalTime(), hi) + " बताइए, क्या करूँ?")
                QuickCommand.SmallTalk.Kind.THANKS -> AssistantReply("You are welcome.", "आपका स्वागत है $hi।", endsTurn = true)
                QuickCommand.SmallTalk.Kind.WHO -> AssistantReply("I am Deep, your personal assistant. I plan your day, remember things, call people and answer messages for you.", "मैं दीप हूँ, आपका निजी सहायक। मैं आपका दिन प्लान करता हूँ, बातें याद रखता हूँ, कॉल करता हूँ और मैसेज के जवाब देता हूँ।")
                QuickCommand.SmallTalk.Kind.BYE -> AssistantReply("Okay.", "ठीक है।", endsTurn = true)
            }
        }
    }

    private fun notOnScreen(what: String, hi: String) = AssistantReply(
        "I could not $what. Android allows it only while the assistant is on screen: unlock the phone and use the assistant button, or make Deepranjan AI the phone's assistant app.",
        "$hi, यह अभी नहीं हो पाया। फ़ोन अनलॉक करके दोबारा कहिए।")

    private fun lengthEn(s: Int) = listOfNotNull((s / 3600).takeIf { it > 0 }?.let { "$it hour${if (it > 1) "s" else ""}" }, (s % 3600 / 60).takeIf { it > 0 }?.let { "$it minute${if (it > 1) "s" else ""}" }, (s % 60).takeIf { it > 0 }?.let { "$it seconds" }).joinToString(" ")
    private fun lengthHi(s: Int) = listOfNotNull((s / 3600).takeIf { it > 0 }?.let { "$it घंटे" }, (s % 3600 / 60).takeIf { it > 0 }?.let { "$it मिनट" }, (s % 60).takeIf { it > 0 }?.let { "$it सेकंड" }).joinToString(" ")
}
