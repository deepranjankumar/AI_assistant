package com.deepranjan.ai.core.assistant

/**
 * Abbreviations as the Hindi speech model writes them, letter by letter ("जी एस टी", "ए टी एम"), put back
 * together ("GST", "ATM"). A search, a map and the language model all do better with the abbreviation.
 *
 * Only abbreviations listed here are joined. Letter names are also ordinary Hindi words ("जी", "के", "आई"),
 * so two of them side by side prove nothing: "शर्मा जी के साथ" is not "GK".
 */
object SpokenLetters {
    private val letters = mapOf('A' to "ए", 'B' to "बी", 'C' to "सी", 'D' to "डी", 'E' to "ई", 'F' to "एफ", 'G' to "जी", 'H' to "एच", 'I' to "आई", 'J' to "जे", 'K' to "के", 'L' to "एल", 'M' to "एम",
        'N' to "एन", 'O' to "ओ", 'P' to "पी", 'Q' to "क्यू", 'R' to "आर", 'S' to "एस", 'T' to "टी", 'U' to "यू", 'V' to "वी", 'W' to "डब्ल्यू", 'X' to "एक्स", 'Y' to "वाई", 'Z' to "ज़ेड")

    private val known = listOf("GST", "ATM", "UPI", "EMI", "OTP", "PNR", "IPL", "PDF", "GPS", "KYC", "TDS", "ITR", "CEO", "SMS", "GDP", "NEFT", "RTGS", "IFSC", "LIC", "SBI", "RBI", "PNB", "HDFC", "ICICI",
        "EPF", "PPF", "MSME", "IIT", "MBA", "USB", "LED", "CCTV", "RTO", "PAN", "FIR", "NGO", "AI", "TV", "HR", "PF", "CA", "MD", "AC", "FD", "CV", "US", "UK")

    private val rules: List<Pair<Regex, String>> = known.filter { it != "PAN" }.sortedByDescending { it.length }.map { word ->
        // Between the letters: nothing, a space or a full stop. Around them: not another Hindi letter.
        Regex("(?<![\\u0900-\\u097F])" + word.map { Regex.escape(letters.getValue(it)) }.joinToString("[\\s.]*") + "(?![\\u0900-\\u097F])") to word
    }

    fun join(text: String): String {
        if (text.none { it in '\u0900'..'\u097F' }) return text
        var out = text
        for ((spoken, written) in rules) out = spoken.replace(out, written)
        return out
    }
}
