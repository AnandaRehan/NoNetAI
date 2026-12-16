package com.ehan.nonetai.data.model

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException

data class GgufInfo(
    val architecture: String?,
    val name: String?,
    val chatTemplate: String?,
    val chatFormat: GgufChatFormat,
)

/**
 * Reads just enough GGUF metadata to label an imported model and choose a prompt format.
 *
 * GGUF is little-endian. The metadata block sits before the tensors, but it can contain
 * large tokenizer arrays, so arrays are skipped instead of being loaded into memory.
 */
object GgufMetadataReader {
    private const val MAGIC = "GGUF"
    private const val LITERTLM_MAGIC = "LITERTLM"
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val MAX_STRING_BYTES = 32L * 1024 * 1024
    private const val MAX_ARRAY_ITEMS = 50_000_000L
    private const val MAX_METADATA_ITEMS = 1_000_000L

    /** Returns the container format when [header] starts with a supported magic. */
    fun detectFormat(header: ByteArray): ModelFormat? {
        if (header.size >= 8 &&
            String(header, 0, 8, Charsets.US_ASCII) == LITERTLM_MAGIC
        ) {
            return ModelFormat.LITERTLM
        }
        if (header.size >= 8 && String(header, 0, 4, Charsets.US_ASCII) == MAGIC) {
            val version = readUInt32(header, 4)
            if (version in 1L..3L) return ModelFormat.GGUF
        }
        return null
    }

    fun read(file: File): GgufInfo = DataInputStream(
        BufferedInputStream(FileInputStream(file), 64 * 1024),
    ).use { input ->
        val magic = ByteArray(4)
        input.readFully(magic)
        if (String(magic, Charsets.US_ASCII) != MAGIC) {
            throw IOException("File GGUF tidak valid (magic tidak cocok).")
        }
        val version = input.readUInt32()
        if (version !in 1L..3L) {
            throw IOException("Versi GGUF $version belum didukung.")
        }
        input.readUInt64() // tensor count
        val metadataCount = input.readUInt64()
        if (metadataCount < 0 || metadataCount > MAX_METADATA_ITEMS) {
            throw IOException("Metadata GGUF tidak valid.")
        }

        var architecture: String? = null
        var name: String? = null
        var chatTemplate: String? = null

        var remaining = metadataCount
        while (remaining > 0) {
            val key = input.readString(MAX_STRING_BYTES)
            val type = input.readUInt32().toInt()
            when {
                key == "general.architecture" -> {
                    architecture = input.readStringValueOrSkip(type) ?: architecture
                }
                key == "general.name" || key == "general.basename" -> {
                    name = input.readStringValueOrSkip(type) ?: name
                }
                key == "tokenizer.chat_template" -> {
                    chatTemplate = input.readStringValueOrSkip(type) ?: chatTemplate
                }
                else -> input.skipValue(type)
            }
            remaining--
            if (architecture != null && name != null && chatTemplate != null) break
        }

        GgufInfo(
            architecture = architecture?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            name = name?.trim()?.takeIf { it.isNotBlank() },
            chatTemplate = chatTemplate,
            chatFormat = detectChatFormat(architecture, chatTemplate),
        )
    }

    fun detectChatFormat(architecture: String?, chatTemplate: String?): GgufChatFormat {
        val template = chatTemplate.orEmpty()
        val arch = architecture.orEmpty().lowercase()
        return when {
            template.contains("<|im_start|>") -> GgufChatFormat.CHATML
            template.contains("<|start_header_id|>") ||
                template.contains("<|eot_id|>") -> GgufChatFormat.LLAMA3
            template.contains("<start_of_turn>") -> GgufChatFormat.GEMMA
            template.contains("<<SYS>>") -> GgufChatFormat.LLAMA2
            template.contains("[INST]") -> GgufChatFormat.MISTRAL
            template.contains("<|user|>") -> GgufChatFormat.PHI3
            arch.startsWith("qwen") -> GgufChatFormat.CHATML
            arch.startsWith("gemma") -> GgufChatFormat.GEMMA
            arch.startsWith("mistral") || arch.startsWith("mixtral") -> GgufChatFormat.MISTRAL
            arch.startsWith("phi") -> GgufChatFormat.PHI3
            // Llama 3 GGUFs normally carry a chat template. A bare `llama` file is
            // more likely to use the classic Llama 2 instruction markers.
            arch == "llama" -> GgufChatFormat.LLAMA2
            else -> GgufChatFormat.CHATML
        }
    }

    private fun DataInputStream.readStringValueOrSkip(type: Int): String? = when (type) {
        TYPE_STRING -> readString(MAX_STRING_BYTES)
        TYPE_ARRAY -> {
            val elementType = readUInt32().toInt()
            val count = readUInt64()
            if (count < 0 || count > MAX_ARRAY_ITEMS) {
                throw IOException("Array metadata GGUF tidak valid.")
            }
            if (elementType == TYPE_STRING && count > 0) {
                val first = readString(MAX_STRING_BYTES)
                repeat((count - 1).toInt()) { skipString() }
                first
            } else {
                skipArrayBody(elementType, count, depth = 1)
                null
            }
        }
        else -> {
            skipValue(type)
            null
        }
    }

    private fun DataInputStream.readString(maxBytes: Long): String {
        val length = readUInt64()
        if (length < 0 || length > maxBytes) {
            throw IOException("String metadata GGUF terlalu besar.")
        }
        val bytes = ByteArray(length.toInt())
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun DataInputStream.skipString() {
        val length = readUInt64()
        if (length < 0 || length > MAX_STRING_BYTES) {
            throw IOException("String metadata GGUF terlalu besar.")
        }
        skipFully(length)
    }

    private fun DataInputStream.skipValue(type: Int, depth: Int = 0) {
        if (depth > 4) throw IOException("Struktur metadata GGUF terlalu dalam.")
        when (type) {
            TYPE_STRING -> skipString()
            TYPE_ARRAY -> {
                val elementType = readUInt32().toInt()
                val count = readUInt64()
                skipArrayBody(elementType, count, depth + 1)
            }
            else -> {
                val size = fixedSize(type)
                if (size < 0) throw IOException("Tipe metadata GGUF $type tidak dikenal.")
                skipFully(size.toLong())
            }
        }
    }

    private fun DataInputStream.skipArrayBody(elementType: Int, count: Long, depth: Int) {
        if (count < 0 || count > MAX_ARRAY_ITEMS) {
            throw IOException("Array metadata GGUF tidak valid.")
        }
        val size = fixedSize(elementType)
        if (size >= 0) {
            skipFully(size.toLong() * count)
            return
        }
        when (elementType) {
            TYPE_STRING -> repeat(count.toInt()) { skipString() }
            TYPE_ARRAY -> repeat(count.toInt()) { skipValue(TYPE_ARRAY, depth) }
            else -> throw IOException("Tipe array metadata GGUF $elementType tidak dikenal.")
        }
    }

    private fun DataInputStream.skipFully(bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (read() < 0) throw EOFException("File GGUF terpotong.")
                remaining--
            }
        }
    }

    private fun DataInputStream.readUInt32(): Long {
        val b0 = readUnsignedByte().toLong()
        val b1 = readUnsignedByte().toLong()
        val b2 = readUnsignedByte().toLong()
        val b3 = readUnsignedByte().toLong()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun DataInputStream.readUInt64(): Long {
        val low = readUInt32()
        val high = readUInt32()
        // Counts and lengths in GGUF metadata are far below Long.MAX_VALUE.
        return low or (high shl 32)
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long {
        val b0 = bytes[offset].toLong() and 0xff
        val b1 = bytes[offset + 1].toLong() and 0xff
        val b2 = bytes[offset + 2].toLong() and 0xff
        val b3 = bytes[offset + 3].toLong() and 0xff
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun fixedSize(type: Int): Int = when (type) {
        0, 1, 7 -> 1 // uint8, int8, bool
        2, 3 -> 2 // uint16, int16
        4, 5, 6 -> 4 // uint32, int32, float32
        10, 11, 12 -> 8 // uint64, int64, float64
        else -> -1
    }
}
