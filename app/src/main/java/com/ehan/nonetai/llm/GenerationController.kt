package com.ehan.nonetai.llm

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Bridges the foreground [GenerationService] notification action to the chat screen.
 *
 * Only one answer can be generated at a time, so a single stop callback is enough.
 * The callback is invoked on the main thread because it updates Compose state.
 */
object GenerationController {
    @Volatile
    var isActive: Boolean = false
        private set

    @Volatile
    private var stopAction: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    fun begin(stop: () -> Unit) {
        stopAction = stop
        isActive = true
    }

    fun end() {
        isActive = false
        stopAction = null
    }

    /** Called by the notification's "Hentikan" action. */
    fun stop() {
        val action = stopAction
        Log.i(TAG, "Stop requested from notification (active=${action != null})")
        if (action == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private const val TAG = "GenerationController"
}
