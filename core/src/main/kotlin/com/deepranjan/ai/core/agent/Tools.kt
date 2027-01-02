package com.deepranjan.ai.core.agent

import com.deepranjan.ai.core.assistant.IntentInterpreter
import com.deepranjan.ai.core.assistant.ParsedIntent
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.nlp.DateTimeParser
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Everything the assistant can do on the phone, described once.
 *
 * The model is shown this list ([forModel]) and, for a request in any wording, names the action it wants with its
 * details; [chosen] turns that into the command the phone carries out. Nothing here is about how a request is
 * worded: understanding the sentence is the model's work. The instant rules ([QuickCommandParser],
 * [DeviceCommandParser]) produce the same commands for the commonest wordings and are only a shortcut; no request
 * depends on them.
 */
object Tools {

    /** What the model chose. */
    sealed interface Chosen {
        data class Quick(val command: QuickCommand) : Chosen
        data class Device(val command: DeviceCommand) : Chosen
        /** Something for the user's own records: a task, a meeting, a reminder, a fact. */
        data class Record(val intent: ParsedIntent) : Chosen
        /** A goal to be planned and kept as the goal and its tasks; [from] is the app of another assistant to ask for the plan (its package), or null. */
        data class Plan(val goal: String, val from: String? = null) : Chosen
        /** A question for another assistant app on the phone (its package), whose answer is read out. */
        data class AskAi(val app: String, val question: String) : Chosen
    }

    /** What was said, when it was said, and the details the model gave. */
    class Asked(val json: JsonObject, val said: String, val now: LocalDateTime) {
        fun text(name: String): String = json.str(name)
        fun flag(name: String, otherwise: Boolean = true): Boolean = when (text(name).lowercase()) {
            "true", "on", "yes", "1" -> true
            "false", "off", "no", "0" -> false
            else -> otherwise
        }
        /**
         * A detail that has only a few allowed values: the one the model wrote, and when it wrote none of them, the
         * one the user said by its name (if they named exactly one).
         */
        fun oneOf(name: String, options: List<String>): String? {
            val written = text(name).trim().lowercase()
            options.firstOrNull { it == written }?.let { return it }
            val words = said.lowercase()
            return options.singleOrNull { Regex("(?<![a-z])${Regex.escape(it)}(?![a-z])").containsMatchIn(words) }
        }
        /** The time in the user's own words, read exactly; failing that, the one the model wrote as HH:MM (a small model miscounts). */
        fun time(name: String): LocalTime? =
            DateTimeParser.parse(said, now).time ?: text(name).let { t -> runCatching { LocalTime.parse(if (t.length == 4) "0$t" else t) }.getOrNull() }
    }

    /**
     * @param fields each detail with what to put in it, as the model is shown it
     * @param about a few words on what it does
     * @param examples a request and the reply that is right for it. They are shown to the model beside the action: a
     *        small model follows an example far better than a description. They show the form of a reply, in
     *        Hindi, English and a mix; they are not the wordings that are understood.
     */
    class Tool(val name: String, val fields: List<Pair<String, String>>, val about: String, val examples: List<Pair<String, String>>, val build: (Asked) -> Chosen?)

    private fun quick(name: String, about: String, vararg fields: Pair<String, String>, eg: List<Pair<String, String>>, build: (Asked) -> QuickCommand?) =
        Tool(name, fields.toList(), about, eg) { a -> build(a)?.let(Chosen::Quick) }

    private fun device(name: String, about: String, vararg fields: Pair<String, String>, eg: List<Pair<String, String>>, build: (Asked) -> DeviceCommand?) =
        Tool(name, fields.toList(), about, eg) { a -> build(a)?.let(Chosen::Device) }

    /** Kept through the understanding that tasks and meetings already use, so that dates said aloud are read the same way. */
    private fun record(name: String, intent: String, about: String, vararg fields: Pair<String, String>, eg: List<Pair<String, String>>) =
        Tool(name, fields.toList(), about, eg) { a ->
            val title = a.text("title").ifBlank { a.text("fact") }
            val asIntent = buildJsonObject {
                put("intent", intent); put("title", title); put("date", a.text("date")); put("time", a.text("time"))
                put("person", a.text("person")); put("priority", "unspecified")
            }
            IntentInterpreter.fromModelOutput(asIntent.toString(), a.said, a.now)?.let(Chosen::Record)
        }

    private inline fun <reified E : Enum<E>> names(): List<String> = enumValues<E>().map { it.name.lowercase() }

    private const val DATE = "YYYY-MM-DD or empty"
    private const val TIME = "HH:MM or empty"

    val all: List<Tool> = listOf(
        device("call", "phone call", "who" to "name",
            eg = listOf("पापा को फ़ोन लगाओ" to """{"do":"call","who":"पापा"}""")) { a -> a.text("who").takeIf { it.isNotBlank() }?.let { DeviceCommand.Call(it) } },
        device("message", "send a message", "who" to "name", "text" to "what to say", "app" to "whatsapp or sms",
            eg = listOf("Ravi ko WhatsApp karo ki main late ho jaunga" to """{"do":"message","who":"Ravi","text":"main late ho jaunga","app":"whatsapp"}""")) { a ->
            a.text("who").takeIf { it.isNotBlank() }?.let { DeviceCommand.Message(it, a.text("text"), sms = a.oneOf("app", listOf("whatsapp", "sms")) == "sms") }
        },
        device("email", "write an email", "who" to "name", "about" to "subject",
            eg = listOf("Verma ji ko mail likho payment ke baare mein" to """{"do":"email","who":"Verma ji","about":"payment"}""")) { a ->
            a.text("who").takeIf { it.isNotBlank() }?.let { DeviceCommand.Email(it, a.text("about")) }
        },
        device("read_message", "read out the latest message received",
            eg = listOf("अभी किसका मैसेज आया, पढ़ो" to """{"do":"read_message"}""")) { DeviceCommand.ReadLastMessage },
        quick("open_app", "open any app on the phone", "name" to "app name",
            eg = listOf("ज़रा YouTube खोल दो" to """{"do":"open_app","name":"YouTube"}""", "mujhe calendar chahiye" to """{"do":"open_app","name":"calendar"}""")) { a ->
            a.text("name").takeIf { it.isNotBlank() }?.let { QuickCommand.OpenApp(it) }
        },
        quick("play", "play a song, music or a video", "query" to "song, artist or video", "app" to "app name or empty",
            eg = listOf("JioSaavn par purane gaane bajao" to """{"do":"play","query":"purane gaane","app":"JioSaavn"}""",
                "ट्रेंडिंग सोंग चलाओ" to """{"do":"play","query":"trending songs","app":""}""")) { a -> QuickCommand.Play(a.text("query"), a.text("app")) },
        quick("navigate", "show the way on the map", "place" to "destination",
            eg = listOf("स्टेशन कैसे पहुँचूँ, रास्ता दिखाओ" to """{"do":"navigate","place":"स्टेशन"}""")) { a -> a.text("place").takeIf { it.isNotBlank() }?.let { QuickCommand.Navigate(it) } },
        quick("web_search", "search the internet in the browser, when they ask for a search", "query" to "words to search",
            eg = listOf("Google par search karo sone ka bhav" to """{"do":"web_search","query":"sone ka bhav"}""")) { a ->
            a.text("query").takeIf { it.isNotBlank() }?.let { QuickCommand.WebSearch(it) }
        },
        quick("alarm", "set an alarm, or switch one off", "time" to "24-hour HH:MM (evening 5 is 17:00) or empty", "on" to "true to set, false to switch off",
            eg = listOf("सात बजे उठा देना" to """{"do":"alarm","time":"07:00","on":"true"}""", "5 बजे का अलार्म बंद कर दो" to """{"do":"alarm","time":"05:00","on":"false"}""")) { a ->
            // Switching one off: the time in the user's words ("शाम 5 बजे" is 17:00). When they did not say which half of the day,
            // the phone finds which 5 o'clock alarm is set instead of guessing (the model wrote 05:00 for an evening one).
            if (a.flag("on")) QuickCommand.Alarm(a.time("time"))
            else {
                val model = a.text("time").let { t -> runCatching { LocalTime.parse(if (t.length == 4) "0$t" else t) }.getOrNull() }
                when {
                    DateTimeParser.saysDayPart(a.said) -> QuickCommand.AlarmOff(a.time("time"), true)
                    model != null && model.hour >= 13 -> QuickCommand.AlarmOff(model, true)      // the model read it as an evening time
                    else -> QuickCommand.AlarmOff(a.time("time"), false)                          // the alarm that is set decides
                }
            }
        },
        quick("timer", "start a timer, or tell the user after some minutes", "minutes" to "number",
            eg = listOf("10 minute baad bata dena" to """{"do":"timer","minutes":"10"}""")) { a ->
            QuickCommand.Timer(DateTimeParser.durationSeconds(a.said) ?: a.text("minutes").toDoubleOrNull()?.let { (it * 60).toInt() }?.takeIf { it > 0 })
        },
        quick("torch", "flashlight", "on" to "true or false",
            eg = listOf("यहाँ अंधेरा है" to """{"do":"torch","on":"true"}""", "light band kar do" to """{"do":"torch","on":"false"}""")) { a -> QuickCommand.Torch(a.flag("on")) },
        quick("volume", "sound louder or quieter", "change" to "up, down, mute or max",
            eg = listOf("awaaz badhao" to """{"do":"volume","change":"up"}""", "फ़ोन साइलेंट कर दो" to """{"do":"volume","change":"mute"}""")) { a ->
            a.oneOf("change", names<QuickCommand.Volume.Change>())?.let { QuickCommand.Volume(enumValueOf<QuickCommand.Volume.Change>(it.uppercase())) }
        },
        quick("media", "control what is playing", "key" to "play, pause, next or previous",
            eg = listOf("अगला गाना" to """{"do":"media","key":"next"}""", "पिछला गाना लगाओ" to """{"do":"media","key":"previous"}""")) { a ->
            a.oneOf("key", names<QuickCommand.Media.Key>())?.let { QuickCommand.Media(enumValueOf<QuickCommand.Media.Key>(it.uppercase())) }
        },
        quick("settings", "open a phone setting", "which" to "wifi, bluetooth, hotspot, internet or location",
            eg = listOf("wifi on karna hai" to """{"do":"settings","which":"wifi"}""")) { a ->
            a.oneOf("which", names<QuickCommand.Panel.Which>())?.let { QuickCommand.Panel(enumValueOf<QuickCommand.Panel.Which>(it.uppercase())) }
        },
        quick("camera", "open the camera", "video" to "true or false",
            eg = listOf("ek photo kheechni hai" to """{"do":"camera","video":"false"}""")) { a -> QuickCommand.Photo(a.flag("video", otherwise = false)) },
        // Whatever the model takes for news ("iPhone Pro Max का price" once), the user's own question is what is asked:
        // never a fixed one, so that the answer is to what was asked.
        Tool("news", emptyList(), "read out today's news", listOf("आज की top 10 खबरें बोल कर बताओ" to """{"do":"news"}""")) { a ->
            Chosen.AskAi(OtherAiAnswer.apps.getValue("gemini"), a.said)
        },
        quick("ride", "book a cab, auto or bike taxi", "service" to "app name or empty", "to" to "destination or empty", "from" to "pickup place or empty",
            eg = listOf("Rapido book karo Sector 18 se airport tak" to """{"do":"ride","service":"Rapido","to":"airport","from":"Sector 18"}""")) { a ->
            QuickCommand.Ride(a.text("service"), a.text("to"), a.text("from"))
        },
        quick("battery", "how much battery is left", eg = listOf("phone kitna charge hai" to """{"do":"battery"}""")) { QuickCommand.Battery },
        record("task", "add_task", "note something the user has to do", "title" to "what to do", "date" to DATE, "time" to TIME,
            eg = listOf("कल बैंक जाना है, लिख लो" to """{"do":"task","title":"बैंक जाना है","date":"","time":""}""")),
        record("meeting", "add_meeting", "put a meeting on the schedule", "title" to "what it is about", "person" to "with whom", "date" to DATE, "time" to TIME,
            eg = listOf("Monday 11 baje Sharma ji se meeting rakho" to """{"do":"meeting","title":"Sharma ji se meeting","person":"Sharma ji","date":"","time":"11:00"}""")),
        record("reminder", "add_reminder", "remind the user at a time", "title" to "of what", "date" to DATE, "time" to TIME,
            eg = listOf("शाम पाँच बजे याद दिलाना कि बिल भरना है" to """{"do":"reminder","title":"बिल भरना है","date":"","time":"17:00"}""")),
        record("remember", "add_memory", "keep a fact the user tells you", "fact" to "the fact",
            eg = listOf("याद रखना कि Mehta ji बुधवार को नहीं मिलते" to """{"do":"remember","fact":"Mehta ji बुधवार को नहीं मिलते"}""")),
        Tool("goal_plan", listOf("goal" to "what is to be achieved", "from" to "gpt, gemini or empty"), "make a step-by-step plan or roadmap and keep it as a goal with its tasks",
            listOf("OS ka roadmap banao aur mere goal mein daal do" to """{"do":"goal_plan","goal":"operating system roadmap","from":""}""",
                "एक साल में business double करने का plan GPT से बनवा कर goal में set करो" to """{"do":"goal_plan","goal":"double the business in one year","from":"gpt"}""")) { a ->
            a.text("goal").takeIf { it.isNotBlank() }?.let { Chosen.Plan(it, OtherAiAnswer.appFor(a.text("from")) ?: OtherAiAnswer.appFor(a.said)) }
        },
        Tool("ask_ai", listOf("who" to "gpt or gemini", "question" to "the question, in full"), "ask ChatGPT or Gemini on the phone and read out its answer; also for anything happening now",
            listOf("Gemini से पूछो कि GST में ITC क्या है" to """{"do":"ask_ai","who":"gemini","question":"GST में ITC क्या है"}""",
                "बिहार में अभी क्या चल रहा है" to """{"do":"ask_ai","who":"gemini","question":"बिहार में अभी क्या चल रहा है"}""")) { a ->
            val app = OtherAiAnswer.appFor(a.text("who")) ?: OtherAiAnswer.appFor(a.said)
            a.text("question").takeIf { it.isNotBlank() && app != null }?.let { Chosen.AskAi(app!!, it) }
        },
        record("task_done", "complete_task", "mark a task as finished", "title" to "which task",
            eg = listOf("report wala kaam ho gaya" to """{"do":"task_done","title":"report"}""")),
    )

    private val byName = all.associateBy { it.name }

    /** The list as the model reads it: one line for each action, in the form it has to answer in, with its examples. */
    fun forModel(): String = all.joinToString("\n") { t ->
        val details = t.fields.joinToString("") { (name, what) -> ""","$name":"$what"""" }
        """{"do":"${t.name}"$details} - ${t.about}. """ + t.examples.joinToString("   ") { (said, reply) -> "\"$said\" -> $reply" }
    }

    /**
     * The JSON form of an action for a model that can be held to a form: "do" is one of the names, every detail is
     * optional text.
     */
    val schema: String by lazy {
        val names = all.joinToString(",") { "\"${it.name}\"" }
        val details = all.flatMap { t -> t.fields.map { it.first } }.distinct().joinToString(",") { "\"$it\":{\"type\":\"string\"}" }
        """{"type":"object","properties":{"do":{"type":"string","enum":[$names]},$details},"required":["do"]}"""
    }

    /**
     * The model's reply in the form the list shows. A small model does not always keep to it: it also writes
     * {"volume":"down"} or {"remember":{"fact":"..."}}, the name of the action where "do" should be. Those are read
     * as what they plainly mean. A reply that has an answer in words is never an action.
     */
    private fun inForm(json: JsonObject): JsonObject? {
        if (json["do"] is JsonPrimitive) return json
        if ("speech_hi" in json || "display_en" in json) return null
        val (name, value) = json.entries.singleOrNull { it.key in byName }?.toPair() ?: return null
        return buildJsonObject {
            put("do", name)
            when (value) {
                is JsonObject -> value.forEach { (k, v) -> put(k, v) }
                is JsonPrimitive -> byName.getValue(name).fields.firstOrNull()?.let { put(it.first, value) }
                else -> {}
            }
            json.forEach { (k, v) -> if (k != name) put(k, v) }
        }
    }

    /** The name of the action the model's reply names, if it names one at all (it may still be one that does not exist). */
    fun named(json: JsonObject): String? = (inForm(json)?.get("do") as? JsonPrimitive)?.content?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" && it != "answer" && it != "none" }

    /** The command for the action the model named, or null when it named none, or one that does not exist or lacks what it needs. */
    fun chosen(json: JsonObject, said: String, now: LocalDateTime): Chosen? {
        val o = inForm(json) ?: return null
        val tool = byName[named(o) ?: return null] ?: return null
        return tool.build(Asked(o, said, now))
    }
}
