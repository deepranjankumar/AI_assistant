package com.deepranjan.ai.core.speech

/**
 * Cuts text that is still being written into finished sentences, so that speaking can start with
 * the first sentence instead of after the last one.
 *
 * Give [update] the whole text so far each time it grows; it returns the sentences that have been
 * completed since the last call. [finish] returns what is left at the end.
 */
class SentenceStream {
    private var taken = 0
    /** Whether anything has been handed out to be spoken. */
    val started: Boolean get() = taken > 0

    fun update(soFar: String): List<String> {
        val out = ArrayList<String>()
        var i = taken
        while (i < soFar.length) {
            val c = soFar[i]
            // A full stop may belong to "4.30" or "Dr." until something follows it; the Hindi danda never does.
            val ends = c == '।' || c == '\n' || ((c == '.' || c == '?' || c == '!') && i + 1 < soFar.length && soFar[i + 1].isWhitespace() && !abbreviation(soFar, i))
            if (ends) take(soFar, i + 1)?.let(out::add)
            i++
        }
        return out
    }

    fun finish(full: String): String? = if (taken >= full.length) null else take(full, full.length)

    private fun take(s: String, end: Int): String? {
        val piece = s.substring(taken, end).trim()
        taken = end
        return piece.takeIf { p -> p.any { it.isLetterOrDigit() } }
    }

    private fun abbreviation(s: String, dot: Int): Boolean {
        if (s[dot] != '.') return false
        val word = s.substring(0, dot).takeLastWhile { !it.isWhitespace() }
        return (word.length == 1 && word[0].isLetter()) || word.lowercase() in setOf("dr", "mr", "mrs", "ms", "rs", "no", "डॉ", "श्री", "रु")
    }
}
