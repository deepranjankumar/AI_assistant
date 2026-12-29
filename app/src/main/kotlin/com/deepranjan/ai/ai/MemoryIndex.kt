package com.deepranjan.ai.ai

import com.deepranjan.ai.core.memory.Hit
import com.deepranjan.ai.core.memory.HybridRetriever
import com.deepranjan.ai.core.memory.Indexed
import com.deepranjan.ai.core.model.MemoryItem
import com.deepranjan.ai.data.Repository
import com.deepranjan.ai.data.SettingsStore

/**
 * Semantic search over remembered facts: embeddings are computed on the device, stored next to
 * each fact in the encrypted database, and compared exactly. Without an embedding model installed
 * it degrades to keyword search rather than failing.
 */
class MemoryIndex(private val repo: Repository, private val ai: AiRuntime, private val settings: SettingsStore) {

    /** Embeds facts that have no vector yet (new, edited, or made with a different model). */
    suspend fun indexPending(limit: Int = 200): Int {
        val model = ai.activeEmbedId(settings.get()) ?: return 0
        var n = 0
        for (m in repo.allMemories()) {
            if (n >= limit) break
            if (m.vector != null && m.embeddingModel == model) continue
            val v = ai.embed(m.item.text, isQuery = false) ?: return n
            repo.setMemoryEmbedding(m.item.id, v, model)
            n++
        }
        return n
    }

    suspend fun search(query: String, k: Int = 6): List<Hit<MemoryItem>> {
        if (query.isBlank()) return emptyList()
        val model = ai.activeEmbedId(settings.get())
        if (model != null) indexPending()
        val all = repo.allMemories()
        if (all.isEmpty()) return emptyList()
        val qv = if (model != null) ai.embed(query, isQuery = true) else null
        val items = all.map { Indexed(it.item, it.item.text, it.vector.takeIf { _ -> it.embeddingModel == model }) }
        return HybridRetriever.search(query, qv, items, k)
    }
}
