package com.edgebridge.ai.core

import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.engine.litertlm.ContextAutoSummarizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ActiveRuntimeState(
    val loadedLlmModelId: String? = null,
    val llmEngineType: EngineType? = null,
    val llmAccelerator: String? = null,
    val loadedEmbeddingModelId: String? = null,
    val embeddingEngineType: EngineType? = null,
    val embeddingAccelerator: String? = null,
    val isGenerating: Boolean = false,
    val isComputingEmbeddings: Boolean = false,
    val lastError: String? = null,
    val lastCompactionNote: String? = null,
) {
    val loadedModelId: String?
        get() = loadedLlmModelId ?: loadedEmbeddingModelId

    val activeEngine: EngineType?
        get() = llmEngineType ?: embeddingEngineType

    val activeAccelerator: String?
        get() = llmAccelerator ?: embeddingAccelerator

    fun isModelLoaded(modelId: String): Boolean =
        loadedLlmModelId == modelId || loadedEmbeddingModelId == modelId

    fun acceleratorFor(modelId: String): String? = when (modelId) {
        loadedLlmModelId -> llmAccelerator
        loadedEmbeddingModelId -> embeddingAccelerator
        else -> null
    }
}

/**
 * Coordinates inference backends with dual independent residency slots:
 * 1 LLM slot + 1 Embedding slot can stay loaded simultaneously in RAM without thrashing.
 */
class BackendCoordinator(
    private val backends: Map<EngineType, InferenceBackend>,
    private val configProvider: (() -> ServerConfig)? = null,
) {
    private val llmMutex = Mutex()
    private val embeddingMutex = Mutex()
    private val stateSync = Any()
    private val _state = MutableStateFlow(ActiveRuntimeState())
    val state: StateFlow<ActiveRuntimeState> = _state.asStateFlow()
    private val contextAutoSummarizer = ContextAutoSummarizer()

    fun backendFor(engineType: EngineType): InferenceBackend {
        return backends[engineType]
            ?: error("Inference backend $engineType is not registered")
    }

    suspend fun availabilitySnapshot(): Map<String, BackendAvailability> {
        return backends.entries.associate { (type, backend) ->
            type.id to backend.checkAvailability()
        }
    }

    suspend fun inspectModel(engineType: EngineType, filePath: String): ModelCapabilities {
        return backendFor(engineType).inspectModel(filePath)
    }

    suspend fun preload(model: RegisteredModel) {
        if (model.capabilities.isEmbeddingModel) {
            embeddingMutex.withLock {
                ensureEmbeddingLoadedLocked(model)
            }
        } else {
            llmMutex.withLock {
                ensureLlmLoadedLocked(model)
            }
        }
    }

    suspend fun unloadAll() {
        llmMutex.withLock {
            embeddingMutex.withLock {
                for (backend in backends.values) {
                    runCatching { backend.unload() }
                }
                refreshRuntimeSlots()
            }
        }
    }

    suspend fun unloadLlm() {
        llmMutex.withLock {
            for (backend in backends.values) {
                runCatching { backend.unloadLlm() }
            }
            refreshRuntimeSlots()
        }
    }

    suspend fun unloadEmbedding() {
        embeddingMutex.withLock {
            for (backend in backends.values) {
                runCatching { backend.unloadEmbedding() }
            }
            refreshRuntimeSlots()
        }
    }

    suspend fun cancelActive() {
        backends.values.forEach { runCatching { it.cancelActive() } }
    }

    suspend fun trimMemory(level: Int) {
        backends.values.forEach { runCatching { it.trimMemory(level) } }
        refreshRuntimeSlots()
    }

    fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent> {
        val backend = backendFor(model.engineType)
        return kotlinx.coroutines.flow.flow {
            llmMutex.withLock {
                ensureLlmLoadedLocked(model)
                updateState { it.copy(isGenerating = true, lastError = null) }

                val serverCfg = configProvider?.invoke() ?: ServerConfig()
                val compactionResult = contextAutoSummarizer.compactIfNeeded(
                    model = model,
                    request = request,
                    enabled = serverCfg.autoSummarizeContext,
                    thresholdRatio = serverCfg.summarizeThresholdRatio,
                    keepRecentMessages = serverCfg.keepRecentMessagesCount,
                ) { summaryReq ->
                    val sb = StringBuilder()
                    backend.streamChatCompletion(model, summaryReq).collect { ev ->
                        if (ev is InferenceStreamEvent.Delta && !ev.text.isNullOrEmpty()) {
                            sb.append(ev.text)
                        }
                    }
                    sb.toString().trim()
                }

                if (compactionResult.wasCompacted) {
                    val note = "Контекст сжат: ${compactionResult.originalEstimatedTokens} → ${compactionResult.compactedEstimatedTokens} tok"
                    updateState { it.copy(lastCompactionNote = note) }
                    emit(
                        InferenceStreamEvent.ContextCompacted(
                            originalEstimatedTokens = compactionResult.originalEstimatedTokens,
                            compactedEstimatedTokens = compactionResult.compactedEstimatedTokens,
                            summarizedMessagesCount = compactionResult.summarizedMessagesCount,
                            usedCache = compactionResult.usedCache,
                        )
                    )
                }

                backend.streamChatCompletion(model, compactionResult.request).collect { event ->
                    if (event is InferenceStreamEvent.Error) {
                        updateState { st -> st.copy(lastError = event.message) }
                    }
                    emit(event)
                }
            }
        }.onCompletion {
            updateState { it.copy(isGenerating = false) }
        }
    }

    suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult {
        return embeddingMutex.withLock {
            ensureEmbeddingLoadedLocked(model)
            updateState { it.copy(isComputingEmbeddings = true, lastError = null) }
            try {
                backendFor(model.engineType).computeEmbeddings(model, inputs, dimensions)
            } finally {
                updateState { it.copy(isComputingEmbeddings = false) }
            }
        }
    }

    private suspend fun ensureLlmLoadedLocked(model: RegisteredModel) {
        val targetBackend = backendFor(model.engineType)
        for ((type, backend) in backends) {
            if (type != model.engineType && backend.loadedLlmModelId() != null) {
                backend.unloadLlm()
            }
        }
        try {
            targetBackend.ensureLoaded(model)
            refreshRuntimeSlots(lastError = null)
        } catch (t: Throwable) {
            refreshRuntimeSlots(lastError = t.message ?: t::class.simpleName)
            throw t
        }
    }

    private suspend fun ensureEmbeddingLoadedLocked(model: RegisteredModel) {
        val targetBackend = backendFor(model.engineType)
        for ((type, backend) in backends) {
            if (type != model.engineType && backend.loadedEmbeddingModelId() != null) {
                backend.unloadEmbedding()
            }
        }
        try {
            targetBackend.ensureLoaded(model)
            refreshRuntimeSlots(lastError = null)
        } catch (t: Throwable) {
            refreshRuntimeSlots(lastError = t.message ?: t::class.simpleName)
            throw t
        }
    }

    private fun refreshRuntimeSlots(lastError: String? = _state.value.lastError) {
        val llmEntry = backends.entries.firstOrNull { it.value.loadedLlmModelId() != null }
        val embEntry = backends.entries.firstOrNull { it.value.loadedEmbeddingModelId() != null }
        updateState { current ->
            current.copy(
                loadedLlmModelId = llmEntry?.value?.loadedLlmModelId(),
                llmEngineType = llmEntry?.key,
                llmAccelerator = llmEntry?.value?.llmAcceleratorName(),
                loadedEmbeddingModelId = embEntry?.value?.loadedEmbeddingModelId(),
                embeddingEngineType = embEntry?.key,
                embeddingAccelerator = embEntry?.value?.embeddingAcceleratorName(),
                lastError = lastError,
            )
        }
    }

    private fun updateState(transform: (ActiveRuntimeState) -> ActiveRuntimeState) {
        synchronized(stateSync) {
            _state.value = transform(_state.value)
        }
    }
}
