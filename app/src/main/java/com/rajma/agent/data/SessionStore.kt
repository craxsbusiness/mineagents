package com.rajma.agent.data

import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.Session
import com.rajma.agent.core.SessionMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
private data class SessionFile(
    val meta: SessionMeta,
    val messages: List<ChatMessage> = emptyList(),
)

/**
 * Session persistence. Each session is a self-contained directory (see [AppPaths]); the
 * messages file is rewritten atomically on every save so a crash mid-write cannot corrupt it.
 */
class SessionStore(private val paths: AppPaths, private val gitInitializer: suspend (File) -> Unit) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val _sessions = MutableStateFlow<List<SessionMeta>>(emptyList())
    val sessions: StateFlow<List<SessionMeta>> = _sessions.asStateFlow()

    suspend fun refresh(): List<SessionMeta> = withContext(Dispatchers.IO) {
        val loaded = paths.sessionsDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir -> load(dir.name)?.meta }
            ?.sortedWith(compareByDescending<SessionMeta> { it.pinned }.thenByDescending { it.updatedAt })
            .orEmpty()
        _sessions.value = loaded
        loaded
    }

    suspend fun create(title: String = "New session"): Session = withContext(Dispatchers.IO) {
        val id = "s_" + UUID.randomUUID().toString().take(12)
        paths.sessionWorkspace(id)
        val session = Session(SessionMeta(id = id, title = title))
        save(session)
        runCatching { gitInitializer(paths.sessionWorkspace(id)) }
        refresh()
        session
    }

    suspend fun load(sessionId: String): Session? = withContext(Dispatchers.IO) {
        val file = paths.sessionMessages(sessionId)
        if (!file.exists()) return@withContext null
        runCatching {
            json.decodeFromString(SessionFile.serializer(), file.readText())
                .let { Session(it.meta, it.messages) }
        }.getOrNull()
    }

    suspend fun save(session: Session) = withContext(Dispatchers.IO) {
        val file = paths.sessionMessages(session.id)
        file.parentFile?.mkdirs()
        val payload = json.encodeToString(
            SessionFile.serializer(),
            SessionFile(
                session.meta.copy(
                    updatedAt = System.currentTimeMillis(),
                    messageCount = session.messages.size,
                ),
                session.messages,
            ),
        )
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(payload)
        tmp.renameTo(file)
        refresh()
        Unit
    }

    suspend fun delete(sessionId: String) = withContext(Dispatchers.IO) {
        File(paths.sessionsDir, sessionId).deleteRecursively()
        refresh()
        Unit
    }

    /** Zip a session's workspace + history into exports/; returns the staged file. */
    suspend fun exportZip(sessionId: String): File = withContext(Dispatchers.IO) {
        val out = File(paths.exportsDir, "rajma-$sessionId.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            val dir = paths.sessionDir(sessionId)
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val entry = ZipEntry("$sessionId/${f.relativeTo(dir).path}")
                zip.putNextEntry(entry)
                f.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        out
    }

    suspend fun messagesOf(sessionId: String): List<ChatMessage> = load(sessionId)?.messages ?: emptyList()
}

/** Serializer helper for tests/tools that need the message list directly. */
val ChatMessageListSerializer = ListSerializer(ChatMessage.serializer())