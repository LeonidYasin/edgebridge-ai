package com.edgebridge.ai.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualResidencyCoordinatorTest {

    private class SlotStubBackend(override val engineType: EngineType) : InferenceBackend {
        private var llmId: String? = null
        private var embId: String? = null

        override suspend fun checkAvailability() = BackendAvailability(true, "stub")
        override suspend fun inspectModel(filePath: String) = ModelCapabilities()
        override suspend fun ensureLoaded(model: RegisteredModel) {
            if (model.capabilities.isEmbeddingModel) embId = model.id else llmId = model.id
        }
        override suspend fun unload() {
            llmId = null
            embId = null
        }
        override suspend fun unloadLlm() { llmId = null }
        override suspend fun unloadEmbedding() { embId = null }
        override fun loadedModelId(): String? = llmId ?: embId
        override fun loadedLlmModelId(): String? = llmId
        override fun loadedEmbeddingModelId(): String? = embId
        override fun activeAcceleratorName(): String? = "CPU"
        override fun llmAcceleratorName(): String? = if (llmId != null) "GPU" else null
        override fun embeddingAcceleratorName(): String? = if (embId != null) "CPU" else null

        override fun streamChatCompletion(model: RegisteredModel, request: NormalizedChatRequest): Flow<InferenceStreamEvent> = flow {
            emit(InferenceStreamEvent.Delta(text = "ok"))
            emit(InferenceStreamEvent.Completed("stop", 4, 2, 10, 200.0))
        }

        override suspend fun computeEmbeddings(model: RegisteredModel, inputs: List<String>, dimensions: Int?): EmbeddingResult {
            return EmbeddingResult(listOf(listOf(1f, 0f)), 3)
        }

        override suspend fun cancelActive() = Unit
        override suspend fun trimMemory(level: Int) = Unit
    }

    @Test
    fun `keeps LLM and Embedding models resident simultaneously across engines`() = runBlocking {
        val llmBackend = SlotStubBackend(EngineType.LITERT_LM)
        val tfliteBackend = SlotStubBackend(EngineType.LITERT_TFLITE)
        val coordinator = BackendCoordinator(
            mapOf(
                EngineType.LITERT_LM to llmBackend,
                EngineType.LITERT_TFLITE to tfliteBackend,
            )
        )

        val gemma4 = RegisteredModel(
            id = "gemma-4-e2b",
            displayName = "Gemma 4",
            filePath = "/tmp/gemma4.litertlm",
            format = ModelFormat.LITERTLM,
            engineType = EngineType.LITERT_LM,
            fileSizeBytes = 100L,
            capabilities = ModelCapabilities(isEmbeddingModel = false),
        )
        val embTflite = RegisteredModel(
            id = "emb-tflite",
            displayName = "EmbeddingGemma TFLite",
            filePath = "/tmp/emb.tflite",
            format = ModelFormat.TFLITE,
            engineType = EngineType.LITERT_TFLITE,
            fileSizeBytes = 50L,
            capabilities = ModelCapabilities(isEmbeddingModel = true),
        )

        coordinator.preload(gemma4)
        coordinator.preload(embTflite)

        val state = coordinator.state.value
        assertEquals("gemma-4-e2b", state.loadedLlmModelId)
        assertEquals("emb-tflite", state.loadedEmbeddingModelId)
        assertEquals("GPU", state.llmAccelerator)
        assertEquals("CPU", state.embeddingAccelerator)

        coordinator.unloadEmbedding()
        assertEquals("gemma-4-e2b", coordinator.state.value.loadedLlmModelId)
        assertNull(coordinator.state.value.loadedEmbeddingModelId)
    }
}
