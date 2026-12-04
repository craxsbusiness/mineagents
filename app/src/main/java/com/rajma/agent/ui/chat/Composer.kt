package com.rajma.agent.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.rajma.agent.core.Attachment
import com.rajma.agent.ui.theme.Iris
import com.rajma.agent.ui.theme.Mist

/**
 * Keyboard-aware composer.
 *
 * The on-screen keyboard is handled with `WindowInsets.ime` padding on a single, non-nested
 * container (no double-counting), so the input glides up with the keyboard instead of lagging or
 * jumping. The send action becomes a stop button while a run is in flight.
 */
@Composable
fun Composer(
    draft: String,
    running: Boolean,
    attachments: List<Attachment>,
    modelLabel: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onRemoveAttachment: (Attachment) -> Unit,
) {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.ime)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        if (attachments.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachments.forEach { attachment ->
                    AttachmentChip(attachment, onRemoveAttachment)
                }
            }
        }

        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onAttach, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Outlined.AttachFile,
                    contentDescription = "Attach a file",
                    tint = Mist,
                    modifier = Modifier.size(20.dp),
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(Iris),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(
                    onSend = { if (!running) onSend() },
                ),
                maxLines = 5,
                decorationBox = { innerTextField ->
                    if (draft.isEmpty()) {
                        Text(
                            text = "Ask Rajma to build something…",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Mist.copy(alpha = 0.7f),
                        )
                    }
                    innerTextField()
                },
            )
            FilledIconButton(
                onClick = { if (running) onStop() else onSend() },
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(14.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Iris,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    imageVector = if (running) Icons.Outlined.Stop else Icons.AutoMirrored.Filled.Send,
                    contentDescription = if (running) "Stop" else "Send",
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Text(
            text = modelLabel,
            style = MaterialTheme.typography.labelSmall,
            color = Mist.copy(alpha = 0.8f),
            modifier = Modifier.padding(start = 18.dp, bottom = 10.dp),
        )
    }
}

@Composable
private fun AttachmentChip(attachment: Attachment, onRemove: (Attachment) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                RoundedCornerShape(10.dp),
            )
            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Text(
            text = attachment.name.take(24),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = { onRemove(attachment) }, modifier = Modifier.size(20.dp)) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Remove",
                modifier = Modifier.size(14.dp),
                tint = Mist,
            )
        }
    }
}
