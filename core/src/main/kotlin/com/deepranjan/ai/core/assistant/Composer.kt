package com.deepranjan.ai.core.assistant

/**
 * "Make a business plan for a second shop", "Verma को देरी के लिए पत्र लिखो", "meeting का agenda बनाओ":
 * a request to write something longer. The language model writes it; this only recognises the request.
 */
object Composer {
    private const val DOC = "business plan|बिज़नेस प्लान|बिजनेस प्लान|marketing plan|मार्केटिंग प्लान|sales plan|सेल्स प्लान|action plan|proposal|प्रपोज़ल|प्रपोजल|प्रस्ताव|letter|लेटर|पत्र|application|एप्लीकेशन|आवेदन|" +
        "notice|नोटिस|agenda|एजेंडा|speech|भाषण|quotation|कोटेशन|advertisement|विज्ञापन|caption|कैप्शन|script|स्क्रिप्ट|essay|निबंध|job description|policy|strategy|रणनीति|checklist|चेकलिस्ट|slogan|स्लोगन|tagline|" +
        "budget|बजट|plan|प्लान|योजना|post|पोस्ट"
    private val english = Regex("^(please\\s+)?(make|create|write|draft|prepare|give me|generate|build)\\s+(me\\s+)?((a|an|the|one|some|my|our)\\s+)?(\\S+\\s+){0,3}?($DOC)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)
    private val hindi = Regex("(?<![\\p{L}\\p{M}])($DOC)\\s+(\\S+\\s+){0,2}?(बनाओ|बना दो|बनाकर दो|बनाइए|लिखो|लिख दो|लिखकर दो|लिखिए|तैयार करो|तैयार कर दो|banao|bana do|banaiye|likho|likh do|likhiye|taiyar karo|tayar karo|draft karo|ready karo)\\s*[.।!]*$",
        RegexOption.IGNORE_CASE)
    /** "आज का प्लान बनाओ", "plan my day": that is the daily planner, not a document. */
    private val dayPlan = Regex("(?<![\\p{L}\\p{M}])(आज|कल|परसों|today|tomorrow|aaj|kal|दिन|day|week|हफ्ते|हफ़्ते|schedule|शेड्यूल)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)
    private val plainPlan = setOf("plan", "प्लान", "योजना")

    /** What is to be written ("business plan", "letter"), or null when the sentence asks for no document. */
    fun kind(said: String): String? {
        val text = said.trim()
        if (text.split(Regex("\\s+")).size > 40) return null
        val kind = (english.find(text)?.groupValues?.get(7) ?: hindi.find(text)?.groupValues?.get(1))?.lowercase() ?: return null
        return if (kind in plainPlan && dayPlan.containsMatchIn(text)) null else kind
    }
}
