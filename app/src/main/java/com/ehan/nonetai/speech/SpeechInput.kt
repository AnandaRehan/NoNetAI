package com.ehan.nonetai.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Offline speech-to-text built on Android's [SpeechRecognizer].
 *
 * Only the on-device recognizer is used (Android 12+). The regular recognizer may send
 * audio to Google even when [RecognizerIntent.EXTRA_PREFER_OFFLINE] is set, which would
 * break the app's "nothing leaves the device" promise. On devices without on-device
 * recognition the mic button shows a short explanation instead.
 */
class SpeechInputController(
    context: Context,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    /**
     * True while we wait for the final result after the user pressed stop. Errors that
     * arrive because of our own stop/cancel should not be shown as failures.
     */
    private var stopping = false

    val isAvailable: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)

    fun start() {
        if (listening) return
        stopping = false
        if (!isAvailable) {
            onError(
                "Input suara offline butuh Android 12+ dengan pengenalan suara on-device " +
                    "(biasanya dari aplikasi Google). Di HP ini fitur itu belum tersedia.",
            )
            return
        }

        val active = recognizer ?: createRecognizer()
        if (active == null) {
            onError("Pengenalan suara offline tidak bisa dimulai di HP ini.")
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

        setListening(true)
        runCatching { active.startListening(intent) }
            .onFailure { error ->
                setListening(false)
                onError("Gagal memulai mikrofon: ${error.message ?: error.javaClass.simpleName}")
            }
    }

    /** Stops recording but still delivers the text recognized so far. */
    fun stop() {
        if (!listening) return
        stopping = true
        runCatching { recognizer?.stopListening() }
        setListening(false)
    }

    fun cancel() {
        stopping = true
        runCatching { recognizer?.cancel() }
        setListening(false)
    }

    fun destroy() {
        stopping = true
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        listening = false
    }

    private fun createRecognizer(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                null
            }
        }.getOrElse { error ->
            onError("Pengenalan suara offline gagal dimuat: ${error.message ?: "tidak diketahui"}")
            null
        }?.also { created ->
            created.setRecognitionListener(Listener())
            recognizer = created
        }
    }

    private fun setListening(value: Boolean) {
        if (listening == value) return
        listening = value
        onListeningChanged(value)
    }

    private fun finishWithError(error: Int) {
        setListening(false)
        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO ->
                "Mikrofon bermasalah. Coba tutup aplikasi lain yang sedang memakai mikrofon."
            SpeechRecognizer.ERROR_CLIENT ->
                "Pengenalan suara terhenti. Coba lagi."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Izin mikrofon belum diberikan. Buka pengaturan aplikasi untuk mengizinkannya."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Pengenalan suara offline belum siap. Unduh paket bahasa Indonesia di " +
                    "pengaturan Google (Speech Services), lalu coba lagi."
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "Nggak kedengeran. Coba bicara lagi lebih dekat ke mikrofon."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "Pengenalan suara masih sibuk. Tunggu sebentar lalu coba lagi."
            SpeechRecognizer.ERROR_SERVER ->
                "Layanan pengenalan suara sedang bermasalah. Coba lagi nanti."
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
                "Terlalu banyak permintaan. Tunggu sebentar lalu coba lagi."
            else -> "Pengenalan suara gagal (kode $error)."
        }
        onError(message)
    }

    private inner class Listener : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            // Errors after our own stop()/cancel() are expected; the final text (if any)
            // arrives through onResults instead.
            if (stopping) {
                stopping = false
                return
            }
            if (!listening && error == SpeechRecognizer.ERROR_CLIENT) return
            finishWithError(error)
        }

        override fun onResults(results: Bundle?) {
            stopping = false
            setListening(false)
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
            if (text.isNullOrBlank()) {
                onError("Nggak kedengeran. Coba bicara lagi lebih dekat ke mikrofon.")
            } else {
                onFinalText(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (stopping) return
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
            if (!text.isNullOrBlank()) onPartialText(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

@Composable
fun rememberSpeechInput(
    onPartialText: (String) -> Unit,
    onFinalText: (String) -> Unit,
    onError: (String) -> Unit,
    onListeningChanged: (Boolean) -> Unit,
): SpeechInputController {
    val context = LocalContext.current
    val currentPartial by rememberUpdatedState(onPartialText)
    val currentFinal by rememberUpdatedState(onFinalText)
    val currentError by rememberUpdatedState(onError)
    val currentListening by rememberUpdatedState(onListeningChanged)

    val controller = remember {
        SpeechInputController(
            context = context,
            onPartialText = { currentPartial(it) },
            onFinalText = { currentFinal(it) },
            onError = { currentError(it) },
            onListeningChanged = { currentListening(it) },
        )
    }

    DisposableEffect(controller) {
        onDispose { controller.destroy() }
    }
    return controller
}
