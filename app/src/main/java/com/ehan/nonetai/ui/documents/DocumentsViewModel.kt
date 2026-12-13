package com.ehan.nonetai.ui.documents

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ehan.nonetai.NonetaiApp
import com.ehan.nonetai.data.db.DocumentEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DocumentsUiState(
    val documents: List<DocumentEntity> = emptyList(),
    val importing: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

class DocumentsViewModel(private val app: NonetaiApp) : ViewModel() {
    private val dao = app.container.database.documentDao()
    private val repository = app.container.documents

    private val _uiState = MutableStateFlow(DocumentsUiState())
    val uiState = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            dao.observeDocuments().collect { documents ->
                _uiState.update { it.copy(documents = documents) }
            }
        }
    }

    fun importDocument(uri: Uri) {
        if (_uiState.value.importing) return
        _uiState.update { it.copy(importing = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                val imported = repository.importDocument(uri)
                val note = if (imported.truncated) {
                    " Dokumen dipotong karena sangat panjang."
                } else {
                    ""
                }
                _uiState.update {
                    it.copy(
                        message = "\"${imported.name}\" siap dipakai: " +
                            "${imported.chunkCount} potongan teks.$note Buka chat, tekan " +
                            "ikon lampiran, lalu pilih dokumen ini.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(error = t.message ?: "Dokumen gagal diimpor.")
                }
            } finally {
                _uiState.update { it.copy(importing = false) }
            }
        }
    }

    fun delete(document: DocumentEntity) {
        viewModelScope.launch {
            runCatching { repository.delete(document.id) }
                .onSuccess {
                    _uiState.update { it.copy(message = "\"${document.name}\" dihapus.") }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(error = "Gagal menghapus dokumen: ${error.message ?: "tidak diketahui"}")
                    }
                }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                DocumentsViewModel(this[APPLICATION_KEY] as NonetaiApp)
            }
        }
    }
}
