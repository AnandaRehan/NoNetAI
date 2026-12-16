package com.ehan.nonetai.llm

import com.ehan.nonetai.data.model.GgufChatFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufPromptFormatterTest {
    private val open = "<think>"
    private val close = "</think>"

    @Test
    fun `chatml keeps persona history and current question`() {
        val prompt = GgufPromptFormatter.format(
            format = GgufChatFormat.CHATML,
            systemPrompt = "Jawab santai.",
            history = listOf(
                PromptTurn("user", "Halo"),
                PromptTurn("model", "Hai juga"),
            ),
            prompt = "Apa kabar?",
            disableThinking = false,
        )

        assertTrue(prompt.contains("<|im_start|>system\nJawab santai.<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>user\nHalo<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>assistant\nHai juga<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
        assertFalse(prompt.contains(open))
    }

    @Test
    fun `chatml adds empty think block for qwen3 non thinking mode`() {
        val prompt = GgufPromptFormatter.format(
            format = GgufChatFormat.CHATML,
            systemPrompt = "",
            history = emptyList(),
            prompt = "Halo",
            disableThinking = true,
        )

        assertTrue(prompt.endsWith("<|im_start|>assistant\n$open\n\n$close\n\n"))
    }

    @Test
    fun `gemma merges persona into first user turn`() {
        val prompt = GgufPromptFormatter.format(
            format = GgufChatFormat.GEMMA,
            systemPrompt = "Persona",
            history = emptyList(),
            prompt = "Halo",
            disableThinking = false,
        )

        assertEquals(
            "<start_of_turn>user\nPersona\n\nHalo<end_of_turn>\n<start_of_turn>model\n",
            prompt,
        )
    }

    @Test
    fun `llama2 puts persona inside the first instruction`() {
        val prompt = GgufPromptFormatter.format(
            format = GgufChatFormat.LLAMA2,
            systemPrompt = "Persona",
            history = listOf(
                PromptTurn("user", "Hai"),
                PromptTurn("model", "Halo"),
            ),
            prompt = "Apa kabar?",
            disableThinking = false,
        )

        assertTrue(prompt.startsWith("[INST] <<SYS>>\nPersona\n<</SYS>>\n\nHai [/INST]"))
        assertTrue(prompt.contains(" Halo </s><s>[INST] Apa kabar? [/INST]"))
    }

    @Test
    fun `llama3 and mistral leave the bos token to the engine`() {
        val llama3 = GgufPromptFormatter.format(
            format = GgufChatFormat.LLAMA3,
            systemPrompt = "Persona",
            history = emptyList(),
            prompt = "Halo",
            disableThinking = false,
        )
        assertFalse(llama3.startsWith("<|begin_of_text|>"))
        assertTrue(
            llama3.startsWith(
                "<|start_header_id|>system<|end_header_id|>\n\nPersona<|eot_id|>",
            ),
        )
        assertTrue(llama3.endsWith("<|start_header_id|>assistant<|end_header_id|>\n\n"))

        val mistral = GgufPromptFormatter.format(
            format = GgufChatFormat.MISTRAL,
            systemPrompt = "Persona",
            history = listOf(
                PromptTurn("user", "Hai"),
                PromptTurn("model", "Halo"),
            ),
            prompt = "Apa kabar?",
            disableThinking = false,
        )
        assertTrue(mistral.startsWith("[INST] Persona\n\nHai [/INST]"))
        assertTrue(mistral.contains(" Halo</s><s>[INST] Apa kabar? [/INST]"))
    }

    @Test
    fun `thinking stripper handles tags split across chunks`() {
        val stripper = ThinkingStripper()
        val out = buildString {
            append(stripper.feed("Halo "))
            append(stripper.feed(open.take(3)))
            append(stripper.feed(open.drop(3)))
            append(stripper.feed("rahasia"))
            append(stripper.feed(close.take(4)))
            append(stripper.feed(close.drop(4)))
            append(stripper.feed("Jawaban"))
            append(stripper.finish())
        }

        assertEquals("Halo Jawaban", out)
    }

    @Test
    fun `clean removes trailing stop marker`() {
        assertEquals(
            "Jawaban",
            GgufPromptFormatter.clean("Jawaban<|im_end|>", GgufChatFormat.CHATML),
        )
    }
}
