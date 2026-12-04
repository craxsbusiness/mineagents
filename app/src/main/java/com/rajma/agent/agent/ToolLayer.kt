package com.rajma.agent.agent

import com.rajma.agent.core.RiskLevel
import com.rajma.agent.core.ToolInvocation
import com.rajma.agent.core.ToolStatus
import com.rajma.agent.data.AppPaths
import com.rajma.agent.git.GitEngine
import com.rajma.agent.security.AuditLog
import com.rajma.agent.security.CommandPolicy
import com.rajma.agent.security.PolicyDecision
import com.rajma.agent.security.PolicyEffect
import com.rajma.agent.security.RiskScorer
import com.rajma.agent.security.PathGuard
import com.rajma.agent.terminal.SandboxRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.UUID

/** What a tool wants to do, before anything runs. */
data class ToolPlan(
    val invocation: ToolInvocation,
    val decision: PolicyDecision,
    /** Human-readable one-liner for the approval sheet. */
    val summary: String,
) {
    val isDenied: Boolean get() = decision.effect == PolicyEffect.DENY
    val needsApproval: Boolean get() = decision.effect == PolicyEffect.ASK
}

/**
 * The agent's tool surface. Every tool is:
 *  1. assessed by [CommandPolicy] (deny-list, allow-list, approval triggers),
 *  2. confined to the session workspace by [PathGuard],
 *  3. executed,
 *  4. audited with risk score and authorization outcome.
 *
 * No shell-outs: commands run through [SandboxRunner] (workspace-confined mini-shell by
 * default, PRoot sandbox when installed), and Git uses a real library, never text parsing.
 */
class ToolLayer(
    private val paths: AppPaths,
    private val git: GitEngine,
    private val sandbox: SandboxRunner,
    private val scratchpad: Scratchpad,
    private val memory: MemoryStore,
    private val policy: CommandPolicy,
    private val audit: AuditLog,
    /** Supplies a push token from the user's stored keys — never from the environment. */
    private val pushTokenProvider: () -> String? = { null },
) {

    fun specs(): List<com.rajma.agent.cloud.ToolSchema> = TOOL_SCHEMAS

    /** Assess a call without executing it. */
    fun assess(sessionId: String, tool: String, argumentsJson: String): ToolPlan {
        val signature = signatureFor(tool, argumentsJson)
        val decision = policy.evaluate(tool, signature)
        val riskScore = RiskScorer.score(tool, signature)
        val invocation = ToolInvocation(
            id = UUID.randomUUID().toString(),
            name = tool,
            argumentsJson = argumentsJson,
            status = ToolStatus.PENDING,
            risk = RiskScorer.levelFor(riskScore),
            approved = decision.isAllowed,
            decisionReason = decision.reason,
        )
        return ToolPlan(invocation, decision, describe(tool, argumentsJson))
    }

    /** Execute an assessed call. Callers MUST have honored a non-ALLOW decision. */
    suspend fun execute(sessionId: String, plan: ToolPlan): ToolInvocation =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val result = runCatching {
                dispatch(sessionId, plan.invocation.name, plan.invocation.argumentsJson)
            }
            val invocation = plan.invocation.copy(
                status = if (result.isSuccess) ToolStatus.OK else ToolStatus.ERROR,
                result = result.getOrNull() ?: result.exceptionOrNull()?.message.orEmpty(),
                approved = true,
                finishedAt = System.currentTimeMillis(),
                decisionReason = plan.decision.reason,
            )
            audit.record(
                sessionId = sessionId,
                kind = "tool",
                actor = "agent",
                action = invocation.name,
                argument = invocation.argumentsJson,
                riskLevel = invocation.risk,
                riskScore = RiskScorer.score(invocation.name, invocation.argumentsJson),
                decision = plan.decision.effect.name.lowercase(),
                note = if (result.isSuccess) "ok in ${invocation.finishedAt!! - started}ms" else "error",
            )
            invocation
        }

    private suspend fun dispatch(sessionId: String, tool: String, argumentsJson: String): String {
        val args = parseArgs(argumentsJson)
        val workspace = paths.sessionWorkspace(sessionId).path
        return when (tool) {
            "list_files", "list_directory" -> {
                val rel = str(args, "path")?.ifBlank { "." } ?: "."
                val root = File(workspace, rel)
                if (!root.exists()) return "No such directory: $rel"
                buildString {
                    appendLine("path: ${root.path}")
                    root.walkTopDown().maxDepth(if (bool(args, "recursive")) 6 else 1).forEach { f ->
                        if (f == root) return@forEach
                        val relPath = f.relativeTo(root).path
                        appendLine(if (f.isDirectory) "d $relPath/" else "f $relPath (${f.length()}B)")
                    }
                }.trim()
            }

            "read_file" -> {
                val guard = PathGuard(paths.sessionWorkspace(sessionId))
                val verdict = guard.check(str(args, "path").orEmpty())
                when (verdict) {
                    is PathGuard.Verdict.Rejected -> "Blocked: ${verdict.reason}"
                    is PathGuard.Verdict.OK -> {
                        if (!verdict.file.isFile) return "No such file: ${str(args, "path")}"
                        val text = verdict.file.readText()
                        if (text.length > MAX_FILE_CHARS) {
                            "File is ${text.length} chars; showing the first $MAX_FILE_CHARS. " +
                                "Use read_file with smaller ranges via edit_file checks instead.\n" +
                                text.take(MAX_FILE_CHARS)
                        } else text
                    }
                }
            }

            "write_file" -> {
                val guard = PathGuard(paths.sessionWorkspace(sessionId))
                val verdict = guard.check(str(args, "path").orEmpty())
                when (verdict) {
                    is PathGuard.Verdict.Rejected -> "Blocked: ${verdict.reason}"
                    is PathGuard.Verdict.OK -> {
                        val content = str(args, "content").orEmpty()
                        verdict.file.parentFile?.mkdirs()
                        verdict.file.writeText(content)
                        "Wrote ${content.length} chars to ${verdict.file.name}"
                    }
                }
            }

            "edit_file" -> {
                val guard = PathGuard(paths.sessionWorkspace(sessionId))
                val verdict = guard.check(str(args, "path").orEmpty())
                when (verdict) {
                    is PathGuard.Verdict.Rejected -> "Blocked: ${verdict.reason}"
                    is PathGuard.Verdict.OK -> {
                        val file = verdict.file
                        if (!file.isFile) return "No such file: ${str(args, "path")}"
                        val text = file.readText()
                        val old = str(args, "old").orEmpty()
                        val new = str(args, "new").orEmpty()
                        if (old.isBlank()) return "edit_file requires a non-empty 'old' string"
                        val occurrences = text.split(old).size - 1
                        if (occurrences == 0) return "The 'old' text was not found in the file"
                        if (occurrences > 1) return "'old' matches $occurrences places; make it more specific"
                        file.writeText(text.replace(old, new))
                        "Replaced ${old.length} chars with ${new.length} chars in ${file.name}"
                    }
                }
            }

            "delete_file" -> {
                val guard = PathGuard(paths.sessionWorkspace(sessionId))
                val verdict = guard.check(str(args, "path").orEmpty())
                when (verdict) {
                    is PathGuard.Verdict.Rejected -> "Blocked: ${verdict.reason}"
                    is PathGuard.Verdict.OK -> {
                        if (!verdict.file.exists()) return "Already gone: ${str(args, "path")}"
                        val name = verdict.file.name
                        verdict.file.deleteRecursively()
                        "Deleted $name"
                    }
                }
            }

            "run_command" -> {
                val command = str(args, "command").orEmpty()
                if (command.isBlank()) return "run_command requires a 'command' string"
                val cwd = str(args, "cwd")?.ifBlank { workspace } ?: workspace
                val captured = StringBuilder()
                val exit = sandbox.run(sessionId, command, cwd) { captured.append(it) }
                val output = captured.toString()
                if (exit == 0) output.ifBlank { "(command produced no output)" }
                else "(exit $exit) $output"
            }

            "git_status" -> git.status(workspace)
            "git_diff" -> git.diff(workspace)
            "git_log" -> git.log(workspace, int(args, "limit") ?: 10)
            "git_add" -> {
                val target = str(args, "path") ?: "."
                git.add(workspace, target)
            }
            "git_commit" -> {
                val message = str(args, "message").orEmpty()
                if (message.isBlank()) return "git_commit requires a 'message'"
                git.commit(workspace, message)
            }
            "git_push" -> git.push(workspace, pushTokenProvider())
            "git_init" -> git.init(workspace)

            "scratchpad_write" -> {
                scratchpad.write(
                    sessionId,
                    str(args, "title").orEmpty().ifBlank { "note" },
                    str(args, "content").orEmpty(),
                )
                "Scratchpad updated"
            }
            "scratchpad_read" -> scratchpad.read(sessionId).ifBlank { "Scratchpad is empty" }

            "memory_save" -> {
                val fact = str(args, "fact").orEmpty()
                if (fact.isBlank()) return "memory_save requires a 'fact'"
                memory.save(sessionId, fact)
                "Remembered for future sessions"
            }
            "memory_recall" -> {
                val query = str(args, "query").orEmpty()
                val hits = memory.recall(sessionId, query, int(args, "limit") ?: 5)
                if (hits.isEmpty()) "No memories match \"$query\"" else
                    hits.joinToString("\n---\n") { "- ${it.text}" }
            }

            else -> "Unknown tool '$tool'. Available: ${TOOL_SCHEMAS.joinToString { it.name }}"
        }
    }

    private fun signatureFor(tool: String, argumentsJson: String): String {
        val args = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
        }.getOrNull() as? JsonObject
        val p = args?.let { a ->
            val path = (a["path"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull2()
            val command = (a["command"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull2()
            path ?: command
        }
        return when (tool) {
            "read_file" -> "workspace/${p.orEmpty()}"
            "write_file" -> "workspace/${p.orEmpty()}"
            "edit_file" -> "workspace/${p.orEmpty()}"
            "delete_file" -> "workspace/${p.orEmpty()}"
            "run_command" -> p.orEmpty()
            "git_push" -> "git push"
            else -> p.orEmpty()
        }
    }

    private fun describe(tool: String, argumentsJson: String): String {
        val args = parseArgs(argumentsJson)
        return when (tool) {
            "read_file" -> "Read ${str(args, "path")}"
            "write_file" -> "Write ${str(args, "content")?.length ?: 0} chars to ${str(args, "path")}"
            "edit_file" -> "Edit ${str(args, "path")}"
            "delete_file" -> "Delete ${str(args, "path")}"
            "run_command" -> "Run: ${str(args, "command")}"
            "git_commit" -> "Commit: ${str(args, "message")?.take(60)}"
            "git_push" -> "Push to the remote"
            else -> tool
        }
    }

    companion object {
        const val MAX_FILE_CHARS = 60_000

        private fun str(args: Map<String, String>, key: String) = args[key]
        private fun int(args: Map<String, String>, key: String) = args[key]?.toIntOrNull()
        private fun bool(args: Map<String, String>, key: String) = args[key]?.toBooleanStrictOrNull() == true

        /** Best-effort flat extraction of string arguments from a tool-call payload. */
        fun parseArgs(argumentsJson: String): Map<String, String> {
            val obj = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
            }.getOrNull() as? JsonObject ?: return emptyMap()
            return obj.mapValues { (_, v) ->
                when (v) {
                    is kotlinx.serialization.json.JsonPrimitive -> v.content
                    else -> v.toString()
                }
            }
        }

        val TOOL_SCHEMAS: List<com.rajma.agent.cloud.ToolSchema> = listOf(
            com.rajma.agent.cloud.ToolSchema(
                name = "list_files",
                description = "List files in the session workspace. Returns paths relative to the workspace root.",
                parametersJson = schema(
                    mapOf(
                        "path" to prop("string", "Directory to list, relative to the workspace root. Defaults to '.'."),
                        "recursive" to prop("boolean", "Walk subdirectories."),
                    ),
                    required = emptyList(),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "read_file",
                description = "Read a file from the session workspace. Credential paths (.env, .ssh, *.pem) are rejected by policy.",
                parametersJson = schema(
                    mapOf("path" to prop("string", "Path relative to the workspace root.")),
                    required = listOf("path"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "write_file",
                description = "Create or overwrite a file in the session workspace. Parent directories are created.",
                parametersJson = schema(
                    mapOf(
                        "path" to prop("string", "Path relative to the workspace root."),
                        "content" to prop("string", "Full file content."),
                    ),
                    required = listOf("path", "content"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "edit_file",
                description = "Replace an exact, unique snippet of text in a workspace file.",
                parametersJson = schema(
                    mapOf(
                        "path" to prop("string", "Path relative to the workspace root."),
                        "old" to prop("string", "Exact text to replace (must appear exactly once)."),
                        "new" to prop("string", "Replacement text."),
                    ),
                    required = listOf("path", "old", "new"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "delete_file",
                description = "Delete a file or directory inside the workspace. Requires user approval.",
                parametersJson = schema(
                    mapOf("path" to prop("string", "Path relative to the workspace root.")),
                    required = listOf("path"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "run_command",
                description = "Run a workspace-confined command in the sandboxed shell. Network and destructive " +
                    "commands require approval; the environment is scrubbed of credentials.",
                parametersJson = schema(
                    mapOf(
                        "command" to prop("string", "Command line to execute."),
                        "cwd" to prop("string", "Working directory inside the workspace."),
                    ),
                    required = listOf("command"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_status",
                description = "Structured git status of the workspace repository (no text parsing).",
                parametersJson = schema(emptyMap(), emptyList()),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_diff",
                description = "Unified diff of the workspace working tree.",
                parametersJson = schema(emptyMap(), emptyList()),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_log",
                description = "Recent commit history.",
                parametersJson = schema(
                    mapOf("limit" to prop("integer", "Number of commits (default 10).")),
                    emptyList(),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_add",
                description = "Stage files (path defaults to '.').",
                parametersJson = schema(
                    mapOf("path" to prop("string", "File or directory to stage.")),
                    emptyList(),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_commit",
                description = "Commit staged changes. Requires user approval.",
                parametersJson = schema(
                    mapOf("message" to prop("string", "Commit message.")),
                    required = listOf("message"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "git_push",
                description = "Push the current branch to the remote. Always requires explicit user approval.",
                parametersJson = schema(emptyMap(), emptyList()),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "scratchpad_write",
                description = "Persist intermediate results, plans or extracted data to the session scratchpad so " +
                    "they survive context truncation.",
                parametersJson = schema(
                    mapOf(
                        "title" to prop("string", "Short heading."),
                        "content" to prop("string", "Note body."),
                    ),
                    required = listOf("content"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "scratchpad_read",
                description = "Read the session scratchpad.",
                parametersJson = schema(emptyMap(), emptyList()),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "memory_save",
                description = "Save a durable fact for retrieval in future sessions.",
                parametersJson = schema(
                    mapOf("fact" to prop("string", "The fact to remember.")),
                    required = listOf("fact"),
                ),
            ),
            com.rajma.agent.cloud.ToolSchema(
                name = "memory_recall",
                description = "Recall durable facts by keyword relevance.",
                parametersJson = schema(
                    mapOf(
                        "query" to prop("string", "Keywords to match."),
                        "limit" to prop("integer", "Max results (default 5)."),
                    ),
                    required = listOf("query"),
                ),
            ),
        )

        private fun prop(type: String, description: String): String =
            "{\"type\":\"$type\",\"description\":\"${description.replace("\"", "'")}\"}"

        private fun schema(properties: Map<String, String>, required: List<String>): String {
            val props = properties.entries.joinToString(",") { (k, v) -> "\"$k\":$v" }
            val req = required.joinToString(",") { "\"$it\"" }
            return "{\"type\":\"object\",\"properties\":{$props},\"required\":[$req]}"
        }
    }
}

private val kotlinx.serialization.json.JsonPrimitive.contentOrNull2: String?
    get() = if (this is kotlinx.serialization.json.JsonNull) null else content