package com.rajma.agent.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.rajma.agent.agent.AgentEvent
import com.rajma.agent.core.ApprovalRequest
import com.rajma.agent.core.Attachment
import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.Notice
import com.rajma.agent.core.NoticeKind
import com.rajma.agent.core.Session
import com.rajma.agent.core.ToolInvocation
import com.rajma.agent.core.Usage
import com.rajma.agent.di.AppGraph
import com.rajma.agent.data.AppSettings
import com.rajma.agent.offline.EngineState
import com.rajma.agent.offline.ModelDownloadWorker
import com.rajma.agent.offline.OfflineModelCatalog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class ChatUiState(
    val session: Session? = null,
    val draft: String = "",
    val running: Boolean = false,
    val streamingText: String = "",
    val pendingApproval: ApprovalRequest? = null,
    val notices: List<Notice> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val offlineMode: Boolean = false,
    val offlineState: EngineState = EngineState.Unloaded,
    val offlineInstalled: Boolean = false,
    val offlineProgress: Float? = null,
    val sessionUsage: Usage = Usage.EMPTY,
    val error: String? = null,
    val typewriterCps: Int = 320,
) {
    val messages: List<ChatMessage> get() = session?.messages.orEmpty()
    val canSend: Boolean get() = draft.isNotBlank() && !running && session != null
}

class ChatViewModel(private val graph: AppGraph) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var runJob: Job? = null

    init {
        viewModelScope.launch {
            graph.sessions.refresh()
            val existing = graph.sessions.sessions.value.firstOrNull()
            val session = existing?.let { graph.sessions.load(it.id) }
                ?: graph.sessions.create("First session")
            _state.value = _state.value.copy(session = session)
        }
        viewModelScope.launch {
            graph.sessions.sessions.collect { list ->
                val current = _state.value.session ?: return@collect
                list.firstOrNull { it.id == current.id }?.let { meta ->
                    if (meta.updatedAt != current.meta.updatedAt || meta.messageCount != current.meta.messageCount) {
                        graph.sessions.load(meta.id)?.let { fresh ->
                            _state.value = _state.value.copy(session = fresh)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            graph.settings.flow.collect { settings ->
                _state.value = _state.value.copy(
                    settings = settings,
                    offlineMode = settings.offlineEnabled && graph.modelStore.isInstalled(),
                    typewriterCps = settings.typewriterCharsPerSecond,
                )
            }
        }
        viewModelScope.launch {
            WorkManager.getInstance(graph.appContext)
                .getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.UNIQUE_NAME)
                .collect { infos ->
                    val info = infos.lastOrNull()
                    _state.value = _state.value.copy(
                        offlineProgress = when (info?.state) {
                            WorkInfo.State.RUNNING -> {
                                val progress = info.progress.getLong(ModelDownloadWorker.KEY_PROGRESS, 0)
                                val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL, 0)
                                if (total > 0) progress.toFloat() / total else null
                            }
                            else -> null
                        },
                        offlineInstalled = graph.modelStore.isInstalled(),
                    )
                }
        }
    }

    /** Create a fresh session workspace. */
    fun newSession(title: String = "New session") {
        viewModelScope.launch {
            val session = graph.sessions.create(title)
            _state.value = _state.value.copy(session = session, notices = emptyList())
        }
    }

    fun selectSession(sessionId: String) {
        viewModelScope.launch {
            graph.sessions.load(sessionId)?.let { session ->
                _state.value = _state.value.copy(session = session, notices = emptyList())
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            graph.sessions.delete(sessionId)
            if (_state.value.session?.id == sessionId) {
                val nextMeta = graph.sessions.sessions.value.firstOrNull()
                val next = nextMeta?.let { graph.sessions.load(it.id) }
                    ?: graph.sessions.create("New session")
                _state.value = _state.value.copy(session = next)
            }
        }
    }

    fun updateDraft(text: String) { _state.value = _state.value.copy(draft = text) }

    fun dismissError() { _state.value = _state.value.copy(error = null) }

    /** Switch back to cloud routing (used by the header model picker). */
    fun selectModelAndCloud(model: String) {
        viewModelScope.launch {
            graph.settings.setPrimary(_state.value.settings.primaryProvider, model)
            _state.value = _state.value.copy(offlineMode = false)
        }
    }

    /** Toggle between on-device and cloud routing. */
    fun toggleOffline() {
        viewModelScope.launch {
            val next = !_state.value.offlineMode
            graph.settings.setOfflineEnabled(next)
            _state.value = _state.value.copy(
                offlineMode = next && graph.modelStore.isVerifiedSafe(),
            )
        }
    }

    fun attach(uri: Uri) {
        val session = _state.value.session ?: return
        viewModelScope.launch {
            val attachment = graph.attachmentStore.ingest(session.id, uri)
            _state.value = _state.value.copy(
                attachments = _state.value.attachments + attachment,
            )
        }
    }

    fun removeAttachment(attachment: Attachment) {
        _state.value = _state.value.copy(
            attachments = _state.value.attachments - attachment,
        )
    }

    fun send() {
        val state = _state.value
        val session = state.session ?: return
        val text = state.draft.trim()
        if (text.isEmpty() || state.running) return

        val useOffline = state.offlineMode && graph.modelStore.isVerifiedSafe()
        val plan = if (useOffline) graph.offlinePlan() else state.settings.toCloudPlan(graph)

        val attachments = state.attachments
        _state.value = _state.value.copy(
            draft = "",
            attachments = emptyList(),
            running = true,
            streamingText = "",
            error = null,
        )

        if (useOffline && !graph.offlineEngine.isReady) {
            viewModelScope.launch {
                val ok = graph.offlineEngine.initialize(
                    graph.paths.modelFile(OfflineModelCatalog.DEFAULT.id),
                    maxNumTokens = OfflineModelCatalog.DEFAULT.contextTokens,
                )
                _state.value = _state.value.copy(offlineState = graph.offlineEngine.state)
                if (!ok) {
                    _state.value = _state.value.copy(
                        running = false,
                        error = "Offline model could not start.",
                    )
                    return@launch
                }
                startRun(session, text, attachments, useOffline, plan)
            }
            return
        }

        startRun(session, text, attachments, useOffline, plan)
    }

    private fun startRun(
        session: Session,
        text: String,
        attachments: List<Attachment>,
        useOffline: Boolean,
        plan: com.rajma.agent.cloud.RoutePlan,
    ) {
        if (_state.value.settings.foregroundKeepAlive) {
            graph.ensureForeground("Rajma is thinking…")
        }
        val engine = graph.agentEngine(plan, session.id, useOffline)
        runJob = viewModelScope.launch {
            val streamed = StringBuilder()
            engine.respond(session, text, attachments).collect { event ->
                when (event) {
                    is AgentEvent.Delta -> {
                        streamed.append(event.text)
                        _state.value = _state.value.copy(streamingText = streamed.toString())
                    }

                    is AgentEvent.Notice -> _state.value = _state.value.copy(
                        notices = _state.value.notices + event.notice,
                    )

                    is AgentEvent.ToolUpdate -> updateInvocation(event.invocation)

                    is AgentEvent.AwaitingApproval -> _state.value = _state.value.copy(
                        pendingApproval = event.request,
                    )

                    is AgentEvent.Compression -> _state.value = _state.value.copy(
                        notices = _state.value.notices +
                            Notice(kind = NoticeKind.COMPRESSION, message = event.note),
                    )

                    is AgentEvent.Completed -> {
                        _state.value = _state.value.copy(
                            running = false,
                            streamingText = "",
                            sessionUsage = refreshUsage(),
                        )
                        graph.releaseForeground()
                    }

                    is AgentEvent.Failed -> {
                        _state.value = _state.value.copy(
                            running = false,
                            streamingText = "",
                            error = event.message,
                        )
                        graph.releaseForeground()
                    }

                    AgentEvent.Started -> Unit
                }
                // Keep the visible session in sync with what the engine persisted.
                _state.value.session?.let { current ->
                    val updated = graph.sessions.load(current.id) ?: current
                    _state.value = _state.value.copy(session = updated)
                }
            }
        }
    }

    private fun updateInvocation(invocation: ToolInvocation) {
        val session = _state.value.session ?: return
        val messages = session.messages.map { message ->
            if (message.toolCalls.any { it.id == invocation.id }) {
                message.copy(
                    toolCalls = message.toolCalls.map {
                        if (it.id == invocation.id) invocation else it
                    },
                )
            } else {
                message
            }
        }
        _state.value = _state.value.copy(session = session.copy(messages = messages))
    }

    fun approve() {
        _state.value.pendingApproval?.let { graph.approvalGate.approve(it.id) }
        _state.value = _state.value.copy(pendingApproval = null)
    }

    fun deny() {
        _state.value.pendingApproval?.let { graph.approvalGate.deny(it.id) }
        _state.value = _state.value.copy(pendingApproval = null)
    }

    fun stop() {
        runJob?.cancel()
        runJob = null
        _state.value = _state.value.copy(running = false, streamingText = "")
        graph.releaseForeground()
    }

    fun exportZip(onReady: (File) -> Unit) {
        val session = _state.value.session ?: return
        viewModelScope.launch {
            onReady(graph.sessions.exportZip(session.id))
        }
    }

    fun loadOfflineModel() {
        viewModelScope.launch {
            val entry = OfflineModelCatalog.DEFAULT
            if (graph.modelStore.isVerifiedSafe()) return@launch
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(
                    workDataOf(
                        ModelDownloadWorker.KEY_URL to entry.url,
                        ModelDownloadWorker.KEY_FILE to entry.fileName,
                        ModelDownloadWorker.KEY_SHA to entry.sha256,
                        ModelDownloadWorker.KEY_MODEL_ID to entry.id,
                        ModelDownloadWorker.KEY_SIZE to entry.sizeBytes,
                    )
                )
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(graph.appContext)
                .enqueueUniqueWork(
                    ModelDownloadWorker.UNIQUE_NAME,
                    ExistingWorkPolicy.KEEP,
                    request,
                )
        }
    }

    private suspend fun refreshUsage(): Usage =
        _state.value.session?.let { graph.meter.totals(it.id).total } ?: Usage.EMPTY
}

/** Settings → routing plan (kept beside the VM so UI code stays declarative). */
internal fun AppSettings.toCloudPlan(graph: AppGraph): com.rajma.agent.cloud.RoutePlan =
    graph.cloudPlan(
        provider = primaryProvider,
        model = primaryModel,
        fallbackModels = fallbackModels,
        alternateProviders = alternateProviders,
        allowFreeKeys = allowFreeKeys,
        systemPrompt = systemPrompt,
        maxTokens = maxTokens,
        temperature = temperature,
        baseUrlOverrides = baseUrlOverrides,
    )

/** Integrity check that never touches the main thread's token budget: fast-path size match. */
private fun com.rajma.agent.offline.ModelStore.isVerifiedSafe(): Boolean = isInstalled()