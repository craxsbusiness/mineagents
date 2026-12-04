package com.rajma.agent.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.rajma.agent.cloud.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "rajma_settings")

/** User-tunable application settings. */
data class AppSettings(
    val primaryProvider: ProviderId = ProviderId.OPENROUTER,
    val primaryModel: String = DEFAULT_MODELS[ProviderId.OPENROUTER]!!.first().first,
    val fallbackModels: List<String> = emptyList(),
    val alternateProviders: List<ProviderId> = emptyList(),
    val allowFreeKeys: Boolean = false,
    val offlineEnabled: Boolean = true,
    val foregroundKeepAlive: Boolean = true,
    val maxTokens: Int = 4_096,
    val temperature: Double = 0.2,
    val typewriterCharsPerSecond: Int = 320,
    val baseUrlOverrides: Map<ProviderId, String> = emptyMap(),
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
) {
    companion object {
        val DEFAULT_MODELS: Map<ProviderId, List<Pair<String, String>>> = mapOf(
            ProviderId.OPENROUTER to listOf(
                "anthropic/claude-sonnet-4.5" to "Claude Sonnet 4.5",
                "anthropic/claude-opus-4.1" to "Claude Opus 4.1",
                "openai/gpt-4o" to "GPT-4o",
                "google/gemini-2.5-pro" to "Gemini 2.5 Pro",
                "deepseek/deepseek-chat-v3-0324" to "DeepSeek V3 0324",
                "qwen/qwen3-coder" to "Qwen3 Coder",
                "deepseek/deepseek-chat-v3-0324:free" to "DeepSeek V3 (free)",
                "qwen/qwen3-coder:free" to "Qwen3 Coder (free)",
            ),
            ProviderId.ANTHROPIC to listOf(
                "claude-sonnet-4-5-20250929" to "Claude Sonnet 4.5",
                "claude-opus-4-1-20250805" to "Claude Opus 4.1",
                "claude-haiku-4-5-20251001" to "Claude Haiku 4.5",
            ),
            ProviderId.DEEPSEEK to listOf(
                "deepseek-chat" to "DeepSeek Chat",
                "deepseek-reasoner" to "DeepSeek Reasoner",
            ),
            ProviderId.KIMI to listOf(
                "moonshot-v1-8k" to "Moonshot v1 8K",
                "moonshot-v1-32k" to "Moonshot v1 32K",
                "kimi-k2-0905-preview" to "Kimi K2 (preview)",
            ),
            ProviderId.OFFLINE to listOf(
                "qwen2.5-coder-1.5b-instruct.int4" to "Qwen2.5 Coder 1.5B (on-device)",
            ),
        )

        const val DEFAULT_SYSTEM_PROMPT =
            "You are Rajma, an agentic coding assistant running entirely on the user's device. " +
                "You work inside a sandboxed session workspace and use tools to read, write, edit and " +
                "execute code. Rules: never touch paths outside the workspace; never read credential " +
                "files (.env, .ssh, *.pem); explain what a tool call will do before risky actions; " +
                "keep answers short and concrete; prefer git for anything the user may want to review."
    }
}

/** Typed DataStore access for [AppSettings]. */
class SettingsStore(private val context: Context) {

    private object Keys {
        val primaryProvider = stringPreferencesKey("primary_provider")
        val primaryModel = stringPreferencesKey("primary_model")
        val fallbackModels = stringPreferencesKey("fallback_models")
        val alternateProviders = stringPreferencesKey("alternate_providers")
        val allowFreeKeys = booleanPreferencesKey("allow_free_keys")
        val offlineEnabled = booleanPreferencesKey("offline_enabled")
        val foregroundKeepAlive = booleanPreferencesKey("foreground_keep_alive")
        val maxTokens = intPreferencesKey("max_tokens")
        val typewriter = intPreferencesKey("typewriter_cps")
        val baseUrlOverrides = stringPreferencesKey("base_url_overrides")
        val systemPrompt = stringPreferencesKey("system_prompt")
        val temperature = stringPreferencesKey("temperature")
    }

    val flow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        withDefaults(prefs)
    }

    private fun withDefaults(prefs: Preferences): AppSettings {
        val defaults = AppSettings()
        val provider = prefs[Keys.primaryProvider]
            ?.let { name -> runCatching { ProviderId.valueOf(name) }.getOrNull() }
        val model = prefs[Keys.primaryModel]
        val providerEnum = provider ?: defaults.primaryProvider
        val modelOrDefault = model?.takeIf { it.isNotBlank() }
            ?: AppSettings.DEFAULT_MODELS[providerEnum]!!.first().first
        return AppSettings(
            primaryProvider = providerEnum,
            primaryModel = modelOrDefault,
            fallbackModels = prefs[Keys.fallbackModels]?.splitCsv().orEmpty(),
            alternateProviders = prefs[Keys.alternateProviders]?.splitCsv()
                ?.mapNotNull { name -> runCatching { ProviderId.valueOf(name) }.getOrNull() }
                .orEmpty(),
            allowFreeKeys = prefs[Keys.allowFreeKeys] ?: defaults.allowFreeKeys,
            offlineEnabled = prefs[Keys.offlineEnabled] ?: defaults.offlineEnabled,
            foregroundKeepAlive = prefs[Keys.foregroundKeepAlive] ?: defaults.foregroundKeepAlive,
            maxTokens = prefs[Keys.maxTokens] ?: defaults.maxTokens,
            temperature = prefs[Keys.temperature]?.toDoubleOrNull() ?: defaults.temperature,
            typewriterCharsPerSecond = prefs[Keys.typewriter] ?: defaults.typewriterCharsPerSecond,
            baseUrlOverrides = prefs[Keys.baseUrlOverrides]?.splitCsv()
                ?.mapNotNull { entry ->
                    val (name, url) = entry.split('=', limit = 2).let { parts ->
                        if (parts.size == 2) parts[0] to parts[1] else return@mapNotNull null
                    }
                    runCatching { ProviderId.valueOf(name) }.getOrNull()?.let { it to url }
                }
                ?.toMap()
                .orEmpty(),
            systemPrompt = prefs[Keys.systemPrompt] ?: defaults.systemPrompt,
        )
    }

    suspend fun setPrimary(provider: ProviderId, model: String) = edit {
        it[Keys.primaryProvider] = provider.name
        it[Keys.primaryModel] = model
    }

    suspend fun setFallbackModels(models: List<String>) = edit {
        it[Keys.fallbackModels] = models.joinToString(",")
    }

    suspend fun setAlternateProviders(providers: List<ProviderId>) = edit {
        it[Keys.alternateProviders] = providers.joinToString(",") { p -> p.name }
    }

    suspend fun setAllowFreeKeys(value: Boolean) = edit { it[Keys.allowFreeKeys] = value }

    suspend fun setOfflineEnabled(value: Boolean) = edit { it[Keys.offlineEnabled] = value }

    suspend fun setForegroundKeepAlive(value: Boolean) = edit { it[Keys.foregroundKeepAlive] = value }

    suspend fun setMaxTokens(value: Int) = edit { it[Keys.maxTokens] = value }

    suspend fun setTemperature(value: Double) = edit { it[Keys.temperature] = value.toString() }

    suspend fun setTypewriterCps(value: Int) = edit { it[Keys.typewriter] = value }

    suspend fun setBaseUrlOverride(provider: ProviderId, url: String?) = edit { prefs ->
        val current = prefs[Keys.baseUrlOverrides]?.splitCsv()?.toMutableList() ?: mutableListOf()
        current.removeAll { it.startsWith("${provider.name}=") }
        if (!url.isNullOrBlank()) current += "${provider.name}=$url"
        prefs[Keys.baseUrlOverrides] = current.joinToString(",")
    }

    suspend fun setSystemPrompt(value: String) = edit { it[Keys.systemPrompt] = value }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.settingsDataStore.edit(block)
    }
}

private fun String.splitCsv(): List<String> =
    split(',').map { it.trim() }.filter { it.isNotEmpty() }