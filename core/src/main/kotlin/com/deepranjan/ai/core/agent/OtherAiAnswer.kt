package com.deepranjan.ai.core.agent

/**
 * Reading the answer of another assistant app (ChatGPT, Gemini) off its screen, after the question was typed into it.
 * The screen is read as pieces of text from top to bottom; the answer is what stands below the question.
 */
object OtherAiAnswer {
    /** The apps that can be asked, by the names a request uses for them. */
    val apps: Map<String, String> = linkedMapOf("gpt" to "com.openai.chatgpt", "gemini" to "com.google.android.apps.bard")

    /** The app a name in a request means ("GPT", "ChatGPT", "जीपीटी", "जेमिनी"); null when none is named. */
    fun appFor(name: String): String? {
        val k = NameMatcher.key(Translit.toLatin(name).lowercase().replace(Regex("[^a-z]"), ""))
        if (k.isEmpty()) return null
        return when {
            // "GPT" as speech recognition writes it in Hindi letters: "जीपीटी", "गपीटी".
            Regex("g.?p.?t|j.?p.?t").containsMatchIn(k) -> apps.getValue("gpt")
            k.contains("gemin") || k.contains("jemin") || k.contains("jamin") || k.contains("bard") -> apps.getValue("gemini")
            else -> null
        }
    }

    /** Buttons and labels around an answer ("Copy", "Share", "Good response"): a line of one or two words that is not a number or a list item. */
    private fun isLabel(t: String): Boolean {
        val w = t.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return w.size <= 2 && !Regex("^\\s*(\\d+[.)]|[-•*])").containsMatchIn(t) && !t.trim().endsWith("।") && !t.trim().endsWith(".")
    }

    /**
     * The answer on a screen whose pieces of text are [items] (top to bottom), to the [question] that was sent: all that
     * stands below the last piece that is the question. Empty when the question is not on the screen yet or nothing is below it.
     */
    fun extract(items: List<String>, question: String): String {
        val at = items.indices.lastOrNull { i -> items[i].trim() == question.trim() || (items[i].length >= question.length / 2 && ResultPick.score(question, items[i]) >= 0.8) }
            ?: return ""
        return items.drop(at + 1).filterNot { isLabel(it) }.joinToString("\n").trim()
    }

    /** What is said aloud of an answer: without the marks of its formatting. */
    fun forSpeech(answer: String): String =
        answer.replace(Regex("[*#`_>|]+"), " ").replace(Regex("[ \\t]+"), " ").lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}
