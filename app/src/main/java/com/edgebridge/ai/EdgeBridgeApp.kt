package com.edgebridge.ai

import android.app.Application
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.data.HuggingFaceClient
import com.edgebridge.ai.data.ModelDownloadManager
import com.edgebridge.ai.data.ModelRegistryStore
import com.edgebridge.ai.data.ServerConfigStore
import com.edgebridge.ai.data.ServerLogStore
import com.edgebridge.ai.engine.litertlm.LiteRtLmBackend
import com.edgebridge.ai.engine.llamacpp.LlamaCppBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(app: Application) {
    val liteRtLmBackend = LiteRtLmBackend(app)
    val llamaCppBackend = LlamaCppBackend()
    val coordinator = BackendCoordinator(
        mapOf(
            EngineType.LITERT_LM to liteRtLmBackend,
            EngineType.LLAMA_CPP to llamaCppBackend,
        )
    )
    val modelRegistryStore = ModelRegistryStore(app, coordinator)
    val serverConfigStore = ServerConfigStore(app)
    val serverLogStore = ServerLogStore()
    val huggingFaceClient = HuggingFaceClient()
    val downloadManager = ModelDownloadManager(app, modelRegistryStore)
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
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        appScope.launch {
            container.coordinator.trimMemory(level)
        }
    }
}
