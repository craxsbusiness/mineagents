package com.rajma.agent.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvScrubberTest {

    private val scrubber = EnvScrubber()

    @Test
    fun `known credential variables are removed`() {
        val env = mapOf(
            "PATH" to "/usr/bin",
            "HOME" to "/home/dev",
            "GITHUB_TOKEN" to "ghp_secret",
            "AWS_SECRET_ACCESS_KEY" to "hunter2",
            "OPENAI_API_KEY" to "sk-123",
        )
        val scrubbed = scrubber.scrub(env)
        assertEquals(setOf("PATH", "HOME"), scrubbed.keys)
        assertEquals(listOf("GITHUB_TOKEN", "AWS_SECRET_ACCESS_KEY", "OPENAI_API_KEY"), scrubber.removedFrom(env))
    }

    @Test
    fun `marker-based detection catches lookalikes`() {
        assertTrue(scrubber.isSecret("MY_SERVICE_TOKEN"))
        assertTrue(scrubber.isSecret("STRIPE_WEBHOOK_SECRET"))
        assertTrue(scrubber.isSecret("DB_PASSWORD"))
        assertTrue(scrubber.isSecret("OPENROUTER_API_KEY"))
        assertFalse(scrubber.isSecret("PATH"))
        assertFalse(scrubber.isSecret("SHELL"))
        assertFalse(scrubber.isSecret("TERM"))
    }

    @Test
    fun `extra deny list is honored`() {
        val custom = EnvScrubber(extraDeny = listOf("RAJMA_LICENSE"))
        assertTrue(custom.isSecret("RAJMA_LICENSE"))
    }
}