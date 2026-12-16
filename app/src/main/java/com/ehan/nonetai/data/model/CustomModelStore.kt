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
                val format = parseFormat(
                    raw = item.optString("format").takeIf { it.isNotBlank() },
                    fileName = fileName,
                )
                val architecture = item.optString("architecture")
                    .takeIf { it.isNotBlank() }
                val chatFormat = item.optString("chatFormat")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { GgufChatFormat.valueOf(raw) }.getOrNull() }
                add(
                    AiModel(
                        id = id,
                        displayName = displayName,
                        tagline = if (format == ModelFormat.GGUF) "Model GGUF" else "Model impor",
                        description = if (format == ModelFormat.GGUF) {
                            "Model GGUF yang dijalankan dengan llama.cpp di HP. " +
                                "Kualitas dan kompatibilitas tergantung file yang dipilih."
                        } else {
                            "Model LiteRT-LM yang diimpor dari penyimpanan HP. " +
                                "Kualitas dan kompatibilitas tergantung file yang dipilih."
                        },
                        fileName = fileName,
                        downloadUrl = "",
                        sizeBytes = size,
                        sha256 = item.optString("sha256").takeIf { it.isNotBlank() },
                        minRamGb = 0,
                        license = "File pengguna",
                        disableThinking = item.optBoolean("disableThinking", false),
                        format = format,
                        architecture = architecture,
                        chatFormat = chatFormat,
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
                    put("format", model.format.name)
                    model.architecture?.let { put("architecture", it) }
                    model.chatFormat?.let { put("chatFormat", it.name) }
                    model.sha256?.let { put("sha256", it) }
                },
            )
        }
        prefs.edit().putString(KEY_MODELS, array.toString()).apply()
    }

    private fun parseFormat(raw: String?, fileName: String): ModelFormat {
        raw?.let { value ->
            runCatching { ModelFormat.valueOf(value) }.getOrNull()?.let { return it }
        }
        // Entries written before GGUF support existed have no format field.
        return if (fileName.endsWith(".gguf", ignoreCase = true)) {
            ModelFormat.GGUF
        } else {
            ModelFormat.LITERTLM
        }
    }

    private companion object {
        const val PREFS_NAME = "custom_models"
        const val KEY_MODELS = "models"
    }
}
