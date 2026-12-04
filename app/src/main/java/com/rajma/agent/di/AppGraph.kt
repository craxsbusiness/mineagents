package com.rajma.agent.di

import android.content.Context
import com.rajma.agent.RajmaApplication
import com.rajma.agent.agent.AgentEngine
import com.rajma.agent.agent.ApprovalGate
import com.rajma.agent.agent.ContextManager
import com.rajma.agent.agent.MemoryStore
import com.rajma.agent.agent.RollingSummaryStore
import com.rajma.agent.agent.Scratchpad
import com.rajma.agent.agent.ToolLayer
import com.rajma.agent.cloud.FailoverRouter
import com.rajma.agent.cloud.KeyManager
import com.rajma.agent.cloud.ProviderRegistry
import com.rajma.agent.cloud.RoutePlan
import com.rajma.agent.cloud.TokenMeter
import com.rajma.agent.data.AppPaths
import com.rajma.agent.data.AttachmentStore
import com.rajma.agent.data.SessionStore
import com.rajma.agent.data.SettingsStore
import com.rajma.agent.git.GitEngine
import com.rajma.agent.git.GitNative
import com.rajma.agent.git.JGitEngine
import com.rajma.agent.git.NativeGitEngine
import com.rajma.agent.offline.InferenceGuard
import com.rajma.agent.offline.LiteRtLmEngine
import com.rajma.agent.offline.ModelStore
import com.rajma.agent.offline.OfflineModelCatalog
import com.rajma.agent.offline.OfflineRouter
import com.rajma.agent.security.AuditLog
import com.rajma.agent.security.CommandPolicy
import com.rajma.agent.service.AiWorkScope
import com.rajma.agent.terminal.ProotSandboxRunner
import com.rajma.agent.terminal.SandboxRunner
import com.rajma.agent.terminal.WorkspaceMiniShell

/**
 * Process-wide object graph. Kept as an explicit constructor-injected graph (no reflection, no
 * annotation processing) so it works identically in debug, release and unit tests.
 */
class AppGraph private constructor(private val app: RajmaApplication) {

    /** Application context for system services (WorkManager, SAF, power). */
    val appContext: Context get() = app

    val paths: AppPaths = app.paths
    val settings: SettingsStore = SettingsStore(app)
    val approvalGate = ApprovalGate()
    val audit: AuditLog = app.audit

    /** The global built-in policy (per-session overrides come from `.opencode.json`). */
    val basePolicy: CommandPolicy get() = app.policy

    val git: GitEngine = if (GitNative.isAvailable) NativeGitEngine() else JGitEngine()

    val sessions = SessionStore(paths) { workspace ->
        runCatching { git.init(workspace.path) }
        Unit
    }

    val keyManager = KeyManager(app)

    val meter = TokenMeter(paths)

    val contextManager = ContextManager()
    val scratchpad = Scratchpad(paths)
    val memory = MemoryStore(paths)
    val summaries = RollingSummaryStore(paths)

    val attachmentStore = AttachmentStore(app, paths)

    val registry = ProviderRegistry()
    val router = FailoverRouter(registry = registry, keyManager = keyManager)

    val inferenceGuard = InferenceGuard(app)
    val offlineEngine = LiteRtLmEngine(app, inferenceGuard)
    val offlineRouter = OfflineRouter(offlineEngine)
    val modelStore = ModelStore(paths)

    val sandbox: SandboxRunner = WorkspaceMiniShell(paths, app.policy, git)
    val proot = ProotSandboxRunner(paths)

    /** Policy for a session: workspace `.opencode.json` when present, built-ins otherwise. */
    fun policyFor(sessionId: String): CommandPolicy {
        val file = java.io.File(paths.sessionWorkspace(sessionId), ".opencode.json")
        return if (file.exists()) {
            runCatching { CommandPolicy.fromJson(file.readText()) }.getOrElse { app.policy }
        } else {
            app.policy
        }
    }

    private fun toolsFor(sessionId: String): ToolLayer = ToolLayer(
        paths = paths,
        git = git,
        sandbox = sandbox,
        scratchpad = scratchpad,
        memory = memory,
        policy = policyFor(sessionId),
        audit = audit,
        pushTokenProvider = {
            keyManager.all().firstOrNull { it.alias.equals("github", true) }?.key
        },
    )

    /** Offline plan: the on-device model, its 4096-token budget, no cloud keys involved. */
    fun offlinePlan(modelId: String = OfflineModelCatalog.DEFAULT.id): RoutePlan = RoutePlan(
        primary = com.rajma.agent.cloud.RouteTarget(
            provider = com.rajma.agent.cloud.ProviderId.OFFLINE,
            model = modelId,
        ),
        offlineBudgetTokens = OfflineModelCatalog.DEFAULT.contextTokens - 400,
        cloudBudgetTokens = 100_000,
    )

    /** Cloud plan from current settings. */
    fun cloudPlan(
        provider: com.rajma.agent.cloud.ProviderId,
        model: String,
        fallbackModels: List<String>,
        alternateProviders: List<com.rajma.agent.cloud.ProviderId>,
        allowFreeKeys: Boolean,
        systemPrompt: String,
        maxTokens: Int,
        temperature: Double,
        baseUrlOverrides: Map<com.rajma.agent.cloud.ProviderId, String>,
    ): RoutePlan = RoutePlan(
        primary = com.rajma.agent.cloud.RouteTarget(
            provider = provider,
            model = model,
            fallbackModels = fallbackModels,
            baseUrl = baseUrlOverrides[provider],
        ),
        alternates = alternateProviders.map { alternate ->
            com.rajma.agent.cloud.RouteTarget(
                provider = alternate,
                model = alternate.defaultModelOrEmpty(),
                baseUrl = baseUrlOverrides[alternate],
            )
        },
        allowFreeKeys = allowFreeKeys,
        systemPrompt = systemPrompt,
        maxTokens = maxTokens,
        temperature = temperature,
    )

    /** Cloud vs offline is a routing decision, so the engine is built per run. */
    fun agentEngine(plan: RoutePlan, sessionId: String, useOffline: Boolean): AgentEngine = AgentEngine(
        engine = if (useOffline) offlineRouter else router,
        plan = plan,
        tools = toolsFor(sessionId),
        contextManager = contextManager,
        scratchpad = scratchpad,
        memory = memory,
        summaries = summaries,
        approval = approvalGate,
        audit = audit,
        meter = meter,
        sessions = sessions,
        paths = paths,
    )

    /** Notify the foreground service so the run is not killed in the background. */
    fun ensureForeground(title: String) {
        AiWorkScope.ensureForeground(app, title)
    }

    fun releaseForeground() {
        AiWorkScope.releaseForeground(app)
    }

    companion object {
        @Volatile
        private var instance: AppGraph? = null

        fun from(context: Context): AppGraph {
            val app = context.applicationContext as RajmaApplication
            return instance ?: synchronized(this) {
                instance ?: AppGraph(app).also { instance = it }
            }
        }

        private fun com.rajma.agent.cloud.ProviderId.defaultModelOrEmpty(): String =
            com.rajma.agent.data.AppSettings.DEFAULT_MODELS[this]?.firstOrNull()?.first.orEmpty()
    }
}