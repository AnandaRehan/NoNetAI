package com.ehan.nonetai.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ehan.nonetai.NonetaiApp
import com.ehan.nonetai.data.db.ConversationEntity
import com.ehan.nonetai.data.db.DocumentEntity
import com.ehan.nonetai.data.db.MessageEntity
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.ModelCatalog
import com.ehan.nonetai.data.settings.AppSettings
import com.ehan.nonetai.llm.ChatEngine
import com.ehan.nonetai.llm.GenerationController
import com.ehan.nonetai.llm.GenerationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ChatRole { USER, MODEL }

data class UiMessage(
    val id: Long,
    val role: ChatRole,
    val content: String,
    val createdAt: Long,
)

data class ChatUiState(
    val conversations: List<ConversationEntity> = emptyList(),
    val activeConversationId: Long? = null,
    val messages: List<UiMessage> = emptyList(),
    val streamingText: String? = null,
    val generating: Boolean = false,
    val preparingModel: Boolean = false,
    val preparingDetail: String? = null,
    val input: String = "",
    val settings: AppSettings = AppSettings(),
    val model: AiModel? = null,
    val modelReady: Boolean = false,
    val deviceSupported: Boolean = true,
    val documents: List<DocumentEntity> = emptyList(),
    val documentId: Long? = null,
    val documentName: String? = null,
    val error: String? = null,
    /** One-shot event: the latest answer that should be read aloud by TTS. */
    val speakText: String? = null,
) {
    val activeTitle: String
        get() = conversations.firstOrNull { it.id == activeConversationId }?.title ?: "Chat baru"
}

class ChatViewModel(private val app: NonetaiApp) : ViewModel() {
    private val dao = app.container.database.chatDao()
    private val documentDao = app.container.database.documentDao()
    private val documentsRepo = app.container.documents
    private val settingsRepo = app.container.settings
    private val modelsRepo = app.container.models
    private val chatEngine = app.container.chatEngine

    private val _uiState = MutableStateFlow(
        ChatUiState(deviceSupported = chatEngine.isSupportedAbi()),
    )
    val uiState = _uiState.asStateFlow()

    private val activeConversationId = MutableStateFlow<Long?>(null)
    private var generationJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepo.settings.collect { settings ->
                val selected = modelsRepo.byId(settings.selectedModelId)
                val model = selected ?: ModelCatalog.recommendedFor(app)
                if (selected == null) {
                    settingsRepo.setSelectedModelId(model.id)
                }
                _uiState.update {
                    it.copy(
                        settings = settings,
                        model = model,
                        modelReady = modelsRepo.isDownloaded(model),
                    )
                }
            }
        }

        viewModelScope.launch {
            var restored = false
            dao.observeConversations().collect { conversations ->
                _uiState.update { state ->
                    val activeId = state.activeConversationId
                    val active = conversations.firstOrNull { it.id == activeId }
                    val documentId = if (activeId == null) {
                        state.documentId
                    } else {
                        // Keep the current choice while the newly created conversation has
                        // not reached this Flow yet.
                        active?.documentId ?: state.documentId
                    }
                    state.copy(
                        conversations = conversations,
                        documentId = documentId,
                        documentName = state.documents.firstOrNull { it.id == documentId }?.name,
                    )
                }
                if (!restored) {
                    restored = true
                    val latest = conversations.firstOrNull()
                    if (latest != null && activeConversationId.value == null) {
                        activeConversationId.value = latest.id
                    }
                }
            }
        }

        viewModelScope.launch {
            activeConversationId.collect { id ->
                _uiState.update { state ->
                    val conversation = state.conversations.firstOrNull { it.id == id }
                    val documentId = if (id == null) {
                        state.documentId
                    } else {
                        conversation?.documentId ?: state.documentId
                    }
                    state.copy(
                        activeConversationId = id,
                        documentId = documentId,
                        documentName = state.documents.firstOrNull { it.id == documentId }?.name,
                    )
                }
            }
        }

        viewModelScope.launch {
            documentDao.observeDocuments().collect { documents ->
                _uiState.update { state ->
                    val attachedId = state.documentId?.takeIf { id ->
                        documents.any { it.id == id }
                    }
                    state.copy(
                        documents = documents,
                        documentId = attachedId,
                        documentName = documents.firstOrNull { it.id == attachedId }?.name,
                    )
                }
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        viewModelScope.launch {
            activeConversationId
                .flatMapLatest { id ->
                    if (id == null) flowOf(emptyList()) else dao.observeMessages(id)
                }
                .collect { rows ->
                    _uiState.update {
                        it.copy(
                            messages = rows.map { row ->
                                UiMessage(
                                    id = row.id,
                                    role = if (row.role == "user") ChatRole.USER else ChatRole.MODEL,
                                    content = row.content,
                                    createdAt = row.createdAt,
                                )
                            },
                        )
                    }
                }
        }
    }

    /** Call when the screen becomes visible again (e.g. back from the model manager). */
    fun refreshModelState() {
        val current = _uiState.value
        val model = modelsRepo.byId(current.settings.selectedModelId)
            ?: ModelCatalog.recommendedFor(app)
        _uiState.update {
            it.copy(model = model, modelReady = modelsRepo.isDownloaded(model))
        }
    }

    fun updateInput(value: String) {
        _uiState.update { it.copy(input = value) }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(error = message) }
    }

    fun consumeSpeakText() {
        _uiState.update { it.copy(speakText = null) }
    }

    fun newChat() {
        if (generationJob?.isActive == true) stopGenerating()
        chatEngine.releaseConversation()
        activeConversationId.value = null
        _uiState.update {
            it.copy(
                streamingText = null,
                preparingModel = false, preparingDetail = null,
                error = null,
                documentId = null,
                documentName = null,
            )
        }
    }

    /**
     * Attaches, changes, or removes ([documentId] = null) the document searched for this
     * chat. Existing conversations keep the choice in Room.
     */
    fun attachDocument(documentId: Long?) {
        if (generationJob?.isActive == true) return
        chatEngine.releaseConversation()
        val activeId = _uiState.value.activeConversationId
        _uiState.update { state ->
            val name = state.documents.firstOrNull { it.id == documentId }?.name
            state.copy(documentId = documentId, documentName = name)
        }
        if (activeId != null) {
            viewModelScope.launch { dao.updateConversationDocument(activeId, documentId) }
        }
    }

    fun selectConversation(id: Long) {
        if (id == activeConversationId.value) return
        if (generationJob?.isActive == true) stopGenerating()
        chatEngine.releaseConversation()
        _uiState.update { state ->
            val conversation = state.conversations.firstOrNull { it.id == id }
            val documentId = conversation?.documentId
            state.copy(
                activeConversationId = id,
                documentId = documentId,
                documentName = state.documents.firstOrNull { it.id == documentId }?.name,
                streamingText = null,
                preparingModel = false, preparingDetail = null,
                error = null,
            )
        }
        activeConversationId.value = id
    }

    fun deleteConversation(id: Long) {
        viewModelScope.launch {
            if (activeConversationId.value == id) {
                if (generationJob?.isActive == true) stopGenerating()
                chatEngine.releaseConversation()
                activeConversationId.value = null
                _uiState.update {
                    it.copy(
                        streamingText = null,
                        preparingModel = false, preparingDetail = null,
                        documentId = null,
                        documentName = null,
                    )
                }
            }
            dao.deleteConversation(id)
        }
    }

    fun send() {
        val snapshot = _uiState.value
        if (snapshot.generating) return
        val text = snapshot.input.trim()
        if (text.isEmpty()) return

        val model = snapshot.model ?: return
        if (!modelsRepo.isDownloaded(model)) {
            _uiState.update {
                it.copy(error = "Model \"${model.displayName}\" belum diunduh. Buka menu Model AI untuk mengunduhnya.")
            }
            return
        }
        if (!chatEngine.isSupportedAbi()) {
            _uiState.update {
                it.copy(error = "HP ini belum didukung. Mesin AI lokal butuh perangkat Android 64-bit (arm64).")
            }
            return
        }

        _uiState.update {
            it.copy(
                input = "",
                error = null,
                generating = true,
                preparingModel = true,
                preparingDetail = "Menyiapkan mesin AI…",
                streamingText = null,
            )
        }

        GenerationController.begin { stopGenerating() }
        GenerationService.start(app, model.displayName)

        generationJob = viewModelScope.launch {
            var conversationId: Long? = snapshot.activeConversationId
            var partial = ""
            try {
                val existingId = conversationId
                val id = existingId ?: createConversation(text, snapshot.documentId)
                conversationId = id
                if (existingId == null) {
                    activeConversationId.value = id
                }

                // Read the history from Room instead of the UI state: after switching
                // conversations the UI may not have rendered the new list yet.
                val history = if (existingId != null) {
                    dao.messagesOf(id).map { message ->
                        ChatEngine.Turn(
                            role = message.role,
                            content = message.content,
                        )
                    }
                } else {
                    emptyList()
                }

                val now = System.currentTimeMillis()
                dao.insertMessage(
                    MessageEntity(
                        conversationId = id,
                        role = "user",
                        content = text,
                        createdAt = now,
                    ),
                )
                dao.touchConversation(id, now)

                val documentContext = snapshot.documentId?.let { documentId ->
                    buildDocumentContext(documentId, snapshot.documentName, text)
                }

                // Read again right before generation: a persona saved on the settings screen
                // must apply even when the UI state has not re-collected the DataStore flow yet.
                val latestSettings = settingsRepo.settings.first()

                val answer = chatEngine.streamAnswer(
                    model = model,
                    modelFile = modelsRepo.fileFor(model),
                    conversationId = id,
                    history = history,
                    prompt = text,
                    documentId = snapshot.documentId,
                    documentContext = documentContext,
                    systemPrompt = latestSettings.systemPrompt,
                    temperature = latestSettings.temperature,
                    preferGpu = latestSettings.preferGpu,
                    onPrepareStage = { stage ->
                        val detail = when (stage) {
                            ChatEngine.PrepareStage.LOADING_MODEL ->
                                "Memuat ${model.displayName} ke RAM…"
                            ChatEngine.PrepareStage.PREPARING_CONVERSATION ->
                                "Menyiapkan percakapan…"
                            ChatEngine.PrepareStage.WAITING_FIRST_TOKEN ->
                                "Memproses pesan pertama…"
                        }
                        if (_uiState.value.activeConversationId == id) {
                            _uiState.update { it.copy(preparingDetail = detail) }
                        }
                    },
                    onChunk = { textSoFar ->
                        partial = textSoFar
                        if (_uiState.value.activeConversationId == id) {
                            _uiState.update {
                                it.copy(preparingModel = false, preparingDetail = null, streamingText = textSoFar)
                            }
                        }
                    },
                )
                withContext(NonCancellable) {
                    persistAnswer(id, answer, interrupted = false)
                }
                if (answer.isNotBlank() && _uiState.value.settings.speakReplies) {
                    _uiState.update { it.copy(speakText = answer) }
                }
            } catch (e: CancellationException) {
                val id = conversationId
                if (id != null) {
                    withContext(NonCancellable) { persistAnswer(id, partial, interrupted = true) }
                }
                throw e
            } catch (t: Throwable) {
                val id = conversationId
                if (id != null && partial.isNotBlank()) {
                    withContext(NonCancellable) { persistAnswer(id, partial, interrupted = true) }
                }
                if (_uiState.value.activeConversationId == conversationId) {
                    _uiState.update { it.copy(error = friendlyMessage(t)) }
                }
            } finally {
                _uiState.update {
                    it.copy(generating = false, preparingModel = false, preparingDetail = null, streamingText = null)
                }
                GenerationController.end()
                GenerationService.stop(app)
                generationJob = null
            }
        }
    }

    override fun onCleared() {
        GenerationController.end()
        GenerationService.stop(app)
        super.onCleared()
    }

    fun stopGenerating() {
        chatEngine.stop()
        generationJob?.cancel()
        _uiState.update { it.copy(preparingModel = false, preparingDetail = null) }
    }

    private suspend fun buildDocumentContext(
        documentId: Long,
        documentName: String?,
        question: String,
    ): String {
        val retrieval = try {
            documentsRepo.retrieve(documentId, question)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            null
        }
        val name = retrieval?.documentName ?: documentName ?: "dokumen"

        if (retrieval == null || retrieval.snippets.isEmpty()) {
            return "Dokumen \"$name\" terpasang di percakapan ini, tetapi tidak ada bagian " +
                "yang cocok dengan pertanyaan pengguna. Katakan dengan jujur bahwa informasi " +
                "itu tidak ditemukan di dokumen. Jawaban umum boleh diberikan asal jelas " +
                "bukan berasal dari dokumen."
        }

        return buildString {
            append("Kutipan dari dokumen \"").append(name).append("\":\n")
            retrieval.snippets.forEachIndexed { index, snippet ->
                append("\n[").append(index + 1).append("] ").append(snippet).append('\n')
            }
            append("\nGunakan kutipan di atas untuk menjawab. Kalau jawabannya ada di kutipan, ")
            append("jawab berdasarkan kutipan itu. Kalau tidak ada, katakan bahwa informasi ")
            append("tersebut tidak ditemukan di dokumen, lalu boleh beri jawaban umum yang ")
            append("jelas bukan dari dokumen.")
        }
    }

    private suspend fun createConversation(firstMessage: String, documentId: Long?): Long {
        val now = System.currentTimeMillis()
        val title = firstMessage
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(60)
            .ifBlank { "Chat baru" }
        return dao.insertConversation(
            ConversationEntity(
                title = title,
                createdAt = now,
                updatedAt = now,
                documentId = documentId,
            ),
        )
    }

    private suspend fun persistAnswer(conversationId: Long, text: String, interrupted: Boolean) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && !interrupted) return
        val content = when {
            trimmed.isEmpty() -> "_(dihentikan)_"
            interrupted -> "$trimmed\n\n_(dihentikan)_"
            else -> trimmed
        }
        val now = System.currentTimeMillis()
        // Best effort: the conversation may have been deleted while the answer was streaming.
        runCatching {
            dao.insertMessage(
                MessageEntity(
                    conversationId = conversationId,
                    role = "model",
                    content = content,
                    createdAt = now,
                ),
            )
            dao.touchConversation(conversationId, now)
        }
    }

    private fun friendlyMessage(t: Throwable): String = when (t) {
        is ChatEngine.UnsupportedDeviceException -> t.message ?: "HP ini belum didukung."
        is ChatEngine.ModelNotReadyException -> t.message ?: "Model belum siap."
        is ChatEngine.EngineLoadException -> t.message ?: "Gagal memuat model."
        is ChatEngine.GenerationException -> t.message ?: "Gagal menjalankan model."
        is OutOfMemoryError -> "RAM tidak cukup untuk memuat model. Tutup aplikasi lain atau pakai model yang lebih kecil."
        else -> "Terjadi kesalahan: ${t.message ?: t.javaClass.simpleName}"
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ChatViewModel(this[APPLICATION_KEY] as NonetaiApp)
            }
        }
    }
}
