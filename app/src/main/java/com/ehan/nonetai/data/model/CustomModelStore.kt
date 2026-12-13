package com.ehan.nonetai.data.model

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists metadata for model files the user imported themselves.
 *
 * The files stay in the same private model folder as the catalog downloads. Only the small
 * metadata list is stored in preferences, so an app update keeps both the files and the list.
 */
class CustomModelStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _models = MutableStateFlow(load())
    val models: StateFlow<List<AiModel>> = _models.asStateFlow()

    fun snapshot(): List<AiModel> = _models.value

    @Synchronized
    fun add(model: AiModel) {
        val current = _models.value
        val index = current.indexOfFirst { it.id == model.id }
        val updated = if (index >= 0) {
            current.toMutableList().apply { set(index, model) }
        } else {
            current + model
        }
        _models.value = updated
        persist(updated)
    }

    @Synchronized
    fun remove(id: String) {
        val current = _models.value
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return
        _models.value = updated
        persist(updated)
    }

    private fun load(): List<AiModel> {
        val raw = prefs.getString(KEY_MODELS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                val fileName = item.optString("fileName")
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .takeIf { it.isNotBlank() } ?: continue
                val size = item.optLong("sizeBytes", 0L)
                if (size <= 0L) continue
                val displayName = item.optString("displayName")
                    .takeIf { it.isNotBlank() }
                    ?: fileName.substringBeforeLast('.', fileName)
                add(
                    AiModel(
                        id = id,
                        displayName = displayName,
                        tagline = "Model impor",
                        description = "Model LiteRT-LM yang diimpor dari penyimpanan HP. " +
                            "Kualitas dan kompatibilitas tergantung file yang dipilih.",
                        fileName = fileName,
                        downloadUrl = "",
                        sizeBytes = size,
                        sha256 = item.optString("sha256").takeIf { it.isNotBlank() },
                        minRamGb = 0,
                        license = "File pengguna",
                        disableThinking = item.optBoolean("disableThinking", false),
                        isCustom = true,
                    ),
                )
            }
        }
    }

    private fun persist(models: List<AiModel>) {
        val array = JSONArray()
        for (model in models) {
            array.put(
                JSONObject().apply {
                    put("id", model.id)
                    put("displayName", model.displayName)
                    put("fileName", model.fileName)
                    put("sizeBytes", model.sizeBytes)
                    put("disableThinking", model.disableThinking)
                    model.sha256?.let { put("sha256", it) }
                },
            )
        }
        prefs.edit().putString(KEY_MODELS, array.toString()).apply()
    }

    private companion object {
        const val PREFS_NAME = "custom_models"
        const val KEY_MODELS = "models"
    }
}
