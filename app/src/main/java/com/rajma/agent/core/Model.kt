package com.rajma.agent.core

import kotlinx.serialization.Serializable

/** Who produced a message. */
@Serializable
enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

/** Token accounting for one model round-trip. Costs are best-effort estimates. */
@Serializable
data class Usage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    val costUsd: Double? = null,
) {
    companion object {
        val EMPTY = Usage()
    }
}

/** A file the user attached to a message. Copied into the session workspace. */
@Serializable
data class Attachment(
    val name: String,
    val mimeType: String,
    /** Path relative to the session directory. */
    val relativePath: String,
    val sizeBytes: Long,
)

/** Retained evidence of a tool call, including its authorization outcome. */
@Serializable
data class ToolInvocation(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val status: ToolStatus,
    val risk: RiskLevel,
    val result: String? = null,
    val approved: Boolean = false,
    val decisionReason: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
) {
    val isTerminal: Boolean
        get() = status == ToolStatus.OK || status == ToolStatus.ERROR ||
            status == ToolStatus.DENIED
}

@Serializable
enum class ToolStatus { PENDING, APPROVED, RUNNING, OK, ERROR, DENIED }

@Serializable
enum class RiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

/** A high-risk action waiting for explicit, parameter-bound user approval. */
@Serializable
data class ApprovalRequest(
    val id: String,
    val toolInvocationId: String,
    val title: String,
    val summary: String,
    val command: String,
    val risk: RiskLevel,
    val riskScore: Int,
    val reason: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: Role,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val toolCalls: List<ToolInvocation> = emptyList(),
    val usage: Usage? = null,
    /** Provider + model that produced an assistant message. */
    val provider: String? = null,
    val model: String? = null,
    val isError: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    /** Non-null while the assistant message is still streaming. */
    val streaming: Boolean = false,
    /** Emitted only when the request was served by a free-tier model/key. */
    val freeModelWarning: Boolean = false,
    val pendingApproval: ApprovalRequest? = null,
) {
    val isUser: Boolean get() = role == Role.USER
    val isAssistant: Boolean get() = role == Role.ASSISTANT
}

@Serializable
data class SessionMeta(
    val id: String,
    val title: String = "New session",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    val messageCount: Int = 0,
)

/** An isolated project workspace: chat history, files, scratchpad, memory, audit log. */
@Serializable
data class Session(
    val meta: SessionMeta,
    val messages: List<ChatMessage> = emptyList(),
) {
    val id: String get() = meta.id
}

/** Rolling summary used by the context compressor to shrink old history. */
@Serializable
data class RollingSummary(val text: String, val updatedAt: Long) {
    companion object {
        val EMPTY = RollingSummary("", 0L)
    }
}

/** Machine-readable notices surfaced to the user (free-tier use, failovers...). */
@Serializable
enum class NoticeKind { FREE_MODEL, FAILOVER, RETRY, COMPRESSION, APPROVAL_DENIED, OFFLINE, SECURITY }

@Serializable
data class Notice(
    val kind: NoticeKind,
    val message: String,
    val model: String? = null,
    val at: Long = System.currentTimeMillis(),
)