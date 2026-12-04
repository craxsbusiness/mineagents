package com.rajma.agent.cloud

import com.rajma.agent.core.Notice
import com.rajma.agent.core.Usage
import kotlinx.serialization.Serializable

/** Supported providers. The app talks to them directly — no cloud intermediary. */
@Serializable
enum class ProviderId {
    OPENROUTER, ANTHROPIC, DEEPSEEK, KIMI, OFFLINE;

    val displayName: String
        get() = when (this) {
            OPENROUTER -> "OpenRouter"
            ANTHROPIC -> "Anthropic"
            DEEPSEEK -> "DeepSeek"
            KIMI -> "Kimi (Moonshot)"
            OFFLINE -> "On-device (LiteRT-LM)"
        }
}

data class ModelInfo(
    val id: String,
    val displayName: String,
    val provider: ProviderId,
    val contextTokens: Int = 128_000,
    val maxOutputTokens: Int = 8_192,
    val isFree: Boolean = false,
    val supportsTools: Boolean = true,
    val notes: String = "",
)

/** A tool as exposed to the model. [parametersJson] is a raw JSON Schema object. */
@Serializable
data class ToolSchema(
    val name: String,
    val description: String,
    val parametersJson: String,
)

/** Provider-neutral message wire format (OpenAI shape; Anthropic converts internally). */
@Serializable
data class WireMessage(
    val role: String,
    val content: String = "",
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolCalls: List<WireToolCall>? = null,
) {
    companion object {
        fun system(text: String) = WireMessage("system", text)
        fun user(text: String) = WireMessage("user", text)
        fun assistant(text: String, toolCalls: List<WireToolCall>? = null) =
            WireMessage("assistant", text, toolCalls = toolCalls)
        fun toolResult(toolCallId: String, toolName: String, content: String) =
            WireMessage("tool", content, toolCallId = toolCallId, toolName = toolName)
    }
}

@Serializable
data class WireToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

/** One streaming request. */
data class ChatRequest(
    val model: String,
    val messages: List<WireMessage>,
    val system: String? = null,
    val tools: List<ToolSchema>? = null,
    val maxTokens: Int = 4_096,
    val temperature: Double = 0.2,
    val apiKey: String,
    /** Cross-provider fallback chain (OpenRouter `models` parameter). */
    val fallbackModels: List<String> = emptyList(),
    /** True when this attempt is on a free-tier key or free-tier model. */
    val freeTier: Boolean = false,
    /** Optional endpoint override for self-hosted OpenAI-compatible gateways. */
    val baseUrlOverride: String? = null,
)

/** Streaming events emitted by [LlmClient.chatStream]. */
sealed interface ChatChunk {
    data class TextDelta(val text: String) : ChatChunk
    data class ToolCall(val id: String, val name: String, val arguments: String) : ChatChunk
    data class Completed(
        val usage: Usage,
        val model: String,
        val finishReason: String? = null,
        val freeTier: Boolean = false,
    ) : ChatChunk

    data class Failed(val error: LlmError) : ChatChunk
    /** A routing/lifecycle notice (free-tier use, failover, budget) for the UI. */
    data class Notice(val notice: com.rajma.agent.core.Notice) : ChatChunk
}

data class LlmError(
    val kind: Kind,
    val message: String,
    val statusCode: Int? = null,
    val retryable: Boolean = false,
) {
    enum class Kind { RATE_LIMIT, AUTH, NETWORK, SERVER, BAD_REQUEST, CANCELLED, UNKNOWN }

    companion object {
        fun cancelled() = LlmError(Kind.CANCELLED, "Cancelled", retryable = false)
        fun network(cause: Throwable) =
            LlmError(Kind.NETWORK, cause.message ?: cause.javaClass.simpleName, retryable = true)

        fun classify(statusCode: Int?, body: String?): LlmError {
            val msg = body?.take(400)?.lineSequence()?.firstOrNull().orEmpty()
            return when (statusCode) {
                401, 403 -> LlmError(Kind.AUTH, "Auth failed ($statusCode): $msg", statusCode, retryable = false)
                404 -> LlmError(Kind.BAD_REQUEST, "Model or endpoint not found ($statusCode): $msg", statusCode, retryable = false)
                408, 409 -> LlmError(Kind.BAD_REQUEST, msg, statusCode, retryable = true)
                413, 422 -> LlmError(Kind.BAD_REQUEST, msg, statusCode, retryable = false)
                429 -> LlmError(Kind.RATE_LIMIT, "Rate limited: $msg", statusCode, retryable = true)
                in 500..599 -> LlmError(Kind.SERVER, "Provider error $statusCode: $msg", statusCode, retryable = true)
                else -> if (statusCode == null)
                    LlmError(Kind.NETWORK, msg.ifBlank { "Network error" }, retryable = true)
                else
                    LlmError(Kind.UNKNOWN, "HTTP $statusCode: $msg", statusCode, retryable = statusCode >= 500)
            }
        }
    }
}

/** A provider adapter. Implementations stream a single request and never retry. */
interface LlmClient {
    val providerId: ProviderId
    fun models(): List<ModelInfo>
    fun chatStream(request: ChatRequest): kotlinx.coroutines.flow.Flow<ChatChunk>
}