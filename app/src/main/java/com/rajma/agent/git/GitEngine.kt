package com.rajma.agent.git

/**
 * Programmatic Git interface.
 *
 * The spec forbids parsing raw `git status` / `git diff` text: every operation returns
 * structured, predictable data. The default engine is [JGitEngine] (pure JVM, always available,
 * no native build); when the optional native libgit2 bridge is compiled in, [NativeGitEngine]
 * takes over automatically.
 */
interface GitEngine {
    suspend fun init(repoPath: String): String
    suspend fun status(repoPath: String): String
    suspend fun diff(repoPath: String): String
    suspend fun log(repoPath: String, limit: Int = 10): String
    suspend fun add(repoPath: String, pathspec: String = "."): String
    suspend fun commit(repoPath: String, message: String): String

    /**
     * Push the current branch. Credentials are supplied explicitly by the caller (from the
     * user's stored key) and are never read from the environment, keeping the scrubber honest.
     */
    suspend fun push(repoPath: String, token: String? = null): String
}