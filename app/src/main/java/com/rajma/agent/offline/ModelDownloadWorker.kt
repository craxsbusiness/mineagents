package com.rajma.agent.offline

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rajma.agent.R
import com.rajma.agent.RajmaApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Resumable, verifiable model download.
 *
 * The model never ships in the APK (store size limits make a 1 GB payload impractical):
 * WorkManager downloads it once into app-private storage, reports progress, verifies SHA-256
 * against the manifest, and retries with backoff. Weights stay mmap'd by LiteRT-LM at runtime,
 * so peak RSS stays far below the file size.
 */
class ModelDownloadWorker(
    private val context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return@withContext Result.failure()
        val sha256 = inputData.getString(KEY_SHA)?.takeIf { it.isNotBlank() }
        val expectedSize = inputData.getLong(KEY_SIZE, 0L)

        val target = File(context.filesDir, "models/$modelId.litertlm")
        val part = File(target.parentFile, target.name + ".part")
        target.parentFile?.mkdirs()

        val alreadyHave = part.length()
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()

        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "*/*")
                .apply { if (alreadyHave > 0) header("Range", "bytes=$alreadyHave-") }
                .build()
            client.newCall(request).execute().use { response ->
                val append = response.code == 206 && alreadyHave > 0
                val body = response.body ?: return@withContext Result.retry()
                if (!response.isSuccessful && response.code != 206) return@withContext Result.retry()

                val total = when {
                    expectedSize > 0 -> expectedSize
                    append -> body.contentLength() + alreadyHave
                    else -> body.contentLength()
                }
                var downloaded = if (append) alreadyHave else 0L
                var lastReportedPercent = -1
                val digest = MessageDigest.getInstance("SHA-256")
                // A resumed request only streams the missing tail, so the already-downloaded
                // prefix must be folded into the digest for the final checksum to mean anything.
                if (append) {
                    part.inputStream().buffered().use { existing ->
                        val prefix = ByteArray(1024 * 256)
                        while (true) {
                            val read = existing.read(prefix)
                            if (read < 0) break
                            digest.update(prefix, 0, read)
                        }
                    }
                }
                FileOutputStream(part, append).use { out ->
                    body.byteStream().buffered().use { input ->
                        val buffer = ByteArray(1024 * 256)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            val percent = if (total > 0) ((downloaded * 100) / total).toInt() else 0
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                setProgress(workDataOf(KEY_PROGRESS to downloaded, KEY_TOTAL to total))
                                setForegroundAsync(foregroundInfo(downloaded, total))
                            }
                        }
                        out.flush()
                    }
                }

                if (downloaded < total && total > 0) return@withContext Result.retry()

                if (sha256 != null) {
                    val hex = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!hex.equals(sha256, ignoreCase = true)) {
                        part.delete()
                        return@withContext Result.failure(
                            workDataOf(KEY_ERROR to "Checksum mismatch — download corrupted")
                        )
                    }
                }
                part.renameTo(target)
                Result.success(workDataOf(KEY_PATH to target.path))
            }
        } catch (e: Throwable) {
            part.delete()
            Result.retry()
        }
    }

    private suspend fun foregroundInfo(downloaded: Long, total: Long): ForegroundInfo {
        val percent = if (total > 0) ((downloaded * 100) / total).toInt() else 0
        val notification = NotificationCompat.Builder(context, RajmaApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("Downloading the offline model")
            .setContentText(
                "$percent% — ${downloaded / (1024 * 1024)} / ${total / (1024 * 1024)} MB"
            )
            .setOngoing(true)
            .setProgress(100, percent, total <= 0)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val UNIQUE_NAME = "offline-model-download"
        const val NOTIFICATION_ID = 2002
        const val KEY_URL = "url"
        const val KEY_FILE = "file"
        const val KEY_SHA = "sha256"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_SIZE = "size"
        const val KEY_PROGRESS = "progress"
        const val KEY_TOTAL = "total"
        const val KEY_PATH = "path"
        const val KEY_ERROR = "error"
    }
}