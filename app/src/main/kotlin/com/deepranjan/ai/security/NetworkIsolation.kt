package com.deepranjan.ai.security

import android.net.TrafficStats
import android.os.Process
import com.deepranjan.ai.AppGraph
import com.deepranjan.ai.core.assistant.RuleIntentParser
import com.deepranjan.ai.core.model.MemoryKind
import com.deepranjan.ai.core.model.Source
import com.deepranjan.ai.core.model.Task
import java.time.LocalDateTime

data class IsolationStep(val name: String, val ok: Boolean, val detail: String)

data class IsolationResult(val steps: List<IsolationStep>, val bytesSent: Long, val bytesReceived: Long, val offlineLockOn: Boolean) {
    /** Passed when every feature ran and the app's network counters did not move at all. */
    val passed: Boolean get() = steps.all { it.ok } && bytesSent == 0L && bytesReceived == 0L

    fun text(): String = buildString {
        appendLine("NETWORK ISOLATION TEST: ${if (passed) "PASSED" else "FAILED"}")
        appendLine("Offline lock: ${if (offlineLockOn) "on" else "off"}")
        appendLine("Bytes sent by this app during the test: $bytesSent")
        appendLine("Bytes received by this app during the test: $bytesReceived")
        appendLine()
        steps.forEach { appendLine("${if (it.ok) "OK  " else "FAIL"}  ${it.name}: ${it.detail}") }
        appendLine()
        append("The counters are the operating system's own per-app traffic statistics. For a full check, switch on aeroplane mode and use the app normally.")
    }
}

/**
 * Exercises the app's normal features while watching the operating system's traffic counters for
 * this app. If any feature opened a connection, the counters would move and the test fails.
 */
object NetworkIsolation {

    suspend fun run(graph: AppGraph): IsolationResult {
        val uid = Process.myUid()
        val tx0 = TrafficStats.getUidTxBytes(uid)
        val rx0 = TrafficStats.getUidRxBytes(uid)
        val steps = ArrayList<IsolationStep>()
        val now = LocalDateTime.now()

        suspend fun step(name: String, block: suspend () -> String) {
            steps += try { IsolationStep(name, true, block()) } catch (e: Exception) { IsolationStep(name, false, e.message ?: e.javaClass.simpleName) }
        }

        step("Encrypted database write and read") {
            val id = graph.repo.saveTask(Task(title = "Isolation test task", createdAt = now))
            val back = graph.repo.task(id) ?: error("task not read back")
            graph.repo.deleteTask(back)
            "wrote, read and removed a task"
        }
        step("Daily plan") { val b = graph.planner.build(now.toLocalDate(), now); "${b.top.size} priorities, ${b.meetings.size} meetings" }
        step("Command understanding without a model") { RuleIntentParser.parse("कल शाम 5 बजे bank जाना है", now).let { "${it.type}, ${it.date} ${it.time}" } }
        step("Memory save and search") {
            val id = graph.repo.addMemory(MemoryKind.OTHER, "Isolation test fact about zebra crossings", Source.USER, true, now)
            val hits = graph.memory.search("zebra crossings")
            graph.repo.deleteMemory(id)
            check(hits.isNotEmpty()) { "saved fact was not found" }
            "found ${hits.size} match(es)" + if (graph.ai.activeEmbedId(graph.settings.get()) != null) " with the embedding model" else " by keywords (no embedding model installed)"
        }
        step("Language model") {
            if (!graph.ai.llmAvailable()) "skipped: no language model installed"
            else graph.ai.withLlm("Isolation test") { llm ->
                val r = llm.generate(com.deepranjan.ai.core.llm.LlmRequest(listOf(com.deepranjan.ai.core.llm.LlmMessage.user("Reply with the single word OK.")), maxTokens = 8))
                "generated ${r.generatedTokens} tokens"
            }
        }
        step("Hindi voice") { graph.speaker.status().using }
        step("Download refused while locked") {
            if (!NetworkGate.offlineLock) "skipped: offline lock is off"
            else try { NetworkGate.open("https://huggingface.co/"); error("a connection was opened despite the lock") } catch (e: OfflineLockException) { "refused as expected" }
        }

        val tx = TrafficStats.getUidTxBytes(uid) - tx0
        val rx = TrafficStats.getUidRxBytes(uid) - rx0
        return IsolationResult(steps, maxOf(0, tx), maxOf(0, rx), NetworkGate.offlineLock)
    }
}
