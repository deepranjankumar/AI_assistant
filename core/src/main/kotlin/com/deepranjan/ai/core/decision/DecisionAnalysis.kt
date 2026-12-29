package com.deepranjan.ai.core.decision

import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.JsonTools.strList

/**
 * A structured evaluation of an idea. The three kinds of statement are kept apart all the way to
 * the screen: what is saved and confirmed, what the user assumed, and what the model suggested.
 */
data class DecisionAnalysis(
    val question: String,
    /** Saved records that were given to the model. Not produced by the model. */
    val confirmedFacts: List<String>,
    val problem: String,
    val userAssumptions: List<String>,
    val opportunities: List<String>,
    val risks: List<String>,
    val requiredResources: List<String>,
    val estimatedTime: String,
    val expectedOutcomes: List<String>,
    val dependencies: List<String>,
    val nextActions: List<String>,
    val speechHi: String
) {
    fun english(): String = buildString {
        appendLine("DECISION SUPPORT")
        appendLine("Question: $question")
        appendLine()
        appendLine("CONFIRMED INFORMATION (from your saved records)")
        if (confirmedFacts.isEmpty()) appendLine("  Nothing saved relates to this.") else confirmedFacts.forEach { appendLine("  - $it") }
        appendLine()
        appendLine("YOUR ASSUMPTIONS (stated by you, not verified)")
        if (userAssumptions.isEmpty()) appendLine("  None identified.") else userAssumptions.forEach { appendLine("  - $it") }
        appendLine()
        appendLine("AI-GENERATED SUGGESTIONS (reasoning by the on-device model, not verified facts)")
        appendLine("Problem identification:")
        appendLine("  ${problem.ifBlank { "Not identified." }}")
        list("Potential opportunities:", opportunities)
        list("Risks:", risks)
        list("Required resources:", requiredResources)
        appendLine("Estimated time:")
        appendLine("  ${estimatedTime.ifBlank { "Cannot estimate from what I know." }}")
        list("Expected outcomes:", expectedOutcomes)
        list("Dependencies:", dependencies)
        list("Recommended next actions:", nextActions)
        appendLine()
        append("Nothing has been done on your behalf. Any action is yours to take.")
    }

    private fun StringBuilder.list(title: String, items: List<String>) {
        appendLine(title)
        if (items.isEmpty()) appendLine("  None identified.") else items.forEach { appendLine("  - $it") }
    }

    companion object {
        fun fromModelOutput(text: String, question: String, confirmedFacts: List<String>): DecisionAnalysis? {
            val o = JsonTools.firstObject(text) ?: return null
            return DecisionAnalysis(
                question = question,
                confirmedFacts = confirmedFacts,
                problem = o.str("problem"),
                userAssumptions = o.strList("user_assumptions"),
                opportunities = o.strList("opportunities"),
                risks = o.strList("risks"),
                requiredResources = o.strList("required_resources"),
                estimatedTime = o.str("estimated_time"),
                expectedOutcomes = o.strList("expected_outcomes"),
                dependencies = o.strList("dependencies"),
                nextActions = o.strList("next_actions"),
                speechHi = o.str("speech_hi")
            )
        }
    }
}
