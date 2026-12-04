package com.rajma.agent.agent

import com.rajma.agent.core.RollingSummary
import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Short-term memory that lives *outside* the context window ("write" in context engineering).
 * Intermediate results, plans and extracted data are appended here so they survive truncation
 * and can be selectively pulled back in when relevant.
 */
class Scratchpad(private val paths: AppPaths) {

    suspend fun write(sessionId: String, title: String, content: String) =
        withContext(Dispatchers.IO) {
            val file = paths.scratchpad(sessionId)
            file.parentFile?.mkdirs()
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date())
            file.appendText("\n## $title ($stamp)\n$content\n")
        }

    suspend fun read(sessionId: String): String = withContext(Dispatchers.IO) {
        paths.scratchpad(sessionId).takeIf { it.exists() }?.readText().orEmpty()
    }

    suspend fun clear(sessionId: String) = withContext(Dispatchers.IO) {
        paths.scratchpad(sessionId).let { if (it.exists()) it.delete() }
        Unit
    }

    suspend fun summary(sessionId: String): RollingSummary = withContext(Dispatchers.IO) {
        val text = paths.scratchpad(sessionId).takeIf { it.exists() }?.readText().orEmpty()
        RollingSummary(text, System.currentTimeMillis())
    }
}