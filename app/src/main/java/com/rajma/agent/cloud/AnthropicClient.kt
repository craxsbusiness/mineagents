package com.rajma.agent.cloud

import com.rajma.agent.core.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * Anthropic Messages API adapter.
 *
 * Stateless by design: the full context is sent each turn, which keeps the agent loop identical
 * across providers and lets [com.rajma.agent.agent.ContextManager] own truncation.
 * Tool results travel as user-side `tool_result` blocks, matching the Messages API.
 */
class AnthropicClient(
    private val baseUrl: String = "https://api.anthropic.com",
    private val supportedModels: List<ModelInfo>,
    private val client: okhttp3.OkHttpClient = HttpTransport.newClient(),
) : LlmClient {

    override val providerId = ProviderId.ANTHROPIC

    override fun models(): List<ModelInfo> = supportedModels

    override fun chatStream(request: ChatRequest): Flow<ChatChunk> = flow {
        val url = "${(request.baseUrlOverride ?: baseUrl).trimEnd('/')}/v1/messages"
        val parser = SseParser()
        val toolBuffers = LinkedHashMap<Int, ToolBuffer>()
        var promptTokens = 0
        var completionTokens = 0
        var finishReason: String? = null

        val httpRequest = HttpTransport.postJson(
            url = url,
            headers = mapOf(
                "x-api-key" to request.apiKey,
                "anthropic-version" to ANTHROPIC_VERSION,
            ),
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
                                usage = Usage(promptTokens, completionTokens, promptTokens + completionTokens),
                                model = request.model,
                                finishReason = finishReason,
                                freeTier = request.freeTier,
                            )
                        )
                        return@collect
                    }
                    val json = J.parseObject(sse.data) ?: return@collect

                    when (sse.event ?: J.string(json, "type")) {
                        "error" -> {
                            val err = J.obj(json["error"]) ?: JsonObject(emptyMap())
                            emit(
                                ChatChunk.Failed(
                                    LlmError(
                                        kind = LlmError.Kind.SERVER,
                                        message = J.string(err, "message") ?: "Anthropic error",
                                        retryable = true,
                                    )
                                )
                            )
                        }

                        "message_start" -> {
                            J.obj(json["message"])?.let { msg ->
                                J.obj(msg["usage"])?.let { u ->
                                    promptTokens = J.int(u, "input_tokens") ?: promptTokens
                                }
                            }
                        }

                        "content_block_start" -> {
                            val block = J.obj(json["content_block"]) ?: return@collect
                            if (J.string(block, "type") == "tool_use") {
                                val index = J.int(json, "index") ?: 0
                                toolBuffers.getOrPut(index) {
                                    ToolBuffer(id = J.string(block, "id"), name = J.string(block, "name"))
                                }
                            }
                        }

                        "content_block_delta" -> {
                            val delta = J.obj(json["delta"]) ?: return@collect
                            when (J.string(delta, "type")) {
                                "text_delta" -> J.string(delta, "text")?.let { emit(ChatChunk.TextDelta(it)) }
                                "input_json_delta" -> {
                                    val index = J.int(json, "index") ?: 0
                                    J.string(delta, "partial_json")?.let {
                                        toolBuffers.getOrPut(index) { ToolBuffer() }.args.append(it)
                                    }
                                }
                            }
                        }

                        "content_block_stop" -> {
                            val index = J.int(json, "index") ?: -1
                            toolBuffers.remove(index)?.let { b ->
                                emit(
                                    ChatChunk.ToolCall(
                                        id = b.id ?: "toolu_${UUID.randomUUID().toString().take(24)}",
                                        name = b.name ?: return@let,
                                        arguments = b.args.toString().ifEmpty { "{}" },
                                    )
                                )
                            }
                        }

                        "message_delta" -> {
                            J.obj(json["usage"])?.let { u ->
                                completionTokens = J.int(u, "output_tokens") ?: completionTokens
                            }
                            J.obj(json["delta"])?.let { d ->
                                J.string(d, "stop_reason")?.let { finishReason = it }
                            }
                        }

                        "message_stop" -> {
                            toolCallsOf(toolBuffers).forEach { emit(it) }
                            emit(
                                ChatChunk.Completed(
                                    usage = Usage(promptTokens, completionTokens, promptTokens + completionTokens),
                                    model = request.model,
                                    finishReason = finishReason ?: "end_turn",
                                    freeTier = request.freeTier,
                                )
                            )
                        }

                        "ping" -> Unit
                    }
                }

                is HttpTransport.StreamEvent.HttpError ->
                    emit(ChatChunk.Failed(LlmError.classify(event.code, event.body)))

                is HttpTransport.StreamEvent.Failed -> emit(
                    if (event.message == "cancelled") ChatChunk.Failed(LlmError.cancelled())
                    else ChatChunk.Failed(LlmError.network(RuntimeException(event.message)))
                )

                HttpTransport.StreamEvent.Done -> Unit
            }
        }
    }

    // ---------------------------------------------------------------- internals

    private fun toolCallsOf(buffers: Map<Int, ToolBuffer>): List<ChatChunk.ToolCall> =
        buffers.values.mapNotNull { b ->
            val name = b.name ?: return@mapNotNull null
            ChatChunk.ToolCall(
                id = b.id ?: "toolu_${UUID.randomUUID().toString().take(24)}",
                name = name,
                arguments = b.args.toString().ifEmpty { "{}" },
            )
        }

    /**
     * Convert the provider-neutral wire history into Anthropic content blocks. Adjacent tool
     * results are merged into a single user message, as required by the Messages API.
     */
    private fun buildBody(request: ChatRequest): JsonObject = buildJsonObject {
        put("model", request.model)
        put("max_tokens", request.maxTokens)
        put("temperature", request.temperature)
        put("stream", true)
        request.system?.let { put("system", it) }
        putJsonArray("messages") {
            val pendingToolResults = mutableListOf<JsonObject>()
            request.messages
                .filter { it.role != "system" }
                .forEach { m ->
                    if (m.role == "tool") {
                        pendingToolResults += buildJsonObject {
                            put("type", "tool_result")
                            put("tool_use_id", m.toolCallId ?: "")
                            put("content", m.content)
                        }
                        return@forEach
                    }
                    if (pendingToolResults.isNotEmpty()) {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                putJsonArray("content") { pendingToolResults.forEach { add(it) } }
                            }
                        )
                        pendingToolResults.clear()
                    }
                    add(
                        buildJsonObject {
                            put("role", if (m.role == "assistant") "assistant" else "user")
                            putJsonArray("content") {
                                if (m.content.isNotEmpty()) {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", m.content)
                                        }
                                    )
                                }
                                m.toolCalls?.forEach { tc ->
                                    add(
                                        buildJsonObject {
                                            put("type", "tool_use")
                                            put("id", tc.id)
                                            put("name", tc.name)
                                            put(
                                                "input",
                                                J.parseObject(tc.arguments)
                                                    ?: buildJsonObject { }
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    )
                }
            if (pendingToolResults.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("content") { pendingToolResults.forEach { add(it) } }
                    }
                )
            }
        }
        if (!request.tools.isNullOrEmpty()) {
            putJsonArray("tools") {
                request.tools.forEach { tool ->
                    add(
                        buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put(
                                "input_schema",
                                J.parseObject(tool.parametersJson) ?: buildJsonObject {
                                    put("type", "object")
                                }
                            )
                        }
                    )
                }
            }
        }
    }

    private class ToolBuffer(
        val id: String? = null,
        val name: String? = null,
        val args: StringBuilder = StringBuilder(),
    )

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
    }
}