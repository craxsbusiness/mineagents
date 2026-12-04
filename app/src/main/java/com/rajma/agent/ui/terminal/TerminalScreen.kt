package com.rajma.agent.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.terminal.ScreenBuffer
import com.rajma.agent.terminal.TermStyle
import com.rajma.agent.terminal.TerminalViewModel
import com.rajma.agent.ui.theme.CodeBlockBackground
import com.rajma.agent.ui.theme.JetBrainsMono
import com.rajma.agent.ui.theme.IrisSoft
import com.rajma.agent.ui.theme.Mist

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    viewModel: TerminalViewModel,
    sessionId: String?,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(sessionId) {
        sessionId?.let { viewModel.attach(it) }
    }
    LaunchedEffect(state.snapshot.generation) {
        if (state.snapshot.lines.isNotEmpty()) {
            listState.scrollToItem(state.snapshot.lines.size - 1)
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Terminal", style = MaterialTheme.typography.titleLarge)
                        Text(
                            state.sandbox,
                            style = MaterialTheme.typography.labelSmall,
                            color = Mist,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { sessionId?.let(viewModel::attach) }) {
                        Icon(imageVector = Icons.Outlined.Terminal, contentDescription = "Reconnect")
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
                .background(CodeBlockBackground),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                items(
                    items = state.snapshot.lines,
                    key = { index -> index },
                ) { line ->
                    TerminalLine(line)
                }
            }

            // Quick keys for common terminal control sequences.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("↑" to "up", "↓" to "down", "←" to "left", "→" to "right", "Tab" to "tab", "^C" to "ctrl-c")
                    .forEach { (label, key) ->
                        OutlinedButton(onClick = { viewModel.sendKey(key) }) {
                            Text(label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
            }

            Row(
                modifier = Modifier.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = state.input,
                    onValueChange = viewModel::input,
                    modifier = Modifier.weight(1f),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetBrainsMono,
                        color = Color(0xFFD6DEEB),
                    ),
                    cursorBrush = SolidColor(IrisSoft),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (state.input.isEmpty()) {
                            Text(
                                "type a command…",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = JetBrainsMono,
                                    color = Mist,
                                ),
                            )
                        }
                        inner()
                    },
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = viewModel::submit) { Text("Run") }
            }
        }
    }
}

@Composable
private fun TerminalLine(segments: List<ScreenBuffer.Segment>) {
    val text = remember(segments) { segments.toAnnotatedString() }
    Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
        Text(
            text = text,
            fontFamily = JetBrainsMono,
            fontSize = 11.sp,
            lineHeight = 17.sp,
            softWrap = false,
        )
    }
}

/** Convert styled cell segments to one AnnotatedString (horizontal scroll, never wrapping). */
fun List<ScreenBuffer.Segment>.toAnnotatedString(): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val default = Color(0xFFC9CFD6)
    segments.forEach { segment ->
        val start = builder.length
        builder.append(segment.text)
        val style = segment.style
        val fg = if (style.inverse) style.bg else style.fg
        val bg = if (style.inverse) style.fg else style.bg
        builder.addStyle(
            SpanStyle(
                color = if (fg < 0) default else Color(fg),
                background = if (bg < 0) Color.Unspecified else Color(bg),
                fontWeight = if (style.bold) FontWeight.SemiBold else FontWeight.Normal,
                fontStyle = if (style.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = if (style.underline) TextDecoration.Underline else TextDecoration.None,
                alpha = if (style.dim) 0.6f else 1f,
            ),
            start,
            builder.length,
        )
    }
    return builder.toAnnotatedString()
}
