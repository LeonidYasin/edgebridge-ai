package com.edgebridge.ai.core

import kotlinx.coroutines.flow.Flow

interface InferenceBackend {
    val engineType: EngineType

    suspend fun checkAvailability(): BackendAvailability

    suspend fun inspectModel(filePath: String): ModelCapabilities

    suspend fun ensureLoaded(model: RegisteredModel)

    suspend fun unload()

    suspend fun unloadLlm() = unload()

    suspend fun unloadEmbedding() = Unit

    fun loadedModelId(): String?

    fun loadedLlmModelId(): String? = loadedModelId()

    fun loadedEmbeddingModelId(): String? = null

    fun activeAcceleratorName(): String?

    fun llmAcceleratorName(): String? = activeAcceleratorName()

    fun embeddingAcceleratorName(): String? = null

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
