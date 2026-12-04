package com.rajma.agent.cloud

import com.rajma.agent.core.Usage
import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One metered model call. Appended to the session's usage.jsonl. */
@Serializable
data class UsageRecord(
    val ts: Long,
    val sessionId: String,
    val provider: String,
    val model: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val costUsd: Double?,
    val freeTier: Boolean,
)

/**
 * Per-session token accounting. The gateway's own `usage` object is the source of truth; costs
 * come from a best-effort static price table and are shown as estimates.
 */
class TokenMeter(private val paths: AppPaths) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(entry: UsageRecord) {
        scope.launch {
            runCatching { paths.usageLog(entry.sessionId).appendText(Json.encodeToString(entry) + "\n") }
        }
    }

    /** Aggregate usage for a session, with free-tier calls counted separately. */
    fun totals(sessionId: String): SessionUsage {
        val file = paths.usageLog(sessionId)
        if (!file.exists()) return SessionUsage()
        var prompt = 0
        var completion = 0
        var cost = 0.0
        var costKnown = false
        var freeCalls = 0
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val record = runCatching { Json.decodeFromString<UsageRecord>(line) }.getOrNull()
                ?: return@forEachLine
            prompt += record.promptTokens
            completion += record.completionTokens
            record.costUsd?.let { cost += it; costKnown = true }
            if (record.freeTier) freeCalls++
        }
        return SessionUsage(
            total = Usage(prompt, completion, prompt + completion, if (costKnown) cost else null),
            freeTierCalls = freeCalls,
        )
    }

    /** Records for the usage viewer, newest last. */
    fun history(sessionId: String): List<UsageRecord> {
        val file = paths.usageLog(sessionId)
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            if (line.isBlank()) null else runCatching { Json.decodeFromString<UsageRecord>(line) }.getOrNull()
        }
    }
}

data class SessionUsage(
    val total: Usage = Usage.EMPTY,
    val freeTierCalls: Int = 0,
)

/**
 * Static USD-per-million-token table for common models. Prices change often; these are
 * estimates for transparency, never billing. Unknown models report `costUsd = null`.
 */
object PricingTable {

    data class Price(val inputPer1M: Double, val outputPer1M: Double)

    private val table: List<Pair<String, Price>> = listOf(
        "claude-opus-4" to Price(15.0, 75.0),
        "claude-sonnet-4" to Price(3.0, 15.0),
        "claude-3-7-sonnet" to Price(3.0, 15.0),
        "claude-haiku-4" to Price(0.8, 4.0),
        "claude-3-5-haiku" to Price(0.8, 4.0),
        "gpt-4o-mini" to Price(0.15, 0.60),
        "gpt-4.1-mini" to Price(0.40, 1.60),
        "gpt-4o" to Price(2.50, 10.0),
        "gpt-4.1" to Price(2.00, 8.00),
        "o4-mini" to Price(1.10, 4.40),
        "deepseek-reasoner" to Price(0.55, 2.19),
        "deepseek-chat" to Price(0.27, 1.10),
        "deepseek-v3" to Price(0.27, 1.10),
        "moonshot" to Price(0.60, 0.60),
        "kimi" to Price(0.60, 0.60),
        "gemini-2.5-pro" to Price(1.25, 10.0),
        "gemini-2.5-flash" to Price(0.30, 2.50),
        "qwen3-coder" to Price(0.30, 1.20),
        "qwen-3-coder" to Price(0.30, 1.20),
        "llama-4-scout" to Price(0.08, 0.30),
    )

    fun priceFor(model: String): Price? {
        val id = model.lowercase()
        if (id.endsWith(":free") || id.contains(":free")) return Price(0.0, 0.0)
        return table.firstOrNull { (needle, _) -> id.contains(needle) }?.second
    }

    fun estimate(model: String, promptTokens: Int, completionTokens: Int): Double? {
        val price = priceFor(model) ?: return null
        return promptTokens / 1_000_000.0 * price.inputPer1M +
            completionTokens / 1_000_000.0 * price.outputPer1M
    }
}