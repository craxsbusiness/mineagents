package com.rajma.agent.terminal

import kotlin.math.max
import kotlin.math.min

/** Terminal cell style. Colors are 0xRRGGBB, or -1 for the terminal default. */
data class TermStyle(
    val fg: Int = -1,
    val bg: Int = -1,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
)

/**
 * Circular screen buffer with scrollback. The emulator exposes an immutable snapshot for the
 * Compose renderer so streaming output never triggers partial-state rebuilds.
 */
class ScreenBuffer(
    val columns: Int = 100,
    val rows: Int = 40,
    scrollback: Int = 1_000,
) {
    data class Cell(val char: Char = ' ', val style: TermStyle = TermStyle())

    private val grid: MutableList<Array<Cell>> =
        MutableList(rows) { Array(columns) { Cell() } }
    private val scrollbackLines: ArrayDeque<List<Cell>> = ArrayDeque()

    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set
    private var savedRow: Int = 0
    private var savedCol: Int = 0
    private var style: TermStyle = TermStyle()
    private var scrollTop: Int = 0
    private var scrollBottom: Int = rows - 1
    private var autowrap: Boolean = true
    private var wrapPending: Boolean = false

    init { if (scrollback <= 0) error("scrollback must be positive") }

    fun putChar(c: Char) {
        if (wrapPending) {
            wrapPending = false
            carriageReturn()
            lineFeed()
        }
        if (cursorCol >= columns) {
            if (autowrap) {
                carriageReturn()
                lineFeed()
            } else {
                cursorCol = columns - 1
            }
        }
        grid[cursorRow][cursorCol] = Cell(c, style)
        cursorCol++
    }

    fun carriageReturn() { cursorCol = 0 }

    fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    fun backspace() { if (cursorCol > 0) cursorCol-- }

    fun tab() { cursorCol = min(columns - 1, ((cursorCol / 8) + 1) * 8) }

    fun moveCursor(row: Int, col: Int) {
        cursorRow = row.coerceIn(0, rows - 1)
        cursorCol = col.coerceIn(0, columns - 1)
        wrapPending = false
    }

    fun moveCursorRelative(dRow: Int, dCol: Int) {
        moveCursor(cursorRow + dRow, cursorCol + dCol)
    }

    fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { eraseLineRight(columns); for (r in cursorRow + 1 until rows) eraseLineRight(columns, r) }
            1 -> { eraseLineLeft(0); for (r in 0 until cursorRow) eraseLineRight(columns, r) }
            else -> clearGrid()
        }
    }

    fun eraseLine(mode: Int) {
        when (mode) {
            0 -> eraseLineRight(columns)
            1 -> eraseLineLeft(0)
            else -> clearRow()
        }
    }

    private fun eraseLineRight(toCol: Int, row: Int = cursorRow) {
        for (c in cursorCol until toCol.coerceAtMost(columns)) grid[row][c] = Cell()
        cursorCol = cursorCol.coerceIn(0, columns - 1)
    }

    private fun eraseLineLeft(fromColExclusive: Int, row: Int = cursorRow) {
        for (c in 0..min(fromColExclusive, cursorCol)) grid[row][c] = Cell()
    }

    private fun clearRow() { grid[cursorRow] = Array(columns) { Cell() } }

    private fun clearGrid() {
        for (r in 0 until rows) grid[r] = Array(columns) { Cell() }
        moveCursor(0, 0)
    }

    fun insertLines(count: Int) {
        val n = max(1, count)
        if (cursorRow in scrollTop..scrollBottom) {
            repeat(n) {
                grid.add(scrollBottom + 1, Array(columns) { Cell() })
                grid.removeAt(cursorRow)
            }
        }
    }

    fun deleteLines(count: Int) {
        val n = max(1, count)
        if (cursorRow in scrollTop..scrollBottom) {
            repeat(n) {
                if (scrollBottom + 1 < grid.size) {
                    grid.removeAt(cursorRow)
                    grid.add(scrollBottom, Array(columns) { Cell() })
                } else clearRow()
            }
        }
    }

    fun deleteChars(count: Int) {
        val n = max(1, count)
        for (c in cursorCol until columns - n) grid[cursorRow][c] = grid[cursorRow][c + n]
        for (c in columns - n until columns) grid[cursorRow][c] = Cell()
    }

    fun insertChars(count: Int) {
        val n = max(1, count)
        for (c in columns - 1 downTo cursorCol + n) grid[cursorRow][c] = grid[cursorRow][c - n]
        for (c in cursorCol until min(cursorCol + n, columns)) grid[cursorRow][c] = Cell()
    }

    /** Scroll the region up by [n]; top lines enter scrollback. */
    fun scrollUp(n: Int) {
        val count = max(1, n)
        repeat(count) {
            scrollbackLines.addLast(grid[scrollTop].toList())
            if (scrollbackLines.size > scrollbackCapacity) scrollbackLines.removeFirst()
            grid.removeAt(scrollTop)
            grid.add(scrollBottom, Array(columns) { Cell() })
        }
    }

    fun scrollDown(n: Int) {
        val count = max(1, n)
        repeat(count) {
            grid.removeAt(scrollBottom)
            grid.add(scrollTop, Array(columns) { Cell() })
        }
    }

    fun setScrollRegion(top: Int, bottom: Int) {
        scrollTop = top.coerceIn(0, rows - 1)
        scrollBottom = bottom.coerceIn(scrollTop + 1, rows - 1)
        moveCursor(0, 0)
    }

    fun saveCursor() { savedRow = cursorRow; savedCol = cursorCol }
    fun restoreCursor() { moveCursor(savedRow, savedCol) }

    fun setAutowrap(enabled: Boolean) {
        autowrap = enabled
        wrapPending = false
    }

    fun setStyle(style: TermStyle) { this.style = style }

    fun resetStyle() { style = TermStyle() }

    fun currentStyle(): TermStyle = style

    fun setWrapPending(pending: Boolean) { wrapPending = pending }

    fun viewport(): List<List<Cell>> = grid.map { it.toList() }

    fun scrollback(): List<List<Cell>> = scrollbackLines.toList()

    private val scrollbackCapacity: Int get() = 1_000

    /** One renderable row: text plus style runs for the rich-text renderer. */
    data class Segment(val text: String, val style: TermStyle)

    fun segmentsOf(cells: List<Cell>): List<Segment> {
        if (cells.isEmpty()) return emptyList()
        val out = mutableListOf<Segment>()
        var currentText = StringBuilder()
        var currentStyle: TermStyle? = null
        cells.forEach { cell ->
            if (cell.char == '\u0000') {
                if (currentText.isNotEmpty()) { out += Segment(currentText.toString(), currentStyle!!) }
                currentText = StringBuilder(); currentStyle = null
            } else if (currentStyle == null) {
                currentText.append(cell.char); currentStyle = cell.style
            } else if (currentStyle == cell.style) {
                currentText.append(cell.char)
            } else {
                out += Segment(currentText.toString(), currentStyle!!)
                currentText = StringBuilder(cell.char.toString())
                currentStyle = cell.style
            }
        }
        if (currentText.isNotEmpty()) out += Segment(currentText.toString(), currentStyle ?: TermStyle())
        return out
    }

    companion object {
        const val TAB_WIDTH = 8
    }
}