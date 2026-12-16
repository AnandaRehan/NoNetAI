package com.ehan.nonetai.llm

import android.content.Context
import android.util.Log
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.GgufChatFormat
import com.ehan.nonetai.data.model.ModelCatalog
import io.github.fadizg.kmpai.llm.EngineConfig
import io.github.fadizg.kmpai.llm.KvCacheControl
import io.github.fadizg.kmpai.llm.LlmEngine
import io.github.fadizg.kmpai.llm.LlmEngineFactory
import io.github.fadizg.kmpai.llm.SamplingParams
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/**
 * llama.cpp backend for user-imported `.gguf` files.
 *
 * Model files stay in the app's private storage. The embedded llama.cpp runtime only
 * ever reads the local file; nothing is sent over the network.
 */
internal class LlamaBackend(private val context: Context) {
    private val lock = Any()

    private var engine: LlmEngine? = null
    private var engineKey = ""
    private var contextSize = 0
    private var generationJob: Job? = null

    suspend fun streamAnswer(
        model: AiModel,
        modelFile: File,
        history: List<ChatEngine.Turn>,
        prompt: String,
        documentId: Long?,
        documentContext: String?,
        systemPrompt: String,
        temperature: Float,
        preferGpu: Boolean,
        onPrepareStage: (ChatEngine.PrepareStage) -> Unit,
        onChunk: (String) -> Unit,
    ): String {
        // Mark the backend busy before loading. Otherwise a memory-trim callback could
        // release the engine while the prompt is still being prepared.
        val job = currentCoroutineContext()[Job]
        synchronized(lock) { generationJob = job }

        try {
            onPrepareStage(ChatEngine.PrepareStage.LOADING_MODEL)
            if (preferGpu) {
                // The Android llama.cpp build has no Vulkan library.
                Log.i(TAG, "GGUF runs on CPU; ignoring GPU preference")
            }
            val active = ensureEngine(model, modelFile)
            currentCoroutineContext().ensureActive()
            onPrepareStage(ChatEngine.PrepareStage.PREPARING_CONVERSATION)

            val format = model.chatFormat ?: GgufChatFormat.CHATML
            val documentLimit = if (contextSize >= 4096) MAX_DOCUMENT_CHARS else 4_000
            val effectivePrompt = if (documentContext.isNullOrBlank()) {
                prompt
            } else {
                "${documentContext.take(documentLimit)}\n\nPertanyaan pengguna: $prompt"
            }

            var turns = trimHistory(history, if (documentId != null) 8_000 else 12_000)
            var fullPrompt = buildPrompt(
                format,
                systemPrompt,
                turns,
                effectivePrompt,
                model.disableThinking,
            )
            var promptTokens = active.countTokens(fullPrompt)
            val limit = contextSize

            // kmpai 0.4.0 hardcodes n_batch = 512 and prefills the whole prompt in
            // one llama_decode batch. llama.cpp aborts the process when a batch is
            // larger than n_batch, so the full prompt must stay below that limit.
            // Drop the oldest user/assistant pairs until it fits; the current
            // question and the persona are always kept.
            while (promptTokens > MAX_PREFILL_TOKENS && turns.isNotEmpty()) {
                turns = turns.drop(1).dropWhile { it.role != "user" }
                fullPrompt = buildPrompt(
                    format,
                    systemPrompt,
                    turns,
                    effectivePrompt,
                    model.disableThinking,
                )
                promptTokens = active.countTokens(fullPrompt)
            }
            if (promptTokens > MAX_PREFILL_TOKENS) {
                throw ChatEngine.EngineLoadException(
                    "Pesan atau dokumen ini terlalu panjang untuk model GGUF. " +
                        "Persingkat teksnya atau pakai model dengan konteks lebih besar.",
                )
            }

            val outputRoom = limit - promptTokens - 16
            if (outputRoom < 64) {
                throw ChatEngine.EngineLoadException(
                    "Percakapan terlalu panjang untuk model GGUF ini. " +
                        "Mulai chat baru atau pakai model dengan konteks lebih besar.",
                )
            }

            val params = SamplingParams(
                maxTokens = minOf(MAX_OUTPUT_TOKENS, outputRoom),
                temperature = temperature,
                topP = 0.95f,
                topK = 40,
                repeatPenalty = 1.1f,
                stop = GgufPromptFormatter.stopSequences(format),
            )

            Log.i(
                TAG,
                "GGUF prompt: chars=${fullPrompt.length} tokens=$promptTokens " +
                    "context=$limit outputRoom=$outputRoom maxTokens=${params.maxTokens} " +
                    "turns=${turns.size}",
            )
            onPrepareStage(ChatEngine.PrepareStage.WAITING_FIRST_TOKEN)
            val stripper = ThinkingStripper()
            val visible = StringBuilder()
            active.generate(fullPrompt, params).collect { token ->
                val text = stripper.feed(token.text)
                if (text.isNotEmpty()) {
                    visible.append(text)
                    onChunk(visible.toString())
                }
            }
            val tail = stripper.finish()
            if (tail.isNotEmpty()) {
                visible.append(tail)
                onChunk(visible.toString())
            }
            return GgufPromptFormatter.clean(visible.toString(), format)
        } catch (e: CancellationException) {
            resetCacheQuietly()
            throw e
        } catch (e: ChatEngine.EngineLoadException) {
            throw e
        } catch (e: OutOfMemoryError) {
            resetCacheQuietly()
            throw e
        } catch (t: Throwable) {
            resetCacheQuietly()
            Log.w(TAG, "GGUF generation failed for ${model.displayName}", t)
            throw ChatEngine.GenerationException(
                "Gagal menjalankan model \"${model.displayName}\". " +
                    "Pastikan file GGUF tidak rusak dan RAM masih cukup." +
                    (t.message?.let { " ($it)" } ?: ""),
                t,
            )
        } finally {
            synchronized(lock) {
                if (generationJob === job) generationJob = null
            }
        }
    }

    /** Cancels the active token collection; llama.cpp stops at the next token callback. */
    fun stop() {
        synchronized(lock) { generationJob }?.cancel()
    }

    /** Drops the KV cache so a new conversation cannot reuse the old prefix. */
    fun releaseConversation() {
        synchronized(lock) {
            if (generationJob?.isActive == true) return
        }
        resetCacheQuietly()
    }

    /** Releases the native model when nothing is being generated. */
    fun release() {
        val old = synchronized(lock) {
            if (generationJob?.isActive == true) return
            val current = engine
            engine = null
            engineKey = ""
            contextSize = 0
            current
        }
        runCatching { old?.close() }
            .onFailure { Log.w(TAG, "Could not close GGUF engine cleanly", it) }
    }

    private suspend fun ensureEngine(model: AiModel, modelFile: File): LlmEngine {
        // GPU offload is not available in this llama.cpp build, so the engine cache
        // key deliberately ignores the app's GPU preference.
        val key = "${model.id}|${modelFile.length()}"
        synchronized(lock) {
            val current = engine
            if (current != null && engineKey == key) return current
        }

        val old = synchronized(lock) {
            val current = engine
            engine = null
            engineKey = ""
            contextSize = 0
            current
        }
        runCatching { old?.close() }
            .onFailure { Log.w(TAG, "Could not close old GGUF engine cleanly", it) }

        val config = EngineConfig(
            contextSize = if (ModelCatalog.totalRamGb(context) >= 6.0) 4096 else 2048,
            gpuLayers = 0,
            threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            mmap = true,
        )
        Log.i(TAG, "Loading GGUF ${model.displayName} (context=${config.contextSize})")
        val loadJob = currentCoroutineContext()[Job]
        if (loadJob?.isActive == false) throw CancellationException("GGUF load cancelled")

        // Native model loading cannot be interrupted. Keep it non-cancellable so a Stop
        // tap cannot make the suspending loader discard a loaded native model without
        // closing it; instead, close it ourselves when the caller is already cancelled.
        val loaded = try {
            withContext(NonCancellable) {
                LlmEngineFactory().load(modelFile.absolutePath, config)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (t: Throwable) {
            if (loadJob?.isActive == false) throw CancellationException("GGUF load cancelled")
            Log.w(TAG, "GGUF engine init failed for ${model.displayName}", t)
            throw ChatEngine.EngineLoadException(
                "Gagal memuat model GGUF \"${model.displayName}\". " +
                    "Pastikan file tidak rusak, formatnya GGUF yang didukung llama.cpp, " +
                    "dan RAM cukup." + (t.message?.let { " ($it)" } ?: ""),
                t,
            )
        }

        // The coroutine may have been cancelled while the native loader was working.
        if (loadJob?.isActive == false) {
            runCatching { loaded.close() }
            throw CancellationException("GGUF load cancelled")
        }

        // Never plan around a larger context than the KV cache we actually asked
        // for. Trimming has to stay inside the allocated context or llama.cpp
        // aborts mid-generation.
        val runtimeContext = minOf(
            loaded.info.contextSize.takeIf { it > 0 } ?: config.contextSize,
            config.contextSize,
        )
        synchronized(lock) {
            engine = loaded
            engineKey = key
            contextSize = runtimeContext
        }
        Log.i(TAG, "GGUF loaded: info.context=${loaded.info.contextSize} runtime=$runtimeContext")
        return loaded
    }

    private fun resetCacheQuietly() {
        val active = synchronized(lock) { engine }
        (active as? KvCacheControl)?.let { cache ->
            runCatching { cache.resetKvCache() }
                .onFailure { Log.w(TAG, "Could not reset GGUF KV cache", it) }
        }
    }

    private fun buildPrompt(
        format: GgufChatFormat,
        systemPrompt: String,
        history: List<ChatEngine.Turn>,
        prompt: String,
        disableThinking: Boolean,
    ): String = GgufPromptFormatter.format(
        format = format,
        systemPrompt = systemPrompt,
        history = history.map { PromptTurn(it.role, it.content) },
        prompt = prompt,
        disableThinking = disableThinking,
    )

    /** Same character-based trimming as the LiteRT path; token counting below is exact. */
    private fun trimHistory(history: List<ChatEngine.Turn>, maxChars: Int): List<ChatEngine.Turn> {
        var total = 0
        val kept = ArrayDeque<ChatEngine.Turn>()
        for (turn in history.asReversed()) {
            if (turn.content.isBlank()) continue
            if (kept.isNotEmpty() && total + turn.content.length > maxChars) break
            total += turn.content.length
            kept.addFirst(turn)
        }
        while (kept.isNotEmpty() && kept.first().role != "user") {
            kept.removeFirst()
        }
        return kept.toList()
    }

    private companion object {
        const val TAG = "LlamaBackend"
        const val MAX_DOCUMENT_CHARS = 8_000

        /**
         * kmpai 0.4.0 sets `n_batch = 512` and sends the prompt as a single
         * `llama_decode` batch, which llama.cpp only tolerates up to `n_batch`
         * tokens. Stay below it with a small margin for the tokenizer's BOS.
         */
        const val MAX_PREFILL_TOKENS = 500
        const val MAX_OUTPUT_TOKENS = 1024
    }
}
