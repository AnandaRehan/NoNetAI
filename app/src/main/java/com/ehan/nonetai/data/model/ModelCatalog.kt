package com.ehan.nonetai.data.model

import android.app.ActivityManager
import android.content.Context

/** Container/inference format of a model file. */
enum class ModelFormat(val extension: String) {
    LITERTLM("litertlm"),
    GGUF("gguf"),
}

/** Prompt format used by a GGUF model. Chosen from its metadata when importing. */
enum class GgufChatFormat {
    CHATML,
    LLAMA3,
    GEMMA,
    LLAMA2,
    MISTRAL,
    PHI3,
}

/**
 * A model that can be downloaded once and then used fully offline.
 *
 * All files come from the public Hugging Face `litert-community` organization, so no
 * Hugging Face account or token is needed in the app.
 */
data class AiModel(
    val id: String,
    val displayName: String,
    val tagline: String,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
    val minRamGb: Int,
    val license: String,
    /** Qwen3 models think by default; chat should use the fast, non-thinking mode. */
    val disableThinking: Boolean = false,
    /** Container format; built-in catalog files are LiteRT-LM. */
    val format: ModelFormat = ModelFormat.LITERTLM,
    /** GGUF architecture from `general.architecture`, e.g. `qwen3` or `llama`. */
    val architecture: String? = null,
    /** Prompt format detected from the GGUF chat template. */
    val chatFormat: GgufChatFormat? = null,
    /** True for a file the user imported from storage instead of the built-in catalog. */
    val isCustom: Boolean = false,
)

object ModelCatalog {
    private const val BASE = "https://huggingface.co/litert-community"

    val qwen06 = AiModel(
        id = "qwen3-0.6b",
        displayName = "Qwen3 0.6B",
        tagline = "Ringan & cepat",
        description = "Paling kecil dan paling cepat. Cocok untuk HP RAM 4–6 GB. " +
            "Cocok untuk obrolan santai, tapi kualitas jawabannya paling sederhana.",
        fileName = "Qwen3-0.6B.litertlm",
        downloadUrl = "$BASE/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm?download=true",
        sizeBytes = 613_722_264L,
        sha256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108",
        minRamGb = 4,
        license = "Apache 2.0",
        disableThinking = true,
    )

    val qwen17 = AiModel(
        id = "qwen3-1.7b",
        displayName = "Qwen3 1.7B",
        tagline = "Seimbang",
        description = "Keseimbangan terbaik antara kualitas dan kecepatan untuk sebagian besar HP. " +
            "Butuh RAM sekitar 6 GB. Rekomendasi default.",
        fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
        downloadUrl = "$BASE/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm?download=true",
        sizeBytes = 977_184_032L,
        sha256 = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
        minRamGb = 6,
        license = "Apache 2.0",
        disableThinking = true,
    )

    val gemma4 = AiModel(
        id = "gemma-4-e2b",
        displayName = "Gemma 4 E2B",
        tagline = "Kualitas terbaik",
        description = "Model terbaru dari Google. Jawaban paling pintar, termasuk Bahasa Indonesia. " +
            "Butuh ruang 2,6 GB dan RAM 8 GB ke atas.",
        fileName = "gemma-4-E2B-it.litertlm",
        downloadUrl = "$BASE/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm?download=true",
        sizeBytes = 2_588_147_712L,
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
        minRamGb = 8,
        license = "Gemma Terms of Use",
    )

    val all: List<AiModel> = listOf(qwen06, qwen17, gemma4)

    fun byId(id: String?): AiModel? = all.firstOrNull { it.id == id }

    /**
     * Picks the best model for the current device. RAM is measured with
     * [ActivityManager.MemoryInfo.totalMem], which is slightly below the marketed size
     * (an 8 GB phone reports ~7.3 GB).
     */
    fun recommendedFor(context: Context): AiModel {
        val ramGb = totalRamGb(context)
        return when {
            ramGb >= 7.0 -> gemma4
            ramGb >= 5.0 -> qwen17
            else -> qwen06
        }
    }

    fun totalRamGb(context: Context): Double {
        val am = context.getSystemService(ActivityManager::class.java) ?: return 0.0
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024.0 * 1024.0 * 1024.0)
    }
}
