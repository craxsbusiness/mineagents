package com.rajma.agent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.cloud.KeyTier
import com.rajma.agent.cloud.ProviderId
import com.rajma.agent.data.AppSettings
import com.rajma.agent.offline.OfflineModelCatalog
import com.rajma.agent.ui.theme.JetBrainsMono
import com.rajma.agent.ui.theme.Mint
import com.rajma.agent.ui.theme.Mist

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    sessionId: String?,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    var showAddKey by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Settings", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionTitle("Model & routing")

            Text(
                "Primary provider",
                style = MaterialTheme.typography.labelLarge,
                color = Mist,
            )
            ProviderDropdown(
                selected = state.settings.primaryProvider,
                onSelect = viewModel::selectProvider,
            )

            Text("Model", style = MaterialTheme.typography.labelLarge, color = Mist)
            ModelDropdown(
                provider = state.settings.primaryProvider,
                selected = state.settings.primaryModel,
                onSelect = viewModel::selectModel,
            )

            OutlinedTextField(
                value = state.settings.fallbackModels.joinToString(", "),
                onValueChange = viewModel::setFallbackModels,
                label = { Text("Fallback models (comma-separated)") },
                modifier = Modifier.fillMaxWidth(),
                supportingText = {
                    Text("OpenRouter's `models` array: tried in order on 429s, downtime or moderation flags.")
                },
            )

            LabeledSwitch(
                title = "Free-tier keys as last resort",
                subtitle = "When every paid key fails, fall back to a free key — always announced in the UI.",
                checked = state.settings.allowFreeKeys,
                onChange = viewModel::setAllowFreeKeys,
            )

            LabeledSwitch(
                title = "Keep agent runs alive in the background",
                subtitle = "Runs inside a foreground service so long generations are not killed.",
                checked = state.settings.foregroundKeepAlive,
                onChange = viewModel::setForegroundKeepAlive,
            )

            HorizontalDivider()

            SectionTitle("API keys")
            Text(
                "Stored encrypted (AES256-GCM) in the Android keystore — never in files, never in logs.",
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            state.keys.forEach { key ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = Mint,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(key.displayName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${key.tier} · ${key.key.take(7)}…${key.key.takeLast(4)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Mist,
                        )
                    }
                    IconButton(onClick = { viewModel.deleteKey(key.provider, key.alias) }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete key",
                            tint = Mist,
                        )
                    }
                }
            }
            OutlinedButton(onClick = { showAddKey = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(imageVector = Icons.Outlined.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Add an API key")
            }

            HorizontalDivider()

            SectionTitle("Offline model")
            val entry = OfflineModelCatalog.DEFAULT
            Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
            Text(
                text = "${entry.sizeBytes / (1024 * 1024)} MB · ${entry.contextTokens}-token window · ${entry.license}",
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            Text(entry.notes, style = MaterialTheme.typography.labelSmall, color = Mist)
            if (state.offlineInstalled) {
                Text(
                    "Installed (${state.offlineSize / (1024 * 1024)} MB). Weights are mapped, not loaded into RAM.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mint,
                )
            }
            state.offlineProgress?.let { progress ->
                Text(
                    "Downloading… ${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mint,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { viewModel.downloadModel() },
                    enabled = !state.offlineInstalled,
                ) {
                    Icon(imageVector = Icons.Outlined.CloudDownload, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.offlineInstalled) "Installed" else "Download")
                }
                if (state.offlineInstalled) {
                    OutlinedButton(onClick = { viewModel.deleteModel() }) { Text("Delete") }
                }
            }

            LabeledSwitch(
                title = "Use the offline model when available",
                subtitle = "Cloud routing is used otherwise; you can also switch from the chat header.",
                checked = state.settings.offlineEnabled,
                onChange = viewModel::setOfflineEnabled,
            )

            HorizontalDivider()

            SectionTitle("Agent behavior")
            OutlinedTextField(
                value = state.settings.systemPrompt,
                onValueChange = viewModel::setSystemPrompt,
                label = { Text("System prompt") },
                modifier = Modifier.fillMaxWidth().height(150.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Max output tokens", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                OutlinedTextField(
                    value = state.settings.maxTokens.toString(),
                    onValueChange = { it.toIntOrNull()?.let(viewModel::setMaxTokens) },
                    modifier = Modifier.width(110.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Typewriter speed (chars/s)", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                OutlinedTextField(
                    value = state.settings.typewriterCharsPerSecond.toString(),
                    onValueChange = { it.toIntOrNull()?.let(viewModel::setTypewriter) },
                    modifier = Modifier.width(110.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Temperature", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                OutlinedTextField(
                    value = state.settings.temperature.toString(),
                    onValueChange = { it.toDoubleOrNull()?.let(viewModel::setTemperature) },
                    modifier = Modifier.width(110.dp),
                )
            }

            HorizontalDivider()

            SectionTitle("Security policy")
            Text(
                "Per-session `.opencode.json`: allow / deny / ask rules. Deny always wins; ask requires an explicit tap.",
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            OutlinedTextField(
                value = state.policyJson,
                onValueChange = { viewModel.savePolicy(sessionId, it) },
                modifier = Modifier.fillMaxWidth().height(240.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMono),
            )
            Text(
                "Policy changes apply on the next tool call. `Read(**/.env)` and `Bash(sudo *)` stay denied.",
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            TextButton(onClick = { viewModel.loadPolicy(sessionId) }) {
                Text("Reload from workspace")
            }

            HorizontalDivider()

            SectionTitle("Audit")
            Text(
                "${state.auditBytes / 1024} KB of structured audit events for this session.",
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            OutlinedButton(onClick = { viewModel.clearAudit(sessionId) }) { Text("Clear audit log") }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAddKey) {
        AddKeyDialog(
            onDismiss = { showAddKey = false },
            onSave = { provider, alias, key, tier ->
                viewModel.addKey(provider, alias, key, tier)
                showAddKey = false
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = Mist,
        letterSpacing = 1.4.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun LabeledSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Mist)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ProviderDropdown(selected: ProviderId, onSelect: (ProviderId) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected.displayName)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ProviderId.entries.filter { it != ProviderId.OFFLINE }.forEach { provider ->
                DropdownMenuItem(
                    text = { Text(provider.displayName) },
                    onClick = {
                        onSelect(provider)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelDropdown(
    provider: ProviderId,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val models = AppSettings.DEFAULT_MODELS[provider].orEmpty()
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(models.firstOrNull { it.first == selected }?.second ?: selected)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            models.forEach { (id, label) ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(label)
                            Text(id, style = MaterialTheme.typography.labelSmall, color = Mist)
                        }
                    },
                    onClick = {
                        onSelect(id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun AddKeyDialog(
    onDismiss: () -> Unit,
    onSave: (ProviderId, String, String, KeyTier) -> Unit,
) {
    var provider by remember { mutableStateOf(ProviderId.OPENROUTER) }
    var alias by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var freeTier by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add API key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProviderDropdown(selected = provider, onSelect = { provider = it })
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("Alias (e.g. personal, work, github)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("API key") },
                    singleLine = true,
                )
                LabeledSwitch(
                    title = "Free-tier key",
                    subtitle = "Used only when paid keys fail (and only if enabled).",
                    checked = freeTier,
                    onChange = { freeTier = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(provider, alias, key, if (freeTier) KeyTier.FREE else KeyTier.PAID) },
                enabled = key.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
