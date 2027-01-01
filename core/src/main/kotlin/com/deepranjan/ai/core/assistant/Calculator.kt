package com.deepranjan.ai.core.assistant

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Numbers as they are said in business: "डेढ़ लाख", "2.5 lakh", "45,000", "पैंतालीस हज़ार", "forty five thousand". */
object SpokenNumbers {
    /** Letters with a dot ("ज़", "ड़") have two encodings; speech models and keyboards use both. */
    fun norm(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    sealed interface Item {
        data class Num(val value: BigDecimal) : Item
        data class Word(val text: String) : Item
    }

    private val small: Map<String, Int> = buildMap {
        fun add(n: Int, vararg w: String) = w.forEach { put(norm(it), n) }
        add(0, "शून्य", "zero"); add(1, "एक", "ek", "one"); add(2, "दो", "do", "two"); add(3, "तीन", "teen", "tin", "three"); add(4, "चार", "char", "chaar", "four")
        add(5, "पाँच", "पांच", "panch", "paanch", "five"); add(6, "छह", "छः", "छ", "छे", "chhe", "chhah", "six"); add(7, "सात", "saat", "seven"); add(8, "आठ", "aath", "eight")
        add(9, "नौ", "nau", "nine"); add(10, "दस", "das", "dus", "ten"); add(11, "ग्यारह", "gyarah", "eleven"); add(12, "बारह", "barah", "twelve"); add(13, "तेरह", "terah", "thirteen")
        add(14, "चौदह", "chaudah", "fourteen"); add(15, "पंद्रह", "पन्द्रह", "pandrah", "fifteen"); add(16, "सोलह", "solah", "sixteen"); add(17, "सत्रह", "satrah", "seventeen")
        add(18, "अठारह", "अट्ठारह", "atharah", "eighteen"); add(19, "उन्नीस", "unnis", "nineteen"); add(20, "बीस", "bees", "bis", "twenty")
        add(21, "इक्कीस"); add(22, "बाईस", "बाइस"); add(23, "तेईस", "तेइस"); add(24, "चौबीस"); add(25, "पच्चीस", "pachees", "pachis", "pacchis"); add(26, "छब्बीस"); add(27, "सत्ताईस", "सत्ताइस")
        add(28, "अट्ठाईस", "अट्ठाइस", "अठाईस"); add(29, "उनतीस", "उन्तीस"); add(30, "तीस", "tees", "tis", "thirty"); add(31, "इकतीस", "इकत्तीस"); add(32, "बत्तीस"); add(33, "तैंतीस", "तेंतीस")
        add(34, "चौंतीस", "चौतीस"); add(35, "पैंतीस", "पेंतीस"); add(36, "छत्तीस"); add(37, "सैंतीस", "सेंतीस"); add(38, "अड़तीस", "अड़तीस"); add(39, "उनतालीस", "उन्तालीस")
        add(40, "चालीस", "chalis", "chaalis", "forty"); add(41, "इकतालीस"); add(42, "बयालीस", "बयालिस"); add(43, "तैंतालीस", "तेंतालीस"); add(44, "चवालीस", "चौवालीस"); add(45, "पैंतालीस", "पेंतालीस", "पहतालीस", "पैतालीस")
        add(46, "छियालीस", "छयालीस"); add(47, "सैंतालीस", "सेंतालीस"); add(48, "अड़तालीस", "अड़तालीस"); add(49, "उनचास", "उन्चास"); add(50, "पचास", "pachas", "pachaas", "fifty")
        add(51, "इक्यावन"); add(52, "बावन"); add(53, "तिरपन", "तिरेपन"); add(54, "चौवन", "चौअन"); add(55, "पचपन"); add(56, "छप्पन"); add(57, "सत्तावन"); add(58, "अट्ठावन", "अठावन"); add(59, "उनसठ")
        add(60, "साठ", "saath", "sixty"); add(61, "इकसठ"); add(62, "बासठ"); add(63, "तिरसठ", "तिरेसठ"); add(64, "चौंसठ", "चौसठ"); add(65, "पैंसठ", "पेंसठ"); add(66, "छियासठ", "छयासठ")
        add(67, "सड़सठ", "सड़सठ", "सरसठ"); add(68, "अड़सठ", "अड़सठ"); add(69, "उनहत्तर"); add(70, "सत्तर", "sattar", "seventy"); add(71, "इकहत्तर"); add(72, "बहत्तर"); add(73, "तिहत्तर")
        add(74, "चौहत्तर"); add(75, "पचहत्तर"); add(76, "छिहत्तर"); add(77, "सतहत्तर"); add(78, "अठहत्तर"); add(79, "उन्यासी", "उनासी"); add(80, "अस्सी", "assi", "eighty")
        add(81, "इक्यासी"); add(82, "बयासी"); add(83, "तिरासी"); add(84, "चौरासी"); add(85, "पचासी"); add(86, "छियासी"); add(87, "सत्तासी"); add(88, "अट्ठासी", "अठासी"); add(89, "नवासी")
        add(90, "नब्बे", "nabbe", "ninety"); add(91, "इक्यानवे", "इक्यानबे"); add(92, "बानवे", "बानबे"); add(93, "तिरानवे", "तिरानबे"); add(94, "चौरानवे", "चौरानबे")
        add(95, "पंचानवे", "पंचानबे", "पचानवे"); add(96, "छियानवे", "छियानबे"); add(97, "सत्तानवे", "सत्तानबे"); add(98, "अट्ठानवे", "अट्ठानबे", "अठानवे"); add(99, "निन्यानवे", "निन्यानबे")
    }
    private val multipliers: Map<String, Long> = buildMap {
        fun add(n: Long, vararg w: String) = w.forEach { put(norm(it), n) }
        add(100, "सौ", "sau", "hundred"); add(1_000, "हज़ार", "हजार", "hazar", "hazaar", "hajar", "thousand", "k")
        add(100_000, "लाख", "lakh", "lakhs", "lac", "lacs"); add(1_000_000, "million"); add(10_000_000, "करोड़", "करोड़", "करोड", "crore", "crores", "cr", "karod", "karor")
    }
    private val fractions = mapOf("आधा" to "0.5", "आधे" to "0.5", "aadha" to "0.5", "half" to "0.5", "डेढ़" to "1.5", "डेढ़" to "1.5", "डेढ" to "1.5", "dedh" to "1.5", "derh" to "1.5",
        "ढाई" to "2.5", "अढ़ाई" to "2.5", "dhai" to "2.5", "adhai" to "2.5", "सवा" to "1.25", "sava" to "1.25", "sawa" to "1.25").mapKeys { norm(it.key) }
    private val plusHalf = setOf("साढ़े", "साढ़े", "साढे", "sadhe", "saadhe").map(::norm).toSet()
    private val minusQuarter = setOf("पौने", "paune")
    private val englishTens = setOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    /** "बता दो", "निकाल दो": here "दो" means "give", not two. */
    private val verbStems = setOf("बता", "कर", "निकाल", "घटा", "जोड़", "जोड़", "लगा", "हटा", "दे", "बोल", "दिखा", "bata", "kar", "nikal", "ghata", "jod", "laga", "hata", "de", "bol", "dikha").map(::norm).toSet()
    private val money = setOf("₹", "rs", "rs.", "रुपये", "रुपए", "रुपया", "रु", "रु.", "rupees", "rupee", "rupaye", "inr")

    fun tokens(text: String): List<String> {
        var s = norm(text).lowercase().map { c -> if (c in '०'..'९') '0' + (c - '०') else c }.joinToString("")
        s = s.replace(Regex("(?<=\\d),(?=\\d)"), "").replace("%", " percent ").replace("₹", " ")
        s = s.replace(Regex("(जी|जे)\\s*\\.?\\s*एस\\s*\\.?\\s*टी"), "gst").replace(Regex("\\bg\\s*\\.?\\s*s\\s*\\.?\\s*t\\b"), "gst")
        s = s.replace(Regex("[+*/×÷=]")) { " ${it.value} " }.replace(Regex("(?<=\\d)\\s*[-−]\\s*(?=\\d)"), " - ").replace(Regex("(?<=\\d)(k|cr)\\b"), " $1")
        return s.split(Regex("\\s+")).map { it.trim(',', '?', '!', '।', ':', ';', '"', '\'', '(', ')').trimEnd('.') }.filter { it.isNotEmpty() && it !in money }
    }

    /** The sentence as numbers and the words between them. */
    fun items(text: String): List<Item> {
        val t = tokens(text)
        val out = ArrayList<Item>()
        var total = BigDecimal.ZERO; var current: BigDecimal? = null; var adjust = BigDecimal.ZERO; var open = false; var lastBig = Long.MAX_VALUE
        fun close() {
            if (open) out += Item.Num(total + (current?.plus(adjust) ?: BigDecimal.ZERO))
            total = BigDecimal.ZERO; current = null; adjust = BigDecimal.ZERO; open = false; lastBig = Long.MAX_VALUE
        }
        fun start(v: BigDecimal) { if (current != null) close(); current = v; open = true }
        for ((i, w) in t.withIndex()) {
            val digits = w.toBigDecimalOrNull()?.takeIf { w[0].isDigit() }
            val isGive = (w == "दो" || w == "do") && (i == t.lastIndex || t.getOrNull(i - 1) in verbStems)
            when {
                digits != null -> start(digits)
                w in plusHalf -> { close(); adjust = BigDecimal("0.5"); open = true }
                w in minusQuarter -> { close(); adjust = BigDecimal("-0.25"); open = true }
                w in fractions -> start(BigDecimal(fractions.getValue(w)))
                w in small && !isGive -> {
                    val n = BigDecimal(small.getValue(w))
                    val c = current
                    // "एक सौ पच्चीस": tens and units follow the hundreds.
                    val afterHundreds = c != null && c.signum() > 0 && c.remainder(BigDecimal(100)).signum() == 0 && n < BigDecimal(100)
                    // "forty five": English says tens and units as two words.
                    val afterTens = c != null && t.getOrNull(i - 1) in englishTens && n < BigDecimal.TEN && n.signum() > 0
                    if (c != null && (afterHundreds || afterTens)) current = c + n else start(n)
                }
                w in multipliers && (open || w != "k") && !(w == "k" && current == null) -> {
                    val m = multipliers.getValue(w)
                    if (m == 100L) { current = (current ?: BigDecimal.ONE) * BigDecimal(100); open = true }
                    else {
                        if (m >= lastBig) close()                     // "2 लाख 3 लाख" are two numbers
                        total += ((current ?: BigDecimal.ONE) + adjust) * BigDecimal(m); current = null; adjust = BigDecimal.ZERO; open = true; lastBig = m
                    }
                }
                else -> { close(); out += Item.Word(w) }
            }
        }
        close()
        return out
    }

    /** 125000 -> "1,25,000". Two decimals at most. */
    fun format(v: BigDecimal): String {
        val r = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
        val plain = r.abs().toPlainString(); val whole = plain.substringBefore('.'); val frac = plain.substringAfter('.', "")
        val grouped = if (whole.length <= 3) whole else whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + whole.takeLast(3)
        return (if (r.signum() < 0) "-" else "") + grouped + if (frac.isEmpty()) "" else ".$frac"
    }

    /** For the voice: 125000 -> "1 लाख 25 हज़ार". */
    fun hindi(v: BigDecimal): String {
        val r = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
        if (r.scale() > 0 || r.abs() < BigDecimal(1000)) return (if (r.signum() < 0) "माइनस " else "") + r.abs().toPlainString()
        var n = r.abs().toBigInteger()
        val parts = ArrayList<String>()
        for ((size, name) in listOf(10_000_000L to "करोड़", 100_000L to "लाख", 1_000L to "हज़ार")) {
            val q = n / size.toBigInteger()
            if (q.signum() > 0) { parts += "$q $name"; n -= q * size.toBigInteger() }
        }
        if (n.signum() > 0) parts += n.toString()
        return (if (r.signum() < 0) "माइनस " else "") + parts.joinToString(" ")
    }
}

/**
 * Sums a business owner asks all day: a percentage, GST on or inside an amount, a discount, profit
 * and margin, simple interest, plain arithmetic. Worked out exactly and at once: a language model
 * is slow at this and often wrong.
 */
object Calculator {
    data class Answer(val text: String, val speechHi: String)

    private fun set(vararg w: String): Set<String> = w.map(SpokenNumbers::norm).toSet()

    private val percent = set("percent", "percentage", "pratishat", "parsent", "persent", "प्रतिशत", "परसेंट", "पर्सेंट", "फीसदी", "फ़ीसदी")
    private val gst = set("gst", "जीएसटी", "tax", "टैक्स", "vat", "वैट")
    private val discount = set("discount", "डिस्काउंट", "छूट", "chhoot", "chhut", "off")
    private val interest = set("interest", "ब्याज", "byaj", "byaaj", "सूद", "sood")
    private val years = set("साल", "वर्ष", "बरस", "year", "years", "saal", "sal")
    private val months = set("महीने", "महीना", "माह", "month", "months", "mahine", "mahina")
    private val inside = set("included", "including", "inclusive", "शामिल", "निकालो", "निकाल", "निकालकर", "हटाओ", "हटा", "हटाकर", "hatao", "hata", "nikalo", "nikal", "without", "excluding", "बिना", "bina")
    private val plus = set("+", "plus", "प्लस", "जोड़", "जोड़ो", "जोड़कर", "जोड़", "जोड़ो", "jod", "jodo", "जमा", "add")
    private val minus = set("-", "−", "minus", "माइनस", "घटा", "घटाओ", "घटाकर", "ghata", "ghatao", "subtract", "less")
    private val times = set("*", "x", "×", "into", "इंटू", "गुणा", "गुना", "बुना", "guna", "multiplied", "multiply", "times")
    private val divide = set("/", "÷", "divided", "divide", "भाग", "bhag", "बटा", "डिवाइड", "डिवाइडेड")
    private val profit = set("profit", "मुनाफा", "मुनाफ़ा", "munafa", "margin", "मार्जिन", "लाभ", "labh", "फायदा", "फ़ायदा", "fayda", "नफा", "नफ़ा", "बचा", "बचत")
    private val buy = set("खरीद", "खरीदा", "खरीदी", "ख़रीद", "ख़रीदा", "kharid", "kharida", "khareed", "khareeda", "cost", "लागत", "lagat", "bought", "buy", "buying", "purchase", "purchased")
    private val sell = set("बिक्री", "बेचा", "बेची", "बेच", "bikri", "becha", "bech", "selling", "sell", "sold", "sale")
    /** Words of a plan or an order, not of a sum: "Gupta को 18% GST का bill भेजना है". */
    private val notASum = set("याद", "yaad", "remind", "कल", "tomorrow", "बजे", "baje", "meeting", "मीटिंग", "task", "भेज", "भेजना", "भेजो", "bhej", "bhejna", "bhejo", "call", "कॉल", "message", "मैसेज",
        "mail", "email", "bill", "बिल", "invoice", "payment", "पेमेंट", "order", "ऑर्डर", "remember")
    private val obligation = Regex("(ना|नी|ने|na|ni|ne)\\s+(है|हैं|hai|hain)\\s*$")
    /** "... कितना है": ends like "करना है", and asks for the sum. */
    private val askingHowMuch = Regex("(कितना|कितनी|कितने|kitna|kitni|kitne)\\s+(है|हैं|hai|hain)\\s*$")
    /** Small words that may stand in a spoken sum. Anything else in plain arithmetic means it is not one. */
    private val filler = set("कितना", "कितने", "कितनी", "होता", "होती", "होते", "होगा", "होगी", "होंगे", "है", "हैं", "हुआ", "बताओ", "बताइए", "बता", "दो", "करो", "कर", "करके", "का", "के", "की", "को", "से", "में",
        "पर", "और", "तो", "क्या", "जवाब", "इसे", "ise", "what", "is", "are", "how", "much", "equals", "equal", "=", "kitna", "kitne", "kitni", "hota", "hoga", "hai", "hain", "batao", "bata", "do", "karo", "kar", "ka", "ke",
        "ki", "ko", "se", "me", "mein", "par", "aur", "to", "kya", "calculate", "बराबर", "by", "the", "of", "and", "please", "tell", "me", "दीजिए", "dijiye")

    private val sumWords: Set<String> by lazy { filler + percent + gst + discount + interest + years + months + inside + plus + minus + times + divide + profit + buy + sell +
        set("on", "at", "for", "rate", "दर", "लगाकर", "लगाके", "lagakar", "बाद", "साथ", "amount", "total", "कुल", "टोटल", "price", "कीमत", "दाम", "simple", "साधारण", "with", "after", "before",
            "आएगा", "आएगी", "पड़ेगा", "लगेगा", "lagega", "बनेगा", "बनता", "banega", "निकलेगा", "percent", "कितने", "हुए", "माल", "this", "that", "if", "i", "it", "my") }

    private val c = MathContext.DECIMAL64
    private val hundred = BigDecimal(100)
    private fun f(v: BigDecimal) = SpokenNumbers.format(v)
    private fun h(v: BigDecimal) = SpokenNumbers.hindi(v)

    fun answer(said: String): Answer? {
        val trimmed = said.trim().trimEnd('.', '।', '?', '!')
        if (obligation.containsMatchIn(trimmed.lowercase()) && !askingHowMuch.containsMatchIn(trimmed.lowercase())) return null
        val items = SpokenNumbers.items(trimmed)
        if (items.size > 16) return null
        val words = items.filterIsInstance<SpokenNumbers.Item.Word>().map { it.text }
        val nums = items.withIndex().filter { it.value is SpokenNumbers.Item.Num }.map { it.index to (it.value as SpokenNumbers.Item.Num).value }
        if (nums.size < 2 || words.any { it in notASum }) return null
        fun wordAt(i: Int) = (items.getOrNull(i) as? SpokenNumbers.Item.Word)?.text
        fun has(set: Set<String>) = words.any { it in set }

        // "Verma ने 45000 का माल 18 प्रतिशत छूट पर माँगा" tells something; it does not ask for a sum.
        if (words.count { it !in sumWords } > 1) return null

        if (has(percent)) {
            val p = nums.firstOrNull { wordAt(it.first + 1) in percent }
            if (p == null) return shareOf(nums, ::wordAt)
            val rate = p.second
            val others = nums.filter { it.first != p.first }
            if (has(interest)) {
                val span = others.firstOrNull { wordAt(it.first + 1) in years || wordAt(it.first + 1) in months }
                val base = others.singleOrNull { it.first != span?.first }?.second ?: return null
                val t = when { span == null -> BigDecimal.ONE; wordAt(span.first + 1) in months -> span.second.divide(BigDecimal(12), c); else -> span.second }
                val i = base.multiply(rate).divide(hundred, c).multiply(t)
                return Answer("Simple interest on ${f(base)} at ${f(rate)}% for ${span?.let { "${f(it.second)} ${if (wordAt(it.first + 1) in months) "months" else "years"}" } ?: "1 year"} is ${f(i)}. Total ${f(base + i)}.",
                    "साधारण ब्याज ${h(i)} होगा, कुल ${h(base + i)}।")
            }
            val base = others.singleOrNull()?.second ?: return null
            val part = base.multiply(rate).divide(hundred, c)
            return when {
                has(gst) -> {
                    val label = if (words.any { it == "gst" || it == "जीएसटी" }) "GST" else "Tax"
                    val labelHi = if (label == "GST") "जीएसटी" else "टैक्स"
                    if (has(inside) || Regex("(में|mein|me) (से|se)").containsMatchIn(trimmed.lowercase())) {
                        val before = base.divide(BigDecimal.ONE + rate.divide(hundred, c), c)
                        Answer("${f(base)} including ${f(rate)}% $label: ${f(before)} before tax, $label ${f(base - before)}.", "टैक्स से पहले ${h(before)}, $labelHi ${h(base - before)}।")
                    } else Answer("$label at ${f(rate)}% on ${f(base)} is ${f(part)}. Total ${f(base + part)}.", "${h(rate)} प्रतिशत $labelHi ${h(part)} है, कुल ${h(base + part)}।")
                }
                has(discount) -> Answer("${f(rate)}% off ${f(base)} is ${f(part)}. Price after discount ${f(base - part)}.", "छूट ${h(part)}, छूट के बाद कीमत ${h(base - part)}।")
                has(plus) -> Answer("${f(base)} plus ${f(rate)}% is ${f(base + part)}.", "जवाब ${h(base + part)} है।")
                has(minus) -> Answer("${f(base)} less ${f(rate)}% is ${f(base - part)}.", "जवाब ${h(base - part)} है।")
                else -> Answer("${f(rate)}% of ${f(base)} is ${f(part)}.", "${h(base)} का ${h(rate)} प्रतिशत ${h(part)} होता है।")
            }
        }

        if (nums.size == 2 && has(buy) && has(sell)) {
            val buyFirst = words.indexOfFirst { it in buy } < words.indexOfFirst { it in sell }
            val cost = if (buyFirst) nums[0].second else nums[1].second
            val sale = if (buyFirst) nums[1].second else nums[0].second
            if (cost.signum() <= 0 || sale.signum() <= 0) return null
            val gain = sale - cost
            val onCost = gain.abs().multiply(hundred).divide(cost, c); val onSale = gain.abs().multiply(hundred).divide(sale, c)
            return if (gain.signum() >= 0) Answer("Profit ${f(gain)}: ${f(onCost)}% on cost, ${f(onSale)}% margin on the selling price.", "मुनाफ़ा ${h(gain)}, लागत पर ${h(onCost)} प्रतिशत, बिक्री पर ${h(onSale)} प्रतिशत मार्जिन।")
            else Answer("Loss ${f(gain.abs())}: ${f(onCost)}% of the cost.", "घाटा ${h(gain.abs())}, लागत का ${h(onCost)} प्रतिशत।")
        }
        return arithmetic(items, nums.map { it.second }, words)
    }

    /** "450, 9000 का कितना प्रतिशत है", "what percent of 9000 is 450". */
    private fun shareOf(nums: List<Pair<Int, BigDecimal>>, wordAt: (Int) -> String?): Answer? {
        if (nums.size != 2) return null
        val whole = nums.firstOrNull { wordAt(it.first + 1) in set("का", "के", "की", "ka", "ke", "ki") || wordAt(it.first - 1) == "of" } ?: return null
        val part = nums.first { it.first != whole.first }.second
        if (whole.second.signum() == 0) return null
        val share = part.multiply(hundred).divide(whole.second, c)
        return Answer("${f(part)} is ${f(share)}% of ${f(whole.second)}.", "${h(part)}, ${h(whole.second)} का ${h(share)} प्रतिशत है।")
    }

    private fun arithmetic(items: List<SpokenNumbers.Item>, nums: List<BigDecimal>, words: List<String>): Answer? {
        fun op(w: String) = when (w) { in plus -> '+'; in minus -> '-'; in times -> '×'; in divide -> '÷'; else -> null }
        if (words.any { op(it) == null && it !in filler }) return null
        val ops = words.mapNotNull { op(it) }
        val sequence: List<Any> = when {
            // "5000 में से 1250 घटाओ", "90000 को 12 से भाग दो": two numbers and what to do with them, in any word order.
            nums.size == 2 && ops.size == 1 -> listOf(nums[0], ops[0], nums[1])
            else -> {
                // "450 plus 380 minus 30": an operation between every two numbers.
                val seq = ArrayList<Any>()
                for (it in items) when (it) {
                    is SpokenNumbers.Item.Num -> { if (seq.lastOrNull() is BigDecimal) return null; seq += it.value }
                    is SpokenNumbers.Item.Word -> op(it.text)?.let { o -> if (seq.lastOrNull() !is BigDecimal) return null; seq += o }
                }
                if (seq.size < 3 || seq.last() !is BigDecimal) return null
                seq
            }
        }
        // Multiplication and division first, then left to right.
        val terms = ArrayList<BigDecimal>(); val signs = ArrayList<Char>()
        var acc = sequence[0] as BigDecimal
        var i = 1
        while (i < sequence.size) {
            val o = sequence[i] as Char; val v = sequence[i + 1] as BigDecimal
            when (o) {
                '×' -> acc = acc.multiply(v, c)
                '÷' -> { if (v.signum() == 0) return null; acc = acc.divide(v, c) }
                else -> { terms += acc; signs += o; acc = v }
            }
            i += 2
        }
        terms += acc
        var result = terms[0]
        for (k in signs.indices) result = if (signs[k] == '+') result + terms[k + 1] else result - terms[k + 1]
        val shown = sequence.joinToString(" ") { if (it is BigDecimal) f(it) else it.toString() }
        return Answer("$shown = ${f(result)}.", "जवाब ${h(result)} है।")
    }
}
