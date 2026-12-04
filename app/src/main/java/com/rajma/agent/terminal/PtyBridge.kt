package com.rajma.agent.terminal

/**
 * JNI bridge to the native PTY layer (`cpp/pty_jni.cpp`). A pseudo-terminal is required for a
 * real shell session (line discipline, echo, window size, job control). The library is tiny and
 * self-contained — it has no external dependencies, so it always builds.
 */
object PtyBridge {
    private val loaded: Boolean = runCatching { System.loadLibrary("rajma-core"); true }.getOrDefault(false)

    val isAvailable: Boolean get() = loaded && nativeAvailable()

    external fun nativeAvailable(): Boolean
    external fun nativeCreate(command: Array<String>, cwd: String, env: Array<String>, cols: Int, rows: Int): Long
    external fun nativeReadFd(fd: Long, buf: ByteArray): Int
    external fun nativeWrite(fd: Long, input: ByteArray): Int
    external fun nativeResize(fd: Long, cols: Int, rows: Int): Int
    external fun nativeClose(fd: Long): Int
    external fun nativeWait(fd: Long): Int
}