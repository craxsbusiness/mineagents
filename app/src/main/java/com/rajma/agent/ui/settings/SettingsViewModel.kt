package com.rajma.agent.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rajma.agent.cloud.KeyTier
import com.rajma.agent.cloud.ProviderId
import com.rajma.agent.cloud.StoredKey
import com.rajma.agent.data.AppGraph
import com.rajma.agent.data.AppSettings
import com.rajma.agent.offline.ModelDownloadWorker
import com.rajma.agent.offline.OfflineModelCatalog
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val keys: List<StoredKey> = emptyList(),
    val offlineInstalled: Boolean = false,
    val offlineSize: Long = 0L,
    val offlineProgress: Float? = null,
    val auditBytes: Long = 0L,
    val policyJson: String = "",
    val saved: Boolean = false,
)

class SettingsViewModel(private val graph: AppGraph) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            graph.settings.flow.collect { settings ->
                _state.value = _state.value.copy(settings = settings)
            }
        }
        viewModelScope.launch {
            graph.settings.flow.collect { }
        }
        refreshKeys()
        refreshOffline()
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
                    )
                }
        }
    }

    fun refreshKeys() {
        _state.value = _state.value.copy(keys = graph.keyManager.all())
    }

    fun addKey(provider: ProviderId, alias: String, key: String, tier: KeyTier) {
        graph.keyManager.save(StoredKey(provider, alias.ifBlank { "default" }, key.trim(), tier))
        refreshKeys()
    }

    fun deleteKey(provider: ProviderId, alias: String) {
        graph.keyManager.delete(provider, alias)
        refreshKeys()
    }

    fun selectProvider(provider: ProviderId) {
        viewModelScope.launch {
            val model = AppSettings.DEFAULT_MODELS[provider]?.firstOrNull()?.first ?: return@launch
            graph.settings.setPrimary(provider, model)
        }
    }

    fun selectModel(model: String) {
        viewModelScope.launch {
            val provider = _state.value.settings.primaryProvider
            graph.settings.setPrimary(provider, model)
        }
    }

    fun setFallbackModels(text: String) {
        viewModelScope.launch {
            graph.settings.setFallbackModels(text.split(',').map { it.trim() }.filter { it.isNotBlank() })
        }
    }

    fun setAlternateProviders(providers: List<ProviderId>) {
        viewModelScope.launch { graph.settings.setAlternateProviders(providers) }
    }

    fun setAllowFreeKeys(value: Boolean) {
        viewModelScope.launch { graph.settings.setAllowFreeKeys(value) }
    }

    fun setOfflineEnabled(value: Boolean) {
        viewModelScope.launch { graph.settings.setOfflineEnabled(value) }
    }

    fun setForegroundKeepAlive(value: Boolean) {
        viewModelScope.launch { graph.settings.setForegroundKeepAlive(value) }
    }

    fun setMaxTokens(value: Int) {
        viewModelScope.launch { graph.settings.setMaxTokens(value.coerceIn(128, 32_768)) }
    }

    fun setTemperature(value: Double) {
        viewModelScope.launch { graph.settings.setTemperature(value.coerceIn(0.0, 2.0)) }
    }

    fun setTypewriter(value: Int) {
        viewModelScope.launch { graph.settings.setTypewriterCps(value.coerceIn(60, 2_000)) }
    }

    fun setBaseUrl(provider: ProviderId, url: String) {
        viewModelScope.launch { graph.settings.setBaseUrlOverride(provider, url.ifBlank { null }) }
    }

    fun setSystemPrompt(text: String) {
        viewModelScope.launch { graph.settings.setSystemPrompt(text) }
    }

    fun refreshOffline() {
        val entry = OfflineModelCatalog.DEFAULT
        _state.value = _state.value.copy(
            offlineInstalled = graph.modelStore.isInstalled(entry),
            offlineSize = graph.modelStore.installedSize(entry),
        )
    }

    fun downloadModel() {
        val entry = OfflineModelCatalog.DEFAULT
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

    fun deleteModel() {
        viewModelScope.launch {
            graph.modelStore.delete(OfflineModelCatalog.DEFAULT)
            graph.offlineEngine.shutdown()
            refreshOffline()
        }
    }

    fun loadAudit(sessionId: String?) {
        sessionId ?: return
        _state.value = _state.value.copy(auditBytes = graph.audit.sizeBytes(sessionId))
    }

    fun clearAudit(sessionId: String?) {
        sessionId ?: return
        graph.audit.clear(sessionId)
        _state.value = _state.value.copy(auditBytes = 0L)
    }

    fun loadPolicy(sessionId: String?) {
        sessionId ?: return
        val file = java.io.File(graph.paths.sessionWorkspace(sessionId), ".opencode.json")
        _state.value = _state.value.copy(
            policyJson = if (file.exists()) file.readText() else DEFAULT_POLICY,
        )
    }

    fun savePolicy(sessionId: String?, json: String) {
        sessionId ?: return
        val file = java.io.File(graph.paths.sessionWorkspace(sessionId), ".opencode.json")
        file.parentFile?.mkdirs()
        file.writeText(json)
        _state.value = _state.value.copy(policyJson = json, saved = true)
    }

    companion object {
        const val DEFAULT_POLICY = """{
  "permissions": {
    "allow": [
      "Read(workspace/**)",
      "Write(workspace/**)",
      "Bash(git status)",
      "Bash(git diff)",
      "Bash(ls *)"
    ],
    "deny": [
      "Bash(rm -rf /*)",
      "Bash(sudo *)",
      "Read(**/.env)",
      "Read(**/.ssh/**)"
    ],
    "ask": [
      "Bash(git push*)",
      "Bash(curl *)",
      "Delete(workspace/**)"
    ]
  }
}
"""
    }
}