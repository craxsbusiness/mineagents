package com.rajma.agent.security

import com.rajma.agent.core.RiskLevel
import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Structured, append-only audit trail. Every tool call, policy decision and model call is
 * recorded with its risk score and authorization outcome so runs can be reviewed and anomalies
 * surfaced later. JSONL keeps the log trivially greppable and cheap to rotate.
 */
class AuditLog(private val paths: AppPaths) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(
        sessionId: String,
        kind: String,
        actor: String,
        action: String,
        argument: String = "",
        riskLevel: RiskLevel = RiskLevel.LOW,
        riskScore: Int = 0,
        decision: String = "allow",
        model: String? = null,
        note: String? = null,
    ) {
        scope.launch {
            runCatching {
                val file = paths.auditLog(sessionId)
                val line = buildJsonObject {
                    put("ts", System.currentTimeMillis())
                    put("session", sessionId)
                    put("kind", kind)
                    put("actor", actor)
                    put("action", action)
                    put("argument", argument.take(600))
                    put("risk", riskLevel.name.lowercase())
                    put("riskScore", riskScore)
                    put("decision", decision)
                    model?.let { put("model", it) }
                    note?.let { put("note", it) }
                }
                file.appendText(line.toString() + "\n")
            }
        }
    }

    /** Raw log text for the UI's audit viewer. */
    fun read(sessionId: String): String =
        paths.auditLog(sessionId).takeIf { it.exists() }?.readText().orEmpty()

    /** Truncate a session's log (user-initiated from settings). */
    fun clear(sessionId: String) {
        paths.auditLog(sessionId).let { if (it.exists()) it.writeText("") }
    }

    fun sizeBytes(sessionId: String): Long =
        paths.auditLog(sessionId).takeIf { it.exists() }?.length() ?: 0L

    /** Rotate away logs beyond [maxBytes]; oldest sessions are trimmed first. */
    fun rotateOlderThan(maxBytes: Long = 5L * 1024 * 1024) {
        scope.launch {
            runCatching {
                val files = paths.sessionsDir.listFiles()?.mapNotNull { dir ->
                    val f = File(dir, "audit.jsonl")
                    if (f.exists()) f else null
                }?.sortedByDescending { it.lastModified() }.orEmpty()
                var total = files.sumOf { it.length() }
                if (total > maxBytes) {
                    files.reversed().forEach { f ->
                        if (total <= maxBytes) return@forEach
                        val size = f.length()
                        f.delete()
                        total -= size
                    }
                }
            }
        }
    }
}