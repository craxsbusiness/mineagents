package com.rajma.agent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.rajma.agent.core.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Copies user-picked files into the session workspace so attachments survive independently of
 * the original location (SAF permissions are revocable; the workspace is not).
 */
class AttachmentStore(
    private val context: Context,
    private val paths: AppPaths,
) {
    suspend fun ingest(sessionId: String, uri: Uri): Attachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = queryName(uri) ?: "file-${System.currentTimeMillis()}"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val target = java.io.File(paths.sessionAttachments(sessionId), sanitize(name))
        resolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Cannot open $uri")
        Attachment(
            name = target.name,
            mimeType = mime,
            relativePath = "attachments/${target.name}",
            sizeBytes = target.length(),
        )
    }

    private fun queryName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) return cursor.getString(index)
        }
        return null
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)

    fun pathOf(sessionId: String, attachment: Attachment): java.io.File =
        java.io.File(paths.sessionAttachments(sessionId), attachment.name)
}