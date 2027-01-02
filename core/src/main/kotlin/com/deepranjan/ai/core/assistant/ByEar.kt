package com.deepranjan.ai.core.assistant

/**
 * Words a speech recogniser writes for other words, put right where the sentence leaves no doubt which was said.
 *
 * Heard on the user's phone (Google's own Hindi recognition, 2026): "आज क्या काम हैं" came out as "आज क्या कम है", and
 * the answer was about prices. Only whole short sentences of a known shape are changed; "दाम क्या कम है" is left alone.
 */
object ByEar {
    private const val KAM = "(?<![\\p{L}\\p{M}])कम(?![\\p{L}\\p{M}])"
    private val tasksMeant = listOf(
        // "आज क्या कम है", "कल के क्या कम हैं", "मेरे कितने कम बाकी हैं"
        Regex("^(आज|कल|परसों|अभी|मेरा|मेरे|मेरी)?\\s*(के|का|की|के लिए)?\\s*(क्या|क्या क्या|कौन ?सा|कौन ?से|कितने)\\s+$KAM\\s+(है|हैं|बाकी|बचा|बचे|पेंडिंग)(\\s+(है|हैं))?$"),
        // "मेरा कौन सा कम बाकी है", "आज का कम बताओ"
        Regex("^(आज|कल|परसों|मेरा|मेरे|मेरी)\\s+(का|के|की)?\\s*(कौन ?सा\\s+|कौन ?से\\s+)?$KAM\\s+(बाकी|बचा|बचे|बताओ|बताइए|सुनाओ|दिखाओ)(\\s+(है|हैं))?$"))

    /**
     * The phone's recognition joins a repeated word with a hyphen ("क्या-क्या", "धीरे-धीरे"); every rule knows these as two
     * words. With the hyphen "आज मुझे क्या-क्या करना है" was not known as a question about the day, and "तुम क्या-क्या कर सकते हो"
     * took the language model 37 seconds. A minus between figures ("5000-20") is left alone.
     */
    private val joined = Regex("(?<=[\\u0900-\\u097F])-(?=[\\u0900-\\u097F])")

    fun fix(text: String): String {
        val words = text.replace(joined, " ")
        val t = words.trim().trimEnd('।', '?', '.', '!').trim()
        return if (tasksMeant.any { it.containsMatchIn(t) }) words.replace(Regex(KAM), "काम") else words
    }
}

/**
 * The few things people say to an assistant that need no thinking: a greeting, thanks, "how are you", "who are you".
 * Answered at once. On the user's phone the language model took eight seconds over "आप कैसे हैं".
 *
 * Only a whole sentence is taken: "नमस्ते, कल की मीटिंग कब है" is a question, not a greeting.
 */
object SmallTalk {
    enum class Kind { GREETING, HOW_ARE_YOU, THANKS, WHO_ARE_YOU, WHAT_CAN_YOU_DO, BYE }

    private fun whole(vararg forms: String) = Regex("^(${forms.joinToString("|")})$", RegexOption.IGNORE_CASE)

    private val rules = listOf(
        Kind.HOW_ARE_YOU to whole("(और |aur )?(आप|तुम|तू)? ?(कैसे|कैसी|कैसा) (हैं|है|हो)( आप| तुम)?", "(आप|तुम) ?(कैसे|कैसी) (हैं|हो) (आज|अभी)", "क्या हाल( चाल)? (है|हैं)", "(aap|tum)? ?(kaise|kaisi) (hain|hai|ho)", "kya haal( chaal)? (hai|hain)",
            "how are you( doing)?( today)?", "how do you do", "हाउ आर यू"),
        Kind.THANKS to whole("(बहुत |bahut )?(बहुत |bahut )?(धन्यवाद|शुक्रिया|थैंक यू|थैंक्यू|थैंक्स|थैंक यू सो मच|dhanyavaad|dhanyawad|shukriya)( आपका| जी| दीप| डीप)?", "thank you( so much| very much)?", "thanks( a lot)?", "आपका (बहुत )?(धन्यवाद|शुक्रिया)"),
        Kind.WHO_ARE_YOU to whole("(आप|तुम|तू) कौन (हैं|हो|है)", "(आपका|तुम्हारा|तेरा) (क्या )?नाम क्या (है|हैं)", "(आपका|तुम्हारा) नाम (बताओ|बताइए)", "(aap|tum) kaun (hain|ho)", "(aapka|tumhara) naam kya hai",
            "who are you", "what is your name", "what's your name"),
        Kind.WHAT_CAN_YOU_DO to whole("(आप|तुम) क्या( क्या)? कर (सकते|सकती) (हैं|हो)", "(आप|तुम) (मेरे लिए |मेरी )?क्या( क्या)? (कर|मदद कर) (सकते|सकती) (हैं|हो)", "(tum|aap) kya( kya)? kar (sakte|sakti) (ho|hain)",
            "what can you do( for me)?", "(आप|तुम) किस काम (आते|आती) (हैं|हो)"),
        Kind.BYE to whole("(बाय|बाय बाय|अलविदा|गुड नाइट|शुभ रात्रि|फिर मिलते हैं|फिर मिलेंगे|bye|bye bye|good ?night|goodbye|see you)( दीप| डीप| जी)?"),
        Kind.GREETING to whole("(नमस्ते|नमस्कार|प्रणाम|हेलो|हैलो|हलो|हाय|हाई|राम राम|जय श्री कृष्ण|जय श्री राम|सुप्रभात|शुभ प्रभात|गुड मॉर्निंग|गुड मोर्निंग|गुड आफ्टरनून|गुड इवनिंग|गुड ईवनिंग|hello|hi|hey|namaste|namaskar|good ?(morning|afternoon|evening))( दीप| डीप| जी| deep)?"))

    /** Which of these [said] is, as a whole sentence; null for everything else. */
    fun kind(said: String): Kind? {
        val t = said.trim().replace(Regex("[।?!.,]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty() || t.split(' ').size > 7) return null
        return rules.firstOrNull { it.second.containsMatchIn(t) }?.first
    }

    /** The spoken Hindi answer and the same in English for the screen. [greeting] is the greeting for this hour of the day. */
    fun answer(kind: Kind, nameHi: String, greeting: String): Pair<String, String> = when (kind) {
        Kind.GREETING -> "Hello. What can I do for you?" to "$greeting बताइए, क्या करना है?"
        Kind.HOW_ARE_YOU -> "I am well. What can I do for you?" to "मैं बिल्कुल ठीक हूँ, $nameHi। बताइए, क्या करना है?"
        Kind.THANKS -> "You are welcome." to "आपका स्वागत है, $nameHi।"
        Kind.WHO_ARE_YOU -> "I am Deep, your personal assistant. I run on this phone itself, without the internet." to "मैं डीप हूँ, आपका निजी सहायक। मैं इसी फ़ोन पर चलता हूँ, बिना इंटरनेट के।"
        Kind.WHAT_CAN_YOU_DO -> "I can set alarms, timers and reminders, note tasks and meetings, tell you your day, do sums and GST, make calls, open apps, and answer questions." to
            "मैं अलार्म, टाइमर और रिमाइंडर लगा सकता हूँ, आपके काम और मीटिंग याद रख सकता हूँ, दिन की योजना बता सकता हूँ, हिसाब और जीएसटी निकाल सकता हूँ, कॉल लगा सकता हूँ, ऐप खोल सकता हूँ और आपके सवालों के जवाब दे सकता हूँ।"
        Kind.BYE -> "Goodbye." to "ठीक है $nameHi, फिर मिलते हैं।"
    }
}

/**
 * Whether an answer of the model says that it does not know or cannot see the thing now ("मेरे पास लाइव जानकारी नहीं है",
 * "I don't have real-time access"): then the question is looked up instead of that being said.
 */
object DoesNotKnow {
    private val says = Regex("(जानकारी नहीं|नहीं दे सकत|नहीं बता सकत|पता नहीं|एक्सेस नहीं|access नहीं|लाइव|रियल[- ]?टाइम|real[- ]?time|live (data|news|information)|" +
        "don'?t have (access|information)|do not have (access|information)|cannot (check|access|browse)|can'?t (check|access|browse)|not able to (check|access))", RegexOption.IGNORE_CASE)
    fun saysSo(answer: String): Boolean = answer.isNotBlank() && says.containsMatchIn(answer)

}
