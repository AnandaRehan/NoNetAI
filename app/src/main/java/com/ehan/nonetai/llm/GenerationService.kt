package com.ehan.nonetai.llm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ehan.nonetai.MainActivity
import com.ehan.nonetai.R

/**
 * Keeps the answer generation alive while the app is in the background and exposes a
 * "Hentikan" action in the notification, so the user can stop the AI without reopening
 * the app. Everything still runs on-device; the service only shows local progress.
 */
class GenerationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand action=${intent?.action}")
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "Stop action received from notification")
            GenerationController.stop()
            stopSelf()
            return START_NOT_STICKY
        }

        // Generation may have finished before the service reached onStartCommand.
        if (!GenerationController.isActive) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification(intent?.getStringExtra(EXTRA_MODEL)))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private fun buildNotification(model: String?): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, GenerationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (model.isNullOrBlank()) {
            "Jawaban diproses di HP, tanpa internet."
        } else {
            "$model memproses jawaban di HP, tanpa internet."
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_generation)
            .setContentTitle("NoNet AI sedang menjawab")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setWhen(System.currentTimeMillis())
            .setUsesChronometer(true)
            .setShowWhen(true)
            .setProgress(0, 0, true)
            .addAction(R.drawable.ic_notification_stop, "Hentikan", stop)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Proses jawaban AI",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Menampilkan proses jawaban AI offline dengan tombol Hentikan."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "GenerationService"
        private const val CHANNEL_ID = "generation"
        private const val NOTIFICATION_ID = 42
        private const val REQUEST_OPEN_APP = 1
        private const val REQUEST_STOP = 2
        private const val ACTION_STOP = "com.ehan.nonetai.action.STOP_GENERATION"
        private const val EXTRA_MODEL = "model"

        fun start(context: Context, modelName: String?) {
            val intent = Intent(context, GenerationService::class.java)
                .putExtra(EXTRA_MODEL, modelName)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { Log.w(TAG, "Could not start the generation notification", it) }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, GenerationService::class.java))
            }
        }
    }
}
