package com.edgebridge.ai.core

import kotlinx.coroutines.flow.Flow

interface InferenceBackend {
    val engineType: EngineType

    suspend fun checkAvailability(): BackendAvailability

    suspend fun inspectModel(filePath: String): ModelCapabilities

    suspend fun ensureLoaded(model: RegisteredModel)

    suspend fun unload()

    fun loadedModelId(): String?

    fun activeAcceleratorName(): String?

    fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent>

    suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult

    suspend fun cancelActive()

    suspend fun trimMemory(level: Int)
}
