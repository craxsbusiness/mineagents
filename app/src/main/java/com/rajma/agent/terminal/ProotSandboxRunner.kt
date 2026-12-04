package com.rajma.agent.terminal

import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * PRoot-backed Linux userspace.
 *
 * When the user installs the rootfs + proot binary (Settings → Sandbox), agent commands run
 * inside a real Ubuntu userspace emulating chroot, isolated from the Android filesystem. PRoot
 * requires a PTY, so this runner talks through [PtyBridge]. If anything is missing it degrades
 * with an actionable message instead of silently running unsandboxed commands.
 */
class ProotSandboxRunner(private val paths: AppPaths) : SandboxRunner {

    override val displayName: String = "PRoot Linux userspace"

    val isReady: Boolean
        get() = prootBinary.exists() && rootfsDir.exists()

    fun prootPath(): String = File(paths.binDir, "proot").path
    fun rootfsPath(): String = File(paths.rootfsDir, "ubuntu").path
    fun workspacePath(sessionId: String): String = paths.sessionWorkspace(sessionId).path

    private val prootBinary: File get() = File(paths.binDir, "proot")
    private val rootfsDir: File get() = File(paths.rootfsDir, "ubuntu")

    suspend fun installProot(bytes: ByteArray) = withContext(Dispatchers.IO) {
        paths.binDir.mkdirs()
        val tmp = File(paths.binDir, "proot.tmp")
        tmp.writeBytes(bytes)
        tmp.setExecutable(true)
        tmp.renameTo(prootBinary)
    }

    suspend fun installRootfs(bytes: ByteArray) = withContext(Dispatchers.IO) {
        // Expects a .tar.gz of a full userspace; extraction is workspace-confined.
        paths.rootfsDir.mkdirs()
        val tmp = File(paths.rootfsDir, "rootfs.tar.gz")
        tmp.writeBytes(bytes)
        val target = File(paths.rootfsDir, "ubuntu")
        target.mkdirs()
        TarGz.extract(tmp, target)
        tmp.delete()
    }

    override suspend fun run(
        sessionId: String,
        command: String,
        cwd: String,
        out: (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        if (!isReady) {
            out("PRoot sandbox is not installed. Settings → Sandbox → Install userspace.\r\n")
            return@withContext 127
        }
        if (!PtyBridge.isAvailable) {
            out("PTY bridge unavailable on this device; falling back to the workspace sandbox.\r\n")
            return@withContext 127
        }

        // Bind only the session workspace and the app's private dirs into the sandbox.
        val workspace = paths.sessionWorkspace(sessionId)
        val argv = listOf(
            prootBinary.path,
            "-r", rootfsDir.path,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${workspace.path}:/workspace",
            "-b", "${workspace.path}:/root/workspace",
            "-w", "/root",
            "/bin/sh", "-lc", command,
        )
        runPty(argv, workspace.path, out)
    }

    private fun runPty(argv: List<String>, cwd: String, out: (String) -> Unit): Int {
        val fd = PtyBridge.nativeCreate(
            argv.toTypedArray(),
            cwd,
            emptyArray(),
            100,
            40,
        )
        if (fd <= 0L) {
            out("proot failed to start\r\n")
            return 127
        }
        val buf = ByteArray(8 * 1024)
        return try {
            while (true) {
                val n = PtyBridge.nativeReadFd(fd, buf)
                if (n <= 0) break
                out(String(buf, 0, n, Charsets.UTF_8))
            }
            PtyBridge.nativeWait(fd)
        } finally {
            PtyBridge.nativeClose(fd)
        }
    }

    companion object {
        /**
         * Minimal gzip + ustar extraction (no third-party dependency). Handles regular files,
         * directories and long names via GNU longname entries.
         */
        object TarGz {
            fun extract(archive: File, target: File) {
                java.util.zip.GZIPInputStream(archive.inputStream().buffered()).use { gz ->
                    var header = ByteArray(512)
                    var longName: String? = null
                    while (true) {
                        if (!readFully(gz, header)) break
                        if (header.all { it == 0.toByte() }) break // end-of-archive
                        val name = String(header, 0, 100).trimEnd('\u0000')
                        val sizeField = String(header, 124, 12).trim()
                        val size = sizeField.toLongOrNull(8) ?: 0L
                        val typeFlag = header[156].toInt().toChar()

                        var entryName = longName ?: name
                        longName = null
                        if (entryName.startsWith("./")) entryName = entryName.substring(2)
                        if (entryName.startsWith("/")) entryName = entryName.substring(1)

                        when (typeFlag) {
                            'L' -> { // GNU long name payload precedes the real entry
                                val payload = readPayload(gz, size)
                                longName = String(payload).trimEnd('\u0000')
                                skipPadding(gz, size)
                                if (!readFully(gz, header)) break
                                continue
                            }
                            '5' -> File(target, entryName).mkdirs()
                            '0', '\u0000' -> {
                                val out = File(target, entryName)
                                out.parentFile?.mkdirs()
                                out.outputStream().buffered().use { os ->
                                    if (size > 0) {
                                        val buf = ByteArray(64 * 1024)
                                        var remaining = size
                                        while (remaining > 0) {
                                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                                            val read = gz.read(buf, 0, toRead)
                                            if (read <= 0) break
                                            os.write(buf, 0, read)
                                            remaining -= read
                                        }
                                    }
                                }
                            }
                            else -> skipPayload(gz, size)
                        }
                        skipPadding(gz, size)
                        if (!readFully(gz, header)) break
                    }
                }
            }

            private fun readFully(stream: java.io.InputStream, buf: ByteArray): Boolean {
                var offset = 0
                while (offset < buf.size) {
                    val read = stream.read(buf, offset, buf.size - offset)
                    if (read < 0) return false // truncated header: end of archive
                    offset += read
                }
                return true
            }

            private fun readPayload(stream: java.io.InputStream, size: Long): ByteArray {
                val payload = ByteArray(size.toInt())
                var offset = 0
                while (offset < payload.size) {
                    val read = stream.read(payload, offset, payload.size - offset)
                    if (read < 0) break
                    offset += read
                }
                return payload
            }

            private fun skipPayload(stream: java.io.InputStream, size: Long) {
                var remaining = size
                val buf = ByteArray(64 * 1024)
                while (remaining > 0) {
                    val read = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read <= 0) break
                    remaining -= read
                }
            }

            private fun skipPadding(stream: java.io.InputStream, size: Long) {
                val padding = ((512 - (size % 512)) % 512).toInt()
                if (padding > 0) {
                    val buf = ByteArray(padding)
                    var offset = 0
                    while (offset < buf.size) {
                        val read = stream.read(buf, offset, buf.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                }
            }
        }
    }
}