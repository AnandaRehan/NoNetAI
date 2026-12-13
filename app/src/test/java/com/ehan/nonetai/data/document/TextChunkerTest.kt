package com.ehan.nonetai.data.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerTest {
    @Test
    fun emptyTextProducesNoChunks() {
        assertEquals(emptyList<String>(), TextChunker.chunk("   \n\n  "))
    }

    @Test
    fun shortTextStaysInOneChunk() {
        val chunks = TextChunker.chunk("Ini dokumen pendek. Isinya cuma dua kalimat.")
        assertEquals(1, chunks.size)
        assertTrue(chunks.first().contains("dokumen pendek"))
    }

    @Test
    fun longTextIsSplitIntoReadableChunks() {
        val sentence = "Pemerintah menetapkan aturan baru untuk melindungi data pribadi warga. "
        val chunks = TextChunker.chunk(sentence.repeat(120))

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 940 })
        assertTrue(chunks.all { it.isNotBlank() })
    }

    @Test
    fun veryLongSentenceIsHardSplit() {
        val chunks = TextChunker.chunk("kata ".repeat(2_000))

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 940 })
    }
}
