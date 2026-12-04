package com.rajma.agent.ui.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.rajma.agent.ui.theme.IrisSoft
import com.rajma.agent.ui.theme.JetBrainsMono

/** One chunk of an assistant message: prose or a fenced code block. */
sealed interface ContentBlock {
    data class Prose(val text: String) : ContentBlock
    data class Code(val language: String, val text: String) : ContentBlock
}

/**
 * Split a message into prose and fenced code blocks. Fences are recognized even while streaming
 * (a trailing unterminated fence is kept as a code block rather than re-parsed as prose).
 */
fun parseBlocks(text: String): List<ContentBlock> {
    val blocks = mutableListOf<ContentBlock>()
    val lines = text.split('\n')
    val prose = StringBuilder()
    var code: StringBuilder? = null
    var language = ""
    for (line in lines) {
        if (line.trimStart().startsWith("```")) {
            if (code == null) {
                if (prose.isNotEmpty()) {
                    blocks += ContentBlock.Prose(prose.toString().trimEnd())
                    prose.clear()
                }
                language = line.trimStart().removePrefix("```").trim().take(24)
                code = StringBuilder()
            } else {
                blocks += ContentBlock.Code(language, code.toString().trimEnd('\n'))
                code = null
                language = ""
            }
        } else if (code != null) {
            code.append(line).append('\n')
        } else {
            prose.append(line).append('\n')
        }
    }
    code?.let { blocks += ContentBlock.Code(language, it.toString().trimEnd('\n')) }
    if (prose.isNotBlank()) blocks += ContentBlock.Prose(prose.toString().trimEnd())
    return blocks
}

/** Lightweight inline styling: `code`, **bold**, *italic* — no full markdown parser needed. */
fun inlineAnnotated(text: String, size: TextUnit = 14.sp): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val pattern = Regex("(\\*\\*[^*]+\\*\\*|\\*[^*]+\\*|`[^`]+`)")
    var cursor = 0
    pattern.findAll(text).forEach { match ->
        if (match.range.first > cursor) builder.append(text.substring(cursor, match.range.first))
        val token = match.value
        when {
            token.startsWith("**") -> {
                val start = builder.length
                builder.append(token.removeSurrounding("**"))
                builder.addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, builder.length)
            }
            token.startsWith("`") -> {
                val start = builder.length
                builder.append(token.removeSurrounding("`"))
                builder.addStyle(
                    SpanStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = size * 0.92f,
                        color = IrisSoft,
                    ),
                    start,
                    builder.length,
                )
            }
            token.startsWith("*") -> {
                val start = builder.length
                builder.append(token.removeSurrounding("*"))
                builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, builder.length)
            }
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) builder.append(text.substring(cursor))
    return builder.toAnnotatedString()
}
