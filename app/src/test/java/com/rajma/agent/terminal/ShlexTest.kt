package com.rajma.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class ShlexTest {

    @Test
    fun `simple command`() {
        assertEquals(listOf("ls", "-la"), Shlex.split("ls -la"))
    }

    @Test
    fun `quoted arguments`() {
        assertEquals(listOf("echo", "hello world"), Shlex.split("echo 'hello world'"))
        assertEquals(listOf("echo", "hello world"), Shlex.split("echo \"hello world\""))
    }

    @Test
    fun `escaped quotes inside quotes`() {
        assertEquals(listOf("echo", "it's"), Shlex.split("echo \"it's\""))
    }

    @Test
    fun `backslash escapes outside single quotes`() {
        assertEquals(listOf("echo", "a b"), Shlex.split("echo a\\ b"))
    }
}