package com.rajma.agent.security

import java.io.File

/**
 * Filesystem containment for agent actions. Every path a tool touches is resolved against
 * the session workspace; anything that escapes it (including via symlinks or `..`) is rejected.
 */
class PathGuard(private val workspaceRoot: File) {

    val root: File get() = workspaceRoot

    init {
        require(workspaceRoot.isDirectory || workspaceRoot.mkdirs()) {
            "Workspace root is unusable: $workspaceRoot"
        }
    }

    /** Resolve `relativeOrAbsolute` inside the workspace, or return null when it escapes. */
    fun resolve(relativeOrAbsolute: String): File? {
        val raw = relativeOrAbsolute.replace('\\', '/')
        val candidate = if (raw.startsWith("/") || raw.matches(Regex("^[A-Za-z]:"))) {
            File(workspaceRoot, raw.trimStart('/').substringAfter(':', ""))
        } else {
            File(workspaceRoot, raw)
        }
        val rootPath = workspaceRoot.canonicalPath
        val resolved = candidate.canonicalFile
        return if (resolved.path == rootPath || resolved.path.startsWith(rootPath + File.separator)) {
            resolved
        } else null
    }

    fun isSensitive(path: String): Boolean {
        val p = path.replace('\\', '/')
        val lastSegment = p.substringAfterLast('/')
        if (lastSegment in SENSITIVE_BASENAMES) return true
        if (lastSegment.startsWith(".env")) return true
        if (SENSITIVE_SUFFIXES.any { lastSegment.endsWith(it) }) return true
        return sensitiveNames.any { p.contains(it) }
    }

    fun check(relativeOrAbsolute: String): Verdict {
        if (isSensitive(relativeOrAbsolute)) {
            return Verdict.Rejected("Sensitive path blocked: $relativeOrAbsolute")
        }
        val resolved = resolve(relativeOrAbsolute)
            ?: return Verdict.Rejected("Path escapes the session workspace: $relativeOrAbsolute")
        return Verdict.OK(resolved)
    }

    sealed interface Verdict {
        data class OK(val file: File) : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    companion object {
        private val SENSITIVE_BASENAMES = setOf(
            ".env", ".npmrc", ".netrc", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519",
            "authorized_keys", "known_hosts", "credentials.json", "secrets.json",
        )
        private val SENSITIVE_SUFFIXES = listOf(
            ".pem", ".key", ".keystore", ".jks", ".p12", ".pfx", ".env", ".kdbx",
        )

        /** Matches anywhere in the path (directory-level gates like `.ssh/`). */
        private val sensitiveNames = listOf(
            "/.ssh/", "/.aws/", "/.kube/", "/.gnupg/",
        )
    }
}

/**
 * Credential scrubbing: subprocesses must never inherit the user's secrets, otherwise an
 * injected or careless agent instruction can exfiltrate them through the environment.
 */
class EnvScrubber(private val extraDeny: List<String> = emptyList()) {

    fun scrub(env: Map<String, String>): Map<String, String> =
        env.filterKeys { !isSecret(it) }

    fun removedFrom(env: Map<String, String>): List<String> =
        env.keys.filter { isSecret(it) }

    fun isSecret(name: String): Boolean {
        val n = name.uppercase()
        if (n in ALWAYS_DROP) return true
        if (extraDeny.any { it.equals(name, ignoreCase = true) }) return true
        val markers = listOf("TOKEN", "SECRET", "PASSWORD", "PASSWD", "APIKEY", "API_KEY",
            "CREDENTIAL", "PRIVATE_KEY", "ACCESS_KEY", "SESSION_KEY", "SIGNING")
        return markers.any { n.contains(it) }
    }

    companion object {
        val ALWAYS_DROP = listOf(
            "GITHUB_TOKEN", "GH_TOKEN", "GITLAB_TOKEN", "OPENAI_API_KEY", "ANTHROPIC_API_KEY",
            "OPENROUTER_API_KEY", "DEEPSEEK_API_KEY", "MOONSHIP_API_KEY", "MOONSHOT_API_KEY",
            "KIMI_API_KEY", "GOOGLE_API_KEY", "GEMINI_API_KEY", "NVIDIA_API_KEY",
            "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN",
            "AZURE_CLIENT_SECRET", "GCP_SERVICE_ACCOUNT_KEY", "NPM_TOKEN", "DOCKER_PASSWORD",
            "SSH_AUTH_SOCK", "DATABASE_URL", "DB_PASSWORD", "SLACK_TOKEN",
        )
    }
}