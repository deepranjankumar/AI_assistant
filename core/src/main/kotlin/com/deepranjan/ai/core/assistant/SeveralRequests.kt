package com.deepranjan.ai.core.assistant

import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.QuickCommand
import com.deepranjan.ai.core.agent.QuickCommandParser
import java.time.LocalDateTime

/**
 * Splits "turn on the torch and set a timer for five minutes" into its requests. "And" also joins
 * things within one request ("दूध और ब्रेड लाना है"), so it splits only when every part is, by itself,
 * a request that the rules understand without doubt.
 */
object SeveralRequests {
    private val joint = Regex("\\s*[,।.;]?\\s+(?:और फिर|और|फिर|उसके बाद|and then|and|then|aur phir|aur|phir)\\s+", RegexOption.IGNORE_CASE)
    private val search = Regex("^\\W*(?:please\\s+)?(?:google|search|गूगल|सर्च)(?:\\s|$)", RegexOption.IGNORE_CASE)
    private const val MAX = 4

    fun split(said: String, now: LocalDateTime, dictation: Boolean = true): List<String>? {
        val parts = said.split(joint).map { it.trim(' ', ',', '.', '।') }.filter { it.isNotEmpty() }
        if (parts.size !in 2..MAX) return null
        // What is dictated or searched for may contain anything, including words that sound like a request.
        if (when (DeviceCommandParser.parse(said)) { is DeviceCommand.Message, is DeviceCommand.Reply, is DeviceCommand.Email -> true; else -> false }) return null
        if (search.containsMatchIn(said) || QuickCommandParser.parse(said, now) is QuickCommand.WebSearch) return null
        val leaves = ArrayList<String>(); val stays = ArrayList<String>()
        for (p in parts) {
            val quick = QuickCommandParser.parse(p, now)
            when {
                quick is QuickCommand.SmallTalk || quick is QuickCommand.WebSearch -> return null
                // These put another screen in front, so they come last.
                quick is QuickCommand.OpenApp || quick is QuickCommand.Navigate || quick is QuickCommand.Play || quick is QuickCommand.Ride || quick is QuickCommand.News ||
                    quick is QuickCommand.Panel || quick is QuickCommand.Photo -> leaves += p
                quick != null -> stays += p
                DeviceCommandParser.parse(p) is DeviceCommand.Call -> leaves += p
                FastPath.parse(p, now, dictation) != null -> stays += p
                else -> return null
            }
        }
        // Only one other screen can be in front.
        return if (leaves.size > 1) null else stays + leaves
    }
}
