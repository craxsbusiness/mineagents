package com.rajma.agent.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajma.agent.ui.theme.CodeBlockBackground
import com.rajma.agent.ui.theme.CodeBlockChrome
import com.rajma.agent.ui.theme.JetBrainsMono
import com.rajma.agent.ui.theme.Mint
import com.rajma.agent.ui.theme.Mist

/**
 * Code block with horizontal scrolling and *never* wrapping. Wrapping would make the height
 * change per token during streaming and drag the whole conversation's scroll position — the
 * spec's biggest streaming jank source. Fixed width + horizontal scroll keeps layout stable.
 */
@Composable
fun CodeBlock(
    language: String,
    code: String,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val horizontal = rememberScrollState()
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CodeBlockBackground),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CodeBlockChrome)
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = language.ifBlank { "code" }.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = Mint,
                letterSpacing = 1.2.sp,
            )
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(code)) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy code",
                    tint = Mist,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        // Only this row scrolls horizontally; the outer layout height stays constant per line.
        Box(modifier = Modifier.horizontalScroll(horizontal).padding(14.dp)) {
            CodeBody(code)
        }
    }
}

@Composable
private fun CodeBody(code: String) {
    val lines = code.split('\n')
    Row {
        if (lines.size > 1) {
            Column(modifier = Modifier.padding(end = 12.dp)) {
                lines.forEachIndexed { index, _ ->
                    Text(
                        text = (index + 1).toString().padStart(3, ' '),
                        fontFamily = JetBrainsMono,
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = Color(0xFF4B5563),
                    )
                }
            }
        }
        Column {
            lines.forEach { line ->
                Text(
                    text = line.ifEmpty { " " },
                    fontFamily = JetBrainsMono,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = Color(0xFFD6DEEB),
                )
            }
        }
    }
}
