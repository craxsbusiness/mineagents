package com.rajma.agent.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.core.SessionMeta
import com.rajma.agent.ui.theme.IrisSoft
import com.rajma.agent.ui.theme.Mist
import com.rajma.agent.ui.theme.PlayfairDisplay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Navigation drawer: brand, new session, the session list (each session is an isolated
 * workspace), and the terminal / settings entries.
 */
@Composable
fun SessionsSheet(
    sessions: List<SessionMeta>,
    activeId: String?,
    onNewSession: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenSettings: () -> Unit,
    onExport: () -> Unit,
) {
    val stamp = SimpleDateFormat("MMM d · HH:mm", Locale.US)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Text(
                text = "Rajma",
                fontFamily = PlayfairDisplay,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.displayLarge,
            )
            Text(
                text = "agentic coding, on device",
                style = MaterialTheme.typography.labelMedium,
                color = IrisSoft,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            TextButton(onClick = onNewSession, modifier = Modifier.padding(top = 12.dp)) {
                Icon(imageVector = Icons.Outlined.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("New session")
            }
        }

        LazyColumn(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
            items(sessions, key = { it.id }) { session ->
                val active = session.id == activeId
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(session.id) }
                        .background(
                            if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else MaterialTheme.colorScheme.surface,
                        )
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = null,
                        tint = if (active) IrisSoft else Mist,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${session.messageCount} messages · ${stamp.format(Date(session.updatedAt))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Mist,
                        )
                    }
                    IconButton(onClick = { onDelete(session.id) }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete session",
                            tint = Mist,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            DrawerAction(Icons.Outlined.Terminal, "Terminal") { onOpenTerminal() }
            DrawerAction(Icons.Outlined.Archive, "Export this session (zip)") { onExport() }
            DrawerAction(Icons.Outlined.Settings, "Settings") { onOpenSettings() }
        }
    }
}

@Composable
private fun DrawerAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Mist, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
