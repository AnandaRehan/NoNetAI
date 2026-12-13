package com.ehan.nonetai.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class AppSettings(
    /** Empty means "not chosen yet"; the UI falls back to the RAM-based recommendation. */
    val selectedModelId: String = "",
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val temperature: Float = 0.8f,
    val preferGpu: Boolean = false,
    val speakReplies: Boolean = false,
)

const val DEFAULT_SYSTEM_PROMPT =
    "Kamu adalah NoNet AI, asisten AI yang berjalan sepenuhnya offline di HP pengguna. " +
        "Jawab dengan jelas, ramah, dan langsung ke inti dalam Bahasa Indonesia. " +
        "Kamu tidak punya akses internet dan tidak bisa membuka link. " +
        "Jika tidak tahu jawabannya, katakan dengan jujur. " +
        "Gunakan teks biasa yang rapi; hindari format markdown seperti ** atau ##. " +
        "Kalau perlu menulis kode, gunakan blok kode dengan tiga backtick."

class SettingsRepository(private val context: Context) {
    private val dataStore = context.settingsDataStore

    private object Keys {
        val selectedModelId = stringPreferencesKey("selected_model_id")
        val systemPrompt = stringPreferencesKey("system_prompt")
        val temperature = floatPreferencesKey("temperature")
        val preferGpu = booleanPreferencesKey("prefer_gpu")
        val speakReplies = booleanPreferencesKey("speak_replies")
    }

    val settings: Flow<AppSettings> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs ->
            AppSettings(
                selectedModelId = prefs[Keys.selectedModelId] ?: "",
                systemPrompt = prefs[Keys.systemPrompt] ?: DEFAULT_SYSTEM_PROMPT,
                temperature = prefs[Keys.temperature] ?: 0.8f,
                preferGpu = prefs[Keys.preferGpu] ?: false,
                speakReplies = prefs[Keys.speakReplies] ?: false,
            )
        }

    suspend fun setSelectedModelId(id: String) = dataStore.edit { it[Keys.selectedModelId] = id }

    suspend fun setSystemPrompt(prompt: String) = dataStore.edit {
        it[Keys.systemPrompt] = prompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
    }

    suspend fun setTemperature(value: Float) = dataStore.edit {
        it[Keys.temperature] = value.coerceIn(0f, 1.5f)
    }

    suspend fun setPreferGpu(enabled: Boolean) = dataStore.edit { it[Keys.preferGpu] = enabled }

    suspend fun setSpeakReplies(enabled: Boolean) = dataStore.edit {
        it[Keys.speakReplies] = enabled
    }
}
