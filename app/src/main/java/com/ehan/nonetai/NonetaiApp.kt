package com.ehan.nonetai

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.ehan.nonetai.data.db.AppDatabase
import com.ehan.nonetai.data.document.DocumentRepository
import com.ehan.nonetai.data.model.ModelRepository
import com.ehan.nonetai.data.settings.SettingsRepository
import com.ehan.nonetai.llm.ChatEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database: AppDatabase = AppDatabase.get(context)
    val documents = DocumentRepository(context, database.documentDao())
    val settings = SettingsRepository(context)
    val models = ModelRepository(
        context = context,
        httpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build(),
    )
    val chatEngine = ChatEngine(context)
}

class NonetaiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Do not unload on TRIM_MEMORY_UI_HIDDEN: switching apps should not make the
        // next reply wait for the model to load again.
        val shouldRelease = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> true
            else -> false
        }
        if (shouldRelease) {
            container.appScope.launch { container.chatEngine.releaseIfIdle() }
        }
    }
}
