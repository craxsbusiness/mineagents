package com.rajma.agent.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** UI state for the integrated terminal. */
data class TerminalUiState(
    val snapshot: TerminalSnapshot,
    val input: String = "",
    val sandbox: String = "workspace sandbox",
    val attached: Boolean = false,
    val announcement: String? = null,
)

class TerminalViewModel(
    private val shell: WorkspaceMiniShell,
    private val proot: ProotSandboxRunner,
) : ViewModel() {

    private val session = TerminalSession()

    private val _state = MutableStateFlow(
        TerminalUiState(session.snapshot(), attached = false)
    )
    val state: StateFlow<TerminalUiState> = _state.asStateFlow()

    @Volatile private var sessionId: String? = null

    init {
        // Poll the screen at ~20fps so streaming output never blocks the UI thread and the
        // renderer only recomposes when the generation counter actually changed.
        viewModelScope.launch {
            var last = session.snapshot().generation
            while (isActive) {
                val snap = session.snapshot()
                if (snap.generation != last) {
                    last = snap.generation
                    _state.update { it.copy(snapshot = snap) }
                }
                delay(50)
            }
        }
    }

    /** Attach the default workspace sandbox for a session. */
    fun attach(sessionId: String) {
        this.sessionId = sessionId
        if (proot.isReady) {
            session.start(sessionId, buildProotProcess(sessionId), viewModelScope)
            _state.update {
                it.copy(
                    attached = true,
                    sandbox = proot.displayName,
                    announcement = "Attached to the PRoot Linux userspace",
                )
            }
        } else {
            session.start(sessionId, MiniShellProcess(shell), viewModelScope)
            _state.update {
                it.copy(
                    attached = true,
                    sandbox = shell.displayName,
                    announcement = "Attached to the workspace sandbox (install a PRoot userspace in " +
                        "Settings → Sandbox for a full shell)",
                )
            }
        }
    }

    fun input(text: String) { _state.update { it.copy(input = text) } }

    fun submit() {
        val line = _state.value.input
        if (line.isBlank()) return
        session.submit(line)
        _state.update { it.copy(input = "") }
    }

    fun sendKey(key: String) {
        when (key) {
            "enter" -> session.submit("")
            "tab" -> session.rawInput("\t")
            "ctrl-c" -> session.rawInput("\u0003")
            "up" -> session.rawInput("\u001b[A")
            "down" -> session.rawInput("\u001b[B")
            "left" -> session.rawInput("\u001b[D")
            "right" -> session.rawInput("\u001b[C")
        }
    }

    fun resize(cols: Int, rows: Int) { session.resize(cols, rows) }

    fun detach() {
        session.stop()
        _state.update { it.copy(attached = false) }
    }

    private fun buildProotProcess(sessionId: String): TerminalProcess = PtyProcess(
        argv = listOf(
            proot.prootPath(),
            "-r", proot.rootfsPath(),
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${proot.workspacePath(sessionId)}:/workspace",
            "-w", "/root",
            "/bin/sh",
        ),
        cwd = proot.workspacePath(sessionId),
    )
}