package com.edgebridge.ai.data

import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.EmbeddingResult
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.InferenceBackend
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.ModelCapabilities
import com.edgebridge.ai.core.ModelFormat
import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.RegisteredModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeRagStoreTest {

    private class SemanticKeywordStubBackend : InferenceBackend {
        override val engineType: EngineType = EngineType.LITERT_LM
        private var loadedEmb: String? = null

        override suspend fun checkAvailability() = BackendAvailability(true, "Stub")
        override suspend fun inspectModel(filePath: String) = ModelCapabilities()
        override suspend fun ensureLoaded(model: RegisteredModel) {
            if (model.capabilities.isEmbeddingModel) loadedEmb = model.id
        }
        override suspend fun unload() { loadedEmb = null }
        override fun loadedModelId(): String? = null
        override fun loadedEmbeddingModelId(): String? = loadedEmb
        override fun activeAcceleratorName(): String? = "GPU"
        override fun streamChatCompletion(model: RegisteredModel, request: NormalizedChatRequest): Flow<InferenceStreamEvent> = emptyFlow()

        override suspend fun computeEmbeddings(
            model: RegisteredModel,
            inputs: List<String>,
            dimensions: Int?,
        ): EmbeddingResult {
            loadedEmb = model.id
            val vectors = inputs.map { text ->
                val low = text.lowercase()
                listOf(
                    if ("youtube" in low || "транскрипт" in low || "видео" in low) 1.0f else 0.05f,
                    if ("погода" in low || "дождь" in low) 1.0f else 0.05f,
                    if ("sqlite" in low || "rag" in low || "вектор" in low) 1.0f else 0.05f,
                )
            }
            return EmbeddingResult(vectors = vectors, promptTokens = inputs.size * 4)
        }

        override suspend fun cancelActive() = Unit
        override suspend fun trimMemory(level: Int) = Unit
    }

    private fun createTestStore(): KnowledgeRagStore {
        val backend = SemanticKeywordStubBackend()
        val coordinator = BackendCoordinator(mapOf(EngineType.LITERT_LM to backend))
        val embModel = RegisteredModel(
            id = "embeddinggemma-2-text-270m",
            displayName = "EmbeddingGemma",
            filePath = "/tmp/emb.litertlm",
            format = ModelFormat.LITERTLM,
            engineType = EngineType.LITERT_LM,
            fileSizeBytes = 1024L,
            capabilities = ModelCapabilities(isEmbeddingModel = true, embeddingDimension = 3),
        )
        return KnowledgeRagStore(
            storage = InMemoryKnowledgeStorage(),
            coordinator = coordinator,
            modelsProvider = { listOf(embModel) },
        )
    }

    @Test
    fun `chunkText splits long text with overlap and float pack roundtrips`() {
        val longText = (1..40).joinToString("\n") { "Абзац номер $it про локальный инференс и обработку транскриптов на Android." }
        val chunks = KnowledgeMath.chunkText(longText, chunkSize = 350, overlap = 60)
        assertTrue(chunks.size >= 4)
        assertTrue(chunks.all { it.length <= 360 })

        val vec = floatArrayOf(0.25f, -0.5f, 1.75f)
        val decoded = KnowledgeMath.decodeFloatArray(KnowledgeMath.encodeFloatArray(vec))
        assertEquals(3, decoded.size)
        assertEquals(0.25f, decoded[0], 1e-6f)
        assertEquals(-0.5f, decoded[1], 1e-6f)
        assertEquals(1.75f, decoded[2], 1e-6f)
    }

    @Test
    fun `ingests transcript into RAG and retrieves relevant semantic chunks`() = runBlocking {
        val store = createTestStore()
        val content = """
            В первом фрагменте обсуждается погода в Москве и осенний дождь.
            ${"Дополнительный нейтральный текст без ключевых слов. ".repeat(20)}
            Во втором фрагменте объясняется база SQLite RAG и векторный поиск по эмбеддингам.
        """.trimIndent()

        val ingest = store.ingestDocument(
            title = "Тестовый ролик",
            sourceUrl = "https://www.youtube.com/watch?v=test123",
            docType = "youtube_transcript",
            content = content,
        )
        assertTrue(ingest.chunksCreated >= 2)
        assertEquals(ingest.chunksCreated, ingest.vectorsComputed)
        assertEquals("embeddinggemma-2-text-270m", ingest.embeddingModelId)

        val search = store.searchChunks("векторный поиск sqlite rag", topK = 2)
        assertEquals("vector", search.searchMode)
        assertFalse(search.hits.isEmpty())
        assertTrue(search.hits.first().content.contains("SQLite RAG"))
    }

    @Test
    fun `saves and recalls learned lessons and custom skills`() = runBlocking {
        val store = createTestStore()
        store.saveLesson(
            triggerText = "YouTube транскрипт видео",
            ruleText = "Используй ПК-режим и rag_search для длинных видео",
            source = "user",
        )
        store.saveLesson(
            triggerText = "погода завтра",
            ruleText = "Проверяй прогноз через DuckDuckGo Lite",
            source = "agent",
        )

        val matched = store.matchLessons("Как прочитать транскрипт видео?", limit = 1)
        assertEquals(1, matched.size)
        assertTrue(matched[0].ruleText.contains("ПК-режим"))

        val custom = store.saveSkill(
            name = "My Recipe!",
            summary = "Краткий рецепт",
            instructions = "Шаг 1. Проверь RAG.\nШаг 2. Сохрани в Downloads.",
        )
        assertEquals("my_recipe", custom.name)
        assertNotNull(store.getSkill("my_recipe"))
        assertTrue(store.skills.value.any { it.name == "youtube_transcript_rag" && it.isBuiltIn })
    }

    @Test
    fun `DownloadsExporter sanitizes unsafe filenames`() {
        assertEquals("report_2026.md", DownloadsExporter.sanitizeFileName("../../evil/report_2026.md"))
        assertEquals("my_notes.md", DownloadsExporter.sanitizeFileName("my:notes"))
        assertEquals("text/markdown", DownloadsExporter.mimeTypeFor("summary.md"))
    }
}
