package com.deepranjan.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * The acceptance run writes its findings to a JSON file on the device after every step, so that a
 * crash part-way still leaves a record. scripts/acceptance pulls the file and turns it into the report.
 *
 * Each entry has a verdict:
 *   pass  - works as required
 *   slow  - works correctly but misses the target for feeling smooth (the report says what to change)
 *   fail  - does not work
 *   info  - a measurement or a skipped step, not a judgement
 */
object AcceptanceReport {
    private val app: App get() = ApplicationProvider.getApplicationContext()
    val dir: File get() = File(app.getExternalFilesDir(null), "acceptance").apply { mkdirs() }
    private val file: File get() = File(dir, "report.json")
    private val json = Json { prettyPrint = true }

    /** "phone" = the real device with the production models; "emulator" = harness check with tiny models. */
    val profile: String get() = InstrumentationRegistry.getArguments().getString("profile") ?: "emulator"
    val onPhone: Boolean get() = profile == "phone"

    fun reset() { file.delete(); File(dir, "screens").deleteRecursively() }

    @Synchronized
    fun record(id: String, title: String, verdict: String, detail: String, metrics: Map<String, Any?> = emptyMap()) {
        val existing = if (file.isFile) runCatching { Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject } }.getOrDefault(emptyList()) else emptyList()
        val entry = buildJsonObject {
            put("id", JsonPrimitive(id)); put("title", JsonPrimitive(title)); put("verdict", JsonPrimitive(verdict)); put("detail", JsonPrimitive(detail))
            put("metrics", JsonObject(metrics.mapValues { (_, v) -> when (v) { is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v?.toString() ?: "") } }))
        }
        file.writeText(json.encodeToString(JsonArray.serializer(), JsonArray(existing.filter { (it["id"] as? JsonPrimitive)?.content != id } + entry)))
        println("ACCEPTANCE [$verdict] $title: $detail")
    }

    /** Runs a step; anything it throws is recorded as a failure with its message and then rethrown. */
    inline fun step(id: String, title: String, block: () -> Unit) {
        try {
            block()
        } catch (e: org.junit.AssumptionViolatedException) {
            record(id, title, "info", "Skipped: ${e.message}")
            throw e
        } catch (e: Throwable) {
            record(id, title, "fail", "${e.javaClass.simpleName}: ${e.message}".take(600))
            throw e
        }
    }

    private val order = listOf("device", "cpu", "models", "tune", "assistant", "speech", "meeting", "microphone", "voice", "alarms", "screens", "isolation", "assistant-button", "calls", "messages", "wake", "heat", "heat-kill",
        "memory", "coldstart", "doze", "kill", "kill-note", "reboot", "crashes", "device-suite")

    private val advice = mapOf(
        "tune" to "Settings > AI: set Context size to 2048 and Memory use to Memory saver, then Tune again. If it stays slow, install the smaller language model (Qwen 3.5 2B) in AI models; confirmations and briefings stay correct, free-form Hindi answers get weaker.",
        "assistant" to "Same as for model speed: smaller context, or the smaller language model. Adding tasks, reminders and meetings by simple phrases is instant in any case.",
        "speech" to "The first clip includes loading the speech model. If commands stay slower than real time, lower the thread count in Settings > AI.",
        "meeting" to "Meeting processing runs in the background; keep the phone charging. Nothing needs changing unless reports take longer than you can accept.",
        "alarms" to "Settings > Reliability: allow exact alarms and set battery use to Unrestricted.",
        "memory" to "Settings > AI > Memory use > Memory saver.",
        "coldstart" to "Usually a one-off after installation while Android optimises the app. Run the acceptance again later.",
        "doze" to "Settings > Reliability: set battery use to Unrestricted so the phone's battery manager does not hold reminders back.",
        "kill" to "Settings > Reliability: set battery use to Unrestricted.",
        "reboot" to "Open the app once after a restart, and set battery use to Unrestricted. Some phones need \"auto-start\" allowed for the app.",
        "assistant-button" to "Settings > Phone actions > Choose, then pick Deepranjan AI as the digital assistant app. Which button or gesture opens the assistant is set in the phone's own gesture settings.",
        "calls" to "Settings > Phone actions: switch on \"Allow phone actions\" and allow Contacts and Phone. If a name is not found, add it under \"What you call people\".",
        "messages" to "Settings > Phone actions: open notification access and switch Deepranjan AI on. If drafting is slow, see the advice for the language model.",
        "wake" to "Hands-free listening is optional. If checks are slow or battery use is high, switch \"Hey Deep\" off and use the assistant button instead.",
        "heat" to "Settings > Heat protection: check the limit. If the AI stops too often in normal use, raise the limit a step; if the phone gets uncomfortably hot before it stops, lower it.",
        "heat-kill" to "The app should end its own process when AI work does not stop on a hot phone, and it did not. Until this is fixed, close the app by hand from the recent-apps screen if the phone gets hot while it is working, and report it.",
        "voice" to "Install the built-in Hindi voice in Settings > AI models, or add an offline Hindi voice in the phone's text-to-speech settings.",
        "models" to "Run scripts/install-models with --push and then Settings > AI models > Install copied files.",
        "crashes" to "Send the lines listed to whoever maintains the app; they show where it stopped."
    )

    /** Writes the human-readable report next to the JSON. Called as the last step of the run. */
    fun render(): String {
        val entries = if (file.isFile) Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject } else emptyList()
        fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.content.orEmpty()
        val sorted = entries.sortedBy { e -> order.indexOf(s(e, "id")).let { if (it < 0) 999 else it } }
        val fails = sorted.filter { s(it, "verdict") == "fail" }
        val slows = sorted.filter { s(it, "verdict") == "slow" }
        val overall = when {
            fails.isNotEmpty() -> "NOT READY: ${fails.size} thing(s) do not work"
            slows.isNotEmpty() -> "WORKS, with ${slows.size} thing(s) slower than the target"
            else -> "READY: everything checked works and meets its target"
        }
        val text = buildString {
            appendLine("# Acceptance report")
            appendLine()
            appendLine("**$overall**")
            appendLine()
            appendLine("Profile: `$profile`" + if (onPhone) " (the real phone, production build and models)" else " (emulator or stand-in models: correctness of each path only, no speed judgement)")
            appendLine()
            appendLine("| | Check | Result |")
            appendLine("|---|---|---|")
            for (e in sorted) {
                val mark = when (s(e, "verdict")) { "pass" -> "PASS"; "slow" -> "SLOW"; "fail" -> "FAIL"; else -> "info" }
                appendLine("| $mark | ${s(e, "title")} | ${s(e, "detail").replace("|", "/").replace("\n", " ")} |")
            }
            if (fails.isNotEmpty() || slows.isNotEmpty()) {
                appendLine()
                appendLine("## What to do")
                appendLine()
                for (e in fails + slows) appendLine("- **${s(e, "title")}** (${s(e, "verdict")}): ${advice[s(e, "id")] ?: "See docs/TROUBLESHOOTING.md."}")
            }
            appendLine()
            appendLine("Targets for \"smooth\": language model at least 4 tokens/second; a typed request answered in 20 s or less (median); a spoken command transcribed no slower than real time; a meeting processed in at most 4 times its length; alarms within 20 s; app opens in 3 s or less; under 5.5 GB with the model loaded.")
        }
        File(dir, "report.md").writeText(text)
        return text
    }
}
