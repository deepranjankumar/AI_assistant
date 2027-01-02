package com.deepranjan.ai.core

import com.deepranjan.ai.core.agent.Tools
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.planning.GoalPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class GoalPlanTest {
    @Test fun theModelsRoadmapBecomesStepsWithTheirWeeks() {
        val p = GoalPlan.fromModelOutput("""```json {"title":"Operating system roadmap","steps":[{"step":"Learn C and computer architecture","weeks":4},{"step":"Write a bootloader","weeks":"2 weeks"},"Build a simple kernel"],"speech_hi":"पहले C सीखिए।"} ```""", "x")!!
        assertEquals("Operating system roadmap", p.title)
        assertEquals(listOf(4, 2, 1), p.steps.map { it.weeks })
        assertEquals(7, p.totalWeeks)
        assertEquals("पहले C सीखिए।", p.speechHi)
    }

    @Test fun noStepsNoPlan() {
        assertNull(GoalPlan.fromModelOutput("""{"title":"x","steps":[]}""", "x"))
        assertNull(GoalPlan.fromModelOutput("मैं नहीं जानता", "x"))
        assertEquals("OS roadmap", GoalPlan.fromModelOutput("""{"steps":[{"step":"a","weeks":1}]}""", "OS roadmap")!!.title)
    }

    @Test fun theModelNamesItAsAnAction() {
        val c = Tools.chosen(JsonTools.firstObject("""{"do":"goal_plan","goal":"operating system roadmap"}""")!!, "हे जेनो OS का roadmap बनाओ और goal में डालो", LocalDateTime.of(2027, 1, 2, 10, 0))
        assertTrue(c is Tools.Chosen.Plan && c.goal == "operating system roadmap")
    }
}

class OtherAiTest {
    @Test fun aPlanWrittenAsAListBecomesSteps() {
        val chatgpt = """
            Here is a roadmap for building an operating system:
            1. **Learn C and computer architecture** – 4 weeks
            2. Write a simple bootloader (2 weeks)
            3. Build a minimal kernel: 2-3 months
            - Add a file system, 3 weeks
            Good luck!
        """.trimIndent()
        val p = GoalPlan.fromList(chatgpt, "Operating system roadmap")!!
        assertEquals(listOf("Learn C and computer architecture – 4 weeks", "Write a simple bootloader (2 weeks)", "Build a minimal kernel: 2-3 months", "Add a file system, 3 weeks"), p.steps.map { it.text })
        assertEquals(listOf(4, 2, 12, 3), p.steps.map { it.weeks })   // "2-3 months": the longer end
        val byWeek = GoalPlan.fromList("Week 1-2: Learn the basics of C\nWeek 3: Write the bootloader", "x")!!
        assertEquals(listOf(2, 1), byWeek.steps.map { it.weeks })
        assertNull(GoalPlan.fromList("Just one line of prose.", "x"))
    }

    @Test fun theAnswerIsWhatStandsBelowTheQuestion() {
        val screen = listOf("ChatGPT", "New chat", "OS का roadmap बनाओ", "Here is a roadmap:", "1. Learn C – 4 weeks", "2. Write a bootloader – 2 weeks", "Copy", "Share", "Message")
        assertEquals("Here is a roadmap:\n1. Learn C – 4 weeks\n2. Write a bootloader – 2 weeks", com.deepranjan.ai.core.agent.OtherAiAnswer.extract(screen, "OS का roadmap बनाओ"))
        assertEquals("", com.deepranjan.ai.core.agent.OtherAiAnswer.extract(listOf("ChatGPT", "Message"), "OS का roadmap बनाओ"))
        // Seen on the phone: Google's location notice stood between the question and Gemini's answer.
        val gemini = listOf("आज सोने का भाव क्या है", "Get more relevant responses", "To see more relevant places and info, let Google use your precise location.",
            "Dismiss precise location prompt", "Not this time", "Aaj India mein 24K gold ka bhav lagbhag ₹1,25,840 per 10 grams hai.", "22K gold lagbhag ₹1,15,350 per 10 grams hai.", "Share")
        assertEquals("Aaj India mein 24K gold ka bhav lagbhag ₹1,25,840 per 10 grams hai.\n22K gold lagbhag ₹1,15,350 per 10 grams hai.", com.deepranjan.ai.core.agent.OtherAiAnswer.extract(gemini, "आज सोने का भाव क्या है"))
    }

    @Test fun theAppIsKnownByHoweverItIsSaid() {
        for (n in listOf("GPT", "ChatGPT", "chat gpt", "जीपीटी", "गपीटी")) assertEquals(n, "com.openai.chatgpt", com.deepranjan.ai.core.agent.OtherAiAnswer.appFor(n))
        for (n in listOf("Gemini", "जेमिनी", "जेमिनाई")) assertEquals(n, "com.google.android.apps.bard", com.deepranjan.ai.core.agent.OtherAiAnswer.appFor(n))
        assertNull(com.deepranjan.ai.core.agent.OtherAiAnswer.appFor(""))
    }
}
