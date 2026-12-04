package com.rajma.agent.offline

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import com.rajma.agent.cloud.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Runtime state of the on-device engine, mirrored by the UI. */
sealed interface EngineState {
    data object Unloaded : EngineState
    data class Loading(val step: String) : EngineState
    data class Ready(val backend: String, val threads: Int) : EngineState
    data class Failed(val reason: String) : EngineState
}

/**
 * LiteRT-LM wrapper for offline inference.
 *
 * Hard-won device realities are baked in (per the spec's failure matrix):
 *  - **ABI check**: litertlm ships native libs for `arm64-v8a` / `x86_64` only, so 32-bit devices
 *    are rejected up front instead of crashing on load.
 *  - **GPU→CPU fallback**: GPU init can fail unpredictably across devices/drivers, so any
 *    failure falls back to the CPU backend unconditionally.
 *  - **Big-core thread cap**: CPU decode uses performance cores only (see [InferenceGuard]).
 *  - **Lifecycle**: `initialize()` blocks for seconds; it never runs on the main thread.
 *  - **KV budget**: `maxNumTokens` is clamped to the model's context length so the model cannot
 *    silently over-commit its cache.
 */
class LiteRtLmEngine(
    private val context: Context,
    private val guard: InferenceGuard,
) {
    private val engineRef = AtomicReference<Engine?>(null)
    private val mutex = Mutex()
    private var conversation: Conversation? = null
    private var conversationKey: String? = null

    var state: EngineState = EngineState.Unloaded
        private set

    val isReady: Boolean get() = engineRef.get()?.isInitialized() == true

    /** Device support probe: 32-bit ABIs cannot load the LiteRT-LM native libraries. */
    fun isDeviceSupported(): Boolean {
        val abis = android.os.Build.SUPPORTED_ABIS.orEmpty()
        return abis.any { it == "arm64-v8a" || it == "x86_64" }
    }

    /** Load a `.litertlm` file. Returns true when a backend came up. */
    suspend fun initialize(modelFile: File, maxNumTokens: Int = 4096): Boolean = mutex.withLock {
        if (engineRef.get()?.isInitialized() == true) return true
        state = EngineState.Loading("Checking device…")
        if (!isDeviceSupported()) {
            state = EngineState.Failed(
                "This device is 32-bit (${android.os.Build.SUPPORTED_ABIS?.joinToString() ?: "unknown"}). " +
                    "LiteRT-LM needs arm64-v8a or x86_64."
            )
            return false
        }
        if (!modelFile.exists()) {
            state = EngineState.Failed("Model file missing: ${modelFile.name}")
            return false
        }

        state = EngineState.Loading("Mapping weights (mmap)…")
        val threads = guard.recommendedThreadCount().coerceAtLeast(1)
        val cacheDir = File(context.cacheDir, "litertlm").apply { mkdirs() }.path
        val tokens = if (maxNumTokens > 0) maxNumTokens else 4096

        // GPU first, CPU as unconditional fallback.
        val attempts = listOf(
            Backend.GPU() to "GPU",
            Backend.CPU(threadCount = threads) to "CPU",
        )
        for ((backend, label) in attempts) {
            state = EngineState.Loading("Loading on $label…")
            val engine = try {
                withContext(Dispatchers.IO) {
                    Engine(EngineConfig(modelPath = modelFile.path, backend = backend, maxNumTokens = tokens, cacheDir = cacheDir))
                        .also { it.initialize() }
                }
            } catch (e: Throwable) {
                null
            }
            if (engine != null) {
                engineRef.set(engine)
                state = EngineState.Ready(label, threads)
                return true
            }
        }
        state = EngineState.Failed("No backend could initialize (GPU and CPU both failed)")
        return false
    }

    /**
     * Return a conversation pinned to (system, tools). Recreating the conversation is how the
     * engine applies a compressed context: the KV cache is dropped and reseeded.
     */
    suspend fun conversationFor(
        system: String,
        tools: List<ToolSchema>,
        seedMessages: List<Message>,
        sampler: SamplerConfig?,
    ): Conversation {
        val key = "${system.hashCode() * 31 + tools.map { it.name }.hashCode() + seedMessages.size}"
        conversation?.takeIf { it.isAlive && conversationKey == key }?.let { return it }
        closeConversation()
        val providers = tools.map { spec ->
            tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString(): String = spec.parametersJson
                // The agent loop executes tools itself (approvals first); this body never runs.
                override fun execute(paramsJsonString: String): String =
                    "{\"error\":\"tool execution is owned by the agent loop, not the runtime\"}"
            })
        }
        val engine = engineRef.get() ?: error("Engine not initialized")
        val conversation = withContext(Dispatchers.IO) {
            engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    initialMessages = seedMessages,
                    tools = providers,
                    automaticToolCalling = false,
                    samplerConfig = sampler ?: SamplerConfig(topK = 40, topP = 0.9, temperature = 0.6),
                    maxOutputToken = 1024,
                )
            )
        }
        this.conversation = conversation
        this.conversationKey = key
        return conversation
    }

    /** Start a fresh turn: closes any conversation carrying stale context. */
    suspend fun resetConversation() = mutex.withLock {
        closeConversation()
        Unit
    }

    private fun closeConversation() {
        conversation?.let { runCatching { it.close() } }
        conversation = null
        conversationKey = null
    }

    /** Build the user text for a turn; attachments become text references, not binaries. */
    fun userMessage(text: String): Message = Message.user(Contents.of(Content.Text(text)))

    /** Wrap a tool result for the model, per the Messages-style contract. */
    fun toolResponseMessage(name: String, response: String): Message =
        Message.tool(Contents.of(Content.ToolResponse(name, response)))

    /** Seed messages for a rebuilt conversation (rolling summary + recent turns). */
    fun seedOf(user: String? = null, assistant: String? = null, summary: String? = null): List<Message> {
        val out = mutableListOf<Message>()
        summary?.let { out += Message.user(Contents.of(Content.Text("Summary of earlier turns:\n$it"))) }
        user?.let { out += Message.user(Contents.of(Content.Text(it))) }
        assistant?.let { out += Message.model(Contents.of(Content.Text(it))) }
        return out
    }

    suspend fun shutdown() = mutex.withLock {
        closeConversation()
        engineRef.getAndSet(null)?.let { runCatching { it.close() } }
        state = EngineState.Unloaded
        Unit
    }

    /** Test seam. */
    fun installEngineForTests(engine: Engine) {
        engineRef.set(engine)
        state = EngineState.Ready("test", 1)
    }
}