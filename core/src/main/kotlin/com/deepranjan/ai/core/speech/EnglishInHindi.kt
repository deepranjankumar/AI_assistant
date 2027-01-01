package com.deepranjan.ai.core.speech

/**
 * Writes the English words of a sentence in Devanagari, for the Hindi voice only.
 *
 * Answers mix Hindi and English ("आज आपकी कोई meeting नहीं है"). The Hindi voice says a word in Latin letters
 * badly ("meeting" comes out as "मीत") and the same word in Devanagari well ("मीटिंग"), so the text is rewritten
 * just before it is spoken; what is shown on the screen is never changed.
 *
 * A word is looked up in a table of some 30,000 common English words (english-in-hindi.tsv, built by
 * tools/speech-eval/english_in_hindi.py). Short words in capitals that are not in it are spelled out letter by
 * letter ("HDFC"), and anything else is written by its spelling as well as that can be done.
 */
object EnglishInHindi {
    private const val RESOURCE = "/english-in-hindi.tsv"
    private val table: Table by lazy { Table.load(RESOURCE) }

    private val word = Regex("[A-Za-z]+(?:['’][A-Za-z]+)*")
    /** "a.m.", "U.S.", "e.g.": single letters with full stops are said letter by letter. */
    private val dotted = Regex("(?<![A-Za-z])(?:[A-Za-z]\\.){2,}")
    /** A full stop after one of these is part of the short form, not the end of a sentence. */
    private val shortForms = setOf("dr", "mr", "mrs", "ms", "rs", "vs", "etc", "pvt", "ltd", "govt", "dept")

    private val letters = mapOf(
        'a' to "ए", 'b' to "बी", 'c' to "सी", 'd' to "डी", 'e' to "ई", 'f' to "एफ़", 'g' to "जी", 'h' to "एच", 'i' to "आई",
        'j' to "जे", 'k' to "के", 'l' to "एल", 'm' to "एम", 'n' to "एन", 'o' to "ओ", 'p' to "पी", 'q' to "क्यू", 'r' to "आर",
        's' to "एस", 't' to "टी", 'u' to "यू", 'v' to "वी", 'w' to "डब्ल्यू", 'x' to "एक्स", 'y' to "वाई", 'z' to "ज़ेड",
    )

    /** How many words the table holds; 0 when it could not be read. */
    val size: Int get() = table.size

    /** Reads the table ahead of the first answer, off the main thread. */
    fun prepare() { table.size }

    /** [text] with every word in Latin letters written in Devanagari. Text without Latin letters comes back as it is. */
    fun forVoice(text: String): String {
        if (text.none { it in 'a'..'z' || it in 'A'..'Z' }) return text
        val spelled = dotted.replace(text) { m -> m.value.filter { it.isLetter() }.map { letters.getValue(it.lowercaseChar()) }.joinToString(" ") }
        val out = StringBuilder(spelled.length + 16)
        var at = 0
        for (m in word.findAll(spelled)) {
            out.append(spelled, at, m.range.first)
            at = m.range.last + 1
            val afterNumber = spelled.substring(0, m.range.first).trimEnd(' ').lastOrNull()?.isDigit() == true
            out.append(said(m.value, afterNumber))
            if (m.value.lowercase() in shortForms && spelled.getOrNull(at) == '.' && spelled.getOrNull(at + 1) == ' ') at++
        }
        out.append(spelled, at, spelled.length)
        return out.toString()
    }

    /** One word in Latin letters as the Hindi voice should say it. */
    internal fun said(token: String, afterNumber: Boolean = false): String {
        val low = token.lowercase().replace('’', '\'')
        if (low.length == 1) return if (token == "a") "अ" else letters.getValue(low[0])
        if (afterNumber && (low == "am" || low == "pm")) return spell(low)
        val capitals = token.all { it.isUpperCase() }
        if (capitals && low.length == 2) return table[low]?.takeIf { low == "ok" } ?: spell(low)
        table[low]?.let { return it }
        if (capitals && low.length <= 5) return spell(low)
        // "company's", "invoices": the word that is known, with the ending said after it.
        val stem = low.removeSuffix("'s").let { if (it == low) low.removeSuffix("s") else it }
        if (stem != low && stem.length > 1) table[stem]?.let { return it + if (endsInConsonant(it)) "्स" else "ज़" }
        // "PowerPoint", "PhonePe": each part by itself.
        val parts = token.split(Regex("(?<=[a-z])(?=[A-Z])"))
        if (parts.size > 1) return parts.joinToString(" ") { said(it) }
        if (low.contains('\'')) return low.split('\'').filter { it.isNotEmpty() }.joinToString("") { said(it) }
        if (low.length <= 5 && low.none { it in "aeiouy" }) return spell(low)
        return bySpelling(low)
    }

    private fun spell(low: String): String = low.filter { it in 'a'..'z' }.map { letters.getValue(it) }.joinToString(" ")

    private fun endsInConsonant(hindi: String): Boolean = hindi.lastOrNull()?.let { it in 'क'..'ह' || it == '़' } == true

    // ---- a word that is in no list, written by its spelling ----
    // Common English words are in the table, so what reaches this is mostly an Indian name or a company's
    // name. It is therefore read the way Hindi is written in Latin letters: t is त and d is द.

    private val consonantGroups = listOf(
        "chh" to "छ", "ksh" to "क्ष", "sh" to "श", "ch" to "च", "th" to "थ", "ph" to "फ", "kh" to "ख", "gh" to "घ",
        "bh" to "भ", "dh" to "ध", "jh" to "झ", "ck" to "क", "dd" to "ड्ड", "ss" to "स", "zz" to "ज़", "ff" to "फ़", "qu" to "क्व",
    )
    private val consonants = mapOf(
        'b' to "ब", 'd' to "द", 'f' to "फ़", 'g' to "ग", 'h' to "ह", 'j' to "ज", 'k' to "क", 'l' to "ल", 'm' to "म", 'n' to "न",
        'p' to "प", 'q' to "क", 'r' to "र", 's' to "स", 't' to "त", 'v' to "व", 'w' to "व", 'x' to "क्स", 'y' to "य", 'z' to "ज़",
    )
    /** letters -> the vowel at the start of a syllable and its sign after a consonant */
    private val vowelPairs = mapOf(
        "aa" to ("आ" to "ा"), "ee" to ("ई" to "ी"), "ea" to ("ई" to "ी"), "oo" to ("ऊ" to "ू"), "ai" to ("ऐ" to "ै"),
        "ei" to ("ए" to "े"), "au" to ("औ" to "ौ"), "ou" to ("औ" to "ौ"), "oi" to ("ऑइ" to "ॉइ"), "oa" to ("ओ" to "ो"),
        "ie" to ("ई" to "ी"),
    )
    private const val VOWELS = "aeiou"

    /** The best guess for a word no list has, such as a name: every consonant is kept, vowels follow the spelling. */
    internal fun bySpelling(low: String): String {
        val w = low.filter { it in 'a'..'z' }
        val out = StringBuilder()
        var open = false                       // the last consonant written still needs its vowel
        fun consonant(c: String) { if (open) out.append('्'); out.append(c); open = true }
        fun vowel(v: Pair<String, String>) { out.append(if (open) v.second else v.first); open = false }
        var i = 0
        while (i < w.length) {
            val c = w[i]
            val next = w.getOrNull(i + 1)
            val last = i == w.lastIndex
            val afterVowel = i > 0 && w[i - 1] in VOWELS
            val group = consonantGroups.firstOrNull { w.startsWith(it.first, i) }
            val pair = if (next != null) vowelPairs["$c$next"] else null
            when {
                group != null -> { consonant(group.second); i += group.first.length }
                c == 'c' -> { consonant(if (next != null && next in "eiy") "स" else "क"); i++ }
                // The nasal before another consonant is the dot above the line: "ranjan", "ambani".
                (c == 'n' && next != null && next in "tdkgcjs" || c == 'm' && next != null && next in "bp") && afterVowel -> { out.append('ं'); open = false; i++ }
                c == 'y' && !afterVowel && i > 0 && (next == null || next !in VOWELS) -> { vowel(if (last) "ई" to "ी" else "इ" to "ि"); i++ }
                c in consonants -> { consonant(consonants.getValue(c)); i++ }
                c == 'e' && next == 'y' && i + 2 == w.length -> { vowel("ए" to "े"); i += 2 }      // "pandey"
                pair != null -> { vowel(pair); i += 2 }
                c == 'a' -> {
                    // Long at the end and in "kumar" or "flipkart", short in "sharma".
                    val beforeR = next == 'r' && (i + 2 == w.length || (i + 3 == w.length && w[i + 2] !in VOWELS))
                    vowel(if ((last && w.length > 2) || beforeR) "आ" to "ा" else "अ" to ""); i++
                }
                c == 'e' -> { vowel("ए" to "े"); i++ }
                c == 'i' -> { vowel(if (last) "ई" to "ी" else "इ" to "ि"); i++ }
                c == 'o' -> { vowel("ओ" to "ो"); i++ }
                c == 'u' -> { vowel(if (last) "ऊ" to "ू" else "उ" to "ु"); i++ }
                else -> i++
            }
        }
        return out.toString()
    }

    /** The table as one text with the start of every line, so that 30,000 words cost about a megabyte. */
    private class Table(private val text: String, private val starts: IntArray) {
        val size: Int get() = starts.size

        operator fun get(word: String): String? {
            var lo = 0
            var hi = starts.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val from = starts[mid]
                val tab = text.indexOf('\t', from)
                val order = text.substring(from, tab).compareTo(word)
                when {
                    order == 0 -> return text.substring(tab + 1, text.indexOf('\n', tab).let { if (it < 0) text.length else it })
                    order < 0 -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return null
        }

        companion object {
            fun load(resource: String): Table {
                val text = runCatching {
                    EnglishInHindi::class.java.getResourceAsStream(resource)?.use { String(it.readBytes(), Charsets.UTF_8) }
                }.getOrNull().orEmpty()
                val starts = ArrayList<Int>(32_000)
                var at = 0
                while (at < text.length) {
                    val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
                    if (text.indexOf('\t', at) in (at + 1) until end) starts.add(at)
                    at = end + 1
                }
                return Table(text, starts.toIntArray())
            }
        }
    }
}
