package com.deepranjan.ai.core.speech

/**
 * Words given to the speech model before a spoken command, as if they had just been said. The Hindi
 * model was trained on Hindi; English words that everyone uses on a phone ("torch", "alarm",
 * "timer") it writes by ear, or loses. Seeing them spelled makes it write them.
 */
object CommandVocabulary {
    /** The same for the small model that writes English requests. */
    const val ENGLISH = "Play songs on YouTube. Open WhatsApp. Call papa. Set an alarm for 6 am. Set a timer for 10 minutes. What is the time? Turn on the torch. Book a Rapido. Today's top news. Remind me at 5 pm."

    const val PROMPT = "टॉर्च जला दो। अलार्म लगा दो। टाइमर लगाओ। कैमरा खोलो। व्हाट्सऐप मैसेज। जीएसटी, प्रतिशत, मीटिंग, बैंक, पेमेंट, कॉल, गाना, यूट्यूब, न्यूज़, रैपिडो।"
}
