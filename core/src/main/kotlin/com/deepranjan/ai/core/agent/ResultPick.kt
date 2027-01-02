package com.deepranjan.ai.core.agent

/**
 * Chooses which item on a music or video app's search results to press, so that what was asked for plays.
 *
 * YouTube has no way for another app to say "play this": asked, it only shows search results. Spotify and
 * YouTube Music often only open. The assistant therefore presses the result itself (through the Android
 * accessibility service the user switches on), the way the user would with a finger. This decides which one,
 * from the text on the screen only: the result whose words match the request best, nearest the top; never
 * the search box (it holds the request itself) and never an advertisement.
 */
object ResultPick {
    /** One piece of text on the screen. [top] is its distance from the top of the screen in pixels. */
    data class Item(val text: String, val top: Int, val editable: Boolean = false, val sponsored: Boolean = false)

    /** Words that are about the request rather than what to play ("गाने", "songs", "चलाओ"); they may or may not be in a title. */
    private val filler = setOf("song", "songs", "gane", "gana", "gaane", "gaana", "geet", "ke", "ki", "ka", "ko", "se", "par", "pe", "me", "mein",
        "the", "of", "by", "play", "video", "music", "chalao", "bajao", "lagao", "sunao", "new", "latest", "purane", "hindi")

    /** The app's own line about the search ("Did you mean: …"): pressing it searches again instead of playing (seen on the phone). */
    /**
     * A button that does something to a result instead of playing it ("Add … to My Library" was pressed on the phone
     * in Spotify and changed the user's library). Its words are in the app's own language for the button.
     */
    private val actionButton = Regex("^\\s*(add|remove|save|like|unlike|follow|unfollow|download|share|more options|more|hide|report|subscribe|जोड़ें|हटाएं|सेव|लाइक|डाउनलोड|शेयर|सदस्यता)\\b", RegexOption.IGNORE_CASE)

    /** A channel or a profile is a page of results, not something that plays ("Kumar Sanu, Official Artist Channel" was pressed and nothing new played). */
    private val notPlayable = Regex("(\\bchannel\\b|\\bsubscribers?\\b|चैनल|सब्सक्राइबर)", RegexOption.IGNORE_CASE)

    private val aboutTheSearch = Regex("^\\s*(did you mean|showing results for|search instead for|no results|results for|now playing|क्या आपका मतलब|इसके नतीजे)", RegexOption.IGNORE_CASE)

    private fun words(s: String): List<String> =
        Translit.words(s).map { NameMatcher.key(it) }.filter { it.length >= 2 }

    /** How much of [query] is in [text]: 0 to 1. Words are compared by sound, so "अरीजीत" matches "Arijit". */
    fun score(query: String, text: String): Double {
        val q = words(query).filter { it !in filler }.ifEmpty { words(query) }
        if (q.isEmpty()) return 0.0
        val t = words(text)
        if (t.isEmpty()) return 0.0
        val found = q.count { w -> t.any { it == w || (w.length >= 4 && it.length >= 4 && NameMatcher.distance(w, it) <= 1) } }
        return found.toDouble() / q.size
    }

    /**
     * @return the index in [items] of the one to press, or null when none fits well enough. With a request that
     * names nothing in particular ("गाने चलाओ"), the first result below the search box is taken.
     */
    fun best(query: String, items: List<Item>): Int? {
        val queryKey = words(query).joinToString(" ")
        val candidates = items.withIndex().filter { (_, it) ->
            !it.editable && !it.sponsored && it.text.isNotBlank() && words(it.text).joinToString(" ") != queryKey && !aboutTheSearch.containsMatchIn(it.text) && !actionButton.containsMatchIn(it.text) && !notPlayable.containsMatchIn(it.text)
        }
        if (candidates.isEmpty()) return null
        val specific = words(query).any { it !in filler }
        if (!specific) {
            // Below whatever holds the request (the search box), the first real result.
            val boxTop = items.filter { it.editable || words(it.text).joinToString(" ") == queryKey }.maxOfOrNull { it.top } ?: Int.MIN_VALUE
            return candidates.filter { it.value.top > boxTop && words(it.value.text).size >= 2 }.minByOrNull { it.value.top }?.index
        }
        val scored = candidates.map { it to score(query, it.value.text) }.filter { it.second >= MIN_SCORE }
        val top = scored.maxOfOrNull { it.second } ?: return null
        return scored.filter { it.second >= top - 0.01 }.minByOrNull { it.first.value.top }?.first?.index
    }

    private const val MIN_SCORE = 0.5
}
