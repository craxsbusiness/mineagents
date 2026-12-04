package com.rajma.agent.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PathGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun guard(): PathGuard = PathGuard(tmp.root)

    @Test
    fun `relative paths stay inside the workspace`() {
        val verdict = guard().check("src/main.kt")
        assertTrue(verdict is PathGuard.Verdict.OK)
        assertTrue((verdict as PathGuard.Verdict.OK).file.path.startsWith(tmp.root.path))
    }

    @Test
    fun `parent traversal is contained`() {
        val verdict = guard().check("../../etc/passwd")
        assertNull(verdict.let { if (it is PathGuard.Verdict.OK) it.file else null })
    }

    @Test
    fun `sensitive paths are rejected before resolution`() {
        val verdict = guard().check(".env")
        assertTrue(verdict is PathGuard.Verdict.Rejected)
        val ssh = guard().check(".ssh/id_rsa")
        assertTrue(ssh is PathGuard.Verdict.Rejected)
        val pem = guard().check("certs/server.pem")
        assertTrue(pem is PathGuard.Verdict.Rejected)
    }

    @Test
    fun `workspace root itself is allowed`() {
        val verdict = guard().check(".")
        assertTrue(verdict is PathGuard.Verdict.OK)
        assertEquals(tmp.root.canonicalFile, (verdict as PathGuard.Verdict.OK).file)
    }

    @Test
    fun `deeply nested path resolves`() {
        tmp.newFolder("a", "b")
        val verdict = guard().check("a/b/c.kt")
        assertNotNull(verdict)
    }
}