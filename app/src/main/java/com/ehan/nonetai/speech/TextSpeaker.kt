package com.ehan.nonetai.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/**
 * Reads answers with the system text-to-speech engine. Android TTS works offline once the
 * Indonesian voice data is installed; nothing is sent to a server.
 *
 * The engine is created lazily on the first [speak] call, so simply opening the chat does
 * not trigger TTS initialization or errors on devices without a speech engine.
 */
class TextSpeaker(context: Context, private val onError: (String) -> Unit) {
    private val appContext = context.applicationContext
    private var engine: TextToSpeech? = null
    private var initializing = false
    private var ready = false
    private var pending: String? = null

    fun speak(text: String) {
        val cleaned = cleanForSpeech(text)
        if (cleaned.isBlank()) return
        pending = cleaned
        if (ready) {
            engine?.let { tts ->
                pending = null
                speakNow(tts, cleaned)
            }
        } else {
            ensureInitialized()
        }
    }

    fun stop() {
        pending = null
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        pending = null
        ready = false
        initializing = false
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
    }

    private fun ensureInitialized() {
        if (initializing || engine != null) return
        initializing = true
        val created = runCatching { TextToSpeech(appContext, ::onInitialized) }
            .getOrElse { error ->
                initializing = false
                failPending(
                    "Mesin suara tidak bisa disiapkan: " +
                        (error.message ?: error.javaClass.simpleName),
                )
                return
            }
        engine = created
    }

    private fun onInitialized(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            resetFailedEngine()
            failPending(
                "Mesin suara tidak bisa disiapkan. Coba pasang suara Bahasa Indonesia " +
                    "di pengaturan HP.",
            )
            return
        }
        val tts = engine
        if (tts == null) {
            initializing = false
            failPending("Mesin suara tidak siap. Coba lagi.")
            return
        }
        val indonesian = tts.setLanguage(Locale.forLanguageTag("id-ID"))
        if (indonesian == TextToSpeech.LANG_MISSING_DATA ||
            indonesian == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            val fallback = tts.setLanguage(Locale.getDefault())
            if (fallback == TextToSpeech.LANG_MISSING_DATA ||
                fallback == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                onError(
                    "Suara Bahasa Indonesia belum terpasang, jadi gua pakai suara default. " +
                        "Buka Pengaturan Android → Bahasa & input → Output teks-ke-suara " +
                        "untuk mengunduh suaranya.",
                )
            }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = Unit

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onError("Gagal membacakan jawaban. Coba lagi.")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                onError("Gagal membacakan jawaban (kode $errorCode).")
            }
        })
        ready = true
        initializing = false
        pending?.let { text ->
            pending = null
            speakNow(tts, text)
        }
    }

    /** Drops a broken engine so the next [speak] can try to initialize again. */
    private fun resetFailedEngine() {
        initializing = false
        ready = false
        runCatching { engine?.shutdown() }
        engine = null
    }

    /** Reports an initialization failure only if the user actually asked to speak. */
    private fun failPending(message: String) {
        val hadPending = pending != null
        pending = null
        if (hadPending) onError(message)
    }

    private fun speakNow(tts: TextToSpeech, text: String) {
        runCatching {
            tts.stop()
            val max = TextToSpeech.getMaxSpeechInputLength().coerceAtMost(4_000)
            splitForSpeech(text, max).forEachIndexed { index, part ->
                val queue = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                tts.speak(part, queue, null, "nonetai-answer-$index")
            }
        }.onFailure {
            onError("Gagal membacakan jawaban: ${it.message ?: it.javaClass.simpleName}")
        }
    }

    private fun cleanForSpeech(text: String): String = text
        // Code is easier to read on screen than to listen to.
        .replace(Regex("```[\\s\\S]*?```"), " Ada contoh kode di jawaban. ")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("!\\[(.*?)]\\(.*?\\)"), "$1")
        .replace(Regex("\\[(.*?)]\\(.*?\\)"), "$1")
        .replace(Regex("https?://\\S+"), " tautan ")
        .replace(Regex("[*_#>]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Splits long answers on sentence boundaries so TTS does not cut words off. */
    private fun splitForSpeech(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val parts = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + max).coerceAtMost(text.length)
            if (end < text.length) {
                val breakAt = maxOf(
                    text.lastIndexOf('.', end),
                    text.lastIndexOf('?', end),
                    text.lastIndexOf('!', end),
                    text.lastIndexOf('\n', end),
                )
                if (breakAt > start + max / 3) end = breakAt + 1
            }
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) parts += part
            start = end
        }
        return parts
    }
}

@Composable
fun rememberTextSpeaker(onError: (String) -> Unit): TextSpeaker {
    val context = LocalContext.current
    val currentError by rememberUpdatedState(onError)
    val speaker = remember {
        TextSpeaker(context) { message -> currentError(message) }
    }
    DisposableEffect(speaker) {
        onDispose { speaker.shutdown() }
    }
    return speaker
}
