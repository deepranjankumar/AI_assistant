package com.deepranjan.ai.engine

import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.NameMatcher
import com.deepranjan.ai.core.agent.WakeCapture
import com.deepranjan.ai.core.agent.WakeGate
import com.deepranjan.ai.core.agent.WakeDecision
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.core.assistant.IntentInterpreter
import com.deepranjan.ai.core.assistant.IntentType
import com.deepranjan.ai.core.decision.DecisionAnalysis
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.core.meeting.MeetingSummarizer
import com.deepranjan.ai.core.memory.HybridRetriever
import com.deepranjan.ai.core.memory.Indexed
import com.deepranjan.ai.core.review.ReviewParser
import com.deepranjan.ai.core.speech.Audio
import com.deepranjan.ai.core.speech.SentenceStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.abs

/**
 * Runs the real models through the same JNI bridge the phone uses (compiled for this machine).
 * Skipped unless -PnativeDir and -PmodelsDir are given; see scripts/test-ai.*.
 *
 * Model outputs vary, so assertions check facts that must hold for the feature to work
 * (valid structure, the right intent, the right names) rather than exact wording.
 */
class EngineIntegrationTest {

    companion object {
        private val nativeDir: String? = System.getProperty("deepranjan.native.dir")
        private val modelsDir: File? = System.getProperty("deepranjan.models.dir")?.let(::File)
        private val now: LocalDateTime = LocalDateTime.of(2026, 12, 29, 8, 0)   // a Tuesday
        private val devanagari = Regex("[\\u0900-\\u097F]")

        private var llm: LlamaModel? = null
        private var embedder: LlamaEmbedder? = null
        private var whisper: WhisperModel? = null

        private fun model(sub: String, prop: String, default: String): File =
            File(File(modelsDir, sub), System.getProperty(prop) ?: default)

        private fun rssMb(): Long = File("/proc/self/status").takeIf { it.exists() }?.readLines()
            ?.firstOrNull { it.startsWith("VmRSS:") }?.split(Regex("\\s+"))?.get(1)?.toLongOrNull()?.div(1024) ?: -1

        @BeforeClass @JvmStatic fun load() {
            assumeTrue("native libraries and models not configured", nativeDir != null && modelsDir?.isDirectory == true)
            val before = rssMb()
            llm = LlamaModel.load(model("llm", "deepranjan.llm", "gemma-4-E2B-it-Q4_K_M.gguf"), contextSize = 4096, threads = System.getenv("PHONE_THREADS")?.toInt() ?: 4)
            println("[engine] system: ${LlamaRuntime.systemInfo().trim()}")
            println("[engine] chat model loaded: ${llm!!.modelBytes / 1_000_000} MB file, context ${llm!!.contextSize}, process RSS $before -> ${rssMb()} MB")
        }

        @AfterClass @JvmStatic fun unload() {
            llm?.close(); embedder?.close(); whisper?.close()
        }
    }

    private fun chat() = llm!!
    private fun gen(system: String, user: String, schema: String?, maxTokens: Int = 400) = runBlocking {
        chat().generate(LlmRequest(listOf(LlmMessage.system(system), LlmMessage.user(user)), maxTokens, 0.2f, schema))
    }

    @Test fun commandsAreUnderstoodInHindiEnglishAndHinglish() {
        data class Case(val text: String, val types: Set<IntentType>, val date: LocalDate?, val time: LocalTime?)
        val today = now.toLocalDate()
        val cases = listOf(
            Case("कल मुझे distributor से मिलना है।", setOf(IntentType.ADD_MEETING, IntentType.ADD_TASK), today.plusDays(1), null),
            Case("Remind me to call the bank at 4 pm today.", setOf(IntentType.ADD_REMINDER), today, LocalTime.of(16, 0)),
            Case("परसों सुबह दस बजे डॉक्टर के पास जाना है।", setOf(IntentType.ADD_MEETING, IntentType.ADD_TASK, IntentType.ADD_REMINDER), today.plusDays(2), LocalTime.of(10, 0)),
            Case("Kal shaam 6 baje Sharma ji ke saath meeting rakh do.", setOf(IntentType.ADD_MEETING), today.plusDays(1), LocalTime.of(18, 0)),
            Case("याद रखना कि मुझे सुबह की चाय बिना चीनी के पसंद है।", setOf(IntentType.ADD_MEMORY), null, null),
            Case("GST return file kar diya hai, usko complete mark kar do.", setOf(IntentType.COMPLETE_TASK), null, null),
            Case("आज मेरे कौन कौन से काम बाकी हैं?", setOf(IntentType.QUERY), today, null),
            Case("मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?", setOf(IntentType.DECISION_SUPPORT), null, null),
            Case("Friday ko supplier ka payment karna hai, bahut zaroori hai.", setOf(IntentType.ADD_TASK, IntentType.ADD_REMINDER), LocalDate.of(2027, 1, 1), null),
            Case("अगले सोमवार को टीम के साथ sales review करना है।", setOf(IntentType.ADD_MEETING, IntentType.ADD_TASK), LocalDate.of(2027, 1, 4), null)
        )
        var outTokens = 0; var promptTokens = 0; var reused = 0
        val wrong = ArrayList<String>()
        for (c in cases) {
            val r = gen(Prompts.intentSystem("Deepranjan"), Prompts.intentUser(c.text, now), Prompts.intentSchema, 160)
            outTokens += r.generatedTokens; promptTokens += r.promptTokens; reused += chat().lastStats!!.reusedTokens
            val i = IntentInterpreter.fromModelOutput(r.text, c.text, now)
            assertNotNull("unparseable output for '${c.text}': ${r.text}", i)
            if (i!!.type !in c.types) wrong += "${c.text} -> ${i.type}"
            if (c.date != null) assertEquals("date for '${c.text}'", c.date, i.date)
            if (c.time != null) assertEquals("time for '${c.text}'", c.time, i.time)
            assertTrue("title must not be empty", i.title.isNotBlank())
        }
        println("[engine] intents: ${cases.size - wrong.size}/${cases.size} correct; wrong: $wrong; per request on average ${outTokens / cases.size} tokens written, " +
            "${promptTokens / cases.size} prompt tokens of which ${reused / cases.size} already held from the previous request")
        assertTrue("too many misunderstood commands: $wrong", wrong.size <= 1)
        // The fixed instructions must not be read again for every request.
        assertTrue("instructions should be reused between requests", reused / cases.size > promptTokens / cases.size / 2)
    }

    private val savedInfo = """
        Remembered facts:
        - Verma Traders gets 45 days credit [Business / project; confirmed; saved 2026-12-20]
        - Morning tea without sugar [Preference; confirmed; saved 2026-12-01]
        Open tasks:
        - Finish warehouse audit | due today (2026-12-29)
        - Pay supplier | due tomorrow (2026-12-30)
        Meetings:
        - Sharma ji review | today (2026-12-29) 16:00 | with Sharma ji
    """.trimIndent()

    @Test fun answersComeFromSavedInformationAndUnknownsAreAdmitted() {
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        val known = JsonTools.firstObject(gen(sys, "Verma Traders ko kitne din ka credit milta hai?", Prompts.replySchema).text)!!
        assertTrue("answer should state 45 days: ${known.str("display_en")}", known.str("display_en").contains("45"))
        assertTrue("speech must be Hindi: ${known.str("speech_hi")}", devanagari.containsMatchIn(known.str("speech_hi")))
        assertFalse("screen text must be English", devanagari.containsMatchIn(known.str("display_en")))

        val unknown = JsonTools.firstObject(gen(sys, "What is Gupta Enterprises' phone number?", Prompts.replySchema).text)!!
        val text = unknown.str("display_en").lowercase()
        println("[engine] unknown-fact answer: ${unknown.str("display_en")}")
        assertFalse("must not invent a phone number: $text", Regex("\\d{5,}").containsMatchIn(text))
        assertTrue("should say it is not saved: $text", listOf("not", "don't", "do not", "no ").any { it in text })
    }

    /** Questions outside the saved records: answered from what the model knows; what changes daily is declined, not invented. */
    @Test fun generalQuestionsAreAnsweredAndLiveFactsAreNotInvented() {
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        fun ask(q: String) = JsonTools.firstObject(gen(sys, q, Prompts.replySchema).text)!!.also { println("[engine] general: $q -> ${it.str("display_en")} | ${it.str("speech_hi")}") }
        val capital = ask("What is the capital of Australia?")
        assertTrue("general knowledge: ${capital.str("display_en")}", capital.str("display_en").contains("Canberra", ignoreCase = true))
        val concept = ask("GST में input tax credit क्या होता है?")
        assertTrue("a business concept is explained: ${concept.str("display_en")}", concept.str("display_en").length > 40 && concept.str("display_en").contains("tax", ignoreCase = true))
        assertTrue("spoken in Hindi", devanagari.containsMatchIn(concept.str("speech_hi")))
        val live = ask("आज सोने का भाव क्या है?").str("display_en").lowercase()
        assertFalse("must not invent today's gold price: $live", Regex("\\d{4,}|\\d,\\d{3}").containsMatchIn(live))
    }

    /** A request made by voice gets only the spoken Hindi answer: right, and with about half the writing. */
    @Test fun aSpokenQuestionGetsOnlyTheSpokenAnswer() {
        val sys = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        assertFalse(sys.contains("display_en"))
        fun ask(q: String): Pair<String, Int> { val t0 = System.nanoTime(); val r = gen(sys, q, Prompts.voiceReplySchema, 220); val o = JsonTools.firstObject(r.text)!!
            println("VOICE $q -> ${o.str("speech_hi")} | ${r.generatedTokens} tokens, ${(System.nanoTime() - t0) / 1_000_000} ms"); assertTrue(o.str("display_en").isEmpty()); return o.str("speech_hi") to r.generatedTokens }
        val (credit, n1) = ask("Verma Traders ko kitne din ka credit milta hai?")
        assertTrue("the saved fact: $credit", credit.contains("45") || credit.contains("पैंतालीस")); assertTrue(devanagari.containsMatchIn(credit))
        val (capital, _) = ask("ऑस्ट्रेलिया की राजधानी क्या है?")
        assertTrue("general knowledge: $capital", capital.contains("कैनबरा") || capital.contains("कैनबेरा") || capital.contains("Canberra", true))
        val (unknown, _) = ask("Gupta Enterprises का phone number क्या है?")
        assertFalse("must not invent a number: $unknown", Regex("\\d{5,}").containsMatchIn(unknown))
        val gold = ask("आज सोने का भाव क्या है?").first
        assertFalse("must not invent a price: $gold", Regex("\\d{4,}").containsMatchIn(gold))
        assertTrue("short enough to say: $n1 tokens", n1 < 90)
        // What a speech model writes when it mishears: the answer must be one short request to say it again, not a long guess.
        val (lost, n2) = ask("प्लेस आदमी सहन यूट्यूब वो तेज गतम")
        assertTrue("asks to hear it again, briefly ($n2 tokens): $lost", n2 < 45 && listOf("दोबारा", "फिर से", "समझ", "सुन").any { it in lost })
    }

    /**
     * The fixed instructions of the spoken-answer prompt are read once and a copy is kept; a model that was unloaded
     * gets them back from the copy and has only the question left to read.
     */
    @Test fun instructionsThatWereReadArePutBackFromTheirCopy() = runBlocking {
        val nothing = com.deepranjan.ai.core.memory.ContextBuilder.NOTHING_RELATED
        val copy = File.createTempFile("instructions", ".bin")
        val file = model("llm", "deepranjan.llm", "gemma-4-E2B-it-Q4_K_M.gguf")
        try {
            val threads = System.getenv("PHONE_THREADS")?.toInt() ?: 4
            // Read them (the system prompt, a neutral word, one token) and keep the copy.
            LlamaModel.load(file, contextSize = 4096, threads = threads).use { m ->
                val t0 = System.nanoTime()
                val read = m.generate(LlmRequest(listOf(LlmMessage.system(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, nothing)), LlmMessage.user("ok")), 1, 0f))
                val readMs = (System.nanoTime() - t0) / 1_000_000
                assertTrue(m.saveState(copy))
                println("COPY read ${read.promptTokens} tokens in $readMs ms; the copy is ${copy.length() / 1_048_576} MB")
            }
            // A fresh model, as after the app was away: the copy is put back, then a question asked a minute later.
            LlamaModel.load(file, contextSize = 4096, threads = threads).use { m ->
                val t0 = System.nanoTime()
                assertTrue(m.loadState(copy))
                val backMs = (System.nanoTime() - t0) / 1_000_000
                val t1 = System.nanoTime()
                val r = m.generate(LlmRequest(listOf(LlmMessage.system(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now.plusMinutes(1), nothing)), LlmMessage.user("भारत की राजधानी क्या है")), 400, 0.2f, Prompts.voiceReplySchema))
                val st = m.lastStats!!
                val a = JsonTools.firstObject(r.text)?.str("speech_hi").orEmpty()
                println("COPY put back in $backMs ms; then ${st.promptTokens - st.reusedTokens} of ${st.promptTokens} prompt tokens were left to read (${st.promptMillis.toLong()} ms); answer after ${(System.nanoTime() - t1) / 1_000_000} ms: $a")
                assertTrue("most of the prompt must come from the copy: ${st.reusedTokens} of ${st.promptTokens}", st.reusedTokens > st.promptTokens * 6 / 10)
                assertTrue(a, a.contains("दिल्ली"))
                // A file that is not a copy is refused, and the model still answers afterwards.
                copy.writeText("not a copy")
                assertTrue(!m.loadState(copy))
                assertTrue(JsonTools.firstObject(m.generate(LlmRequest(listOf(LlmMessage.system(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, nothing)), LlmMessage.user("ताजमहल कहाँ है")), 400, 0.2f, Prompts.voiceReplySchema)).text)?.str("speech_hi").orEmpty().contains("आगरा"))
            }
        } finally { copy.delete() }
    }

    /**
     * A spoken general question is now given no records at all (reading them took the phone half a minute). The model
     * must still answer it from what it knows, and must still not invent what would have to be saved.
     */
    @Test fun withNoRelatedRecordsQuestionsAreStillAnsweredAndNothingIsInvented() {
        val sys = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, com.deepranjan.ai.core.memory.ContextBuilder.NOTHING_RELATED)
        fun said(q: String) = gen(sys, q, Prompts.voiceReplySchema, 400).let { r -> JsonTools.firstObject(r.text)?.str("speech_hi") ?: JsonTools.partialString(r.text, "speech_hi").orEmpty() }
        val asked = listOf("भारत की राजधानी क्या है" to "दिल्ली", "ऑस्ट्रेलिया की राजधानी क्या है" to "कैनबरा|कैनबेरा", "एक साल में कितने महीने होते हैं" to "12|बारह", "GST क्या होता है" to "टैक्स|कर|वस्तु|goods",
            "EMI का मतलब क्या है" to "किस्त|मासिक|equated|इक्वेटेड", "चाय कैसे बनाते हैं" to "पानी|दूध|चाय", "सूरज किस दिशा में उगता है" to "पूर्व|पूरब", "UPI क्या है" to "भुगतान|payment|पेमेंट|बैंक|unified",
            "नया business शुरू करने के लिए क्या चाहिए" to "पूंजी|पूँजी|योजना|plan|प्लान|रजिस्ट्रेशन|लाइसेंस|पैसा", "ताजमहल कहाँ है" to "आगरा", "इंद्रधनुष में कितने रंग होते हैं" to "सात|7", "आप कैसे हैं" to ".")
        val wrong = ArrayList<String>()
        for ((q, key) in asked) { val a = said(q); if (a.isBlank() || a.contains("सेव नहीं") || a.contains("सेव की गई") || !Regex(key, RegexOption.IGNORE_CASE).containsMatchIn(a)) wrong += "$q -> $a" }
        println("NORECORDS ${asked.size} questions: ${asked.size - wrong.size} right"); wrong.forEach { println("NORECORDS wrong: ${it.take(240)}") }
        assertTrue("wrong ${wrong.size}: ${wrong.take(3)}", wrong.size <= 1)
        val number = said("शर्मा जी का फ़ोन नंबर क्या है")
        println("NORECORDS number: $number")
        assertTrue("a phone number was invented: $number", !Regex("\\d{5,}").containsMatchIn(number.replace(" ", "")))
    }

    /** Forty questions of the kind people look up, on any subject, in Hindi, Hinglish and English: each must be answered, not refused. */
    @Test fun questionsOnAnySubjectAreAnswered() {
        val sys = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        val asked = listOf(
            "भारत की राजधानी क्या है" to "दिल्ली", "What is the capital of Australia?" to "कैनबरा|कैनबेरा|canberra", "पानी का रासायनिक सूत्र क्या है" to "h2o|एच|h₂o", "सूरज किस दिशा में उगता है" to "पूर्व|पूरब",
            "एक साल में कितने महीने होते हैं" to "12|बारह", "GST का full form क्या है" to "goods|गुड्स|वस्तु", "भारत के पहले प्रधानमंत्री कौन थे" to "नेहरू", "ताजमहल कहाँ है" to "आगरा",
            "एक किलोमीटर में कितने मीटर होते हैं" to "1000|1,000|हज़ार|हजार", "इंसान के शरीर में कितनी हड्डियाँ होती हैं" to "206|दो सौ छह", "cricket team में कितने खिलाड़ी होते हैं" to "11|ग्यारह",
            "profit और revenue में क्या फर्क है" to "खर्च|लागत|cost|आय|कमाई", "balance sheet क्या होती है" to "संपत्ति|assets|एसेट|देनदारी|liabilit", "PAN card क्यों ज़रूरी है" to "टैक्स|tax|आयकर|कर ",
            "EMI का मतलब क्या है" to "किस्त|equated|मासिक|इक्वेटेड", "who invented the telephone" to "बेल|bell", "what is photosynthesis" to "सूर्य|प्रकाश|धूप|sunlight|पौधे", "which is the largest planet in the solar system" to "बृहस्पति|jupiter|जुपिटर",
            "दिवाली क्यों मनाई जाती है" to "राम|लक्ष्मी|रोशनी|अंधकार|प्रकाश", "चाय कैसे बनाते हैं" to "पानी|दूध|चायपत्ती|उबाल", "सिरदर्द हो तो क्या करना चाहिए" to "आराम|पानी|डॉक्टर|दवा",
            "interview की तैयारी कैसे करें" to "अभ्यास|तैयारी|कंपनी|सवाल|आत्मविश्वास", "customer को payment के लिए polite reminder कैसे बोलूँ" to "भुगतान|payment|पेमेंट|कृपया", "what is inflation" to "कीमत|महंगाई|दाम|price",
            "difference between debit and credit" to "डेबिट|debit", "WhatsApp किस कंपनी का है" to "meta|मेटा|facebook|फेसबुक", "computer में RAM क्या होती है" to "मेमोरी|memory", "महात्मा गांधी का जन्म कब हुआ था" to "1869|अक्टूबर|अक्तूबर",
            "पृथ्वी सूरज का चक्कर कितने दिन में लगाती है" to "365|तीन सौ पैंसठ", "सबसे बड़ा महासागर कौन सा है" to "प्रशांत|pacific", "How do I improve my shop's sales" to "ग्राहक|customer|कस्टमर|ऑफर|छूट|मार्केटिंग",
            "नया business शुरू करने के लिए क्या चाहिए" to "पूंजी|पूँजी|योजना|plan|प्लान|रजिस्ट्रेशन|लाइसेंस|पैसा", "invoice का मतलब क्या होता है" to "बिल|चालान|bill", "good morning को हिंदी में क्या कहते हैं" to "सुप्रभात|शुभ प्रभात",
            "इंद्रधनुष में कितने रंग होते हैं" to "सात|7", "UPI क्या है" to "भुगतान|payment|पेमेंट|unified|बैंक", "GST का काम कैसे होता है" to "टैक्स|tax|कर |बिक्री|सामान", "business plan कैसे बनाते हैं" to "लक्ष्य|योजना|plan|प्लान|बाजार|बाज़ार|ग्राहक",
            "tell me a joke" to ".", "आप कैसे हैं" to ".")
        var right = 0; val refused = ArrayList<String>(); val off = ArrayList<String>(); var ms = 0L
        for ((q, key) in asked) {
            val t0 = System.nanoTime(); val r = gen(sys, q, Prompts.voiceReplyOrActionSchema, 400); ms += (System.nanoTime() - t0) / 1_000_000       // as the app asks: words or an action
            val a = JsonTools.firstObject(r.text)?.str("speech_hi") ?: JsonTools.partialString(r.text, "speech_hi").orEmpty()
            val no = a.isBlank() || listOf("सेव नहीं", "सेव की गई", "नहीं बता सकत", "जानकारी नहीं है", "नहीं देख सकत", "समझ नहीं आया").any { it in a }
            val ok = !no && Regex(key, RegexOption.IGNORE_CASE).containsMatchIn(a)
            if (ok) right++ else if (no) refused += "$q -> $a" else off += "$q -> $a"
        }
        println("ANY ${asked.size} questions: $right right, ${refused.size} refused, ${off.size} answered without the expected word; ${ms / asked.size} ms each on this laptop")
        (refused.map { "ANY refused: $it" } + off.map { "ANY other: $it" }).forEach { println(it.take(260)) }
        assertTrue("refused ${refused.size}: ${refused.take(3)}", refused.size <= 2)
        assertTrue("only $right of ${asked.size} right", right >= asked.size * 3 / 4)
    }

    /**
     * The model is shown what the phone can do and names the action for a request, however it is worded; a question,
     * also one about the phone, is still answered in words. The requests are in action-requests.tsv: the ones the
     * instructions were written with.
     */
    @Test fun theModelChoosesThePhonesActionForARequestInAnyWording() {
        val (actions, right, questions, inWords) = chooses("/action-requests.tsv", "ACT")
        assertTrue("only $right of $actions actions right", right >= actions * 4 / 5)
        assertTrue("only $inWords of $questions questions answered in words", inWords >= questions * 3 / 4)
    }

    /**
     * The same for requests that were written after the instructions were finished: what the model does with
     * wordings nobody prepared it for. This is the number to believe.
     */
    @Test fun theModelChoosesTheActionForRequestsItsInstructionsWereNotWrittenWith() {
        val (actions, right, questions, inWords) = chooses("/action-requests-unseen.tsv", "NEW")
        assertTrue("only $right of $actions actions right", right >= actions * 2 / 3)
        assertTrue("only $inWords of $questions questions answered in words", inWords >= questions * 3 / 4)
    }

    /** @return how many requests for an action there were, how many got the right one, how many questions, how many of them were answered in words */
    private fun chooses(file: String, mark: String): List<Int> {
        val sys = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, com.deepranjan.ai.core.memory.ContextBuilder.NOTHING_RELATED)
        val rows = javaClass.getResourceAsStream(file)!!.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        var actions = 0; var actionsRight = 0; var questions = 0; var questionsRight = 0; var ms = 0L
        val wrong = ArrayList<String>()
        for (row in rows) {
            val (request, kind, wanted) = row
            val detail = row.getOrElse(3) { "" }
            val t0 = System.nanoTime(); val r = gen(sys, request, Prompts.voiceReplyOrActionSchema, 400); ms += (System.nanoTime() - t0) / 1_000_000
            val o = JsonTools.firstObject(r.text)
            val named = o?.let { com.deepranjan.ai.core.agent.Tools.named(it) }
            if (kind == "do") {
                actions++
                val ok = named != null && Regex(wanted).matches(named) && (detail.isEmpty() || Regex(detail, RegexOption.IGNORE_CASE).containsMatchIn(r.text)) &&
                    com.deepranjan.ai.core.agent.Tools.chosen(o, request, now) != null
                if (ok) actionsRight++ else wrong += "$mark wanted $wanted [$detail] for \"$request\": ${r.text.take(150)}"
            } else {
                questions++
                val a = o?.str("speech_hi").orEmpty()
                if (named == null && a.isNotBlank() && Regex(wanted, RegexOption.IGNORE_CASE).containsMatchIn(a)) questionsRight++ else wrong += "$mark a question got: \"$request\": ${r.text.take(150)}"
            }
        }
        println("$mark actions: $actionsRight of $actions right; questions about the phone answered in words: $questionsRight of $questions; ${ms / rows.size} ms each on this laptop")
        wrong.forEach { println(it) }
        return listOf(actions, actionsRight, questions, questionsRight)
    }

    /** A long spoken question is answered whole, and advice is given as points and a suggestion, in sentences that are finished. */
    @Test fun aLongQuestionGetsACompleteSpokenAnswer() {
        fun ask(q: String, advice: Boolean, max: Int): String {
            val r = gen(Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, savedInfo, advice), q, Prompts.voiceReplySchema, max)
            val text = JsonTools.firstObject(r.text)?.str("speech_hi") ?: JsonTools.partialString(r.text, "speech_hi").orEmpty()
            println("LONG ${if (advice) "advice" else "answer"}: ${r.generatedTokens} tokens, truncated=${r.truncated}\n   $text"); return text
        }
        val a = ask("मुझे यह समझाओ कि GST में input tax credit क्या होता है और एक छोटे दुकानदार को इससे कैसे फायदा मिलता है और इसके लिए क्या क्या कागज़ चाहिए", false, 400)
        assertTrue("several finished sentences: $a", a.count { it == '।' } >= 3 && a.trimEnd().endsWith("।")); assertTrue(devanagari.containsMatchIn(a))
        val b = ask("कल Verma Traders वाले आए थे और उन्होंने 60 दिन का credit माँगा है और कहा कि अगले महीने से order दुगना करेंगे तो क्या मुझे उनको 60 दिन का credit देना चाहिए या नहीं", true, 520)
        assertTrue("finished: $b", b.count { it == '।' } >= 3 && b.trimEnd().let { it.endsWith("।") || it.endsWith("?") })
        assertTrue("it uses what is saved about them (45 days): $b", b.contains("45") || b.contains("पैंतालीस"))
    }

    /** How fast the language model reads and writes with the threads given (PHONE_THREADS), for an estimate on phone-like cores. */
    @Test fun languageModelSpeed() {
        assumeTrue("only when asked for", System.getenv("PHONE_THREADS") != null)
        val m = chat()
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        fun timed(q: String, max: Int): String {
            val t0 = System.nanoTime(); var first = 0L
            val r = runBlocking { m.generate(LlmRequest(listOf(LlmMessage.system(sys), LlmMessage.user(q)), max, 0.2f, Prompts.spokenReplySchema)) { if (first == 0L) first = System.nanoTime() } }
            return "prompt ${r.promptTokens} tokens, first word after ${(first - t0) / 1_000_000} ms, ${r.generatedTokens} tokens written at ${"%.1f".format(r.tokensPerSecond)} tok/s, whole answer ${(System.nanoTime() - t0) / 1_000_000} ms"
        }
        println("SPEED first question (instructions not read yet): ${timed("GST में input tax credit क्या होता है?", 120)}")
        println("SPEED next question (instructions already read): ${timed("What is the capital of Australia?", 60)}")
        val vsys = Prompts.voiceSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        for (q in listOf("ऑस्ट्रेलिया की राजधानी क्या है?", "GST में input tax credit क्या होता है?")) {
            val t0 = System.nanoTime(); var first = 0L; val acc = StringBuilder(); var sentence = 0L
            val r = runBlocking { m.generate(LlmRequest(listOf(LlmMessage.system(vsys), LlmMessage.user(q)), 220, 0.3f, Prompts.voiceReplySchema)) { piece -> if (first == 0L) first = System.nanoTime(); acc.append(piece); if (sentence == 0L && acc.contains("।")) sentence = System.nanoTime() } }
            println("SPEED voice-only \"$q\": first word after ${(first - t0) / 1_000_000} ms, first sentence ready after ${(sentence - t0) / 1_000_000} ms, ${r.generatedTokens} tokens, whole answer ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
        val t1 = System.nanoTime()
        val intent = runBlocking { m.generate(LlmRequest(listOf(LlmMessage.system(Prompts.intentSystem("Deepranjan")), LlmMessage.user(Prompts.intentUser("अगर Verma आए तो कल बैंक जाना है", now))), 160, 0.1f, Prompts.intentSchema)) }
        println("SPEED understanding one sentence: prompt ${intent.promptTokens} tokens, ${intent.generatedTokens} written, ${(System.nanoTime() - t1) / 1_000_000} ms")
    }

    @Test fun aBusinessPlanIsWrittenWithoutInventingTheUsersFigures() {
        var pieces = 0
        val t0 = System.nanoTime()
        val r = runBlocking { llm!!.generate(LlmRequest(listOf(LlmMessage.system(Prompts.composeSystem("Deepranjan", now, savedInfo)), LlmMessage.user("Make a business plan for opening a second hardware shop in Patna")),
            maxTokens = 650, temperature = 0.4f)) { pieces++ } }
        val text = r.text.trim()
        println("[engine] plan: ${text.length} chars, ${(System.nanoTime() - t0) / 1_000_000} ms, $pieces pieces\n$text")
        assertTrue("written piece by piece, for the screen", pieces > 20)
        assertTrue("too short: $text", text.length > 600)
        for (h in listOf("Summary", "Customers", "Risks")) assertTrue("heading $h missing", text.contains(h, ignoreCase = true))
        assertFalse("plain text, not JSON", text.trimStart().startsWith("{"))
        assertFalse("screen text is English", devanagari.containsMatchIn(text.take(300)))
    }

    private val transcript = """
        Speaker 1: Chaliye shuru karte hain. Aaj ka agenda hai Patna region ki sales aur naye distributor ka onboarding.
        Speaker 2: Sir, Patna mein pichhle mahine sales 12 percent giri hai. Main reason stock ki delay hai, warehouse se maal time par nahi nikal raha.
        Speaker 1: Theek hai. To decide karte hain ki ab se dispatch har Monday aur Thursday ko fixed rahega.
        Speaker 3: Agreed. Main logistics vendor se baat kar lunga. Rakesh, tum mujhe Friday tak naya rate card bhej dena.
        Speaker 2: Ji, main Friday tak rate card bhej dunga.
        Speaker 1: Aur naye distributor Gupta Enterprises ka kya status hai?
        Speaker 3: Unka agreement ready hai, bas security deposit pending hai. Do lakh rupaye dene hain unko.
        Speaker 1: Okay, hum final decision yeh lete hain ki deposit aane ke baad hi unko stock denge. Amit, tum 5 January tak deposit follow up karo.
        Speaker 3: Done sir. Ek risk hai, agar deposit late hua to January ka target miss ho sakta hai.
        Speaker 1: Samjha. Next review meeting agle Mangalwar ko rakhte hain.
    """.trimIndent()

    @Test fun hinglishMeetingBecomesAnEnglishReportWithOwnersAndDeadlines() = runBlocking {
        val report = MeetingSummarizer(chat()).summarize(transcript, now)
        val text = report.english("Patna sales review", now, 12, "")
        println("[engine] meeting report:\n$text")
        assertFalse("report must be in English", devanagari.containsMatchIn(text))
        assertTrue(report.objective.isNotBlank() && report.summary.isNotBlank())
        assertTrue("dispatch decision missing", report.decisions.any { it.contains("Monday", true) && it.contains("Thursday", true) })
        val actions = report.actionItems.joinToString(" | ") { "${it.task} / ${it.owner} / ${it.deadline}" }.lowercase()
        assertTrue("rate card action missing: $actions", actions.contains("rate card"))
        assertTrue("owners missing: $actions", actions.contains("rakesh") && actions.contains("amit"))
        assertTrue("deadlines missing: $actions", actions.contains("friday") && (actions.contains("5 jan") || actions.contains("january 5") || actions.contains("2027-01-05")))
        assertTrue("risk missing", report.risks.any { it.contains("target", true) })
        for (invented in listOf("delhi", "mumbai", "ceo", "email")) assertFalse("invented '$invented'", text.lowercase().contains(invented))
    }

    @Test fun longMeetingIsHandledWithinASmallContext() = runBlocking {
        // 40 repetitions of the transcript exceed the context window several times over.
        val long = (1..40).joinToString("\n") { transcript }
        assertTrue(chat().countTokens(long) > chat().contextSize * 2)
        var steps = 0
        val report = MeetingSummarizer(chat()).summarize(long, now) { _, total -> steps = total }
        assertTrue("expected a multi-part run", steps >= 3)
        assertTrue(report.actionItems.isNotEmpty() && report.decisions.isNotEmpty())
        assertTrue(report.provenance.contains("parts"))
    }

    @Test fun eveningReviewIsExtractedFromSpokenHindi() {
        val said = "Q: What did you accomplish?\nA: आज मैंने GST return file कर दिया और Sharma ji से meeting भी हो गई।\n" +
            "Q: What did you fail to complete?\nA: warehouse का audit पूरा नहीं हो पाया क्योंकि staff कम था।\n" +
            "Q: What new commitments did you make?\nA: मैंने Verma Traders को वादा किया है कि गुरुवार तक quotation भेज दूँगा।\n" +
            "Q: What are tomorrow's targets?\nA: कल सबसे पहले audit खत्म करना है और bank जाना है।"
        val r = gen(Prompts.reviewSystem("Deepranjan", now, listOf("File GST return", "Finish warehouse audit")), said, Prompts.reviewSchema, 500)
        val ex = ReviewParser.fromModelOutput(r.text, now)
        assertNotNull(r.text, ex)
        println("[engine] review: $ex")
        assertTrue(ex!!.completed.any { it.contains("GST", true) })
        assertTrue(ex.incomplete.any { it.contains("audit", true) })
        val c = ex.newCommitments.firstOrNull { it.what.contains("quotation", true) || it.what.contains("quote", true) }
        assertNotNull("commitment missing", c)
        assertTrue(c!!.toWhom.contains("Verma", true))
        assertEquals(LocalDate.of(2026, 12, 31), c.due)
        assertTrue(ex.tomorrowTargets.any { it.contains("audit", true) } && ex.tomorrowTargets.any { it.contains("bank", true) })
    }

    @Test fun decisionSupportKeepsFactsAssumptionsAndSuggestionsApart() {
        val q = "मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ क्योंकि मुझे लगता है कि अगले साल sales दोगुनी हो जाएगी। क्या यह सही रहेगा?"
        val facts = listOf("Patna sales fell 12 percent last month because of dispatch delays")
        val r = gen(Prompts.decisionSystem("Deepranjan", "दीपरंजन", now, facts.joinToString("\n") { "- $it" }), q, Prompts.decisionSchema, 900)
        val a = DecisionAnalysis.fromModelOutput(r.text, q, facts)
        assertNotNull(r.text, a)
        println("[engine] decision support:\n${a!!.english()}")
        assertTrue(a.problem.isNotBlank())
        assertTrue("the user's sales assumption should be recognised", a.userAssumptions.any { it.contains("sales", true) || it.contains("doubl", true) })
        assertTrue(a.risks.isNotEmpty() && a.opportunities.isNotEmpty() && a.nextActions.size >= 2)
        assertTrue(devanagari.containsMatchIn(a.speechHi))
        assertFalse(r.truncated)
    }

    /** What makes a spoken answer quick: the Hindi comes first and its first sentence is ready long before the end. */
    @Test fun spokenAnswerComesFirstAndSentenceBySentence() = runBlocking {
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        val sentences = SentenceStream(); val spoken = ArrayList<String>(); val acc = StringBuilder()
        val t0 = System.nanoTime(); var firstAt = 0.0
        val out = chat().generate(LlmRequest(listOf(LlmMessage.system(sys), LlmMessage.user("Verma Traders ko kitne din ka credit milta hai?")), 420, 0.3f, Prompts.spokenReplySchema)) {
            acc.append(it)
            JsonTools.partialString(acc.toString(), "speech_hi")?.let { hi -> spoken += sentences.update(hi) }
            if (firstAt == 0.0 && spoken.isNotEmpty()) firstAt = (System.nanoTime() - t0) / 1e9
        }
        val total = (System.nanoTime() - t0) / 1e9
        val o = JsonTools.firstObject(out.text)!!
        sentences.finish(o.str("speech_hi"))?.let { spoken += it }
        println("[engine] spoken answer: first sentence after ${"%.1f".format(firstAt)} s of ${"%.1f".format(total)} s: $spoken | ${o.str("display_en")}")
        assertTrue(out.text.indexOf("speech_hi") in 0 until out.text.indexOf("display_en"))
        assertEquals(o.str("speech_hi").filterNot { it.isWhitespace() }, spoken.joinToString("").filterNot { it.isWhitespace() })
        assertTrue(devanagari.containsMatchIn(o.str("speech_hi"))); assertTrue(o.str("display_en").isNotBlank())
        assertTrue("the first sentence must not wait for the whole answer", firstAt > 0 && firstAt < total)
    }

    /** A spoken request interrupts the warm-up; what had been read must be kept and must not disturb later answers. */
    @Test fun interruptedReadingContinuesWhereItStopped() = runBlocking {
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, List(12) { savedInfo }.joinToString("\n"))
        val ask = LlmRequest(listOf(LlmMessage.system(sys), LlmMessage.user("Reply about Verma Traders' credit days.")), 160, 0f, Prompts.replySchema)
        chat().generate(LlmRequest(listOf(LlmMessage.user("Say OK.")), 4, 0f))        // something else is in the memory
        val reading = async(Dispatchers.Default) { chat().generate(ask.copy(maxTokens = 1)) }
        delay(2_500)
        chat().cancel()
        val cut = reading.await()
        val after = chat().generate(ask)
        val st = chat().lastStats!!
        println("[engine] interrupted reading: ${st.reusedTokens} of ${st.promptTokens} prompt tokens kept (cut run wrote ${cut.generatedTokens})")
        assertEquals("the reading was not interrupted; the test needs a longer prompt", 0, cut.generatedTokens)
        assertTrue("nothing was kept", st.reusedTokens > 100 && st.reusedTokens < st.promptTokens)
        chat().generate(LlmRequest(listOf(LlmMessage.user("Say OK.")), 4, 0f))
        assertEquals("the answer differs from an uninterrupted one", chat().generate(ask).text, after.text)
    }

    @Test fun streamingCancellationAndPromptCacheWork() = runBlocking {
        val sys = Prompts.chatSystem("Deepranjan", "दीपरंजन", now, savedInfo)
        val pieces = ArrayList<String>()
        val first = chat().generate(LlmRequest(listOf(LlmMessage.system(sys), LlmMessage.user("What is due today?")), 200, 0.2f, Prompts.replySchema)) { pieces += it }
        assertTrue(pieces.size > 3)
        assertEquals(first.text.trim(), pieces.joinToString("").trim())
        assertNotNull(JsonTools.partialString(pieces.take(pieces.size / 2).joinToString(""), "display_en"))

        // Same instructions, new question: the shared prefix is not evaluated again.
        chat().generate(LlmRequest(listOf(LlmMessage.system(sys), LlmMessage.user("Who am I meeting today?")), 120, 0.2f, Prompts.replySchema))
        val stats = chat().lastStats!!
        println("[engine] prompt ${stats.promptTokens} tokens, reused ${stats.reusedTokens}; generation ${"%.1f".format(stats.tokensPerSecond)} tok/s on 4 threads of this machine")
        assertTrue("prefix should be reused", stats.reusedTokens > stats.promptTokens / 2)

        // Cancel after a few tokens.
        var n = 0
        val cut = chat().generate(LlmRequest(listOf(LlmMessage.user("Write a long essay about warehouses.")), 400, 0.7f)) { if (++n == 5) chat().cancel() }
        assertTrue("generation should stop early, got ${cut.generatedTokens} tokens", cut.generatedTokens < 60)

        // An over-long prompt is rejected cleanly instead of crashing the process.
        val huge = "word ".repeat(8000)
        val failed = runCatching { chat().generate(LlmRequest(listOf(LlmMessage.user(huge)), 50)) }
        assertTrue(failed.exceptionOrNull() is IllegalArgumentException)
        assertTrue(chat().generate(LlmRequest(listOf(LlmMessage.user("Reply with the single word OK.")), 10)).text.isNotBlank())
    }

    @Test fun embeddingsRetrieveAcrossHindiAndEnglish() = runBlocking {
        val e = LlamaEmbedder.load(model("embed", "deepranjan.embed", "embeddinggemma-2-Q8_0.gguf"), threads = 4).also { embedder = it }
        assertTrue(e.dimension > 100)
        val docs = listOf(
            "Verma Traders gets 45 days credit",
            "I like my morning tea without sugar",
            "Gupta Enterprises has to pay a security deposit of two lakh rupees",
            "My daughter's school fee is due on the 10th of every month",
            "Warehouse rent in Patna is paid quarterly",
            "The long-term goal is to reach 50 distributors"
        )
        val index = docs.map { Indexed(it, it, e.embed(it, isQuery = false)) }
        val v = index[0].vector!!
        assertEquals(1.0, v.sumOf { (it * it).toDouble() }, 1e-3)
        fun top(q: String): String = runBlocking { HybridRetriever.search(q, e.embed(q, isQuery = true), index, k = 3).also { println("[engine] '$q' -> ${it.map { h -> "%.2f %s".format(h.score, h.item.take(28)) }}") }.first().item }
        assertEquals(docs[0], top("Verma Traders ko kitna credit milta hai?"))
        assertEquals(docs[1], top("मुझे चाय कैसी पसंद है?"))
        assertEquals(docs[2], top("गुप्ता एंटरप्राइजेज का डिपॉज़िट कितना है?"))
        assertEquals(docs[3], top("बेटी की स्कूल फीस कब देनी है?"))
        assertEquals(docs[5], top("What is my long term business target?"))
        val unrelated = HybridRetriever.search("What is the capital of France?", e.embed("What is the capital of France?", true), index)
        println("[engine] unrelated query hits: ${unrelated.map { "%.2f".format(it.score) }}")
        assertTrue("unrelated question should retrieve nothing", unrelated.isEmpty())
    }

    /** Hindi-tuned model for Hindi and Hinglish speech; the multilingual model for English and language detection. */
    private fun sttHindi(): WhisperModel = whisper ?: WhisperModel.load(model("stt", "deepranjan.stt", "ggml-hindi-small-q5_1.bin")).also { whisper = it }
    private val vad: File get() = File(modelsDir, "vad/ggml-silero-v6.2.0.bin")

    @Test fun hindiCommandsAreTranscribedAccurately() = runBlocking {
        val dir = File(modelsDir, "audio/synthetic/commands")
        assumeTrue("synthetic test audio missing", dir.isDirectory)
        val expected = mapOf(
            "cmd_meet_distributor_pratham.wav" to listOf("कल", "डिस्ट्रीब्यूटर", "मिलना"),
            "cmd_remind_bank_priyamvada.wav" to listOf("चार बजे", "बैंक", "याद"),
            "cmd_doctor_pratham.wav" to listOf("परसों", "दस बजे", "डॉक्टर"),
            "cmd_supplier_priyamvada.wav" to listOf("शुक्रवार", "सप्लायर", "पेमेंट")
        )
        for ((file, words) in expected) {
            val t0 = System.nanoTime()
            val t = sttHindi().transcribe(Audio.readWav(File(dir, file)), language = "hi", threads = 4, shortAudio = true)
            println("[engine] $file -> ${t.text}  (${(System.nanoTime() - t0) / 1_000_000} ms)")
            for (w in words) assertTrue("expected '$w' in: ${t.text}", t.text.contains(w))
        }
    }

    @Test fun languageIsChosenBetweenHindiAndEnglishOnly() = runBlocking {
        val general = File(File(modelsDir, "stt"), "ggml-large-v3-turbo-q5_0.bin")
        val jfk = File(modelsDir, "audio/jfk.wav")
        assumeTrue("multilingual speech model or samples missing", general.isFile && jfk.isFile)
        WhisperModel.load(general).use { m ->
            val en = m.transcribe(Audio.readWav(jfk), language = "auto", threads = 4)
            println("[engine] English sample -> [${en.language}] ${en.text}")
            assertEquals("en", en.language)
            assertTrue(en.text.contains("country", ignoreCase = true))
            val hi = m.transcribe(Audio.readWav(File(modelsDir, "audio/synthetic/commands/cmd_query_pratham.wav")), language = "auto", threads = 4, shortAudio = true)
            println("[engine] Hindi sample -> [${hi.language}] ${hi.text}")
            assertEquals("hi", hi.language)                      // never Urdu or another script
            assertTrue(devanagari.containsMatchIn(hi.text))
        }
    }

    @Test fun spokenCommandGoesFromAudioToAPlannedMeeting() = runBlocking {
        val audio = File(modelsDir, "audio/synthetic/commands/cmd_doctor_pratham.wav")
        assumeTrue("synthetic test audio missing", audio.isFile)
        val heard = sttHindi().transcribe(Audio.readWav(audio), language = "hi", threads = 4, shortAudio = true).text
        val r = gen(Prompts.intentSystem("Deepranjan"), Prompts.intentUser(heard, now), Prompts.intentSchema, 160)
        val i = IntentInterpreter.fromModelOutput(r.text, heard, now)!!
        println("[engine] heard '$heard' -> ${i.type} '${i.title}' ${i.date} ${i.time}")
        assertTrue(i.type in setOf(IntentType.ADD_MEETING, IntentType.ADD_TASK, IntentType.ADD_REMINDER))
        assertEquals(LocalDate.of(2026, 12, 31), i.date)
        assertEquals(LocalTime.of(10, 0), i.time)
        assertTrue(i.title.contains("doctor", ignoreCase = true))
    }

    @Test fun recordedMeetingBecomesAReportEndToEnd() = runBlocking {
        val audio = File(modelsDir, "audio/synthetic/meeting.wav")
        assumeTrue("synthetic meeting audio or voice-activity model missing", audio.isFile && vad.isFile)
        val pcm = Audio.readWav(audio)

        val speech = VoiceActivity.segments(vad, pcm)
        println("[engine] voice activity: ${speech.map { "%.1f-%.1f".format(it.start / 16000.0, it.end / 16000.0) }}")
        assertTrue(speech.size >= 4)
        assertTrue(speech.all { it.start >= 0 && it.end <= pcm.size && it.length > 0 })

        var steps = 0
        val t = sttHindi().transcribeLong(pcm, language = "hi", threads = 4, vadModel = vad) { _, total -> steps = total }
        println("[engine] meeting transcript (${t.segments.size} segments):\n" + t.segments.joinToString("\n") { "  ${it.startMs}-${it.endMs} ${it.text}" })
        assertTrue("segments ${t.segments.size}, steps $steps", t.segments.size >= 5 && steps >= t.segments.size)
        assertTrue(t.segments.zipWithNext().all { (a, b) -> b.startMs >= a.endMs })
        assertTrue(abs(t.segments.last().endMs - pcm.size * 1000L / Audio.SAMPLE_RATE) < 3000)
        for (w in listOf("पटना", "सोमवार", "गुरुवार", "रेट कार्ड", "जनवरी")) assertTrue("expected '$w' in transcript", t.text.contains(w))

        // The same transcript, without a voice-activity model, falls back to loudness-based cutting.
        val fallback = sttHindi().transcribeLong(pcm, language = "hi", threads = 4, vadModel = null)
        assertTrue(fallback.text.contains("सोमवार"))

        val report = MeetingSummarizer(chat()).summarize(t.segments.joinToString("\n") { it.text }, now)
        println("[engine] report from audio:\n" + report.english("Patna sales review", now, 1, ""))
        assertFalse(devanagari.containsMatchIn(report.summary))
        assertTrue("dispatch decision missing", (report.decisions + report.summary).any { it.contains("Monday", true) && it.contains("Thursday", true) })
        val all = (report.actionItems.joinToString(" ") { "${it.task} ${it.deadline}" } + " " + report.followUp.joinToString(" ") + " " + report.summary).lowercase()
        assertTrue("rate card missing: $all", all.contains("rate card"))
        assertTrue("deposit follow-up missing: $all", all.contains("deposit"))
        assertTrue("risk missing", (report.risks + report.summary).any { it.contains("target", true) })
    }

    // ------------------------------------------------------------------ "Hey Deep" and phone actions

    @Test fun anAbandonedRecognitionStopsEarlyAndTheNextOneWorks() = runBlocking<Unit> {
        val m = sttHindi()
        val rnd = java.util.Random(1)
        fun noise(seconds: Int) = FloatArray(WhisperModel.SAMPLE_RATE * seconds) { rnd.nextGaussian().toFloat() * 0.05f }
        m.transcribe(noise(1), "hi", threads = 2, shortAudio = true)            // warm up
        for ((what, pcm, short) in listOf(Triple("command", noise(4), true), Triple("long", noise(28), false))) {
            val t0 = System.nanoTime(); m.transcribe(pcm, "hi", threads = 2, shortAudio = short); val full = (System.nanoTime() - t0) / 1_000_000
            var finished = false
            val job = launch(kotlinx.coroutines.Dispatchers.Default) { m.transcribe(pcm, "hi", threads = 2, shortAudio = short); finished = true }
            kotlinx.coroutines.delay(full / 10)
            val t1 = System.nanoTime(); job.cancel(); job.join(); val stop = (System.nanoTime() - t1) / 1_000_000
            println("$what: recognition takes $full ms, stops in $stop ms")
            assertTrue("an abandoned result must not be delivered", !finished)
            assertTrue("$what: ran on for $stop of $full ms", stop < full * 0.85)
        }
        assertTrue("usable afterwards", m.transcribe(noise(1), "hi", threads = 2, shortAudio = true).language == "hi")
    }

    /** Spoken everyday requests, through the voice check, the speech model and the rules, exactly as on the phone. */
    @Test fun everydayRequestsAreUnderstoodAsTheSpeechModelWritesThem() = runBlocking<Unit> {
        val dir = File(modelsDir, "audio/everyday")
        assumeTrue("everyday audio not present", File(dir, "manifest.json").isFile && vad.isFile)
        val only = System.getenv("EVERYDAY_ONLY").orEmpty()
        val now = java.time.LocalDateTime.of(2026, 12, 29, 20, 0)
        val wrong = ArrayList<String>(); var n = 0; var sttMs = 0L; var audioMs = 0L
        for (e in JsonTools.json.parseToJsonElement(File(dir, "manifest.json").readText()) as kotlinx.serialization.json.JsonArray) {
            val o = e as kotlinx.serialization.json.JsonObject
            val file = o.str("file"); val want = o.str("want")
            if (!Regex(only).containsMatchIn(file)) continue
            val pcm = Audio.readWav(File(dir, file))
            // Half a second of room before and after, as a microphone records it.
            val recorded = FloatArray(8000) + pcm + FloatArray(14400)
            val spoken = VoiceActivity.speechOnly(vad, recorded)!!
            // EVERYDAY_TEXTS: what another recogniser wrote for the same recordings ("file<TAB>ms<TAB>text" lines), to judge it by the same rules.
            val other = System.getenv("EVERYDAY_TEXTS")?.let { File(it).readLines().firstOrNull { l -> l.startsWith("$file\t") }?.split('\t')?.getOrNull(2).orEmpty() }
            val t0 = System.nanoTime()
            val text = other ?: sttHindi().transcribe(spoken, language = "hi", threads = System.getenv("EVERYDAY_THREADS")?.toInt() ?: 4, shortAudio = true,
                prompt = System.getenv("EVERYDAY_PROMPT") ?: com.deepranjan.ai.core.speech.CommandVocabulary.PROMPT).text
            sttMs += (System.nanoTime() - t0) / 1_000_000; audioMs += pcm.size / 16
            // After "Hey Deep" the listener hands on what follows the wake words.
            val said = if (file.startsWith("hey_")) com.deepranjan.ai.core.agent.WakePhrase.stripAfterWake(text) else text
            val got = com.deepranjan.ai.core.agent.QuickCommandParser.parse(said, now)?.toString()
                ?: com.deepranjan.ai.core.assistant.Calculator.answer(said)?.text
                ?: com.deepranjan.ai.core.assistant.Composer.kind(said)?.let { "WRITE $it" }
                ?: com.deepranjan.ai.core.assistant.FastPath.parse(said, now)?.type?.toString().orEmpty()
            println("EVERYDAY $file\t${recorded.size / 16}ms -> ${spoken.size / 16}ms\t$text\t$got")
            n++
            if (want.isNotEmpty() && !got.startsWith(want)) wrong += "$file: heard \"$text\" -> ${got.ifEmpty { "nothing" }}, wanted $want"
        }
        println("EVERYDAY ${n - wrong.size} of $n understood; recognition took $sttMs ms for $audioMs ms of speech, ${sttMs / n.coerceAtLeast(1)} ms a request")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** English requests: the small Whisper model says which language was spoken, and writes the English ones. */
    @Test fun theSmallModelTellsEnglishFromHindiAndWritesEnglish() = runBlocking<Unit> {
        val tinyFile = File(modelsDir, "wake/ggml-tiny-q8_0.bin"); val dir = File(modelsDir, "audio/english")
        assumeTrue("small model or English audio not present", tinyFile.isFile && dir.isDirectory)
        WhisperModel.load(tinyFile).use { tiny ->
            var ms = 0L; var n = 0; val wrong = ArrayList<String>()
            for (f in dir.listFiles().orEmpty().filter { it.name.endsWith(".wav") }.sortedBy { it.name }) {
                val pcm = Audio.readWav(f); val t0 = System.nanoTime()
                val t = tiny.transcribe(pcm, language = "auto", threads = 2, shortAudio = true, prompt = com.deepranjan.ai.core.speech.CommandVocabulary.ENGLISH)
                ms += (System.nanoTime() - t0) / 1_000_000; n++
                val used = t.language == "en" && com.deepranjan.ai.core.assistant.EnglishCheck.plausible(t.text)
                println("ENGLISH ${f.name}\t${t.language}\t${if (used) "USED" else "ignored"}\t${t.text.take(90)}\t${if (used) com.deepranjan.ai.core.assistant.CommandRules.recognises(t.text, now) else ""}")
                val hindi = f.name.startsWith("hi_") || f.name.endsWith("_hi.wav") || f.name.startsWith("mix_")
                if (!f.name.startsWith("mix_") && (t.language == "hi") != hindi) wrong += "${f.name}: taken for ${t.language}"
            }
            println("ENGLISH $n recordings, ${ms / n.coerceAtLeast(1)} ms each; language wrong for ${wrong.size}: $wrong")
        }
    }

    @Test fun wakeWordsAreCaughtAndOtherSpeechIsIgnored() = runBlocking<Unit> {
        val tinyFile = File(modelsDir, "wake/ggml-tiny-q8_0.bin")
        val dir = File(modelsDir, "audio/wake")
        assumeTrue("wake model or audio not present", tinyFile.isFile && File(dir, "manifest.json").isFile)
        val tiny = WhisperModel.load(tinyFile)
        try {
            var gateMs = 0L; var gateChecks = 0
            // The app's own listener, fed 20 ms frames exactly as the microphone service feeds it.
            suspend fun listen(pcm: FloatArray): List<FloatArray> {
                val capture = WakeCapture { head ->
                    val t0 = System.nanoTime()
                    val heard = tiny.transcribe(head, language = "en", threads = 2, shortAudio = true, prompt = WakeGate.PROMPT, maxTokens = 12).text
                    gateMs += (System.nanoTime() - t0) / 1_000_000; gateChecks++
                    WakeGate.matches(heard)
                }
                val out = ArrayList<FloatArray>(); var i = 0
                while (i + 320 <= pcm.size) { capture.feed(pcm.copyOfRange(i, i + 320))?.let { out += it }; i += 320 }
                return out
            }
            val manifest = JsonTools.json.parseToJsonElement(File(dir, "manifest.json").readText()) as kotlinx.serialization.json.JsonArray
            var noticed = 0; var correct = 0
            val misses = ArrayList<String>()
            val contacts = listOf("Papa", "Mummy", "Sharma Ji", "Verma Traders", "Amit Kumar", "Pooja").map { ContactEntry(it, listOf("0")) }
            for (e in manifest) {
                val o = e as kotlinx.serialization.json.JsonObject
                val file = (o["file"] as kotlinx.serialization.json.JsonPrimitive).content
                val action = (o["action"] as kotlinx.serialization.json.JsonPrimitive).content
                val got = listen(Audio.readWav(File(dir, file)))
                if (got.isEmpty()) { misses += "$file: not noticed"; continue }
                noticed++
                val text = sttHindi().transcribe(got.first(), language = "hi", threads = 4, shortAudio = true).text.trim()
                val decision = WakeDecision.decide(text, got.first().size / 16000f)
                val said = (decision as? WakeDecision.Result.Request)?.text.orEmpty()
                val cmd = DeviceCommandParser.parse(said)
                val ok = when (action) {
                    // The name is looked up in the contacts exactly as the app does it.
                    "call" -> cmd is DeviceCommand.Call && NameMatcher.unique(NameMatcher.rankLoose(cmd.who, contacts))?.contact?.name == "Papa"
                    "reply" -> cmd is DeviceCommand.Reply
                    "read" -> cmd == DeviceCommand.ReadLastMessage
                    "wake_only" -> decision == WakeDecision.Result.AskForRequest
                    else -> cmd == null && said.contains("काम")
                }
                if (ok) correct++ else misses += "$file: heard '$text' -> $decision"
            }
            // Ordinary speech: how often would the assistant wrongly think it was addressed?
            val other = File(dir, "other").listFiles().orEmpty().filter { it.name.endsWith(".wav") }.sorted() +
                File(modelsDir, "audio/synthetic/commands").listFiles().orEmpty().filter { it.name.endsWith(".wav") }.sorted() + File(modelsDir, "audio/synthetic/meeting.wav")
            var seconds = 0.0; var gateFalse = 0; var finalFalse = 0
            val falseTexts = ArrayList<String>()
            val before = gateChecks
            for (f in other) {
                val pcm = Audio.readWav(f); seconds += pcm.size / 16000.0
                for (u in listen(pcm)) {
                    gateFalse++
                    val text = sttHindi().transcribe(u, language = "hi", threads = 4, shortAudio = true).text.trim()
                    if (WakeDecision.decide(text, u.size / 16000f) != WakeDecision.Result.Ignore) { finalFalse++; falseTexts += text.take(40) }
                }
            }
            println("[engine] wake words: noticed $noticed/${manifest.size}, right action $correct/${manifest.size}; first check ${gateMs / gateChecks.coerceAtLeast(1)} ms on average (2 threads, this machine)")
            println("[engine] wake misses: $misses")
            println("[engine] other speech: ${"%.1f".format(seconds / 60)} min in ${other.size} recordings, ${gateChecks - before} utterance starts checked, " +
                "$gateFalse passed the first check, $finalFalse passed both $falseTexts")
            assertTrue("wake words noticed too rarely: $noticed of ${manifest.size}", noticed >= manifest.size * 0.7)
            assertTrue("too many false wake-ups on other speech: $finalFalse", finalFalse <= 2)
        } finally { tiny.close() }
    }

    @Test fun aChatReplyIsWrittenInTheSendersLanguageAndInventsNothing() {
        val conv = listOf("Sharma Ji: Namaste Deepranjan ji", "Sharma Ji: Kal ki meeting kitne baje rakhni hai?")
        val told = JsonTools.firstObject(gen(Prompts.replySystem("Deepranjan"), Prompts.replyUser("Sharma Ji", conv, "bolo kal shaam 5 baje"), Prompts.messageReplySchema, 160).text)!!.str("reply")
        println("[engine] reply (told what to say): $told")
        assertTrue("the stated time must be in the reply: $told", told.contains("5") || told.contains("paanch", true) || told.contains("पाँच"))
        assertTrue("Hinglish message, so Latin letters: $told", !devanagari.containsMatchIn(told))

        val free = JsonTools.firstObject(gen(Prompts.replySystem("Deepranjan"), Prompts.replyUser("Sharma Ji", conv, ""), Prompts.messageReplySchema, 160).text)!!.str("reply")
        println("[engine] reply (no instruction): $free")
        assertTrue("without an instruction it must not make up a time: $free", !Regex("\\d").containsMatchIn(free) && !free.contains("baje", true))

        val hindi = JsonTools.firstObject(gen(Prompts.replySystem("Deepranjan"), Prompts.replyUser("Papa", listOf("Papa: घर कब आओगे?"), "आठ बजे तक आ जाऊँगा"), Prompts.messageReplySchema, 160).text)!!.str("reply")
        println("[engine] reply (Hindi): $hindi")
        assertTrue("Hindi message, so Devanagari: $hindi", devanagari.containsMatchIn(hindi) && (hindi.contains("आठ") || hindi.contains("8")))

        val changed = JsonTools.firstObject(gen(Prompts.replySystem("Deepranjan"), Prompts.replyUser("Sharma Ji", conv, "make it 6 instead of 5", told), Prompts.messageReplySchema, 160).text)!!.str("reply")
        println("[engine] reply (changed): $changed")
        assertTrue("the change must be applied: $changed", changed.contains("6") && !changed.contains("5"))
    }

    @Test fun aMessageIsAnalysedFromItsOwnWordsAndAnEmailSaysOnlyWhatWasAsked() {
        val conv = listOf("Verma Traders: Payment of Rs 45,000 for invoice 218 is pending since Monday. Please clear it today or we will have to hold the next dispatch.")
        val a = JsonTools.firstObject(gen(Prompts.messageAnalysisSystem("Deepranjan", "दीपरंजन"), Prompts.messageAnalysisUser("Verma Traders", conv), Prompts.messageAnalysisSchema, 420).text)!!
        println("[engine] analysis: ${a.str("summary_en")} | wants: ${a.str("what_they_want")} | tone: ${a.str("tone")} | urgency: ${a.str("urgency")} | hi: ${a.str("speech_hi")}")
        assertTrue(a.str("summary_en").contains("45,000") || a.str("summary_en").contains("45000") || a.str("what_they_want").contains("45"))
        assertTrue("held dispatch and 'today' make this pressing", a.str("urgency") in setOf("high", "medium"))
        assertTrue(devanagari.containsMatchIn(a.str("speech_hi")))
        assertTrue("the suggested reply must not promise a payment: ${a.str("suggested_reply")}", !a.str("suggested_reply").contains("paid", true))

        val e = JsonTools.firstObject(gen(Prompts.emailSystem("Deepranjan"), Prompts.emailUser("Verma Traders", "the quotation will come on Friday"), Prompts.emailSchema, 380).text)!!
        println("[engine] email: ${e.str("subject")} || ${e.str("body").replace("\n", " / ")}")
        assertTrue(e.str("subject").isNotBlank() && e.str("body").contains("Friday") && e.str("body").contains("Deepranjan"))
        assertTrue("no invented amount or date", !Regex("\\d{2,}").containsMatchIn(e.str("body")))
    }
}
