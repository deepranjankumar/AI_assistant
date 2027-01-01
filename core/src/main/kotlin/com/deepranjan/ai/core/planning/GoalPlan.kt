package com.deepranjan.ai.core.planning

import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A goal's roadmap as the model wrote it ([com.deepranjan.ai.core.llm.Prompts.goalPlanSystem]): its steps become the goal's tasks. */
data class GoalPlan(val title: String, val steps: List<Step>, val speechHi: String) {
    data class Step(val text: String, val weeks: Int)

    val totalWeeks: Int get() = steps.sumOf { it.weeks }

    companion object {
        private val weeksIn = Regex("(\\d+)\\s*(?:-|to|से)?\\s*(\\d+)?\\s*(weeks?|wks?|हफ़्ते|हफ्ते|हफ़्ता|हफ्ता|सप्ताह)", RegexOption.IGNORE_CASE)
        private val monthsIn = Regex("(\\d+)\\s*(months?|महीने|महीना)", RegexOption.IGNORE_CASE)
        private val weekRange = Regex("^\\s*(week|weeks|हफ़्ता|हफ्ता|सप्ताह)\\s*(\\d+)\\s*(?:-|to|से)\\s*(\\d+)", RegexOption.IGNORE_CASE)

        /**
         * A plan another assistant wrote as a numbered or bulleted list ("1. Learn C - 4 weeks", "Week 3-4: Write a
         * bootloader"): each item is a step, with the weeks it names (one when it names none). Null when fewer than two items.
         */
        fun fromList(text: String, title: String): GoalPlan? {
            val steps = text.lines().map { it.trim() }.mapNotNull { line ->
                val m = Regex("^(?:\\d+\\s*[.):-]|[-•*]|step\\s*\\d+\\s*[:.-]?|week\\s*\\d+(?:\\s*[-–]\\s*\\d+)?\\s*[:.-])\\s*(.+)$", RegexOption.IGNORE_CASE).find(line) ?: return@mapNotNull null
                val body = m.groupValues[1].replace(Regex("[*_`#]+"), "").trim()
                if (body.split(Regex("\\s+")).size < 2) return@mapNotNull null
                val weeks = weekRange.find(line)?.let { it.groupValues[3].toInt() - it.groupValues[2].toInt() + 1 }
                    ?: weeksIn.find(body)?.let { w -> w.groupValues[2].toIntOrNull() ?: w.groupValues[1].toInt() }
                    ?: monthsIn.find(body)?.let { it.groupValues[1].toInt() * 4 } ?: 1
                Step(body.take(140), weeks.coerceIn(1, 52))
            }.take(15)
            return if (steps.size >= 2) GoalPlan(title, steps, "") else null
        }

        /** Reads the model's reply; a small model's loose forms (a step as plain text, weeks as text) are accepted. Null when there are no steps. */
        fun fromModelOutput(out: String, fallbackTitle: String): GoalPlan? {
            val o = JsonTools.firstObject(out) ?: return null
            val steps = (o["steps"] as? JsonArray).orEmpty().mapNotNull { e ->
                when (e) {
                    is JsonObject -> e.str("step").trim().takeIf { it.isNotEmpty() }?.let { t ->
                        val w = (e["weeks"] as? JsonPrimitive)?.let { it.intOrNull ?: it.content.filter(Char::isDigit).toIntOrNull() } ?: 1
                        Step(t, w.coerceIn(1, 52))
                    }
                    is JsonPrimitive -> e.content.trim().takeIf { it.isNotEmpty() }?.let { Step(it, 1) }
                    else -> null
                }
            }.take(15)
            if (steps.isEmpty()) return null
            return GoalPlan(o.str("title").trim().ifBlank { fallbackTitle }, steps, o.str("speech_hi").trim())
        }
    }
}
