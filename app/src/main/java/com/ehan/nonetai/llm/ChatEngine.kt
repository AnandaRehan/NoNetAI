package com.ehan.nonetai.llm

import android.content.Context
import android.os.Build
import android.util.Log
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.ModelFormat
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the active inference runtime: LiteRT-LM for `.litertlm` files and llama.cpp for
 * `.gguf` files, plus the conversation state of the chat that is currently open.
 *
 * Only one reply can be generated at a time. Engines are expensive to load, so they stay
 * alive while the app is in use and can be released when the system is low on memory.
 */
class ChatEngine(private val context: Context) {
    data class Turn(val role: String, val content: String)

    /** Coarse steps shown in the chat while the first token is not ready yet. */
    enum class PrepareStage {
        LOADING_MODEL,
        PREPARING_CONVERSATION,
        WAITING_FIRST_TOKEN,
    }

    class ModelNotReadyException(message: String) : Exception(message)
    class UnsupportedDeviceException(message: String) : Exception(message)
    class EngineLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)
    class GenerationException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val lock = Any()
    private val generationMutex = Mutex()
    private val llama = LlamaBackend(context)

    private var engine: Engine? = null
    private var engineKey: String = ""
    private var conversation: Conversation? = null
    private var conversationKey: String = ""

    @Volatile private var generating = false

    private val cacheDir: File
        get() = File(context.cacheDir, "litertlm").apply { mkdirs() }

    init {
        runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
            .onFailure { Log.w(TAG, "Could not lower native LiteRT-LM log level", it) }
    }

    /** Both runtimes ship arm64-v8a and x86_64 native libraries. */
    fun isSupportedAbi(): Boolean =
        Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }

    /**
     * Streams the model's answer to [prompt]. [onChunk] receives the full answer so far, so
     * the UI can render a growing bubble. Returns the final answer.
     *
     * [history] must not contain [prompt]; it is the conversation before this turn.
     */
    suspend fun streamAnswer(
        model: AiModel,
        modelFile: File,
        conversationId: Long,
        history: List<Turn>,
        prompt: String,
        documentId: Long?,
        documentContext: String?,
        systemPrompt: String,
        temperature: Float,
        preferGpu: Boolean,
        onPrepareStage: (PrepareStage) -> Unit = {},
        onChunk: (String) -> Unit,
    ): String = generationMutex.withLock {
        if (!isSupportedAbi()) {
            throw UnsupportedDeviceException(
                "HP ini belum didukung: mesin AI lokal butuh prosesor arm64. " +
                    "Coba HP lain dengan Android 64-bit.",
            )
        }
        if (!modelFile.isFile || modelFile.length() != model.sizeBytes) {
            throw ModelNotReadyException(
                "Model \"${model.displayName}\" belum diunduh dengan lengkap. " +
                    "Buka menu Model AI untuk mengunduh atau mengimpornya.",
            )
        }

        synchronized(lock) { generating = true }
        val builder = StringBuilder()
        try {
            if (model.format == ModelFormat.GGUF) {
                // Engine loading/freeing and token counting are blocking JNI calls, so
                // keep them off the main thread; token generation itself runs on IO.
                return withContext(Dispatchers.Default) {
                    // Only one backend stays in RAM at a time.
                    synchronized(lock) { closeLitertLocked() }
                    llama.streamAnswer(
                        model = model,
                        modelFile = modelFile,
                        history = history,
                        prompt = prompt,
                        documentId = documentId,
                        documentContext = documentContext,
                        systemPrompt = systemPrompt,
                        temperature = temperature,
                        preferGpu = preferGpu,
                        onPrepareStage = onPrepareStage,
                        onChunk = onChunk,
                    )
                }
            }

            onPrepareStage(PrepareStage.LOADING_MODEL)
            val activeConversation = withContext(Dispatchers.Default) {
                // The user switched back to a LiteRT-LM model; free the llama.cpp model
                // away from the main thread.
                llama.release()
                ensureEngine(model, modelFile, preferGpu)
                onPrepareStage(PrepareStage.PREPARING_CONVERSATION)
                ensureConversation(
                    model = model,
                    conversationId = conversationId,
                    history = history,
                    systemPrompt = systemPrompt,
                    temperature = temperature,
                    documentId = documentId,
                )
            }
            onPrepareStage(PrepareStage.WAITING_FIRST_TOKEN)

            val effectivePrompt = if (documentContext.isNullOrBlank()) {
                prompt
            } else {
                "$documentContext\n\nPertanyaan pengguna: $prompt"
            }

            withContext(Dispatchers.Default) {
                activeConversation.sendMessageAsync(
                    text = effectivePrompt,
                    extraContext = if (model.disableThinking) {
                        mapOf("enable_thinking" to false)
                    } else {
                        emptyMap()
                    },
                ).collect { message ->
                    // LiteRT-LM emits one incremental chunk per callback. Thinking channels
                    // (if any) are ignored; only visible text is shown in the chat.
                    val text = message.contents.contents
                        .filterIsInstance<Content.Text>()
                        .joinToString("") { it.text }
                    if (text.isNotEmpty()) {
                        builder.append(text)
                        onChunk(builder.toString())
                    }
                }
            }
            builder.toString()
        } catch (e: CancellationException) {
            resetConversation()
            throw e
        } catch (t: Throwable) {
            resetConversation()
            throw t
        } finally {
            synchronized(lock) { generating = false }
        }
    }

    /** Asks the native runtime to stop the current generation. */
    fun stop() {
        llama.stop()
        val current = synchronized(lock) { conversation } ?: return
        runCatching { current.cancelProcess() }
            .onFailure { Log.w(TAG, "cancelProcess failed", it) }
    }

    /** Closes the active conversation but keeps the engine loaded. */
    fun releaseConversation() {
        llama.releaseConversation()
        synchronized(lock) {
            if (generating) return
            runCatching { conversation?.close() }
            conversation = null
            conversationKey = ""
        }
    }

    /** Releases the engine when nothing is being generated. */
    fun releaseIfIdle() {
        llama.release()
        synchronized(lock) {
            if (generating) return
            closeLitertLocked()
        }
    }

    private fun ensureEngine(model: AiModel, modelFile: File, preferGpu: Boolean) {
        val key = "${model.id}|$preferGpu|${modelFile.length()}"
        synchronized(lock) {
            if (engine != null && engineKey == key) return
            closeLitertLocked()
        }

        val backends = buildList {
            if (preferGpu && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Backend.GPU())
            }
            add(Backend.CPU(threadCount = 4))
        }

        var lastError: Throwable? = null
        for (backend in backends) {
            val type = backend.name
            val candidate = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    maxNumTokens = 4096,
                    cacheDir = cacheDir.absolutePath,
                ),
            )
            try {
                candidate.initialize()
                synchronized(lock) {
                    engine = candidate
                    engineKey = key
                }
                Log.i(TAG, "Engine ready on $type for ${model.displayName}")
                return
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "Engine init failed on $type", t)
                runCatching { candidate.close() }
            }
        }

        throw EngineLoadException(
            "Gagal memuat model \"${model.displayName}\". " +
                "Pastikan RAM cukup dan file model tidak rusak. " +
                (lastError?.message ?: ""),
            lastError,
        )
    }

    private fun ensureConversation(
        model: AiModel,
        conversationId: Long,
        history: List<Turn>,
        systemPrompt: String,
        temperature: Float,
        documentId: Long?,
    ): Conversation {
        val currentEngine = synchronized(lock) { engine }
            ?: throw EngineLoadException("Model belum siap.")
        val key = "$conversationId|${model.id}|$systemPrompt|$temperature|" +
            (documentId?.toString() ?: "no-document")

        synchronized(lock) {
            val current = conversation
            if (current != null && conversationKey == key) {
                val tokens = runCatching { current.getTokenCount() }.getOrDefault(0)
                // The document context is appended to this turn's prompt, so rebuild the
                // conversation earlier and let trimHistory make room for it.
                val limit = if (documentId != null) 2500 else 3000
                if (tokens < limit) return current
            }
            runCatching { current?.close() }
            conversation = null
            conversationKey = ""
        }

        // Document context is injected into the current prompt, so leave more room for it.
        val initialMessages = trimHistory(history, if (documentId != null) 4500 else 8000)
            .map { turn ->
            if (turn.role == "user") Message.user(turn.content) else Message.model(turn.content)
        }

        Log.i(
            TAG,
            "Creating conversation: persona=${systemPrompt.length} chars, " +
                "history=${initialMessages.size} messages",
        )
        val created = currentEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(systemPrompt),
                initialMessages = initialMessages,
                samplerConfig = SamplerConfig(
                    topK = 40,
                    topP = 0.95,
                    temperature = temperature.toDouble(),
                ),
                extraContext = if (model.disableThinking) {
                    mapOf("enable_thinking" to false)
                } else {
                    emptyMap()
                },
                // Prefill the persona now, so the first reply cannot race the preface setup.
                prefillPrefaceOnInit = true,
                maxOutputToken = 1024,
            ),
        )
        synchronized(lock) {
            conversation = created
            conversationKey = key
        }
        return created
    }

    /**
     * Keeps the tail of the conversation that fits comfortably in a 4k-token context.
     * A character-based estimate is enough here and avoids loading a tokenizer.
     */
    private fun trimHistory(history: List<Turn>, maxChars: Int): List<Turn> {
        var total = 0
        val kept = ArrayDeque<Turn>()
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

    private fun resetConversation() {
        synchronized(lock) {
            runCatching { conversation?.close() }
            conversation = null
            conversationKey = ""
        }
    }

    private fun closeLitertLocked() {
        runCatching { conversation?.close() }
        conversation = null
        conversationKey = ""
        runCatching { engine?.close() }
            .onFailure { Log.w(TAG, "Could not close engine cleanly", it) }
        engine = null
        engineKey = ""
        runCatching { cacheDir.deleteRecursively() }
    }

    private companion object {
        const val TAG = "ChatEngine"
    }
}
