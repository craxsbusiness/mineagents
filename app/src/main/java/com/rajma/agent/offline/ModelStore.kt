package com.rajma.agent.offline

import com.rajma.agent.data.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Tracks the on-device model blob: presence, size, integrity. */
class ModelStore(
    private val paths: AppPaths,
    private val entryProvider: () -> OfflineModelEntry = { OfflineModelCatalog.DEFAULT },
) {
    val entry: OfflineModelEntry get() = entryProvider()

    fun file(entry: OfflineModelEntry = this.entry): File = paths.modelFile(entry.id)

    fun isInstalled(entry: OfflineModelEntry = this.entry): Boolean =
        file(entry).let { it.isFile && it.length() == entry.sizeBytes }

    fun installedSize(entry: OfflineModelEntry = this.entry): Long =
        file(entry).takeIf { it.exists() }?.length() ?: 0L

    /** Bytes downloaded so far of an interrupted download. */
    fun partialProgress(): Pair<Long, Long>? {
        val part = partialFile()
        if (!part.exists()) return null
        val expected = entry.sizeBytes
        return part.length() to expected
    }

    fun partialFile(): File = File(paths.modelsDir, entry.fileName + ".part")

    /** SHA-256 verification; a mismatched or truncated blob is deleted. */
    suspend fun verify(entry: OfflineModelEntry = this.entry): Boolean = withContext(Dispatchers.IO) {
        val file = file(entry)
        if (!file.isFile || file.length() != entry.sizeBytes) return@withContext false
        if (entry.sha256.isBlank()) return@withContext true // manifest without checksum
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        val ok = hex.equals(entry.sha256, ignoreCase = true)
        if (!ok) file.delete()
        ok
    }

    suspend fun delete(entry: OfflineModelEntry = this.entry) = withContext(Dispatchers.IO) {
        file(entry).delete()
        partialFile().delete()
        Unit
    }

    /** True when a usable blob exists and passes integrity checks (when a checksum is known). */
    suspend fun isVerified(): Boolean {
        val entry = entry
        if (!file(entry).isFile) return false
        if (file(entry).length() != entry.sizeBytes) return false
        return entry.sha256.isBlank() || verify(entry)
    }
}