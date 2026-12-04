package com.rajma.agent.offline

import com.google.ai.edge.litertlm.Content
import com.rajma.agent.cloud.ChatChunk
import com.rajma.agent.cloud.ChatEngine
import com.rajma.agent.cloud.ChatRequest
import com.rajma.agent.cloud.LlmError
import com.rajma.agent.cloud.RoutePlan
import com.rajma.agent.core.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * On-device chat engine.
 *
 * Unlike the cloud path (stateless: full context every turn), LiteRT-LM owns its own KV-cache
 * conversation, so this router delivers only the *delta* since its last emit — otherwise every
 * turn would duplicate history. When [com.rajma.agent.agent.ContextManager] compresses a long
 * session, it rebuilds the request fresh and the router detects the shrink and reseeds a new
 * conversation from the summary, which is exactly how a 4096-token window survives a long
 * coding session.
 */
class OfflineRouter(
    private val engine: LiteRtLmEngine,
    private val modelLabel: String = "qwen2.5-coder-1.5b-instruct.int4 (on-device)",
) : ChatEngine {

    private var deliveredUpTo = 0
    private var toolCounter = 0

    override fun chat(request: ChatRequest, plan: RoutePlan): Flow<ChatChunk> = flow {
        if (!engine.isReady) {
            emit(
                ChatChunk.Failed(
                    LlmError(
                        kind = LlmError.Kind.BAD_REQUEST,
                        message = "Offline model is not loaded. Download it in Settings → Offline.",
                        retryable = false,
                    )
                )
            )
            return@flow
        }

        // Context compression detection: the wire history got shorter than what we already sent,
        // so the KV cache is stale and the conversation must be reseeded from the summary.
        if (request.messages.size < deliveredUpTo) {
            engine.resetConversation()
            deliveredUpTo = 0
        }

        val conversation = engine.conversationFor(
            system = request.system ?: "You are a helpful coding assistant.",
            tools = request.tools ?: emptyList(),
            seedMessages = emptyList(),
            sampler = null,
        )

        // Deliver everything not yet consumed: user turns and tool results.
        var lastText: String? = null
        var lastToolResult: Pair<String, String>? = null
        for (i in deliveredUpTo until request.messages.size) {
            val message = request.messages[i]
            when (message.role) {
                "user", "system" -> message.content.takeIf { it.isNotBlank() }
                    ?.let { lastText = it }
                "tool" -> lastToolResult = (message.toolName ?: "tool") to message.content
                else -> Unit
            }
        }
        deliveredUpTo = request.messages.size

        val message = lastToolResult?.let { (name, response) ->
            engine.toolResponseMessage(name, response)
        } ?: engine.userMessage(lastText ?: request.messages.lastOrNull()?.content.orEmpty())

        var finishReason: String? = null
        var producedText = 0
        conversation.sendMessageAsync(message).collect { chunk ->
            chunk.contents.contents.forEach { content ->
                when (content) {
                    is Content.Text -> {
                        producedText += content.text.length
                        emit(ChatChunk.TextDelta(content.text))
                    }
                    else -> Unit
                }
            }
            chunk.toolCalls.forEach { toolCall ->
                toolCounter++
                emit(
                    ChatChunk.ToolCall(
                        id = "offline_tool_$toolCounter",
                        name = toolCall.name,
                        arguments = jsonArgs(toolCall.arguments),
                    )
                )
            }
            chunk.finishReason?.let { finishReason = it }
        }

        val promptTokens = (request.messages.sumOf { it.content.length } + 3) / 4
        emit(
            ChatChunk.Completed(
                usage = Usage(
                    promptTokens = promptTokens,
                    completionTokens = (producedText + 3) / 4,
                    totalTokens = promptTokens + (producedText + 3) / 4,
                ),
                model = modelLabel,
                finishReason = finishReason,
                freeTier = true,
            )
        )
    }

    /** Convert the runtime's argument map to a stable JSON string. */
    private fun jsonArgs(arguments: Map<String, Any?>): String {
        if (arguments.isEmpty()) return "{}"
        val sb = StringBuilder("{")
        arguments.entries.forEachIndexed { index, (key, value) ->
            if (index > 0) sb.append(',')
            sb.append('"').append(key).append("\":\"")
                .append(value?.toString()?.replace("\\", "\\\\")?.replace("\"", "\\\"") ?: "")
                .append('"')
        }
        sb.append('}')
        return sb.toString()
    }
}