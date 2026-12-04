package com.rajma.agent.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.Role
import com.rajma.agent.core.ToolInvocation
import com.rajma.agent.core.ToolStatus
import com.rajma.agent.ui.theme.Heat
import com.rajma.agent.ui.theme.IrisSoft
import com.rajma.agent.ui.theme.JetBrainsMono
import com.rajma.agent.ui.theme.Mint
import com.rajma.agent.ui.theme.Mist
import com.rajma.agent.ui.theme.UserBubble
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The streaming-safe message list.
 *
 * Per the spec's UX section, two behaviors make streaming feel premium:
 *  1. **Anchoring**: the user's message jumps to the top of the viewport when a run starts, so
 *     the reply grows *below* it instead of pushing content around;
 *  2. **Follow-the-bottom**: once the reply reaches the bottom, the list keeps pace with it —
 *     but only while the user hasn't scrolled up, so reading an older message is never yanked
 *     away by a new token.
 * Plus a vsync-paced typewriter so the UI never rebuilds faster than tokens arrive, and
 * `skipToEnd()` for people who want the answer instantly.
 */
@Composable
fun MessageList(
    messages: List<ChatMessage>,
    streamingText: String,
    running: Boolean,
    typewriterCps: Int,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // How many entries: each message + one synthetic slot for the in-flight reply.
    val itemCount = messages.size + if (running || streamingText.isNotEmpty()) 1 else 0
    val isStreaming = running || streamingText.isNotEmpty()
    val lastIndex = (itemCount - 1).coerceAtLeast(0)

    // 1. Anchor: jump to the newest user message as soon as a run begins.
    LaunchedEffect(running) {
        if (running) {
            val index = messages.indexOfLast { it.role == Role.USER }
            if (index >= 0) listState.scrollToItem(index)
        }
    }

    // 2. Follow-the-bottom (only when the user is already near the end).
    val atBottom by remember(listState, itemCount) {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= itemCount - 3
        }
    }
    LaunchedEffect(streamingText.length, itemCount) {
        if (isStreaming && atBottom) listState.animateScrollToItem(lastIndex)
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
            when {
                message.role == Role.USER -> UserMessage(message)
                message.role == Role.TOOL -> ToolResultCard(message)
                else -> AssistantMessage(message)
            }
        }
        if (isStreaming) {
            item(key = "streaming") {
                StreamingBubble(streamingText, typewriterCps, atBottom)
            }
        }
    }
}

@Composable
private fun UserMessage(message: ChatMessage) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                .background(UserBubble)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (message.attachments.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = message.attachments.joinToString { "📎 ${it.name}" },
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist,
                )
            }
        }
    }
}

@Composable
private fun AssistantMessage(message: ChatMessage) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.SmartToy,
                contentDescription = null,
                tint = IrisSoft,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "RAJMA",
                style = MaterialTheme.typography.labelSmall,
                color = IrisSoft,
                letterSpacing = 1.6.sp,
            )
            if (message.freeModelWarning) {
                Spacer(Modifier.width(8.dp))
                FreeTierBadge()
            }
            message.model?.let { model ->
                Spacer(Modifier.weight(1f))
                Text(
                    text = model.take(42),
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist.copy(alpha = 0.7f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (message.toolCalls.isNotEmpty()) {
            message.toolCalls.forEach { invocation -> ToolCallChip(invocation) }
            Spacer(Modifier.height(6.dp))
        }
        if (message.text.isNotBlank()) {
            parseBlocks(message.text).forEach { block ->
                when (block) {
                    is ContentBlock.Prose -> Text(
                        text = inlineAnnotated(block.text),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    is ContentBlock.Code -> {
                        Spacer(Modifier.height(8.dp))
                        CodeBlock(language = block.language, code = block.text)
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        message.usage?.let { usage ->
            if (usage.totalTokens > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = usageLabel(usage),
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@Composable
private fun StreamingBubble(text: String, typewriterCps: Int, atBottom: Boolean) {
    // Typewriter: reveal at a fixed characters/second rate so rapid token bursts cannot starve
    // recomposition. Backlog accelerates, and skipToEnd() renders everything instantly.
    var revealed by remember { mutableStateOf(0) }
    var skip by remember { mutableStateOf(false) }
    LaunchedEffect(text, skip) {
        if (skip) { revealed = text.length; return@LaunchedEffect }
        val budget = (typewriterCps.coerceAtLeast(60) / 60).coerceAtLeast(4)
        while (isActive && revealed < text.length) {
            revealed = (revealed + budget).coerceAtMost(text.length)
            delay(16)
        }
    }
    val shown = if (skip) text else text.take(revealed)
    Column(modifier = Modifier.fillMaxWidth()) {
        AssistantLabel()
        Spacer(Modifier.height(6.dp))
        if (shown.isEmpty()) ThinkingDots() else {
            parseBlocks(shown).forEach { block ->
                when (block) {
                    is ContentBlock.Prose -> Text(
                        text = inlineAnnotated(block.text),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    is ContentBlock.Code -> {
                        Spacer(Modifier.height(8.dp))
                        CodeBlock(language = block.language, code = block.text)
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        if (!atBottom) {
            androidx.compose.material3.TextButton(onClick = { skip = true }) {
                Text("Skip to end", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun AssistantLabel() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = Icons.Outlined.SmartToy,
            contentDescription = null,
            tint = IrisSoft,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "RAJMA",
            style = MaterialTheme.typography.labelSmall,
            color = IrisSoft,
            letterSpacing = 1.6.sp,
        )
    }
}

@Composable
private fun ThinkingDots() {
    val transition = rememberInfiniteTransition(label = "dots")
    val alpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulse",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(IrisSoft.copy(alpha = alpha))
            )
        }
    }
}

@Composable
private fun FreeTierBadge() {
    Text(
        text = "FREE TIER",
        style = MaterialTheme.typography.labelSmall,
        color = Heat,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Heat.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        letterSpacing = 1.sp,
    )
}

@Composable
private fun ToolCallChip(invocation: ToolInvocation) {
    var expanded by remember { mutableStateOf(false) }
    val (label, color) = when (invocation.status) {
        ToolStatus.RUNNING -> "Running" to IrisSoft
        ToolStatus.OK -> "Done" to Mint
        ToolStatus.ERROR -> "Error" to MaterialTheme.colorScheme.error
        ToolStatus.DENIED -> "Denied" to MaterialTheme.colorScheme.error
        ToolStatus.PENDING -> "Pending" to Heat
        ToolStatus.APPROVED -> "Approved" to Mint
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = invocation.name,
                fontFamily = JetBrainsMono,
                fontSize = 11.5.sp,
                color = color,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = { expanded = !expanded }) {
                Text(
                    text = if (expanded) "hide" else label,
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                )
            }
        }
        if (expanded) {
            Text(
                text = invocation.argumentsJson,
                fontFamily = JetBrainsMono,
                fontSize = 10.5.sp,
                color = Mist,
            )
            invocation.result?.let { result ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = result.take(2000),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ToolResultCard(message: ChatMessage) {
    val invocation = message.toolCalls.firstOrNull() ?: return
    ToolCallChip(invocation)
}

private fun usageLabel(usage: com.rajma.agent.core.Usage): String = buildString {
    append("${usage.promptTokens} prompt · ${usage.completionTokens} completion")
    usage.costUsd?.let { cost ->
        if (cost > 0.0) append(" · est. $${"%.4f".format(cost)}")
    }
}
