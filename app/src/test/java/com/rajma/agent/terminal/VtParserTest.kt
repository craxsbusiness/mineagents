package com.rajma.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VtParserTest {

    @Test
    fun `basic text lands in the buffer`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("hello")
        assertEquals("hello", screen.viewport()[0].joinToString("") { it.char.toString() }.trim())
    }

    @Test
    fun `newline moves cursor down`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("line1\nline2")
        assertEquals("line1", screen.viewport()[0].joinToString("") { it.char.toString() }.trim())
        assertEquals("line2", screen.viewport()[1].joinToString("") { it.char.toString() }.trim())
    }

    @Test
    fun `carriage return resets column`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("long line\rshort")
        val row0 = screen.viewport()[0].joinToString("") { it.char.toString() }
        assertTrue(row0.startsWith("short"))
    }

    @Test
    fun `CSI cursor position (H)`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("\u001b[3;5Hx")
        assertEquals("x", screen.viewport()[2][4].char.toString())
    }

    @Test
    fun `CSI erase display`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("hello world")
        parser.feed("\u001b[2J")
        val full = screen.viewport().joinToString("\n") { it.joinToString("") { it.char.toString() } }
        assertTrue(full.trim().isEmpty())
    }

    @Test
    fun `SGR colours produce styled cells`() {
        val screen = ScreenBuffer(10, 5)
        val parser = VtParser(screen)
        parser.feed("\u001b[31mred\u001b[0mnormal")
        val row = screen.viewport()[0]
        val red = row.filter { it.char != ' ' }.take(3).map { it.style.fg }.distinct().first()
        val normal = row.drop(3).filter { it.char != ' ' }.take(6).map { it.style.fg }.distinct().first()
        assertEquals(-1, normal) // default fg
        assertTrue(red != -1) // red applied
    }

    @Test
    fun `scroll up puts lines into scrollback`() {
        val screen = ScreenBuffer(10, 3, 100)
        val parser = VtParser(screen)
        for (i in 1..4) parser.feed("line $i\r\n")
        assertEquals(2, screen.scrollback().size)
        assertEquals("line 1", screen.scrollback()[0].joinToString("") { it.char.toString() }.trim())
    }

    @Test
    fun `UTF-8 partial bytes are buffered`() {
        val screen = ScreenBuffer(20, 5)
        val parser = VtParser(screen)
        parser.feedBytes("hello ".toByteArray())
        parser.feedBytes("wor".toByteArray())
        parser.feedBytes("ld".toByteArray())
        assertEquals("hello world", screen.viewport()[0].joinToString("") { it.char.toString() }.trim())
    }
}