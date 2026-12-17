package com.edgebridge.ai

import android.app.Application
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.data.DownloadsExporter
import com.edgebridge.ai.data.HuggingFaceClient
import com.edgebridge.ai.data.KnowledgeRagStore
import com.edgebridge.ai.data.ModelDownloadManager
import com.edgebridge.ai.data.ModelRegistryStore
import com.edgebridge.ai.data.ServerConfigStore
import com.edgebridge.ai.data.ServerLogStore
import com.edgebridge.ai.engine.litertlm.LiteRtLmBackend
import com.edgebridge.ai.engine.llamacpp.LlamaCppBackend
import com.edgebridge.ai.engine.tflite.LiteRtTfliteBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(app: Application) {
    val serverConfigStore = ServerConfigStore(app)
    val liteRtLmBackend = LiteRtLmBackend(app)
    val liteRtTfliteBackend = LiteRtTfliteBackend()
    val llamaCppBackend = LlamaCppBackend()
    val coordinator = BackendCoordinator(
        backends = mapOf(
            EngineType.LITERT_LM to liteRtLmBackend,
            EngineType.LITERT_TFLITE to liteRtTfliteBackend,
            EngineType.LLAMA_CPP to llamaCppBackend,
        ),
        configProvider = { serverConfigStore.config.value },
    )
    val modelRegistryStore = ModelRegistryStore(app, coordinator)
    val serverLogStore = ServerLogStore()
    val huggingFaceClient = HuggingFaceClient()
    val downloadManager = ModelDownloadManager(app, modelRegistryStore)
    val knowledgeStore = KnowledgeRagStore(
        context = app,
        coordinator = coordinator,
        modelsProvider = { modelRegistryStore.models.value },
    )
    val downloadsExporter = DownloadsExporter(app)
}

class EdgeBridgeApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.modelRegistryStore.loadRegistry()
            container.knowledgeStore.refreshFromDisk()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        appScope.launch {
            container.coordinator.trimMemory(level)
        }
    }
}
