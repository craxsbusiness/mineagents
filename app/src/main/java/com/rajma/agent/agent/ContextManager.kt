package com.rajma.agent.agent

import com.rajma.agent.cloud.WireMessage
import com.rajma.agent.cloud.WireToolCall
import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.RollingSummary
import com.rajma.agent.core.Role

/** Cheap, deterministic token estimate (≈4 chars/token) good enough for budgeting. */
object TokenEstimator {
    fun of(text: String): Int = if (text.isEmpty()) 0 else (text.length + 3) / 4
    fun of(messages: List<WireMessage>): Int =
        messages.sumOf { of(it.content) + of(it.toolCalls?.joinToString { it.name + it.arguments } ?: "") + 4 }
}

/**
 * Context engineering: what the model actually sees each turn.
 *
 * Four techniques from the spec, in order of application:
 *  - **select**: only relevant history is inlined (keyword + file-mention scoring against the
 *    latest user turn), the newest messages always stay verbatim;
 *  - **write**: bulky intermediate state lives in the scratchpad / memory, injected only as a
 *    compact system block;
 *  - **compress**: older turns collapse into the rolling summary; extremely long tool results
 *    are truncated in place;
 *  - **isolate**: heavy sub-tasks are handed to a separate turn (the agent loop) with their own
 *    budget instead of one giant prompt.
 */
class ContextManager {

    data class ContextInput(
        val messages: List<ChatMessage>,
        val systemPrompt: String,
        val scratchpad: String,
        val memory: List<MemoryFact>,
        val rollingSummary: RollingSummary,
        val model: String,
        val budgetTokens: Int,
    )

    data class BuiltContext(
        val wire: List<WireMessage>,
        val system: String,
        val usedTokens: Int,
        val budgetTokens: Int,
        val droppedMessages: Int,
        val compressedChars: Int,
        val notes: List<String>,
    )

    fun build(input: ContextInput): BuiltContext {
        val notes = mutableListOf<String>()
        val systemText = buildString {
            append(input.systemPrompt.trim())
            if (input.memory.isNotEmpty()) {
                append("\n\n## Durable memory (recalled by relevance)\n")
                input.memory.take(8).forEach { append("- ${it.text}\n") }
            }
            val pad = input.scratchpad.trim()
            if (pad.isNotEmpty()) {
                append("\n\n## Scratchpad (outside the context window)\n")
                if (pad.length > MAX_PAD_CHARS) {
                    append(pad.takeLast(MAX_PAD_CHARS))
                    append("\n[scratchpad trimmed to the most recent $MAX_PAD_CHARS chars]")
                } else append(pad)
            }
            if (input.rollingSummary.text.isNotBlank()) {
                append("\n\n## Rolling summary of earlier turns\n")
                append(input.rollingSummary.text)
            }
        }

        val all = input.messages
            .filter { !it.streaming }
            .filter { !(it.isError && it.text.isBlank()) }

        val budget = input.budgetTokens
        val systemTokens = TokenEstimator.of(systemText) + 4
        var remaining = budget - systemTokens

        // --- tail: newest messages always verbatim (bounded to 70% of the budget) ---
        val tailBudget = (budget * TAIL_SHARE).toInt()
        val tail = ArrayDeque<ChatMessage>()
        var tailTokens = 0
        for (m in all.asReversed()) {
            val t = estimateMessage(m)
            if (tailTokens + t > minOf(remaining, tailBudget) && tail.isNotEmpty()) break
            if (t > MAX_SINGLE_MESSAGE_TOKENS) {
                // A gigantic single message is truncated rather than dropped.
                val trimmed = truncateMessage(m, MAX_SINGLE_MESSAGE_TOKENS)
                val tt = estimateMessage(trimmed)
                if (tailTokens + tt > minOf(remaining, tailBudget) && tail.isNotEmpty()) break
                tail.addFirst(trimmed)
                tailTokens += tt
                notes += "Truncated a very large message (${t}→$tt tokens)."
            } else {
                tail.addFirst(m)
                tailTokens += t
            }
            if (tail.size >= VERBATIM_TAIL_MAX) break
        }

        // --- older history: selection by relevance, budget-capped ---
        val older = all.dropLast(tail.size)
        var dropped = 0
        val keptOlder = mutableListOf<ChatMessage>()
        if (older.isNotEmpty()) {
            val newestUser = all.lastOrNull { it.isUser }?.text.orEmpty()
            val scored = older.mapIndexed { index, m ->
                val recency = (index + 1).toDouble() / older.size
                val relevance = relevanceOf(m, newestUser)
                (tripleOf(m, recency, relevance))
            }.sortedByDescending { it.third * 0.75 + it.second * 0.25 }

            val olderBudget = (budget * OLDER_SHARE).toInt()
            var olderTokens = 0
            for (triple in scored) {
                val m = triple.first
                val t = estimateMessage(m)
                if (olderTokens + t > olderBudget) { dropped++; continue }
                if (t > MAX_SINGLE_MESSAGE_TOKENS) { dropped++; continue }
                olderTokens += t
                keptOlder += m
            }
            if (dropped > 0) {
                notes += "$dropped older message(s) dropped; the rolling summary stands in for them."
            }
        }

        keptOlder.sortBy { it.createdAt }
        val wire = buildWire(systemText, keptOlder + tail)
        val used = systemTokens + TokenEstimator.of(wire)
        if (used > budget) {
            notes += "Context used $used of $budget tokens — trimming further next turn."
        }
        val compressedChars = older.sumOf { it.text.length } - keptOlder.sumOf { it.text.length }
        return BuiltContext(
            wire = wire,
            system = systemText,
            usedTokens = used,
            budgetTokens = budget,
            droppedMessages = dropped,
            compressedChars = compressedChars.coerceAtLeast(0),
            notes = notes,
        )
    }

    // ---------------------------------------------------------------- internals

    private fun tripleOf(m: ChatMessage, recency: Double, relevance: Double) =
        Triple(m, recency, relevance)

    private fun estimateMessage(m: ChatMessage): Int {
        var t = TokenEstimator.of(m.text) + 4
        m.toolCalls.forEach {
            t += TokenEstimator.of(it.name + it.argumentsJson)
            it.result?.let { r -> t += TokenEstimator.of(r) }
        }
        return t
    }

    private fun truncateMessage(m: ChatMessage, maxTokens: Int): ChatMessage {
        val maxChars = maxTokens * 4
        return m.copy(
            text = if (m.text.length > maxChars) m.text.take(maxChars) + "\n[…truncated…]" else m.text,
            toolCalls = m.toolCalls.map {
                it.copy(result = it.result?.take(maxChars)?.plus("\n[…truncated…]"))
            },
        )
    }

    /** Keyword overlap + file-mention boost; the latest user turn sets the query. */
    fun relevanceOf(m: ChatMessage, query: String): Double {
        if (query.isBlank()) return 0.5
        val q = MemoryStore.tokenize(query)
        if (q.isEmpty()) return 0.5
        val hay = MemoryStore.tokenize(m.text + " " + m.toolCalls.joinToString { it.name + it.argumentsJson })
        val hits = q.count { it in hay }
        val overlap = hits.toDouble() / q.size
        val fileMentions = m.toolCalls.count { tc ->
            tc.argumentsJson.contains('"') &&
                q.any { term -> tc.argumentsJson.contains(term) }
        }
        return (overlap * 0.8 + (fileMentions.coerceAtMost(3)) * 0.1).coerceIn(0.0, 1.0)
    }

    private fun buildWire(systemText: String, messages: List<ChatMessage>): List<WireMessage> {
        val out = mutableListOf<WireMessage>()
        messages.forEach { m ->
            when (m.role) {
                Role.USER -> out += WireMessage.user(m.text)
                Role.ASSISTANT -> out += WireMessage.assistant(
                    text = m.text,
                    toolCalls = m.toolCalls.map { tc ->
                        WireToolCall(tc.id, tc.name, tc.argumentsJson)
                    }.ifEmpty { null },
                )
                Role.TOOL -> out += WireMessage.toolResult(
                    toolCallId = m.toolCalls.firstOrNull()?.id ?: m.id,
                    toolName = m.toolCalls.firstOrNull()?.name ?: "tool",
                    content = m.text,
                )
                Role.SYSTEM -> Unit // system is passed separately
            }
        }
        return out
    }

    companion object {
        const val VERBATIM_TAIL_MAX = 8
        const val MAX_SINGLE_MESSAGE_TOKENS = 3_000
        const val MAX_PAD_CHARS = 6_000
        const val TAIL_SHARE = 0.70
        const val OLDER_SHARE = 0.25
    }
}