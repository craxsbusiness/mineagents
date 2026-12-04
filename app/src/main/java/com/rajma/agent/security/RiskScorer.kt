package com.rajma.agent.security

import com.rajma.agent.core.RiskLevel

/**
 * Heuristic risk model: destructive, network-touching, credential-touching or irreversible
 * actions score higher. Scores feed the audit log and pre-select an approval posture.
 */
object RiskScorer {

    private val irreversible = listOf(
        "git push", "git push --force", "drop table", "drop database", "shutdown", "reboot",
        "mkfs", "dd if=", "fdisk", "wipe",
    )
    private val destructive = listOf(
        "rm ", "rm\t", "rmdir", "unlink", "shred", "truncate", "> ", ">> ", "mv ",
        "git clean", "git reset --hard", "git checkout --",
    )
    private val network = listOf(
        "curl", "wget", "nc ", "ssh", "scp", "rsync", "ftp", "telnet", "http://", "https://",
    )
    private val credentialHints = listOf(
        "token", "secret", "password", "passwd", "api_key", "apikey", "credential",
        ".env", ".ssh", "id_rsa", ".pem", ".key", "authorized_keys", ".aws", ".kube",
    )

    fun score(tool: String, argument: String): Int {
        val text = argument.lowercase()
        val toolName = tool.lowercase()
        var score = 15

        if (irreversible.any { text.contains(it) }) score += 45
        if (destructive.any { text.contains(it) }) score += 30
        if (network.any { text.contains(it) }) score += 20
        if (credentialHints.any { text.contains(it) }) score += 25

        when (toolName) {
            "run_command", "bash", "shell" -> score += 15
            "git_push" -> score += 45
            "delete_file" -> score += 40
            "write_file", "edit_file" -> score += 10
            "git_commit" -> score += 15
        }

        if (text.contains("--force") || text.contains("-f ")) score += 25
        if (text.contains("production") || text.contains("prod")) score += 15
        if (text.startsWith("git push origin")) score += 10

        return score.coerceIn(0, 100)
    }

    fun levelFor(score: Int): RiskLevel = when {
        score >= 80 -> RiskLevel.CRITICAL
        score >= 60 -> RiskLevel.HIGH
        score >= 35 -> RiskLevel.MEDIUM
        else -> RiskLevel.LOW
    }
}