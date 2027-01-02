package com.deepranjan.ai.core.planning

import java.time.LocalDateTime

/**
 * Getting ready for what is planned: some time before each task or meeting that has a time today, the assistant
 * looks at it and does what helps (checks the weather or the news around, books the ride the plan asks for) and
 * says what it found and did. What to do is decided by the model ([com.deepranjan.ai.core.llm.Prompts.prepareSystem]);
 * this only says when.
 */
object Preparation {
    /** How long before the time the getting ready happens. */
    const val LEAD_MINUTES = 30L

    /** [key] tells one planned thing at one time from every other, so that it is got ready once. */
    data class Item(val key: String, val title: String, val at: LocalDateTime)

    /** The planned things to get ready for now: today, still ahead, within [LEAD_MINUTES], not done before. */
    fun due(items: List<Item>, done: Set<String>, now: LocalDateTime): List<Item> =
        items.filter { it.key !in done && it.at.toLocalDate() == now.toLocalDate() && it.at.isAfter(now) && !it.at.minusMinutes(LEAD_MINUTES).isAfter(now.plusMinutes(1)) }
            .sortedBy { it.at }

    /** When to look next: the earliest getting-ready time still ahead today; null when there is none. */
    fun nextAt(items: List<Item>, done: Set<String>, now: LocalDateTime): LocalDateTime? =
        items.filter { it.key !in done && it.at.toLocalDate() == now.toLocalDate() && it.at.isAfter(now) }
            .minOfOrNull { it.at.minusMinutes(LEAD_MINUTES) }?.let { if (it.isAfter(now)) it else now.plusSeconds(30) }
}
