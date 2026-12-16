package com.ehan.nonetai.data.model

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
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
    private val customStore = CustomModelStore(context)

    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun fileFor(model: AiModel): File = File(modelsDir, model.fileName)

    /** Built-in catalog models followed by files the user imported themselves. */
    fun allModels(): List<AiModel> = ModelCatalog.all + customStore.snapshot()

    fun byId(id: String?): AiModel? =
        ModelCatalog.byId(id) ?: customStore.snapshot().firstOrNull { it.id == id }

    fun removeCustomModel(id: String) = customStore.remove(id)

    /** Drops metadata for imported files that are no longer present. */
    fun pruneMissingCustomModels() {
        customStore.snapshot()
            .filterNot { isDownloaded(it) }
            .forEach { customStore.remove(it.id) }
    }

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

    /** Returns the provider-reported size, or null when the provider does not expose one. */
    private fun queryFileSize(uri: Uri): Long? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                cursor.getLong(index)
            } else {
                null
            }
        }
    }.getOrNull()

    /** Returns the provider-reported display name, if it has one. */
    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                cursor.getString(index)
            } else {
                null
            }
        }
    }.getOrNull()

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

    /**
     * Copies a model file that the user picked through the storage picker into the app's
     * private model folder. The copied file is checked by size and SHA-256 before it is
     * exposed as ready, so a wrong or truncated pick cannot be loaded by the chat engine.
     */
    suspend fun importModel(
        model: AiModel,
        uri: Uri,
        onProgress: (Long, Long) -> Unit,
    ) = withContext(ioDispatcher) {
        val target = fileFor(model)
        val part = partialFile(model)
        val expected = model.sizeBytes

        if (target.isFile && target.length() == expected) {
            onProgress(expected, expected)
            return@withContext
        }

        val sourceSize = queryFileSize(uri)
        if (sourceSize != null && sourceSize > 0 && sourceSize != expected) {
            throw IOException(
                "Ukuran file (${formatBytes(sourceSize)}) tidak cocok dengan " +
                    "${model.displayName} (${formatBytes(expected)}). Pilih file model yang benar.",
            )
        }

        val free = freeSpaceBytes()
        val needed = expected + 128L * 1024 * 1024
        if (free >= 0 && free < needed) {
            throw IOException(
                "Penyimpanan tidak cukup. Butuh sekitar ${formatBytes(expected)} ruang kosong " +
                    "untuk menyalin model ini.",
            )
        }

        part.delete()
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("File yang dipilih tidak bisa dibuka.")

            input.use { source ->
                FileOutputStream(part).use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    onProgress(0, expected)

                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read <= 0) break
                        copied += read
                        if (copied > expected) {
                            throw IOException(
                                "File yang dipilih lebih besar dari ${model.displayName}. " +
                                    "Pastikan memilih file model yang benar.",
                            )
                        }
                        out.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150 || copied == expected) {
                            lastReport = now
                            onProgress(copied, expected)
                        }
                    }
                    out.flush()

                    if (copied != expected) {
                        throw IOException(
                            "Ukuran file tidak cocok: ${formatBytes(copied)} dari " +
                                "${formatBytes(expected)}. File mungkin belum lengkap.",
                        )
                    }
                }
            }
            onProgress(expected, expected)

            model.sha256?.let { expectedHash ->
                val actual = sha256(part)
                if (!actual.equals(expectedHash, ignoreCase = true)) {
                    throw IOException(
                        "File ini bukan ${model.displayName} atau rusak " +
                            "(checksum tidak cocok).",
                    )
                }
            }

            target.delete()
            if (!part.renameTo(target)) {
                throw IOException("Gagal menyimpan file model ke penyimpanan aplikasi.")
            }
            onProgress(expected, expected)
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    /**
     * Copies a `.litertlm` or `.gguf` file the user picked, then registers it as a custom
     * model. Unlike the catalog import above, there is no known expected size or checksum,
     * so the hash is computed while copying and stored for future integrity checks.
     */
    suspend fun importCustomModel(
        uri: Uri,
        onProgress: (Long, Long) -> Unit,
    ): AiModel = withContext(ioDispatcher) {
        val sourceSize = queryFileSize(uri)?.takeIf { it > 0 }
        val free = freeSpaceBytes()
        if (sourceSize != null) {
            val needed = sourceSize + 128L * 1024 * 1024
            if (free >= 0 && free < needed) {
                throw IOException(
                    "Penyimpanan tidak cukup. Butuh sekitar ${formatBytes(sourceSize)} ruang kosong " +
                        "untuk menyalin model ini.",
                )
            }
        } else if (free >= 0 && free < 128L * 1024 * 1024) {
            throw IOException("Penyimpanan tidak cukup untuk menyalin model ini.")
        }

        val temp = File(modelsDir, "custom-import-${UUID.randomUUID()}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val total = sourceSize ?: 0L
        var format = ModelFormat.LITERTLM

        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("File yang dipilih tidak bisa dibuka.")
            input.use { source ->
                FileOutputStream(temp).use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var lastReport = 0L
                    onProgress(0, total)

                    // Check the container magic before copying gigabytes of data.
                    // .litertlm starts with "LITERTLM"; .gguf starts with "GGUF" plus
                    // a little-endian version number.
                    val header = ByteArray(8)
                    var headerRead = 0
                    while (headerRead < header.size) {
                        val read = source.read(header, headerRead, header.size - headerRead)
                        if (read <= 0) break
                        headerRead += read
                    }
                    val detected = if (headerRead == header.size) {
                        GgufMetadataReader.detectFormat(header)
                    } else {
                        null
                    }
                    if (detected == null) {
                        throw IOException(
                            "File ini bukan model .litertlm atau .gguf yang valid. " +
                                "Pilih file model yang benar.",
                        )
                    }
                    format = detected
                    digest.update(header)
                    out.write(header)
                    copied = header.size.toLong()

                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read <= 0) break
                        copied += read
                        if (sourceSize != null && copied > sourceSize) {
                            throw IOException(
                                "File yang dipilih berubah saat disalin. Coba pilih ulang.",
                            )
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150 || copied == total) {
                            lastReport = now
                            onProgress(copied, total)
                        }
                    }
                    out.flush()
                }
            }

            if (copied <= 0L) {
                throw IOException("File yang dipilih kosong.")
            }
            if (sourceSize != null && copied != sourceSize) {
                throw IOException(
                    "File hanya tersalin ${formatBytes(copied)} dari ${formatBytes(sourceSize)}. " +
                        "Coba pilih ulang filenya.",
                )
            }
            currentCoroutineContext().ensureActive()

            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val existing = customStore.snapshot().firstOrNull { model ->
                model.sha256 != null &&
                    model.sha256.equals(hash, ignoreCase = true) &&
                    isDownloaded(model)
            }
            if (existing != null) {
                temp.delete()
                onProgress(copied, copied)
                return@withContext existing
            }

            val ggufInfo = if (format == ModelFormat.GGUF) {
                runCatching { GgufMetadataReader.read(temp) }.getOrNull()
            } else {
                null
            }
            val rawSourceName = queryDisplayName(uri)
            val sourceName = rawSourceName
                ?.substringBeforeLast('.', rawSourceName)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val displayName = ggufInfo?.name
                ?.removeSuffix(".gguf")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: sourceName
                ?: "Model impor"
            val base = displayName
                .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                .trim('_', '.', '-')
                .take(40)
                .ifBlank { "Model" }
            val fileName = "$base-${hash.take(12)}.${format.extension}"
            val target = File(modelsDir, fileName)

            target.delete()
            if (!temp.renameTo(target)) {
                throw IOException("Gagal menyimpan file model ke penyimpanan aplikasi.")
            }

            val isQwen3 = ggufInfo?.architecture?.startsWith("qwen3") == true ||
                displayName.contains("qwen3", ignoreCase = true)
            val model = AiModel(
                id = "custom-$hash",
                displayName = displayName,
                tagline = if (format == ModelFormat.GGUF) {
                    "Model GGUF" + (ggufInfo?.architecture?.takeIf { it.isNotBlank() }
                        ?.let { " · $it" } ?: "")
                } else {
                    "Model impor"
                },
                description = if (format == ModelFormat.GGUF) {
                    "Model GGUF yang dijalankan dengan llama.cpp di HP. " +
                        "Kualitas dan kompatibilitas tergantung file yang dipilih."
                } else {
                    "Model LiteRT-LM yang diimpor dari penyimpanan HP. " +
                        "Kualitas dan kompatibilitas tergantung file yang dipilih."
                },
                fileName = fileName,
                downloadUrl = "",
                sizeBytes = copied,
                sha256 = hash,
                minRamGb = 0,
                license = "File pengguna",
                // Qwen3 files think by default. GGUF uses a non-thinking prompt;
                // LiteRT-LM uses its extra context flag.
                disableThinking = if (format == ModelFormat.GGUF) {
                    isQwen3
                } else {
                    displayName.contains("qwen", ignoreCase = true)
                },
                format = format,
                architecture = ggufInfo?.architecture,
                chatFormat = if (format == ModelFormat.GGUF) {
                    ggufInfo?.chatFormat ?: GgufChatFormat.CHATML
                } else {
                    null
                },
                isCustom = true,
            )
            customStore.add(model)
            onProgress(copied, copied)
            model
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    /** Writes a downloaded model to a destination picked by the user (for example Downloads). */
    suspend fun exportModel(
        model: AiModel,
        uri: Uri,
        onProgress: (Long, Long) -> Unit,
    ) = withContext(ioDispatcher) {
        val source = fileFor(model)
        if (!source.isFile || source.length() != model.sizeBytes) {
            throw IOException(
                "File ${model.displayName} belum lengkap. Unduh atau impor modelnya dulu.",
            )
        }

        val total = source.length()
        val resolver = context.contentResolver
        val output = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: throw IOException("Lokasi penyimpanan yang dipilih tidak bisa ditulis.")

        try {
            output.use { out ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    onProgress(0, total)

                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        copied += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150 || copied == total) {
                            lastReport = now
                            onProgress(copied, total)
                        }
                    }
                    out.flush()

                    if (copied != total) {
                        throw IOException(
                            "Backup tidak selesai: ${formatBytes(copied)} dari " +
                                "${formatBytes(total)}.",
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            deleteDestinationQuietly(uri)
            throw e
        } catch (t: Throwable) {
            deleteDestinationQuietly(uri)
            throw t
        }

        onProgress(total, total)
    }

    /** Cleans up a half-written backup so it cannot be mistaken for a valid one. */
    private fun deleteDestinationQuietly(uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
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
