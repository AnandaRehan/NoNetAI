package com.ehan.nonetai.ui.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ehan.nonetai.NonetaiApp
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.DownloadState
import com.ehan.nonetai.data.model.ModelCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ModelTransfer {
    val modelId: String
    val bytes: Long
    val total: Long

    data class Importing(
        override val modelId: String,
        override val bytes: Long,
        override val total: Long,
        /** Used while importing a new, not-yet-registered model file. */
        val label: String? = null,
    ) : ModelTransfer

    data class Exporting(
        override val modelId: String,
        override val bytes: Long,
        override val total: Long,
    ) : ModelTransfer
}

data class ModelsUiState(
    val models: List<AiModel> = emptyList(),
    val selectedId: String = "",
    val recommendedId: String = "",
    val ramGb: Double = 0.0,
    val freeSpaceBytes: Long = -1,
    val downloads: Map<String, DownloadState> = emptyMap(),
    val transfer: ModelTransfer? = null,
    val message: String? = null,
    val deviceSupported: Boolean = true,
    val error: String? = null,
) {
    val anyDownloading: Boolean
        get() = transfer != null ||
            downloads.values.any { it is DownloadState.Downloading || it is DownloadState.Verifying }
}

class ModelsViewModel(private val app: NonetaiApp) : ViewModel() {
    private val settingsRepo = app.container.settings
    private val modelsRepo = app.container.models
    private val recommended = ModelCatalog.recommendedFor(app)

    private val initialModels = modelsRepo.allModels()
    private val _uiState = MutableStateFlow(
        ModelsUiState(
            models = initialModels,
            selectedId = recommended.id,
            recommendedId = recommended.id,
            ramGb = ModelCatalog.totalRamGb(app),
            freeSpaceBytes = modelsRepo.freeSpaceBytes(),
            downloads = initialModels.associate { model ->
                model.id to if (modelsRepo.isDownloaded(model)) DownloadState.Ready else DownloadState.Idle
            },
            deviceSupported = app.container.chatEngine.isSupportedAbi(),
        ),
    )
    val uiState = _uiState.asStateFlow()

    private var downloadJob: Job? = null
    private var transferJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepo.settings.collect { settings ->
                val selected = modelsRepo.byId(settings.selectedModelId) ?: recommended
                _uiState.update { it.copy(selectedId = selected.id) }
            }
        }
    }

    fun refreshFromDisk() {
        modelsRepo.pruneMissingCustomModels()
        val models = modelsRepo.allModels()
        val current = _uiState.value
        val updated = models.associate { model ->
            val state = current.downloads[model.id]
            model.id to when {
                state is DownloadState.Downloading || state is DownloadState.Verifying -> state
                modelsRepo.isDownloaded(model) -> DownloadState.Ready
                else -> DownloadState.Idle
            }
        }
        val selectedId = current.selectedId
            .takeIf { id -> models.any { it.id == id } }
            ?: recommended.id
        if (selectedId != current.selectedId) {
            viewModelScope.launch { settingsRepo.setSelectedModelId(selectedId) }
        }
        _uiState.update {
            it.copy(
                models = models,
                selectedId = selectedId,
                downloads = updated,
                freeSpaceBytes = modelsRepo.freeSpaceBytes(),
            )
        }
    }

    fun download(model: AiModel) {
        if (downloadJob?.isActive == true || transferJob?.isActive == true) return
        _uiState.update {
            it.copy(
                error = null,
                downloads = it.downloads + (model.id to DownloadState.Downloading(
                    bytes = modelsRepo.partialBytes(model),
                    total = model.sizeBytes,
                )),
            )
        }
        downloadJob = viewModelScope.launch {
            try {
                modelsRepo.download(model) { done, total ->
                    val state = if (total > 0 && done >= total) {
                        DownloadState.Verifying
                    } else {
                        DownloadState.Downloading(done, total)
                    }
                    _uiState.update {
                        it.copy(downloads = it.downloads + (model.id to state))
                    }
                }
                _uiState.update {
                    it.copy(
                        downloads = it.downloads + (model.id to DownloadState.Ready),
                        freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                    )
                }
                val settings = settingsRepo.settings.first()
                val selected = modelsRepo.byId(settings.selectedModelId)
                if (selected == null || !modelsRepo.isDownloaded(selected)) {
                    settingsRepo.setSelectedModelId(model.id)
                }
            } catch (e: CancellationException) {
                _uiState.update {
                    it.copy(
                        downloads = it.downloads + (model.id to DownloadState.Idle),
                        freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                    )
                }
                throw e
            } catch (t: Throwable) {
                val message = t.message ?: "Unduhan gagal. Coba lagi."
                _uiState.update {
                    it.copy(
                        downloads = it.downloads + (model.id to DownloadState.Failed(message)),
                        error = message,
                        freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                    )
                }
            } finally {
                downloadJob = null
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun importModel(model: AiModel, uri: Uri) {
        if (downloadJob?.isActive == true || transferJob?.isActive == true) return

        transferJob = viewModelScope.launch {
            val thisJob = this.coroutineContext[Job]
            _uiState.update {
                it.copy(
                    transfer = ModelTransfer.Importing(model.id, 0, model.sizeBytes),
                    message = null,
                )
            }
            try {
                modelsRepo.importModel(model, uri) { done, total ->
                    if (transferJob == thisJob && thisJob?.isActive == true) {
                        _uiState.update {
                            it.copy(
                                transfer = ModelTransfer.Importing(model.id, done, total),
                            )
                        }
                    }
                }
                if (transferJob != thisJob) return@launch

                _uiState.update { state ->
                    state.copy(
                        downloads = state.downloads + (model.id to DownloadState.Ready),
                        transfer = null,
                        freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                        message = "Model ${model.displayName} berhasil diimpor dari penyimpanan.",
                    )
                }

                val settings = settingsRepo.settings.first()
                val selected = modelsRepo.byId(settings.selectedModelId)
                if (selected == null || !modelsRepo.isDownloaded(selected)) {
                    settingsRepo.setSelectedModelId(model.id)
                    _uiState.update { it.copy(selectedId = model.id) }
                }
            } catch (e: CancellationException) {
                if (transferJob == thisJob) {
                    _uiState.update { it.copy(transfer = null) }
                }
                throw e
            } catch (t: Throwable) {
                if (transferJob == thisJob) {
                    _uiState.update {
                        it.copy(
                            transfer = null,
                            freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                            message = t.message ?: "Gagal mengimpor model.",
                        )
                    }
                }
            } finally {
                if (transferJob == thisJob) transferJob = null
            }
        }
    }

    /** Imports a LiteRT-LM or GGUF file that is not part of the built-in catalog. */
    fun importCustomModel(uri: Uri) {
        if (downloadJob?.isActive == true || transferJob?.isActive == true) return

        transferJob = viewModelScope.launch {
            val thisJob = this.coroutineContext[Job]
            _uiState.update {
                it.copy(
                    transfer = ModelTransfer.Importing(
                        modelId = "",
                        bytes = 0,
                        total = 0,
                        label = "Model baru dari penyimpanan",
                    ),
                    message = null,
                )
            }
            try {
                val model = modelsRepo.importCustomModel(uri) { done, total ->
                    if (transferJob == thisJob && thisJob?.isActive == true) {
                        _uiState.update {
                            it.copy(
                                transfer = ModelTransfer.Importing(
                                    modelId = "",
                                    bytes = done,
                                    total = total,
                                    label = "Model baru dari penyimpanan",
                                ),
                            )
                        }
                    }
                }
                if (transferJob != thisJob) return@launch

                _uiState.update { state ->
                    state.copy(
                        models = modelsRepo.allModels(),
                        downloads = state.downloads + (model.id to DownloadState.Ready),
                        transfer = null,
                        freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                        message = "Model ${model.displayName} berhasil diimpor dan dipilih.",
                    )
                }
                settingsRepo.setSelectedModelId(model.id)
                _uiState.update { it.copy(selectedId = model.id) }
            } catch (e: CancellationException) {
                if (transferJob == thisJob) {
                    _uiState.update { it.copy(transfer = null) }
                }
                throw e
            } catch (t: Throwable) {
                if (transferJob == thisJob) {
                    _uiState.update {
                        it.copy(
                            transfer = null,
                            freeSpaceBytes = modelsRepo.freeSpaceBytes(),
                            message = t.message ?: "Gagal mengimpor model.",
                        )
                    }
                }
            } finally {
                if (transferJob == thisJob) transferJob = null
            }
        }
    }

    fun exportModel(model: AiModel, uri: Uri) {
        if (downloadJob?.isActive == true || transferJob?.isActive == true) return
        if (!modelsRepo.isDownloaded(model)) {
            _uiState.update { it.copy(message = "Model ${model.displayName} belum ada.") }
            return
        }

        transferJob = viewModelScope.launch {
            val thisJob = this.coroutineContext[Job]
            _uiState.update {
                it.copy(
                    transfer = ModelTransfer.Exporting(model.id, 0, model.sizeBytes),
                    message = null,
                )
            }
            try {
                modelsRepo.exportModel(model, uri) { done, total ->
                    if (transferJob == thisJob && thisJob?.isActive == true) {
                        _uiState.update {
                            it.copy(
                                transfer = ModelTransfer.Exporting(model.id, done, total),
                            )
                        }
                    }
                }
                if (transferJob != thisJob) return@launch
                _uiState.update {
                    it.copy(
                        transfer = null,
                        message = "Backup ${model.displayName} berhasil disimpan.",
                    )
                }
            } catch (e: CancellationException) {
                if (transferJob == thisJob) {
                    _uiState.update { it.copy(transfer = null) }
                }
                throw e
            } catch (t: Throwable) {
                if (transferJob == thisJob) {
                    _uiState.update {
                        it.copy(
                            transfer = null,
                            message = t.message ?: "Gagal mengekspor model.",
                        )
                    }
                }
            } finally {
                if (transferJob == thisJob) transferJob = null
            }
        }
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        _uiState.update { it.copy(transfer = null) }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    fun delete(model: AiModel) {
        val snapshot = _uiState.value
        val current = snapshot.downloads[model.id]
        if (transferJob?.isActive == true) return
        if (downloadJob?.isActive == true &&
            (current is DownloadState.Downloading || current is DownloadState.Verifying)
        ) {
            return
        }
        modelsRepo.delete(model)
        if (model.isCustom) modelsRepo.removeCustomModel(model.id)

        val models = modelsRepo.allModels()
        val downloads = models.associate { item ->
            item.id to when {
                item.id == model.id -> DownloadState.Idle
                snapshot.downloads[item.id] != null -> snapshot.downloads.getValue(item.id)
                modelsRepo.isDownloaded(item) -> DownloadState.Ready
                else -> DownloadState.Idle
            }
        }
        val selectedId = snapshot.selectedId
            .takeIf { id -> id != model.id && models.any { it.id == id } }
            ?: recommended.id
        if (selectedId != snapshot.selectedId) {
            viewModelScope.launch { settingsRepo.setSelectedModelId(selectedId) }
        }
        _uiState.update {
            it.copy(
                models = models,
                selectedId = selectedId,
                downloads = downloads,
                freeSpaceBytes = modelsRepo.freeSpaceBytes(),
            )
        }
    }

    fun selectModel(model: AiModel) {
        viewModelScope.launch { settingsRepo.setSelectedModelId(model.id) }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ModelsViewModel(this[APPLICATION_KEY] as NonetaiApp)
            }
        }
    }
}
