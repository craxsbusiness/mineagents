package com.rajma.agent.agent

import com.rajma.agent.cloud.ChatChunk
import com.rajma.agent.cloud.ChatEngine
import com.rajma.agent.cloud.ChatRequest
import com.rajma.agent.cloud.LlmError
import com.rajma.agent.cloud.PricingTable
import com.rajma.agent.cloud.ProviderId
import com.rajma.agent.cloud.RoutePlan
import com.rajma.agent.cloud.TokenMeter
import com.rajma.agent.cloud.UsageRecord
import com.rajma.agent.core.ApprovalRequest
import com.rajma.agent.core.Attachment
import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.Notice
import com.rajma.agent.core.RollingSummary
import com.rajma.agent.core.Role
import com.rajma.agent.core.Session
import com.rajma.agent.core.ToolInvocation
import com.rajma.agent.core.ToolStatus
import com.rajma.agent.core.Usage
import com.rajma.agent.data.AppPaths
import com.rajma.agent.data.SessionStore
import com.rajma.agent.security.AuditLog
import com.rajma.agent.security.RiskScorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.UUID

/** What the UI needs to render a live agent run. */
sealed interface AgentEvent {
    data object Started : AgentEvent
    data class Delta(val text: String) : AgentEvent
    data class Notice(val notice: com.rajma.agent.core.Notice) : AgentEvent
    data class ToolUpdate(val invocation: ToolInvocation) : AgentEvent
    data class AwaitingApproval(val request: ApprovalRequest) : AgentEvent
    data class Compression(val note: String) : AgentEvent
    data class Completed(
        val messageId: String,
        val usage: Usage,
        val model: String,
        val freeTier: Boolean,
    ) : AgentEvent

    data class Failed(val message: String) : AgentEvent
}

/**
 * The agentic loop.
 *
 * One user turn becomes: build a budgeted context → stream the model → execute requested tools
 * (policy-gated, approval-gated, audited) → feed results back → repeat until the model answers
 * with content and no tool calls. Runs inside the foreground-service-backed
 * [com.rajma.agent.service.AiWorkScope], so long runs are never killed by the OS.
 */
class AgentEngine(
    private val engine: ChatEngine,
    private val plan: RoutePlan,
    private val tools: ToolLayer,
    private val contextManager: ContextManager,
    private val scratchpad: Scratchpad,
    private val memory: MemoryStore,
    private val summaries: RollingSummaryStore,
    private val approval: ApprovalGate,
    private val audit: AuditLog,
    private val meter: TokenMeter,
    private val sessions: SessionStore,
    private val paths: AppPaths,
    private val maxIterations: Int = 8,
) {

    fun respond(
        session: Session,
        userText: String,
        attachments: List<Attachment> = emptyList(),
    ): Flow<AgentEvent> = flow {
        emit(AgentEvent.Started)

        val attachmentSuffix = if (attachments.isEmpty()) "" else
            "\n\nAttached: " + attachments.joinToString(", ") { it.name }
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = Role.USER,
            text = userText + attachmentSuffix,
            attachments = attachments,
        )
        save(session, session.messages + userMessage)

        // Rolling history for this run: grows as tools execute.
        val run = mutableListOf<ChatMessage>(userMessage)

        for (iteration in 1..maxIterations) {
            val built = contextManager.build(
                ContextManager.ContextInput(
                    messages = run,
                    systemPrompt = plan.systemPrompt ?: defaultSystemPrompt(),
                    scratchpad = scratchpad.read(session.id),
                    memory = memory.all(session.id),
                    rollingSummary = summaries.read(session.id),
                    model = plan.primary.model,
                    budgetTokens = contextBudgetFor(plan),
                )
            )
            built.notes.forEach { emit(AgentEvent.Compression(it)) }

            val assistantId = UUID.randomUUID().toString()
            val assistant = StringBuilder()
            var usage = Usage.EMPTY
            var model = plan.primary.model
            var freeTier = false
            val toolCalls = mutableListOf<ChatChunk.ToolCall>()
            var failed = false

            engine.chat(
                ChatRequest(
                    model = plan.primary.model,
                    messages = built.wire,
                    system = built.system,
                    tools = tools.specs(),
                    maxTokens = plan.maxTokens,
                    temperature = plan.temperature,
                    apiKey = "",
                    fallbackModels = plan.primary.fallbackModels,
                ),
                plan,
            ).collect { chunk ->
                when (chunk) {
                    is ChatChunk.TextDelta -> {
                        assistant.append(chunk.text)
                        emit(AgentEvent.Delta(chunk.text))
                    }

                    is ChatChunk.ToolCall -> {
                        toolCalls += chunk
                        emit(
                            AgentEvent.ToolUpdate(
                                ToolInvocation(
                                    id = UUID.randomUUID().toString(),
                                    name = chunk.name,
                                    argumentsJson = chunk.arguments,
                                    status = ToolStatus.PENDING,
                                    risk = RiskScorer.levelFor(
                                        RiskScorer.score(chunk.name, chunk.arguments)
                                    ),
                                )
                            )
                        )
                    }

                    is ChatChunk.Notice -> emit(AgentEvent.Notice(chunk.notice))

                    is ChatChunk.Completed -> {
                        usage = chunk.usage
                        model = chunk.model
                        freeTier = chunk.freeTier
                        meter.record(
                            UsageRecord(
                                ts = System.currentTimeMillis(),
                                sessionId = session.id,
                                provider = plan.primary.provider.name,
                                model = chunk.model,
                                promptTokens = chunk.usage.promptTokens,
                                completionTokens = chunk.usage.completionTokens,
                                costUsd = PricingTable.estimate(
                                    chunk.model,
                                    chunk.usage.promptTokens,
                                    chunk.usage.completionTokens,
                                ),
                                freeTier = chunk.freeTier,
                            )
                        )
                    }

                    is ChatChunk.Failed -> {
                        save(session, run)
                        emit(AgentEvent.Failed(chunk.error.message))
                        failed = true
                    }
                }
            }

            if (failed) return@flow

            // Execute the requested tools, then assemble the assistant turn.
            val invocations = mutableListOf<ToolInvocation>()
            val toolMessages = mutableListOf<ChatMessage>()
            for (chunk in toolCalls) {
                val tplan = tools.assess(session.id, chunk.name, chunk.arguments)
                var invocation = tplan.invocation

                when {
                    tplan.isDenied -> {
                        invocation = invocation.copy(
                            status = ToolStatus.DENIED,
                            result = tplan.decision.reason,
                            finishedAt = System.currentTimeMillis(),
                        )
                        audit.record(
                            sessionId = session.id,
                            kind = "tool",
                            actor = "agent",
                            action = chunk.name,
                            argument = chunk.arguments,
                            riskLevel = invocation.risk,
                            riskScore = RiskScorer.score(chunk.name, chunk.arguments),
                            decision = "deny",
                            note = tplan.decision.reason,
                        )
                        emit(AgentEvent.ToolUpdate(invocation))
                    }

                    tplan.needsApproval -> {
                        val request = ApprovalRequest(
                            id = UUID.randomUUID().toString(),
                            toolInvocationId = invocation.id,
                            title = "Approve ${chunk.name}",
                            summary = tplan.summary,
                            command = tplan.decision.reason,
                            risk = invocation.risk,
                            riskScore = RiskScorer.score(chunk.name, chunk.arguments),
                            reason = tplan.decision.reason,
                        )
                        emit(AgentEvent.AwaitingApproval(request))
                        if (!approval.await(request)) {
                            invocation = invocation.copy(
                                status = ToolStatus.DENIED,
                                result = "Denied by user",
                                finishedAt = System.currentTimeMillis(),
                            )
                            audit.record(
                                sessionId = session.id,
                                kind = "tool",
                                actor = "agent",
                                action = chunk.name,
                                argument = chunk.arguments,
                                riskLevel = invocation.risk,
                                riskScore = RiskScorer.score(chunk.name, chunk.arguments),
                                decision = "deny",
                                note = "user denied",
                            )
                            emit(AgentEvent.ToolUpdate(invocation))
                        } else {
                            invocation = invocation.copy(
                                status = ToolStatus.RUNNING,
                                approved = true,
                            )
                            emit(AgentEvent.ToolUpdate(invocation))
                            invocation = tools.execute(session.id, tplan)
                            emit(AgentEvent.ToolUpdate(invocation))
                        }
                    }

                    else -> {
                        invocation = invocation.copy(status = ToolStatus.RUNNING, approved = true)
                        emit(AgentEvent.ToolUpdate(invocation))
                        invocation = tools.execute(session.id, tplan)
                        emit(AgentEvent.ToolUpdate(invocation))
                    }
                }

                invocations += invocation
                toolMessages += ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = Role.TOOL,
                    text = invocation.result.orEmpty().ifBlank { "(no output)" },
                    toolCalls = listOf(invocation),
                )
            }

            val assistantMessage = ChatMessage(
                id = assistantId,
                role = Role.ASSISTANT,
                text = assistant.toString(),
                usage = usage,
                provider = plan.primary.provider.name,
                model = model,
                freeModelWarning = freeTier,
                toolCalls = invocations,
            )

            run += assistantMessage
            run += toolMessages
            save(session, run)

            if (toolCalls.isEmpty()) {
                emit(AgentEvent.Completed(assistantId, usage, model, freeTier))
                return@flow
            }

            if (iteration == maxIterations) {
                emit(AgentEvent.Compression("Tool-call limit reached; returning the last answer."))
                emit(AgentEvent.Completed(assistantId, usage, model, freeTier))
                return@flow
            }
        }
    }.flowOn(Dispatchers.Default)

    /** 3600 tokens for the offline model's 4096-token window; generous cloud default. */
    private fun contextBudgetFor(plan: RoutePlan): Int =
        if (plan.primary.provider == ProviderId.OFFLINE) {
            plan.offlineBudgetTokens
        } else {
            plan.cloudBudgetTokens
        }

    private fun defaultSystemPrompt(): String =
        "You are Rajma, an agentic coding assistant. Use tools to inspect and modify the " +
            "session workspace. Never touch paths outside it; never read credential files. " +
            "Explain risky actions before you take them."

    private suspend fun save(session: Session, messages: List<ChatMessage>) {
        sessions.save(session.copy(messages = messages))
    }

    companion object {
        const val DEFAULT_CLOUD_BUDGET = 100_000
        const val DEFAULT_OFFLINE_BUDGET = 3_600
    }
}

/** Per-session rolling summary file: the compressed stand-in for old turns. */
class RollingSummaryStore(private val paths: AppPaths) {
    fun read(sessionId: String): RollingSummary {
        val file = file(sessionId)
        if (!file.exists()) return RollingSummary.EMPTY
        return RollingSummary(file.readText(), file.lastModified())
    }

    fun write(sessionId: String, text: String) {
        val file = file(sessionId)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    fun file(sessionId: String): File = File(paths.sessionDir(sessionId), "summary.md")
}