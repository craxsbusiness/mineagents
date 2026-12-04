package com.rajma.agent.data

import android.content.Context
import java.io.File

/**
 * On-disk layout. Every session owns a private, isolated directory tree:
 *
 *   filesDir/sessions/<id>/messages.json      chat history
 *   filesDir/sessions/<id>/attachments/      user files copied into the workspace
 *   filesDir/sessions/<id>/workspace/        agent file sandbox (cwd for tools/shell)
 *   filesDir/sessions/<id>/scratchpad.md     short-term memory outside the LLM context
 *   filesDir/sessions/<id>/memory/           long-term memory fragments
 *   filesDir/sessions/<id>/audit.jsonl       structured, append-only audit log
 *   filesDir/sessions/<id>/usage.jsonl       per-turn token accounting
 *   filesDir/models/                          on-device model blobs (mmap'd by LiteRT-LM)
 *   filesDir/exports/                         zips staged for the SAF share sheet
 *   filesDir/rootfs/                          optional PRoot Linux userspace
 *   filesDir/bin/                             optional downloaded binaries (proot)
 */
class AppPaths(private val context: Context) {

    val root: File get() = context.filesDir

    val sessionsDir: File get() = File(root, "sessions").apply { mkdirs() }
    val modelsDir: File get() = File(root, "models").apply { mkdirs() }
    val exportsDir: File get() = File(root, "exports").apply { mkdirs() }
    val rootfsDir: File get() = File(root, "rootfs").apply { mkdirs() }
    val binDir: File get() = File(root, "bin").apply { mkdirs() }
    val cacheDir: File get() = context.cacheDir

    fun sessionDir(sessionId: String): File =
        File(sessionsDir, sessionId).apply { mkdirs() }

    fun sessionMessages(sessionId: String): File =
        File(sessionDir(sessionId), "messages.json")

    fun sessionWorkspace(sessionId: String): File =
        File(sessionDir(sessionId), "workspace").apply { mkdirs() }

    fun sessionAttachments(sessionId: String): File =
        File(sessionDir(sessionId), "attachments").apply { mkdirs() }

    fun scratchpad(sessionId: String): File =
        File(sessionDir(sessionId), "scratchpad.md")

    fun memoryDir(sessionId: String): File =
        File(sessionDir(sessionId), "memory").apply { mkdirs() }

    fun auditLog(sessionId: String): File =
        File(sessionDir(sessionId), "audit.jsonl")

    fun usageLog(sessionId: String): File =
        File(sessionDir(sessionId), "usage.jsonl")

    fun modelFile(modelId: String): File =
        File(modelsDir, "$modelId.litertlm")
}