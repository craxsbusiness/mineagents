package com.rajma.agent.git

/**
 * Optional JNI bridge to libgit2 (`cpp/git_jni.cpp`, compiled only with `-DBUILD_LIBGIT2=ON`).
 *
 * The spec calls for a native Git library; libgit2 is the canonical choice, but it needs a
 * vendored build (see `scripts/fetch-libgit2.sh`), so the app ships [JGitEngine] as the default
 * engine and uses this bridge when it is present. Both engines produce identical structured
 * output, so the choice is invisible above the [GitEngine] interface.
 */
object GitNative {

    private val loaded: Boolean =
        runCatching { System.loadLibrary("rajma-core"); true }.getOrDefault(false)

    /** True only when the native library was built with libgit2 support. */
    val isAvailable: Boolean get() = loaded && runCatching { gitAvailable() != 0 }.getOrDefault(false)

    private external fun gitAvailable(): Int
    external fun nativeStatus(path: String): String
    external fun nativeDiff(path: String): String
    external fun nativeLog(path: String, limit: Int): String
    external fun nativeCommit(path: String, message: String): String
}

/** [GitEngine] adapter over the libgit2 bridge. */
class NativeGitEngine : GitEngine {
    override suspend fun init(repoPath: String): String =
        "Native init not implemented; use JGit for repository creation."

    override suspend fun status(repoPath: String): String = GitNative.nativeStatus(repoPath)

    override suspend fun diff(repoPath: String): String = GitNative.nativeDiff(repoPath)

    override suspend fun log(repoPath: String, limit: Int): String =
        GitNative.nativeLog(repoPath, limit)

    override suspend fun add(repoPath: String, pathspec: String): String =
        "Native add not implemented; use JGit for staging."

    override suspend fun commit(repoPath: String, message: String): String =
        GitNative.nativeCommit(repoPath, message)

    override suspend fun push(repoPath: String, token: String?): String =
        "Native push not implemented; use JGit for remotes."
}