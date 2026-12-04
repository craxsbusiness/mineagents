package com.rajma.agent.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Tier of a stored key. Free-tier keys are last-resort and always announced in the UI. */
@Serializable
enum class KeyTier { PAID, FREE }

@Serializable
data class StoredKey(
    val provider: ProviderId,
    val alias: String,
    val key: String,
    val tier: KeyTier = KeyTier.PAID,
) {
    val displayName: String get() = "$alias (${provider.displayName})"
}

/**
 * API keys live in [EncryptedSharedPreferences] (AES256-SIV keys, AES256-GCM values), never in
 * plain SharedPreferences or the session workspace. Keys are per-provider and per-alias so a
 * user can keep several paid keys and one free key per provider for failover.
 */
class KeyManager(context: Context) {

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        STORE_NAME,
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun save(key: StoredKey) {
        prefs.edit()
            .putString(entryId(key.provider, key.alias), json.encodeToString(key))
            .apply()
    }

    fun delete(provider: ProviderId, alias: String) {
        prefs.edit().remove(entryId(provider, alias)).apply()
    }

    fun keys(provider: ProviderId): List<StoredKey> =
        all().filter { it.provider == provider }

    fun all(): List<StoredKey> =
        prefs.all.values.mapNotNull { raw ->
            (raw as? String)?.let { stored ->
                runCatching { json.decodeFromString<StoredKey>(stored) }.getOrNull()
            }
        }

    /** True when at least one non-free key exists for the provider. */
    fun hasPaidKey(provider: ProviderId): Boolean =
        keys(provider).any { it.tier == KeyTier.PAID }

    companion object {
        const val STORE_NAME = "rajma_keys"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun entryId(provider: ProviderId, alias: String) = "key:${provider.name}:$alias"
    }
}