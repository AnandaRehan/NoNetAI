package com.ehan.nonetai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ehan.nonetai.NonetaiApp
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.ModelCatalog
import com.ehan.nonetai.data.settings.AppSettings
import com.ehan.nonetai.data.settings.DEFAULT_SYSTEM_PROMPT
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val model: AiModel? = null,
)

class SettingsViewModel(private val app: NonetaiApp) : ViewModel() {
    private val settingsRepo = app.container.settings
    private val modelsRepo = app.container.models

    val uiState = settingsRepo.settings
        .map { settings ->
            SettingsUiState(
                settings = settings,
                model = modelsRepo.byId(settings.selectedModelId)
                    ?: ModelCatalog.recommendedFor(app),
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SettingsUiState(),
        )

    fun savePrompt(prompt: String) {
        // Application scope keeps the write alive if the user immediately goes back.
        app.container.appScope.launch { settingsRepo.setSystemPrompt(prompt.trim()) }
    }

    fun resetPrompt() {
        app.container.appScope.launch { settingsRepo.setSystemPrompt(DEFAULT_SYSTEM_PROMPT) }
    }

    fun setTemperature(value: Float) {
        viewModelScope.launch { settingsRepo.setTemperature(value) }
    }

    fun setPreferGpu(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setPreferGpu(enabled) }
    }

    fun setSpeakReplies(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setSpeakReplies(enabled) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(this[APPLICATION_KEY] as NonetaiApp)
            }
        }
    }
}
