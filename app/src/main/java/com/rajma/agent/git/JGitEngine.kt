package com.rajma.agent.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.util.io.DisabledOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * JGit-backed engine: real repository operations, structured output, zero shell-outs, works on
 * every ABI. Long operations run on the IO dispatcher.
 */
class JGitEngine : GitEngine {

    override suspend fun init(repoPath: String): String = withContext(Dispatchers.IO) {
        val dir = File(repoPath)
        dir.mkdirs()
        if (File(dir, ".git").exists()) return@withContext "Already a repository"
        Git.init().setDirectory(dir).call().close()
        Git.open(dir).use { git ->
            val config = git.repository.config
            config.setString("user", null, "name", "Rajma Agent")
            config.setString("user", null, "email", "agent@rajma.local")
            config.save()
        }
        "Initialized an empty repository"
    }

    override suspend fun status(repoPath: String): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            val s = git.status().call()
            buildString {
                appendLine("branch: ${git.repository.branch}")
                if (s.added.isNotEmpty()) appendLine("added: ${s.added.joinToString()}")
                if (s.changed.isNotEmpty()) appendLine("changed: ${s.changed.joinToString()}")
                if (s.removed.isNotEmpty()) appendLine("removed: ${s.removed.joinToString()}")
                if (s.missing.isNotEmpty()) appendLine("missing: ${s.missing.joinToString()}")
                if (s.modified.isNotEmpty()) appendLine("modified: ${s.modified.joinToString()}")
                if (s.untracked.isNotEmpty()) appendLine("untracked: ${s.untracked.joinToString()}")
                if (s.conflicting.isNotEmpty()) appendLine("conflicting: ${s.conflicting.joinToString()}")
                if (s.isClean) appendLine("clean")
            }.trim()
        }
    }

    override suspend fun diff(repoPath: String): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            val entries = git.diff().call()
            if (entries.isEmpty()) return@use "No changes"
            DiffFormatter(DisabledOutputStream.INSTANCE).use { fmt ->
                fmt.setRepository(git.repository)
                entries.joinToString("\n---\n") { entry -> describe(fmt, entry) }
            }
        }
    }

    override suspend fun log(repoPath: String, limit: Int): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            val commits: Iterable<RevCommit> = git.log().setMaxCount(limit).call()
            if (!commits.iterator().hasNext()) return@use "No commits yet"
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            commits.joinToString("\n") { c ->
                val date = stamp.format(Date(c.commitTime * 1000L))
                "$date ${c.name.take(7)} ${c.shortMessage}"
            }
        }
    }

    override suspend fun add(repoPath: String, pathspec: String): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            if (pathspec.isBlank() || pathspec == ".") git.add().addFilepattern(".").call()
            else git.add().addFilepattern(pathspec).call()
            "Staged: $pathspec"
        }
    }

    override suspend fun commit(repoPath: String, message: String): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            val result = git.commit().setMessage(message).call()
            "Committed ${result.name.take(7)}: $message"
        }
    }

    override suspend fun push(repoPath: String, token: String?): String = withContext(Dispatchers.IO) {
        Git.open(File(repoPath)).use { git ->
            val provider: CredentialsProvider? =
                token?.takeIf { it.isNotBlank() }?.let {
                    UsernamePasswordCredentialsProvider("x-access-token", it)
                }
            val results = git.push().apply { if (provider != null) setCredentialsProvider(provider) }.call()
            buildString {
                results.forEach { r ->
                    r.remoteUpdates.forEach { u ->
                        appendLine("${u.remoteName}: ${u.status}")
                    }
                }
            }.trim().ifEmpty { "Push complete" }
        }
    }

    private fun describe(fmt: DiffFormatter, entry: DiffEntry): String {
        val buffer = ByteArrayOutputStream()
        fmt.setOutputStream(buffer)
        fmt.format(entry)
        val path = entry.newPath.ifBlank { entry.oldPath }
        return "${entry.changeType.name.lowercase()} $path\n${buffer.toString(Charsets.UTF_8.name())}"
    }
}