package com.ehan.nonetai.data.model

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufMetadataReaderTest {
    @Test
    fun `reads architecture name and chat template`() {
        val file = File.createTempFile("test-model", ".gguf")
        try {
            file.writeBytes(
                buildGguf(
                    metadata = listOf(
                        Kv("general.architecture", Value.StringValue("qwen3")),
                        Kv("general.name", Value.StringValue("Test GGUF")),
                        Kv("test.array", Value.UInt32Array(listOf(1, 2, 3))),
                        Kv(
                            "tokenizer.chat_template",
                            Value.StringArray(listOf("<|im_start|>user\n{message}<|im_end|>")),
                        ),
                    ),
                ),
            )

            val info = GgufMetadataReader.read(file)

            assertEquals("qwen3", info.architecture)
            assertEquals("Test GGUF", info.name)
            assertTrue(info.chatTemplate.orEmpty().contains("<|im_start|>"))
            assertEquals(GgufChatFormat.CHATML, info.chatFormat)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `detects supported container headers`() {
        val litert = ByteArray(8) { "LITERTLM".toByteArray()[it] }
        assertEquals(ModelFormat.LITERTLM, GgufMetadataReader.detectFormat(litert))

        val gguf = ByteArray(8).apply {
            "GGUF".toByteArray().copyInto(this)
            this[4] = 3
        }
        assertEquals(ModelFormat.GGUF, GgufMetadataReader.detectFormat(gguf))

        assertNull(GgufMetadataReader.detectFormat(ByteArray(8)))
    }

    @Test
    fun `detects common chat templates`() {
        assertEquals(
            GgufChatFormat.LLAMA3,
            GgufMetadataReader.detectChatFormat("llama", "<|start_header_id|>user<|end_header_id|>"),
        )
        assertEquals(
            GgufChatFormat.GEMMA,
            GgufMetadataReader.detectChatFormat("gemma3", "<start_of_turn>user"),
        )
        assertEquals(
            GgufChatFormat.MISTRAL,
            GgufMetadataReader.detectChatFormat("mistral", "[INST] {message} [/INST]"),
        )
        assertEquals(
            GgufChatFormat.LLAMA2,
            GgufMetadataReader.detectChatFormat("llama", null),
        )
        assertEquals(
            GgufChatFormat.PHI3,
            GgufMetadataReader.detectChatFormat("phi3", null),
        )
    }

    private data class Kv(val key: String, val value: Value)

    private sealed interface Value {
        data class StringValue(val value: String) : Value
        data class StringArray(val values: List<String>) : Value
        data class UInt32Array(val values: List<Int>) : Value
    }

    private fun buildGguf(metadata: List<Kv>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray())
        out.writeUInt32(3)
        out.writeUInt64(0) // tensor count
        out.writeUInt64(metadata.size.toLong())
        for (kv in metadata) {
            out.writeString(kv.key)
            when (val value = kv.value) {
                is Value.StringValue -> {
                    out.writeUInt32(8)
                    out.writeString(value.value)
                }
                is Value.StringArray -> {
                    out.writeUInt32(9)
                    out.writeUInt32(8)
                    out.writeUInt64(value.values.size.toLong())
                    value.values.forEach { out.writeString(it) }
                }
                is Value.UInt32Array -> {
                    out.writeUInt32(9)
                    out.writeUInt32(4)
                    out.writeUInt64(value.values.size.toLong())
                    value.values.forEach { out.writeUInt32(it.toLong()) }
                }
            }
        }
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeUInt32(value: Long) {
        for (shift in 0 until 32 step 8) write((value shr shift).toInt() and 0xff)
    }

    private fun ByteArrayOutputStream.writeUInt64(value: Long) {
        for (shift in 0 until 64 step 8) write((value shr shift).toInt() and 0xff)
    }

    private fun ByteArrayOutputStream.writeString(value: String) {
        val bytes = value.toByteArray()
        writeUInt64(bytes.size.toLong())
        write(bytes)
    }
}
