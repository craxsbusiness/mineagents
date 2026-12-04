package com.rajma.agent.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Immutable render state handed to the Compose renderer. */
data class TerminalSnapshot(
    val lines: List<List<ScreenBuffer.Segment>>,
    val cursorRow: Int,
    val cursorCol: Int,
    val generation: Long,
)

/** Emits bytes/text into the terminal screen. */
interface TerminalSink {
    fun output(text: String)
    fun setPrompt(prompt: String)
    fun exit(code: Int)
}

/**
 * A live terminal session: escape-sequence parser + screen buffer + a swappable process
 * (workspace shell, PTY or PRoot). Output that arrives between frames is coalesced; the UI
 * receives a fresh snapshot per update.
 */
class TerminalSession(val columns: Int = 100, val rows: Int = 40) {

    private val _screen = ScreenBuffer(columns, rows)
    private val parser = VtParser(_screen)

    @Volatile private var generation: Long = 0
    @Volatile private var prompt: String = "$ "

    private val inputChannel = Channel<String>(Channel.UNLIMITED)
    private var job: Job? = null

    @Volatile
    var running: Boolean = false
        private set

    fun feedOutput(text: String) {
        parser.feed(text)
        generation++
    }

    fun feedBytes(bytes: ByteArray) {
        parser.feedBytes(bytes)
        generation++
    }

    fun resize(cols: Int, rows: Int) { /* PTY resize delegated to the process */ }

    fun submit(line: String) {
        inputChannel.trySend(line)
    }

    fun rawInput(text: String) {
        inputChannel.trySend(text)
    }

    fun setPromptText(prompt: String) { this.prompt = prompt }

    fun snapshot(): TerminalSnapshot = TerminalSnapshot(
        lines = (_screen.scrollback() + _screen.viewport()).map { _screen.segmentsOf(it) },
        cursorRow = _screen.cursorRow,
        cursorCol = _screen.cursorCol,
        generation = generation,
    )

    fun start(sessionId: String, process: TerminalProcess, scope: CoroutineScope) {
        stop()
        running = true
        job = scope.launch {
            val sink = object : TerminalSink {
                override fun output(text: String) = feedOutput(text)
                override fun setPrompt(prompt: String) { setPromptText(prompt) }
                override fun exit(code: Int) { running = false }
            }
            process.run(sessionId, inputChannel, sink)
            running = false
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        running = false
    }

    val isActive: Boolean get() = job?.isActive == true
}

/** The interactive side of a terminal process. */
interface TerminalProcess {
    suspend fun run(sessionId: String, input: ReceiveChannel<String>, sink: TerminalSink)
}

/** Workspace-confined interactive shell (no PTY required). */
class MiniShellProcess(private val shell: WorkspaceMiniShell) : TerminalProcess {

    override suspend fun run(sessionId: String, input: ReceiveChannel<String>, sink: TerminalSink) {
        sink.output("Rajma workspace sandbox — type `help`. Confined to this session's workspace.\r\n$ ")
        while (!input.isClosedForReceive) {
            val line = kotlinx.coroutines.withTimeoutOrNull(250) { input.receive() } ?: continue
            sink.output(line + "\r\n")
            if (line.equals("exit", true)) { sink.output("bye\r\n"); sink.exit(0); return }
            val code = shell.run(sessionId, line, ".", sink::output)
            if (code == 0) sink.output("$ ") else sink.output("$ ")
        }
    }
}

/** A real process attached through a PTY (used by the PRoot sandbox). */
class PtyProcess(
    private val argv: List<String>,
    private val cwd: String,
) : TerminalProcess {

    override suspend fun run(sessionId: String, input: ReceiveChannel<String>, sink: TerminalSink) {
        withContext(Dispatchers.IO) {
            val fd = PtyBridge.nativeCreate(
                argv.toTypedArray(),
                cwd,
                emptyArray(),
                100,
                40,
            )
            if (fd <= 0) {
                sink.output("Process failed to start.\r\n")
                sink.exit(127)
                return@withContext
            }
            val reader = Thread { readLoop(fd, sink) }.apply { isDaemon = true; start() }
            try {
                for (chunk in input) PtyBridge.nativeWrite(fd, (chunk + "\n").toByteArray())
            } finally {
                PtyBridge.nativeClose(fd)
                reader.join(500)
                sink.exit(0)
            }
        }
    }

    private fun readLoop(fd: Long, sink: TerminalSink) {
        val buf = ByteArray(8 * 192)
        while (true) {
            val n = try { PtyBridge.nativeReadFd(fd, buf) } catch (_: Throwable) { -1 }
            if (n <= 0) break
            sink.output(String(buf, 0, n, Charsets.UTF_8))
        }
    }
}