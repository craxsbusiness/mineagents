package com.rajma.agent.agent

import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A remembered fact with the timestamp it was captured. */
data class MemoryFact(val text: String, val createdAt: Long)

/**
 * Long-term memory ("select" across sessions).
 *
 * Facts are stored as per-session markdown fragments and retrieved by keyword scoring. This is
 * deliberately a BM25-style scorer over plain text instead of an embedding index: it is fully
 * on-device, needs no model download, and is exact-verifiable. The retrieval seam
 * ([recall]) is where a vector store would drop in if semantic recall is ever needed.
 */
class MemoryStore(private val paths: AppPaths) {

    suspend fun save(sessionId: String, fact: String): MemoryFact = withContext(Dispatchers.IO) {
        val dir = paths.memoryDir(sessionId)
        val now = System.currentTimeMillis()
        val file = File(dir, "fact-$now.md")
        file.writeText(fact.trim())
        MemoryFact(fact.trim(), now)
    }

    suspend fun all(sessionId: String): List<MemoryFact> = withContext(Dispatchers.IO) {
        paths.memoryDir(sessionId).listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { f ->
                MemoryFact(f.readText().trim(), f.lastModified())
            }
            .orEmpty()
    }

    /**
     * Retrieve facts relevant to [query]. Scoring: term-frequency over unique query terms,
     * normalized by length, with a small recency tie-breaker.
     */
    suspend fun recall(sessionId: String, query: String, limit: Int = 5): List<MemoryFact> =
        withContext(Dispatchers.IO) {
            val terms = tokenize(query)
            if (terms.isEmpty()) return@withContext all(sessionId).take(limit)
            all(sessionId)
                .map { fact ->
                    val haystack = tokenize(fact.text)
                    val hits = terms.count { it in haystack }
                    val score = hits.toDouble() / terms.size +
                        (fact.createdAt / 1e13) // recency tie-break, tiny
                    fact to score
                }
                .filter { it.second > 0.0 }
                .sortedByDescending { it.second }
                .take(limit)
                .map { it.first }
        }

    /** Merge facts from other sessions into this session's memory (portable sessions). */
    suspend fun importFrom(sessionId: String, facts: List<MemoryFact>) = withContext(Dispatchers.IO) {
        facts.forEach { save(sessionId, it.text) }
        Unit
    }

    companion object {
        fun tokenize(text: String): Set<String> =
            text.lowercase()
                .split(Regex("[^a-z0-9_+.#-]+"))
                .filter { it.length > 2 }
                .toSet()
    }
}