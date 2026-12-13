package com.ehan.nonetai.data.model

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val bytes: Long, val total: Long) : DownloadState
    data object Verifying : DownloadState
    data object Ready : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * Manages model files inside the app's private storage. A download can be resumed after
 * the app was closed or the connection dropped: the partial data lives next to the final
 * file with a `.part` suffix.
 */
class ModelRepository(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun fileFor(model: AiModel): File = File(modelsDir, model.fileName)

    fun isDownloaded(model: AiModel): Boolean {
        val file = fileFor(model)
        return file.isFile && file.length() == model.sizeBytes
    }

    fun partialBytes(model: AiModel): Long =
        File(modelsDir, "${model.fileName}.part").let { if (it.isFile) it.length() else 0L }

    fun delete(model: AiModel) {
        fileFor(model).delete()
        partialFile(model).delete()
    }

    fun freeSpaceBytes(): Long = try {
        StatFs(modelsDir.absolutePath).availableBytes
    } catch (_: Exception) {
        -1L
    }

    private fun partialFile(model: AiModel) = File(modelsDir, "${model.fileName}.part")

    /**
     * Downloads [model], resuming when possible. [onProgress] is called with
     * (downloaded bytes, total bytes) at most a few times per second.
     */
    suspend fun download(model: AiModel, onProgress: (Long, Long) -> Unit) = withContext(ioDispatcher) {
        val target = fileFor(model)
        val part = partialFile(model)

        if (target.length() == model.sizeBytes) {
            onProgress(model.sizeBytes, model.sizeBytes)
            return@withContext
        }
        target.delete()

        // A previous run may have downloaded everything but stopped before verification.
        if (part.isFile && part.length() == model.sizeBytes) {
            finalizeDownload(model, part, target, onProgress)
            return@withContext
        }

        var existing = if (part.isFile) part.length() else 0L
        if (existing > model.sizeBytes) {
            part.delete()
            existing = 0L
        }
        val free = freeSpaceBytes()
        val needed = (model.sizeBytes - existing) + 128L * 1024 * 1024
        if (free >= 0 && free < needed) {
            throw IOException("Penyimpanan tidak cukup. Butuh sekitar ${formatBytes(model.sizeBytes - existing)} ruang kosong.")
        }

        val request = Request.Builder()
            .url(model.downloadUrl)
            .header("User-Agent", "NoNetAI/1.0 (Android)")
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Unduhan gagal (HTTP ${response.code}).")
            }
            val append = response.code == 206 && existing > 0
            if (!append) existing = 0L

            val body = response.body ?: throw IOException("Server tidak mengirim data.")
            val total = if (model.sizeBytes > 0) model.sizeBytes else existing + body.contentLength()
            // If the server ignored the Range header, the file is written from scratch.
            var written = if (append) existing else 0L
            var lastReport = 0L
            onProgress(written, total)

            FileOutputStream(part, append).use { out ->
                val buffer = ByteArray(256 * 1024)
                val input = body.byteStream()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    written += read
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 150 || written == total) {
                        lastReport = now
                        onProgress(written, total)
                    }
                }
                out.flush()
            }

            if (part.length() != model.sizeBytes) {
                throw IOException(
                    "Ukuran file tidak cocok (${formatBytes(part.length())} dari ${formatBytes(model.sizeBytes)}). " +
                        "Coba unduh ulang.",
                )
            }
        }

        finalizeDownload(model, part, target, onProgress)
    }

    private suspend fun finalizeDownload(
        model: AiModel,
        part: File,
        target: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        onProgress(model.sizeBytes, model.sizeBytes)
        model.sha256?.let { expected ->
            val actual = sha256(part)
            if (!actual.equals(expected, ignoreCase = true)) {
                part.delete()
                throw IOException("File model rusak (checksum tidak cocok). Coba unduh ulang.")
            }
        }

        if (!part.renameTo(target)) {
            throw IOException("Gagal menyimpan file model.")
        }
        onProgress(model.sizeBytes, model.sizeBytes)
    }

    private suspend fun sha256(file: File): String = withContext(ioDispatcher) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(512 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "?"
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format("%.1f GB", bytes / gb)
        bytes >= mb -> String.format("%.0f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
