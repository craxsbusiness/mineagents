package com.rajma.agent.cloud

import okhttp3.OkHttpClient

/** Per-provider routing target chosen in settings. */
data class RouteTarget(
    val provider: ProviderId,
    val model: String,
    val fallbackModels: List<String> = emptyList(),
    val baseUrl: String? = null,
)

/** Ordered routing plan: primary target first, then alternates; free keys only as a last resort. */
data class RoutePlan(
    val primary: RouteTarget,
    val alternates: List<RouteTarget> = emptyList(),
    val allowFreeKeys: Boolean = false,
    val systemPrompt: String? = null,
    val maxTokens: Int = 4_096,
    val temperature: Double = 0.2,
    /** Context budgets. The offline model's window is small and fixed. */
    val cloudBudgetTokens: Int = 100_000,
    val offlineBudgetTokens: Int = 3_600,
) {
    val targets: List<RouteTarget> get() = listOf(primary) + alternates
}

/**
 * Builds provider adapters and knows each provider's model catalog. Direct provider endpoints
 * are configurable (settings), so self-hosted OpenAI-compatible gateways work unchanged.
 */
class ProviderRegistry(
    private val httpClient: OkHttpClient = HttpTransport.newClient(),
) {

    fun clientFor(target: RouteTarget): LlmClient = when (target.provider) {
        ProviderId.OPENROUTER -> OpenAiCompatibleClient(
            providerId = ProviderId.OPENROUTER,
            baseUrl = target.baseUrl ?: "https://openrouter.ai/api/v1",
            supportedModels = defaultModels(ProviderId.OPENROUTER),
            client = httpClient,
        )

        ProviderId.DEEPSEEK -> OpenAiCompatibleClient(
            providerId = ProviderId.DEEPSEEK,
            baseUrl = target.baseUrl ?: "https://api.deepseek.com/v1",
            supportedModels = defaultModels(ProviderId.DEEPSEEK),
            client = httpClient,
        )

        ProviderId.KIMI -> OpenAiCompatibleClient(
            providerId = ProviderId.KIMI,
            baseUrl = target.baseUrl ?: "https://api.moonshot.ai/v1",
            supportedModels = defaultModels(ProviderId.KIMI),
            client = httpClient,
        )

        ProviderId.ANTHROPIC -> AnthropicClient(
            baseUrl = target.baseUrl ?: "https://api.anthropic.com",
            supportedModels = defaultModels(ProviderId.ANTHROPIC),
            client = httpClient,
        )

        ProviderId.OFFLINE -> error(
            "Offline requests are served by OfflineRouter, not by a cloud adapter"
        )
    }

    fun defaultModels(provider: ProviderId): List<ModelInfo> = when (provider) {
        ProviderId.OPENROUTER -> listOf(
            ModelInfo("anthropic/claude-sonnet-4.5", "Claude Sonnet 4.5", ProviderId.OPENROUTER, 200_000, 64_000),
            ModelInfo("anthropic/claude-opus-4.1", "Claude Opus 4.1", ProviderId.OPENROUTER, 200_000, 32_000),
            ModelInfo("openai/gpt-4o", "GPT-4o", ProviderId.OPENROUTER, 128_000, 16_384),
            ModelInfo("openai/gpt-4o-mini", "GPT-4o mini", ProviderId.OPENROUTER, 128_000, 16_384),
            ModelInfo("google/gemini-2.5-pro", "Gemini 2.5 Pro", ProviderId.OPENROUTER, 1_000_000, 65_536),
            ModelInfo("deepseek/deepseek-chat-v3-0324", "DeepSeek V3 0324", ProviderId.OPENROUTER, 128_000, 8_192),
            ModelInfo("qwen/qwen3-coder", "Qwen3 Coder 480B", ProviderId.OPENROUTER, 256_000, 65_536),
            ModelInfo("deepseek/deepseek-chat-v3-0324:free", "DeepSeek V3 (free)", ProviderId.OPENROUTER, 128_000, 8_192, isFree = true),
            ModelInfo("qwen/qwen3-coder:free", "Qwen3 Coder (free)", ProviderId.OPENROUTER, 256_000, 65_536, isFree = true),
            ModelInfo("meta-llama/llama-3.3-70b-instruct:free", "Llama 3.3 70B (free)", ProviderId.OPENROUTER, 128_000, 8_192, isFree = true),
        )

        ProviderId.ANTHROPIC -> listOf(
            ModelInfo("claude-sonnet-4-5-20250929", "Claude Sonnet 4.5", ProviderId.ANTHROPIC, 200_000, 64_000),
            ModelInfo("claude-opus-4-1-20250805", "Claude Opus 4.1", ProviderId.ANTHROPIC, 200_000, 32_000),
            ModelInfo("claude-haiku-4-5-20251001", "Claude Haiku 4.5", ProviderId.ANTHROPIC, 200_000, 8_192),
        )

        ProviderId.DEEPSEEK -> listOf(
            ModelInfo("deepseek-chat", "DeepSeek Chat", ProviderId.DEEPSEEK, 65_536, 8_192),
            ModelInfo("deepseek-reasoner", "DeepSeek Reasoner", ProviderId.DEEPSEEK, 65_536, 8_192),
        )

        ProviderId.KIMI -> listOf(
            ModelInfo("moonshot-v1-8k", "Moonshot v1 8K", ProviderId.KIMI, 8_192, 4_096),
            ModelInfo("moonshot-v1-32k", "Moonshot v1 32K", ProviderId.KIMI, 32_768, 4_096),
            ModelInfo("moonshot-v1-128k", "Moonshot v1 128K", ProviderId.KIMI, 131_072, 4_096),
            ModelInfo("kimi-k2-0905-preview", "Kimi K2 (preview)", ProviderId.KIMI, 131_072, 8_192),
        )

        // The offline catalog lives in com.rajma.agent.offline.OfflineModelCatalog; cloud
        // routing never offers these models directly.
        ProviderId.OFFLINE -> listOf(
            ModelInfo("qwen2.5-coder-1.5b-instruct.int4", "Qwen2.5 Coder 1.5B (on-device)", ProviderId.OFFLINE, 4_096, 2_048, supportsTools = false),
        )
    }
}

/**
 * Smart routing with automatic failover.
 *
 * Order: paid key on the primary target → other paid keys on the primary target → paid keys on
 * alternates → free keys (only when the user opts in, and always announced). A free-tier model
 * is never silent: [com.rajma.agent.core.NoticeKind.FREE_MODEL] is emitted before the first
 * chunk every time a request is served by a free key or a `:free` model.
 */
class FailoverRouter(
    private val registry: ProviderRegistry,
    private val keyManager: KeyManager,
    private val maxAttemptsPerTarget: Int = 3,
) : ChatEngine {

    override fun chat(request: ChatRequest, plan: RoutePlan): kotlinx.coroutines.flow.Flow<ChatChunk> =
        kotlinx.coroutines.flow.flow {
            val attempts = buildAttempts(plan)
            if (attempts.isEmpty()) {
                emit(
                    ChatChunk.Failed(
                        LlmError(
                            kind = LlmError.Kind.AUTH,
                            message = "No API key configured. Add a key in Settings → Providers.",
                        )
                    )
                )
                return@flow
            }

            var lastError: LlmError? = null
            for ((index, attempt) in attempts.withIndex()) {
                val remaining = attempts.size - index - 1
                val freeTier = attempt.isFreeTier
                if (freeTier) {
                    emit(
                        ChatChunk.Notice(
                            com.rajma.agent.core.Notice(
                                kind = com.rajma.agent.core.NoticeKind.FREE_MODEL,
                                message = "Served by a free-tier model (${attempt.target.model}). " +
                                    "Free endpoints are single-host, rate-limited and may retain prompts. " +
                                    "Treat this as a last resort.",
                                model = attempt.target.model,
                            )
                        )
                    )
                }

                val attemptRequest = request.copy(
                    model = attempt.target.model,
                    messages = request.messages,
                    tools = request.tools,
                    system = request.system,
                    maxTokens = request.maxTokens,
                    temperature = request.temperature,
                    apiKey = attempt.key,
                    fallbackModels = attempt.target.fallbackModels,
                    freeTier = freeTier,
                    baseUrlOverride = attempt.target.baseUrl,
                )

                val client = registry.clientFor(attempt.target)
                var sawTerminalFailure = false
                client.chatStream(attemptRequest).collect { chunk ->
                    if (chunk is ChatChunk.Failed) {
                        lastError = chunk.error
                        sawTerminalFailure = chunk.error.kind != LlmError.Kind.CANCELLED
                    } else {
                        emit(chunk)
                    }
                }

                if (!sawTerminalFailure) return@flow // success: Completed was emitted
                if (lastError?.kind == LlmError.Kind.CANCELLED) {
                    emit(ChatChunk.Failed(lastError!!))
                    return@flow
                }
                if (remaining > 0) {
                    emit(
                        ChatChunk.Notice(
                            com.rajma.agent.core.Notice(
                                kind = com.rajma.agent.core.NoticeKind.FAILOVER,
                                message = "Failover: ${attempt.target.provider.displayName} ${attempt.target.model} " +
                                    "failed (${lastError?.message}). Trying the next route.",
                                model = attempt.target.model,
                            )
                        )
                    )
                }
            }
            lastError?.let { emit(ChatChunk.Failed(it)) }
                ?: emit(ChatChunk.Failed(LlmError.network(RuntimeException("All routes failed"))))
        }

    private data class Attempt(
        val target: RouteTarget,
        val key: String,
        val isFreeTier: Boolean,
    )

    private fun buildAttempts(plan: RoutePlan): List<Attempt> {
        val attempts = mutableListOf<Attempt>()
        for (target in plan.targets) {
            val keys = keyManager.keys(target.provider)
            val paid = keys.filter { it.tier == KeyTier.PAID }
            val free = keys.filter { it.tier == KeyTier.FREE }
            paid.take(maxAttemptsPerTarget).forEach { k ->
                attempts += Attempt(
                    target = target,
                    key = k.key,
                    isFreeTier = target.model.endsWith(":free") || target.model.contains(":free"),
                )
            }
            if (plan.allowFreeKeys) {
                free.take(maxAttemptsPerTarget).forEach { k ->
                    attempts += Attempt(target = target, key = k.key, isFreeTier = true)
                }
            }
        }
        return attempts
    }
}