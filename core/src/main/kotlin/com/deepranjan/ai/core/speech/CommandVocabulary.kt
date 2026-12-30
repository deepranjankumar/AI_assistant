package com.deepranjan.ai.core.speech

/**
 * Words given to the speech model before a spoken command, as if they had just been said. The Hindi
 * model was trained on Hindi; English words that everyone uses on a phone ("torch", "alarm",
 * "timer") it writes by ear, or loses. Seeing them spelled makes it write them.
 */
object CommandVocabulary {
    const val PROMPT = "टॉर्च जला दो। अलार्म लगा दो। टाइमर लगाओ। कैमरा खोलो। व्हाट्सऐप मैसेज। जीएसटी, प्रतिशत, मीटिंग, बैंक, पेमेंट, कॉल, गाना, यूट्यूब, न्यूज़, रैपिडो।"
}
