package com.edgebridge.ai.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ActiveRuntimeState(
    val loadedModelId: String? = null,
    val activeEngine: EngineType? = null,
    val activeAccelerator: String? = null,
    val isGenerating: Boolean = false,
    val lastError: String? = null,
)

/**
 * Coordinates inference backends, enforcing exclusive model residency in device RAM
 * and serializing concurrent requests cleanly.
 */
class BackendCoordinator(
    private val backends: Map<EngineType, InferenceBackend>,
) {
    private val loadMutex = Mutex()
    private val _state = MutableStateFlow(ActiveRuntimeState())
    val state: StateFlow<ActiveRuntimeState> = _state.asStateFlow()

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
        loadMutex.withLock {
            switchModelLocked(model)
        }
    }

    suspend fun unloadAll() {
        loadMutex.withLock {
            for (backend in backends.values) {
                runCatching { backend.unload() }
            }
            _state.value = ActiveRuntimeState()
        }
    }

    suspend fun cancelActive() {
        backends.values.forEach { runCatching { it.cancelActive() } }
    }

    suspend fun trimMemory(level: Int) {
        backends.values.forEach { runCatching { it.trimMemory(level) } }
        val activeBackend = backends.values.firstOrNull { it.loadedModelId() != null }
        if (activeBackend == null) {
            _state.value = ActiveRuntimeState()
        }
    }

    fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent> {
        val backend = backendFor(model.engineType)
        return kotlinx.coroutines.flow.flow {
            loadMutex.withLock {
                switchModelLocked(model)
                _state.value = _state.value.copy(isGenerating = true, lastError = null)
            }
            backend.streamChatCompletion(model, request).collect { event ->
                if (event is InferenceStreamEvent.Error) {
                    _state.value = _state.value.copy(lastError = event.message)
                }
                emit(event)
            }
        }.onCompletion {
            _state.value = _state.value.copy(isGenerating = false)
        }
    }

    suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult {
        return loadMutex.withLock {
            switchModelLocked(model)
            _state.value = _state.value.copy(isGenerating = true, lastError = null)
            try {
                backendFor(model.engineType).computeEmbeddings(model, inputs, dimensions)
            } finally {
                _state.value = _state.value.copy(isGenerating = false)
            }
        }
    }

    private suspend fun switchModelLocked(model: RegisteredModel) {
        val targetBackend = backendFor(model.engineType)
        for ((type, backend) in backends) {
            if (type != model.engineType && backend.loadedModelId() != null) {
                backend.unload()
            }
        }
        try {
            targetBackend.ensureLoaded(model)
            _state.value = _state.value.copy(
                loadedModelId = targetBackend.loadedModelId(),
                activeEngine = model.engineType,
                activeAccelerator = targetBackend.activeAcceleratorName(),
                lastError = null,
            )
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                loadedModelId = targetBackend.loadedModelId(),
                activeEngine = if (targetBackend.loadedModelId() != null) model.engineType else null,
                activeAccelerator = targetBackend.activeAcceleratorName(),
                lastError = t.message ?: t::class.simpleName,
            )
            throw t
        }
    }
}
