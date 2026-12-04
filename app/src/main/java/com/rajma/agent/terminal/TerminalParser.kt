package com.rajma.agent.terminal

/**
 * A VT100/ECMA-48-flavoured escape-sequence parser. Pure Kotlin, no Android dependency, so the
 * whole state machine is unit-tested on the JVM (see `ansi_parser_test` in the test suite).
 */
class VtParser(private val screen: ScreenBuffer) {

    private enum class State { GROUND, ESC, CSI, OSC, DCS }

    private var state = State.GROUND
    private val params = StringBuilder()
    private var privateMarker = false
    private var utf8Pending = ByteArray(0)

    /** Feed a text chunk (already decoded UTF-8). */
    fun feed(text: String) {
        for (c in text) feedChar(c)
    }

    /** Feed raw bytes, buffering partial UTF-8 sequences across chunks. */
    fun feedBytes(bytes: ByteArray) {
        if (utf8Pending.isEmpty()) {
            val splitAt = partialSuffixLength(bytes)
            utf8Pending = if (splitAt == 0) ByteArray(0) else bytes.copyOfRange(bytes.size - splitAt, bytes.size)
            feed(String(if (splitAt == 0) bytes else bytes.copyOfRange(0, bytes.size - splitAt), Charsets.UTF_8))
        } else {
            val combined = utf8Pending + bytes
            val splitAt = partialSuffixLength(combined)
            utf8Pending = if (splitAt == 0) ByteArray(0) else combined.copyOfRange(combined.size - splitAt, combined.size)
            feed(String(if (splitAt == 0) combined else combined.copyOfRange(0, combined.size - splitAt), Charsets.UTF_8))
        }
    }

    /** How many trailing bytes are the start of an incomplete UTF-8 sequence. */
    private fun partialSuffixLength(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        for (start in maxOf(0, bytes.size - 3) until bytes.size) {
            val b = bytes[start].toInt() and 0xFF
            if (b and 0xC0 != 0x80) { // lead byte
                val expected = when {
                    b and 0x80 == 0 -> 1
                    b and 0xE0 == 0xC0 -> 2
                    b and 0xF0 == 0xE0 -> 3
                    b and 0xF8 == 0xF0 -> 4
                    else -> 1
                }
                val available = bytes.size - start
                if (available < expected) return available
            }
        }
        return 0
    }

    private fun feedChar(c: Char) {
        when (state) {
            State.GROUND -> when {
                c == '\u001B' -> state = State.ESC
                c == '\n' || c == '\u000B' || c == '\u000C' -> screen.lineFeed()
                c == '\r' -> screen.carriageReturn()
                c == '\b' -> screen.backspace()
                c == '\t' -> screen.tab()
                c == '\u0007' -> Unit // bell
                c.code >= 32 -> {
                    screen.putChar(c)
                    if (screen.cursorCol >= screen.columns) screen.setWrapPending(true)
                }
                else -> Unit // other C0 controls: ignored
            }

            State.ESC -> when (c) {
                '[' -> { state = State.CSI; params.clear(); privateMarker = false }
                ']' -> state = State.OSC
                'P', 'X', '^', '_' -> state = State.DCS
                '7' -> screen.saveCursor()
                '8' -> screen.restoreCursor()
                'D' -> screen.lineFeed()
                'M' -> screen.moveCursorRelative(-1, 0) // reverse index
                'E' -> { screen.carriageReturn(); screen.lineFeed() }
                'c' -> { screen.eraseDisplay(2); screen.setScrollRegion(0, screen.rows - 1) }
                '=', '>' -> Unit // keypad modes
                else -> state = State.GROUND
            }

            State.CSI -> when {
                c in '0'..'9' -> params.append(c)
                c == ';' -> params.append(';')
                c == '?' || c == '>' || c == '<' || c == '=' -> privateMarker = true
                c.code in 0x40..0x7E -> { executeCsi(c); state = State.GROUND }
                else -> state = State.GROUND // malformed: abort and resync
            }

            State.OSC -> when {
                c == '\u0007' -> state = State.GROUND
                c == '\\' -> state = State.GROUND
                else -> Unit
            }

            State.DCS -> when {
                c == '\u0007' -> state = State.GROUND
                c == '\\' -> state = State.GROUND
                else -> Unit
            }
        }
    }

    private fun executeCsi(final: Char) {
        val p = parseParams()
        fun arg(index: Int, default: Int): Int =
            p.getOrNull(index)?.takeIf { it >= 0 } ?: default

        when (final) {
            'H', 'f' -> screen.moveCursor(arg(0, 1) - 1, arg(1, 1) - 1)
            'A' -> screen.moveCursorRelative(-arg(0, 1), 0)
            'B' -> screen.moveCursorRelative(arg(0, 1), 0)
            'C' -> screen.moveCursorRelative(0, arg(0, 1))
            'D' -> screen.moveCursorRelative(0, -arg(0, 1))
            'E' -> screen.moveCursorRelative(arg(0, 1), 0).also { screen.carriageReturn() }
            'F' -> screen.moveCursorRelative(-arg(0, 1), 0).also { screen.carriageReturn() }
            'G' -> screen.moveCursor(screen.cursorRow, arg(0, 1) - 1)
            'd' -> screen.moveCursor(arg(0, 1) - 1, screen.cursorCol)
            'J' -> screen.eraseDisplay(arg(0, 0))
            'K' -> screen.eraseLine(arg(0, 0))
            'L' -> screen.insertLines(arg(0, 1))
            'M' -> screen.deleteLines(arg(0, 1))
            'P' -> screen.deleteChars(arg(0, 1))
            '@' -> screen.insertChars(arg(0, 1))
            'S' -> screen.scrollUp(arg(0, 1))
            'T' -> screen.scrollDown(arg(0, 1))
            'r' -> screen.setScrollRegion(arg(0, 1) - 1, arg(1, screen.rows) - 1)
            's' -> screen.saveCursor()
            'u' -> screen.restoreCursor()
            'm' -> applySgr(p)
            'h' -> screen.setAutowrap(true)
            'l' -> screen.setAutowrap(false)
            'g' -> Unit // tab stops
            else -> Unit
        }
    }

    private fun parseParams(): List<Int> {
        val text = params.toString().trim()
        if (text.isEmpty()) return emptyList()
        return text.split(';').map { part ->
            val v = part.trim().toIntOrNull()
            if (v == null) -1 else v
        }
    }

    private fun applySgr(codes: List<Int>) {
        if (codes.isEmpty()) { screen.resetStyle(); return }
        var style = screen.currentStyle()
        var i = 0
        while (i < codes.size) {
            val code = codes[i]
            when (code) {
                -1, 0 -> style = TermStyle()
                1 -> style = style.copy(bold = true)
                2 -> style = style.copy(dim = true)
                3 -> style = style.copy(italic = true)
                4 -> style = style.copy(underline = true)
                7 -> style = style.copy(inverse = true)
                21, 22 -> style = style.copy(bold = false, dim = false)
                23 -> style = style.copy(italic = false)
                24 -> style = style.copy(underline = false)
                27 -> style = style.copy(inverse = false)
                30, 31, 32, 33, 34, 35, 36, 37 -> style = style.copy(fg = ANSI[code - 30])
                39 -> style = style.copy(fg = -1)
                40, 41, 42, 43, 44, 45, 46, 47 -> style = style.copy(bg = ANSI[code - 40])
                49 -> style = style.copy(bg = -1)
                90, 91, 92, 93, 94, 95, 96, 97 -> style = style.copy(fg = ANSI_BRIGHT[code - 90])
                100, 101, 102, 103, 104, 105, 106, 107 -> style = style.copy(bg = ANSI_BRIGHT[code - 100])
                38, 48 -> {
                    // 256-color / truecolor form: 38;5;n or 38;2;r;g;b
                    val consumed = applyExtendedColor(codes, i, style) { style = it }
                    i += consumed
                }
                else -> Unit
            }
            i++
        }
        screen.setStyle(style)
    }

    private fun applyExtendedColor(
        codes: List<Int>,
        start: Int,
        style: TermStyle,
        apply: (TermStyle) -> Unit,
    ): Int {
        val base = codes[start]
        val isForeground = base == 38
        when (codes.getOrNull(start + 1)) {
            5 -> {
                val idx = codes.getOrNull(start + 2)?.takeIf { it in 0..255 } ?: return 2
                val color = PALETTE_256.getOrNull(idx) ?: 0xFFCCCCCC.toInt()
                apply(if (isForeground) style.copy(fg = color) else style.copy(bg = color))
                return 2
            }
            2 -> {
                val r = codes.getOrNull(start + 2)?.coerceIn(0, 255) ?: 0
                val g = codes.getOrNull(start + 3)?.coerceIn(0, 255) ?: 0
                val b = codes.getOrNull(start + 4)?.coerceIn(0, 255) ?: 0
                val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                apply(if (isForeground) style.copy(fg = color) else style.copy(bg = color))
                return 4
            }
            else -> return 0
        }
    }

    companion object {
        val ANSI = intArrayOf(
            0xFF1C1D21.toInt(), // black
            0xFFC74B4B.toInt(), // red
            0xFF7BD88F.toInt(), // green
            0xFFE8C87A.toInt(), // yellow
            0xFF7CA5F5.toInt(), // blue
            0xFFB79BF3.toInt(), // magenta
            0xFF7BC7C7.toInt(), // cyan
            0xFFC9CFD6.toInt(), // white
        )
        val ANSI_BRIGHT = intArrayOf(
            0xFF4A4E57.toInt(),
            0xFFFF7A7A.toInt(),
            0xFF8CF5A0.toInt(),
            0xFFF5D98A.toInt(),
            0xFF9DC0FF.toInt(),
            0xFFD6B8FF.toInt(),
            0xFF8CE0E0.toInt(),
            0xFFEFF2F5.toInt(),
        )
        val PALETTE_256: List<Int> = buildList {
            addAll(ANSI.toList())
            addAll(ANSI_BRIGHT.toList())
            // 216 color cube
            val levels = intArrayOf(0, 95, 135, 175, 215, 255)
            for (r in levels) for (g in levels) for (b in levels) {
                add((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
            }
            // grayscale ramp
            for (i in 0 until 24) {
                val v = 8 + i * 10
                add((0xFF shl 24) or (v shl 16) or (v shl 8) or v)
            }
        }
    }
}