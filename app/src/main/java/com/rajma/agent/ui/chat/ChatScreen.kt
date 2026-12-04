package com.rajma.agent.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.cloud.ProviderId
import com.rajma.agent.core.ApprovalRequest
import com.rajma.agent.core.NoticeKind
import com.rajma.agent.core.RiskLevel
import com.rajma.agent.ui.theme.Heat
import com.rajma.agent.ui.theme.IrisSoft
import com.rajma.agent.ui.theme.Mint
import com.rajma.agent.ui.theme.Mist

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onMenu: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onRemoveAttachment: (com.rajma.agent.core.Attachment) -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onSelectModel: (String) -> Unit,
    onExport: () -> Unit,
    onToggleOffline: () -> Unit,
    onDismissError: () -> Unit,
) {
    var showModelMenu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = state.session?.meta?.title ?: "Rajma",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.offlineMode) "on-device · offline" else "cloud · routed",
                            style = MaterialTheme.typography.labelSmall,
                            color = Mist,
                            letterSpacing = 1.sp,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onMenu) {
                        Icon(imageVector = Icons.Outlined.Menu, contentDescription = "Sessions")
                    }
                },
                actions = {
                    Box {
                        TextButton(onClick = { showModelMenu = true }) {
                            Text(
                                text = if (state.offlineMode) "Qwen 1.5B" else
                                    state.settings.primaryModel.substringAfterLast('/'),
                                style = MaterialTheme.typography.labelMedium,
                                color = IrisSoft,
                                maxLines = 1,
                            )
                        }
                        DropdownMenu(
                            expanded = showModelMenu,
                            onDismissRequest = { showModelMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("On-device (offline)") },
                                onClick = {
                                    onToggleOffline()
                                    showModelMenu = false
                                },
                            )
                            val models = com.rajma.agent.data.AppSettings.DEFAULT_MODELS[
                                state.settings.primaryProvider
                            ].orEmpty()
                            models.forEach { (id, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        onSelectModel(id)
                                        showModelMenu = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = onExport) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Export session",
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            val notices = state.notices.filter { it.kind != NoticeKind.COMPRESSION }
            if (notices.isNotEmpty()) {
                NoticeBanner(notices.last())
            }
            if (state.offlineProgress != null) {
                Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        text = "Downloading offline model… ${(state.offlineProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = Mist,
                    )
                }
            }

            MessageList(
                messages = state.messages,
                streamingText = state.streamingText,
                running = state.running,
                typewriterCps = state.typewriterCps,
                modifier = Modifier.weight(1f),
            )

            state.error?.let { error ->
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    action = { TextButton(onClick = onDismissError) { Text("Dismiss") } },
                ) { Text(error) }
            }

            Composer(
                draft = state.draft,
                running = state.running,
                attachments = state.attachments,
                modelLabel = modelLine(state),
                onDraftChange = onDraftChange,
                onSend = onSend,
                onStop = onStop,
                onAttach = onAttach,
                onRemoveAttachment = onRemoveAttachment,
            )
        }
    }

    state.pendingApproval?.let { request ->
        ApprovalSheet(request, onApprove, onDeny)
    }
}

@Composable
private fun modelLine(state: ChatUiState): String {
    val model = if (state.offlineMode) "Qwen2.5-Coder-1.5B · on device" else
        "${state.settings.primaryProvider.displayName} · ${state.settings.primaryModel}"
    val tokens = state.sessionUsage.totalTokens
    return if (tokens > 0) "$model · $tokens tokens" else model
}

@Composable
private fun NoticeBanner(notice: com.rajma.agent.core.Notice) {
    val color = when (notice.kind) {
        NoticeKind.FREE_MODEL -> Heat
        NoticeKind.SECURITY -> MaterialTheme.colorScheme.error
        else -> Mint
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(color.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Warning,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = notice.message,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalSheet(
    request: ApprovalRequest,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDeny,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
            Text(
                text = request.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                text = request.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RiskBadge(request.risk, request.riskScore)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Approval binds to these exact arguments",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist,
                )
            }
            Spacer(Modifier.size(12.dp))
            CodeBlock(language = "approval", code = request.command)
            Spacer(Modifier.size(8.dp))
            Text(
                text = request.reason,
                style = MaterialTheme.typography.labelSmall,
                color = Mist,
            )
            Spacer(Modifier.size(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onDeny, modifier = Modifier.weight(1f)) {
                    Text("Deny")
                }
                Button(onClick = onApprove, modifier = Modifier.weight(1f)) {
                    Text("Approve once")
                }
            }
            Spacer(Modifier.size(20.dp))
        }
    }
}

@Composable
private fun RiskBadge(level: RiskLevel, score: Int) {
    val color = when (level) {
        RiskLevel.CRITICAL -> MaterialTheme.colorScheme.error
        RiskLevel.HIGH -> Heat
        RiskLevel.MEDIUM -> IrisSoft
        RiskLevel.LOW -> Mint
    }
    Text(
        text = "${level.name} · $score",
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
