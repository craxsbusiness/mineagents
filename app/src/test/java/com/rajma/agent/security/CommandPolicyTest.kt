package com.rajma.agent.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandPolicyTest {

    private val policy = CommandPolicy.default()

    @Test
    fun `deny-list always wins`() {
        val decision = policy.evaluate("run_command", "sudo rm -rf /data")
        assertEquals(PolicyEffect.DENY, decision.effect)
        assertFalse(decision.isAllowed)
    }

    @Test
    fun `rm -rf on filesystem root is denied even though rm is ask`() {
        val decision = policy.evaluate("run_command", "rm -rf /")
        assertEquals(PolicyEffect.DENY, decision.effect)
    }

    @Test
    fun `plain rm requires approval`() {
        val decision = policy.evaluate("run_command", "rm notes.txt")
        assertEquals(PolicyEffect.ASK, decision.effect)
    }

    @Test
    fun `git push requires approval but status is allowed`() {
        assertEquals(PolicyEffect.ASK, policy.evaluate("run_command", "git push origin main").effect)
        assertEquals(PolicyEffect.ALLOW, policy.evaluate("run_command", "git status").effect)
        assertEquals(PolicyEffect.ALLOW, policy.evaluate("run_command", "git diff --stat").effect)
    }

    @Test
    fun `credential files are unreadable`() {
        assertEquals(PolicyEffect.DENY, policy.evaluate("read_file", "workspace/.env").effect)
        assertEquals(PolicyEffect.DENY, policy.evaluate("read_file", "workspace/.ssh/id_rsa").effect)
        assertEquals(PolicyEffect.DENY, policy.evaluate("read_file", "workspace/server.pem").effect)
    }

    @Test
    fun `workspace reads are allowed by default`() {
        assertEquals(PolicyEffect.ALLOW, policy.evaluate("read_file", "workspace/src/main.kt").effect)
    }

    @Test
    fun `unmatched actions default to explicit approval`() {
        val decision = policy.evaluate("deploy_to_mars", "anything")
        assertEquals(PolicyEffect.ASK, decision.effect)
    }

    @Test
    fun `force pushes are denied outright`() {
        assertEquals(PolicyEffect.DENY, policy.evaluate("run_command", "git push --force").effect)
    }

    @Test
    fun `custom policy parses allow deny and ask`() {
        val custom = CommandPolicy.fromJson(
            """
            {"permissions": {
              "allow": ["Bash(echo *)"],
              "deny": ["Bash(nuke *)", "Read(**/.env)"],
              "ask": ["Bash(git push*)"]
            }}
            """.trimIndent(),
        )
        assertEquals(PolicyEffect.ALLOW, custom.evaluate("run_command", "echo hello").effect)
        assertEquals(PolicyEffect.DENY, custom.evaluate("run_command", "nuke everything").effect)
        assertEquals(PolicyEffect.ASK, custom.evaluate("run_command", "git push origin main").effect)
        assertEquals(PolicyEffect.DENY, custom.evaluate("read_file", "deep/.env").effect)
    }

    @Test
    fun `glob matcher handles recursive stars`() {
        assertTrue(Glob.matches("workspace/**", "workspace/a/b/c.kt"))
        assertTrue(Glob.matches("workspace/**", "workspace/notes.md"))
        assertFalse(Glob.matches("workspace/*.kt", "workspace/a/b.kt"))
        assertTrue(Glob.matches("workspace/*.kt", "workspace/Main.kt"))
        assertTrue(Glob.matches("**/.env", "configs/.env"))
        assertTrue(Glob.matches("Read(**/.env)", "read_file workspace/deep/.env") ||
            Glob.matches("**/.env", "workspace/deep/.env"))
    }
}