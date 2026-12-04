package com.rajma.agent.cloud

import com.rajma.agent.core.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * OpenAI-compatible chat-completions adapter used by OpenRouter, DeepSeek and Kimi.
 *
 * OpenRouter additionally supports a `models` array: cross-provider failover is executed by the
 * gateway itself, so a rate-limited primary model falls through to the next entry without any
 * client-side retries. Direct providers (DeepSeek/Kimi) fail fast and
 * [FailoverRouter] moves on to the next configured key.
 */
class OpenAiCompatibleClient(
    override val providerId: ProviderId,
    private val baseUrl: String,
    private val supportedModels: List<ModelInfo>,
    private val client: okhttp3.OkHttpClient = HttpTransport.newClient(),
    private val supportsUsageOption: Boolean = true,
) : LlmClient {

    override fun models(): List<ModelInfo> = supportedModels

    override fun chatStream(request: ChatRequest): Flow<ChatChunk> = flow {
        val url = "${(request.baseUrlOverride ?: baseUrl).trimEnd('/')}/chat/completions"
        val parser = SseParser()
        val toolBuffers = LinkedHashMap<Int, ToolBuffer>()
        var promptTokens = 0
        var completionTokens = 0
        var sawUsage = false
        var lastModel = request.model
        var finishReason: String? = null

        val httpRequest = HttpTransport.postJson(
            url = url,
            headers = mapOf("Authorization" to "Bearer ${request.apiKey}"),
            body = buildBody(request).toString(),
        )

        HttpTransport.stream(client, httpRequest).collect { event ->
            when (event) {
                is HttpTransport.StreamEvent.Line -> {
                    val sse = parser.feed(event.text) ?: return@collect
                    if (sse.isDone) {
                        toolCallsOf(toolBuffers).forEach { emit(it) }
                        emit(
                            ChatChunk.Completed(
                                usage = Usage(
                                    promptTokens = promptTokens,
                                    completionTokens = completionTokens,
                                    totalTokens = promptTokens + completionTokens,
                                ),
                                model = lastModel,
                                finishReason = finishReason,
                                freeTier = request.freeTier,
                            )
                        )
                        return@collect
                    }
                    val json = J.parseObject(sse.data) ?: return@collect

                    J.string(json, "model")?.let { lastModel = it }

                    // Usage arrives in a final chunk that carries empty choices.
                    J.objectAt(json, "usage")?.let { u ->
                        promptTokens = J.int(u, "prompt_tokens") ?: promptTokens
                        completionTokens = J.int(u, "completion_tokens") ?: completionTokens
                        sawUsage = true
                    }

                    J.arr(json["choices"])?.let { choices ->
                        val choice = J.firstObject(choices) ?: return@let
                        val delta = J.obj(choice["delta"]) ?: JsonObject(emptyMap())
                        J.string(delta, "content")?.takeIf { it.isNotEmpty() }?.let {
                            emit(ChatChunk.TextDelta(it))
                        }
                        // DeepSeek-R1-style reasoning is surfaced verbatim so the user keeps
                        // visibility of the chain of thought.
                        J.string(delta, "reasoning_content")?.takeIf { it.isNotEmpty() }?.let {
                            emit(ChatChunk.TextDelta(it))
                        }
                        J.arr(delta["tool_calls"])?.forEach { tcEl ->
                            val tc = J.obj(tcEl) ?: return@forEach
                            val index = J.int(tc, "index") ?: 0
                            val buffer = toolBuffers.getOrPut(index) { ToolBuffer() }
                            J.string(tc, "id")?.let { buffer.id = it }
                            val fn = J.obj(tc["function"]) ?: return@forEach
                            J.string(fn, "name")?.let { buffer.name = it }
                            J.string(fn, "arguments")?.let { buffer.args.append(it) }
                        }
                        J.string(choice, "finish_reason")?.let { finishReason = it }
                    }
                }

                is HttpTransport.StreamEvent.HttpError ->
                    emit(ChatChunk.Failed(LlmError.classify(event.code, event.body)))

                is HttpTransport.StreamEvent.Failed -> emit(
                    if (event.message == "cancelled") ChatChunk.Failed(LlmError.cancelled())
                    else ChatChunk.Failed(LlmError.network(RuntimeException(event.message)))
                )

                HttpTransport.StreamEvent.Done -> {
                    if (!sawUsage) {
                        toolCallsOf(toolBuffers).forEach { emit(it) }
                        emit(
                            ChatChunk.Completed(
                                usage = Usage.EMPTY,
                                model = lastModel,
                                finishReason = finishReason,
                                freeTier = request.freeTier,
                            )
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- internals

    private fun toolCallsOf(buffers: Map<Int, ToolBuffer>): List<ChatChunk.ToolCall> =
        buffers.values.mapNotNull { b ->
            val name = b.name ?: return@mapNotNull null
            ChatChunk.ToolCall(
                id = b.id ?: "call_${UUID.randomUUID().toString().take(24)}",
                name = name,
                arguments = b.args.toString().ifEmpty { "{}" },
            )
        }

    private fun buildBody(request: ChatRequest): JsonObject = buildJsonObject {
        put("model", request.model)
        put("temperature", request.temperature)
        put("max_tokens", request.maxTokens)
        put("stream", true)
        if (supportsUsageOption) {
            putJsonObject("stream_options") { put("include_usage", true) }
        }
        if (request.fallbackModels.isNotEmpty()) {
            putJsonArray("models") {
                add(request.model)
                request.fallbackModels.forEach { add(it) }
            }
        }
        putJsonArray("messages") {
            request.messages.forEach { m -> add(openAiMessage(m)) }
        }
        if (!request.tools.isNullOrEmpty()) {
            putJsonArray("tools") {
                request.tools.forEach { tool ->
                    add(
                        buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tool.name)
                                put("description", tool.description)
                                // The schema is stored as raw JSON so models see it verbatim.
                                put("parameters", J.parseObject(tool.parametersJson) ?: emptySchema())
                            }
                        }
                    )
                }
            }
        }
    }

    private fun emptySchema(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
    }

    private fun openAiMessage(m: WireMessage): JsonObject = buildJsonObject {
        put("role", m.role)
        put("content", m.content)
        m.toolCallId?.let { put("tool_call_id", it) }
        m.toolName?.let { put("name", it) }
        if (!m.toolCalls.isNullOrEmpty()) {
            putJsonArray("tool_calls") {
                m.toolCalls.forEach { tc ->
                    add(
                        buildJsonObject {
                            put("id", tc.id)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tc.name)
                                put("arguments", tc.arguments)
                            }
                        }
                    )
                }
            }
        }
    }

    private class ToolBuffer(
        var id: String? = null,
        var name: String? = null,
        val args: StringBuilder = StringBuilder(),
    )
}