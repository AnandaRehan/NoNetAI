package com.ehan.nonetai.data.document

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.ehan.nonetai.data.db.DocumentChunkEntity
import com.ehan.nonetai.data.db.DocumentDao
import com.ehan.nonetai.data.db.DocumentEntity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.IOException
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Imports PDF/TXT files into Room and retrieves the passages that are most relevant to a
 * question. Retrieval is lexical (BM25) on purpose: it needs no second AI model, runs fast
 * on a phone, and keeps the whole pipeline offline.
 */
class DocumentRepository(
    private val context: Context,
    private val dao: DocumentDao,
) {
    data class ImportedDocument(
        val id: Long,
        val name: String,
        val chunkCount: Int,
        val truncated: Boolean,
    )

    data class Retrieval(
        val documentName: String,
        val snippets: List<String>,
    )

    private data class IndexedChunk(
        val content: String,
        val counts: Map<String, Int>,
        val length: Int,
    )

    private var cachedDocumentId: Long = -1L
    private var cachedChunks: List<IndexedChunk> = emptyList()

    init {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
    }

    suspend fun importDocument(uri: Uri): ImportedDocument = withContext(Dispatchers.IO) {
        val name = queryDisplayName(uri)
        val declaredSize = querySize(uri)
        if (declaredSize > MAX_FILE_BYTES) {
            throw IOException(
                "File terlalu besar (${formatSize(declaredSize)}). Batasnya " +
                    "${formatSize(MAX_FILE_BYTES)} supaya HP tidak kehabisan memori.",
            )
        }

        val mime = context.contentResolver.getType(uri)
        val isPdf = mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
        val raw = extractText(uri, isPdf)
        val normalized = normalize(raw)
        if (normalized.length < MIN_TEXT_CHARS) {
            throw IOException(
                if (isPdf) {
                    "PDF ini tidak punya teks yang bisa dibaca. Kalau isinya hasil scan, " +
                        "dokumen harus di-OCR dulu (fitur OCR belum ada)."
                } else {
                    "File ini tidak berisi teks yang cukup untuk dijadikan bahan tanya-jawab."
                },
            )
        }

        val truncated = normalized.length > MAX_TEXT_CHARS
        val limited = normalized.take(MAX_TEXT_CHARS)
        val chunks = TextChunker.chunk(limited)
        if (chunks.isEmpty()) throw IOException("Tidak ada potongan teks yang bisa diindeks.")

        val document = DocumentEntity(
            name = name,
            sizeBytes = declaredSize.takeIf { it > 0 } ?: raw.length.toLong(),
            charCount = limited.length,
            chunkCount = chunks.size,
            createdAt = System.currentTimeMillis(),
        )
        val id = dao.insertWithChunks(
            document = document,
            chunks = chunks.mapIndexed { index, content ->
                DocumentChunkEntity(documentId = 0, chunkIndex = index, content = content)
            },
        )
        synchronized(this@DocumentRepository) {
            cachedDocumentId = -1L
            cachedChunks = emptyList()
        }
        ImportedDocument(id = id, name = name, chunkCount = chunks.size, truncated = truncated)
    }

    suspend fun delete(documentId: Long) = withContext(Dispatchers.IO) {
        dao.deleteDocumentAndUnlink(documentId)
        synchronized(this@DocumentRepository) {
            if (cachedDocumentId == documentId) {
                cachedDocumentId = -1L
                cachedChunks = emptyList()
            }
        }
    }

    /**
     * Returns the best matching passages of [documentId] for [query], or null when the
     * question shares no useful words with the document.
     */
    suspend fun retrieve(
        documentId: Long,
        query: String,
        maxChunks: Int = MAX_CONTEXT_CHUNKS,
    ): Retrieval? = withContext(Dispatchers.IO) {
        val document = dao.document(documentId) ?: return@withContext null
        val rows = dao.chunksOf(documentId)
        if (rows.isEmpty()) return@withContext null

        // "Ringkas dokumen ini" has no useful search terms. Give the model a spread of
        // passages (beginning, middle, end) instead of refusing because BM25 found nothing.
        if (wantsOverview(query)) {
            val indexes = if (rows.size <= maxChunks) {
                rows.indices.toList()
            } else {
                listOf(0, rows.size / 2, rows.lastIndex).distinct().take(maxChunks)
            }
            return@withContext Retrieval(
                documentName = document.name,
                snippets = indexes.map { rows[it].content },
            )
        }

        val queryTerms = tokenize(query).keys
        if (queryTerms.isEmpty()) return@withContext null

        val chunks = indexFor(documentId, rows)
        val ranked = score(chunks, queryTerms).take(maxChunks)
        if (ranked.isEmpty()) return@withContext null

        Retrieval(
            documentName = document.name,
            snippets = ranked.map { chunks[it.first].content },
        )
    }

    private fun wantsOverview(query: String): Boolean {
        val text = query.lowercase()
        return OVERVIEW_WORDS.any { text.contains(it) }
    }

    private fun indexFor(
        documentId: Long,
        rows: List<DocumentChunkEntity>,
    ): List<IndexedChunk> {
        synchronized(this) {
            if (cachedDocumentId == documentId) return cachedChunks
        }
        val built = rows.map { row ->
            val counts = tokenize(row.content)
            IndexedChunk(content = row.content, counts = counts, length = counts.values.sum())
        }
        synchronized(this) {
            if (cachedDocumentId != documentId) {
                cachedDocumentId = documentId
                cachedChunks = built
            }
        }
        return built
    }

    private fun score(
        chunks: List<IndexedChunk>,
        queryTerms: Set<String>,
    ): List<Pair<Int, Double>> {
        if (chunks.isEmpty()) return emptyList()
        val total = chunks.size.toDouble()
        val averageLength = chunks.sumOf { it.length }.toDouble() / total
        if (averageLength <= 0.0) return emptyList()

        val documentFrequency = HashMap<String, Int>()
        for (term in queryTerms) {
            documentFrequency[term] = chunks.count { it.counts.containsKey(term) }
        }

        val k1 = 1.2
        val b = 0.75
        val ranked = ArrayList<Pair<Int, Double>>()
        chunks.forEachIndexed { index, chunk ->
            var score = 0.0
            for (term in queryTerms) {
                val termFrequency = chunk.counts[term] ?: continue
                val frequency = documentFrequency[term] ?: 0
                if (frequency == 0) continue
                val idf = ln(1.0 + (total - frequency + 0.5) / (frequency + 0.5))
                val denominator = termFrequency +
                    k1 * (1.0 - b + b * chunk.length / averageLength)
                score += idf * termFrequency * (k1 + 1.0) / denominator
            }
            if (score > 0.0) ranked += index to score
        }
        return ranked.sortedByDescending { it.second }
    }

    private fun extractText(uri: Uri, isPdf: Boolean): String {
        val resolver = context.contentResolver
        if (isPdf) {
            val stream = resolver.openInputStream(uri)
                ?: throw IOException("File PDF tidak bisa dibuka.")
            // Large PDFs should use scratch files instead of filling the app heap.
            val scratchDir = File(context.cacheDir, "pdfbox").apply { mkdirs() }
            val usage = MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
            stream.use { input ->
                PDDocument.load(input, usage).use { document ->
                    return PDFTextStripper().getText(document)
                }
            }
        }
        val stream = resolver.openInputStream(uri)
            ?: throw IOException("File tidak bisa dibuka.")
        stream.use { input ->
            return input.bufferedReader(Charsets.UTF_8).use { reader ->
                val builder = StringBuilder()
                val buffer = CharArray(8192)
                // Read a little past the cap so import can report that the file was cut.
                while (builder.length <= MAX_TEXT_CHARS) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    val remaining = MAX_TEXT_CHARS + 1 - builder.length
                    builder.append(buffer, 0, minOf(read, remaining))
                }
                builder.toString()
            }
        }
    }

    private fun normalize(text: String): String = text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace('\u0000', ' ')
        .replace(Regex("[ \\t\\x0B\\f]+"), " ")
        .replace(Regex("\\n[ \\t]*\\n(?:[ \\t]*\\n)+"), "\n\n")
        .trim()

    private fun queryDisplayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        val value = cursor.getString(index)
                        if (!value.isNullOrBlank()) return value
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Dokumen"
    }

    private fun querySize(uri: Uri): Long = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index)
            }
        }
        -1L
    }.getOrDefault(-1L)

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
        else -> "${bytes / 1024} KB"
    }

    private companion object {
        const val MAX_FILE_BYTES = 60L * 1024 * 1024
        const val MAX_TEXT_CHARS = 1_500_000
        const val MIN_TEXT_CHARS = 40
        const val MAX_CONTEXT_CHUNKS = 3

        val WORD = Regex("[\\p{L}\\p{N}]+")

        val OVERVIEW_WORDS = listOf(
            "ringkas", "rangkum", "rangkuman", "kesimpulan", "summary",
            "isi dokumen", "tentang apa", "apa isi",
        )

        // Common Indonesian fillers. Content words are kept, including 3-letter ones.
        val STOPWORDS = setOf(
            "yang", "dan", "atau", "di", "ke", "dari", "untuk", "dengan", "ini", "itu",
            "adalah", "pada", "dalam", "tidak", "akan", "ada", "juga", "saya", "aku",
            "gua", "gue", "kamu", "lu", "lo", "nya", "sih", "deh", "dong", "aja", "saja",
            "karena", "kalau", "kalo", "jadi", "bisa", "sudah", "udah", "belum", "masih",
            "lebih", "sangat", "para", "sebagai", "oleh", "atas", "antara", "tanpa", "bagi",
            "saat", "ketika", "agar", "supaya", "maka", "apa", "siapa", "kapan", "dimana",
            "mana", "bagaimana", "gimana", "kenapa", "mengapa", "berapa", "apakah", "tolong",
            "jelaskan", "sebutkan", "carikan", "mengenai", "tentang", "tersebut", "secara",
            "the", "and", "of", "to", "in", "is", "are", "was", "were", "for", "with",
        )

        fun tokenize(text: String): Map<String, Int> {
            val counts = HashMap<String, Int>()
            for (match in WORD.findAll(text.lowercase())) {
                val word = match.value
                if (word.length < 3 || word in STOPWORDS) continue
                counts[word] = (counts[word] ?: 0) + 1
            }
            return counts
        }
    }
}

/** Splits long extracted text into overlapping passages that fit the model context. */
internal object TextChunker {
    private const val CHUNK_CHARS = 800
    private const val OVERLAP_CHARS = 120
    private val SENTENCE_BREAK = Regex("(?<=[.!?;:])\\s+|\\n+")

    fun chunk(text: String): List<String> {
        val sentences = text.split(SENTENCE_BREAK)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return emptyList()

        val chunks = ArrayList<String>()
        var current = StringBuilder()

        fun flush() {
            val content = current.toString().trim()
            if (content.isNotEmpty()) chunks += content
            current = StringBuilder()
        }

        for (sentence in sentences) {
            if (sentence.length > CHUNK_CHARS) {
                flush()
                var start = 0
                while (start < sentence.length) {
                    val end = (start + CHUNK_CHARS).coerceAtMost(sentence.length)
                    chunks += sentence.substring(start, end).trim()
                    if (end == sentence.length) break
                    start = end - OVERLAP_CHARS
                }
                continue
            }

            if (current.length + sentence.length + 1 > CHUNK_CHARS && current.isNotEmpty()) {
                val previous = current.toString().trim()
                flush()
                val overlap = previous.takeLast(OVERLAP_CHARS)
                    .substringAfterLast(' ', "")
                    .trim()
                if (overlap.isNotEmpty()) current.append(overlap).append(' ')
            }
            current.append(sentence).append(' ')
        }
        flush()
        return chunks
    }
}
