package com.edgebridge.ai.server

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
import com.edgebridge.ai.data.DialogTraceEntry
import com.edgebridge.ai.data.InMemoryKnowledgeStorage
import com.edgebridge.ai.data.KnowledgeIngestResult
import com.edgebridge.ai.data.KnowledgeLesson
import com.edgebridge.ai.data.KnowledgeRagStore
import com.edgebridge.ai.data.KnowledgeSearchResponse
import com.edgebridge.ai.data.KnowledgeSkill
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.data.ServerLogStore
import com.edgebridge.ai.data.ServerRequestLog
import com.edgebridge.ai.openai.ChatCompletionResponse
import com.edgebridge.ai.openai.EmbeddingsResponse
import com.edgebridge.ai.openai.HealthResponse
import com.edgebridge.ai.openai.OpenAiModelsListResponse
import com.edgebridge.ai.openai.OpenAiToolCall
import com.edgebridge.ai.openai.OpenAiToolCallFunction
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Ktor OpenAI-compatible HTTP/SSE routes.
 * Test-only stub backend lives strictly inside src/test/.
 */
class OpenAiHttpServerTest {

    private class TestOnlyStubBackend(
        override val engineType: EngineType = EngineType.LITERT_LM,
    ) : InferenceBackend {
        private var loadedId: String? = null

        override suspend fun checkAvailability() = BackendAvailability(true, "Test stub")
        override suspend fun inspectModel(filePath: String) = ModelCapabilities()
        override suspend fun ensureLoaded(model: RegisteredModel) { loadedId = model.id }
        override suspend fun unload() { loadedId = null }
        override fun loadedModelId(): String? = loadedId
        override fun activeAcceleratorName(): String? = if (loadedId != null) "NPU" else null

        override fun streamChatCompletion(
            model: RegisteredModel,
            request: NormalizedChatRequest,
        ): Flow<InferenceStreamEvent> = flow {
            if (request.tools.isNotEmpty()) {
                emit(InferenceStreamEvent.Delta(reasoning = "Need to call tool."))
                emit(
                    InferenceStreamEvent.ToolCalls(
                        listOf(
                            OpenAiToolCall(
                                id = "call_test_1",
                                function = OpenAiToolCallFunction(
                                    name = request.tools.first().function.name,
                                    arguments = """{"city":"Berlin"}""",
                                ),
                            )
                        )
                    )
                )
                emit(InferenceStreamEvent.Completed("tool_calls", 12, 8, 50, 160.0))
            } else {
                emit(InferenceStreamEvent.Delta(reasoning = "Thinking..."))
                emit(InferenceStreamEvent.Delta(text = "Hello "))
                emit(InferenceStreamEvent.Delta(text = "world!"))
                emit(InferenceStreamEvent.Completed("stop", 10, 4, 40, 100.0))
            }
        }

        override suspend fun computeEmbeddings(
            model: RegisteredModel,
            inputs: List<String>,
            dimensions: Int?,
        ): EmbeddingResult {
            val dim = dimensions ?: 4
            return EmbeddingResult(
                vectors = inputs.map { List(dim) { idx -> (idx + 1) * 0.1f } },
                promptTokens = inputs.size * 3,
            )
        }

        override suspend fun cancelActive() = Unit
        override suspend fun trimMemory(level: Int) = Unit
    }

    private fun sampleDeps(apiKeyEnabled: Boolean = false): OpenAiServerDependencies {
        val backend = TestOnlyStubBackend()
        val coordinator = BackendCoordinator(mapOf(EngineType.LITERT_LM to backend))
        val sampleModels = listOf(
            RegisteredModel(
                id = "gemma-4-e2b",
                displayName = "Gemma 4 E2B",
                filePath = "/data/local/gemma4-e2b.litertlm",
                format = ModelFormat.LITERTLM,
                engineType = EngineType.LITERT_LM,
                fileSizeBytes = 1024L * 1024L * 900L,
                capabilities = ModelCapabilities(
                    supportsText = true,
                    supportsVision = true,
                    supportsAudio = true,
                    supportsThinking = true,
                    supportsToolCalling = true,
                    maxContextTokens = 32768,
                ),
            ),
            RegisteredModel(
                id = "embeddinggemma",
                displayName = "EmbeddingGemma",
                filePath = "/data/local/embeddinggemma.litertlm",
                format = ModelFormat.LITERTLM,
                engineType = EngineType.LITERT_LM,
                fileSizeBytes = 1024L * 1024L * 200L,
                capabilities = ModelCapabilities(isEmbeddingModel = true, embeddingDimension = 768),
            ),
        )
        return OpenAiServerDependencies(
            coordinator = coordinator,
            modelsProvider = { sampleModels },
            configProvider = {
                ServerConfig(
                    port = 8080,
                    apiKeyEnabled = apiKeyEnabled,
                    apiKey = "eb-secret-token",
                    defaultModelId = "gemma-4-e2b",
                )
            },
            logStore = ServerLogStore(),
            memoryProvider = { MemorySnapshotMb(availableMb = 4096, totalMb = 8192) },
            knowledgeStore = KnowledgeRagStore(
                storage = InMemoryKnowledgeStorage(),
                coordinator = coordinator,
                modelsProvider = { sampleModels },
            ),
        )
    }

    @Test
    fun `health and models endpoints return expected metadata`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val healthResp = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthResp.status)
        val health = OpenAiJson.decodeFromString<HealthResponse>(healthResp.bodyAsText())
        assertEquals("ok", health.status)
        assertEquals(4096L, health.availableMemoryMb)

        val modelsResp = client.get("/v1/models")
        assertEquals(HttpStatusCode.OK, modelsResp.status)
        val modelsList = OpenAiJson.decodeFromString<OpenAiModelsListResponse>(modelsResp.bodyAsText())
        assertEquals(2, modelsList.data.size)
        assertEquals("gemma-4-e2b", modelsList.data[0].id)
        assertTrue(modelsList.data[0].edgebridge!!.supportsThinking)
    }

    @Test
    fun `enforces bearer token when apiKeyEnabled is true`() = testApplication {
        val deps = sampleDeps(apiKeyEnabled = true)
        application { configureOpenAiModule(deps) }

        val unauth = client.get("/v1/models")
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        val auth = client.get("/v1/models") {
            header(HttpHeaders.Authorization, "Bearer eb-secret-token")
        }
        assertEquals(HttpStatusCode.OK, auth.status)
    }

    @Test
    fun `chat completions returns non-streaming response and tool calls`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val resp = client.post("/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"default","messages":[{"role":"user","content":"Hello"}]}""")
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        val parsed = OpenAiJson.decodeFromString<ChatCompletionResponse>(resp.bodyAsText())
        assertEquals("gemma-4-e2b", parsed.model)
        assertEquals("Hello world!", parsed.choices[0].message.content)
        assertEquals("Thinking...", parsed.choices[0].message.reasoningContent)
        assertEquals("stop", parsed.choices[0].finishReason)
        assertEquals(14, parsed.usage?.totalTokens)

        val toolResp = client.post("/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"gemma-4-e2b","messages":[{"role":"user","content":"Weather?"}],"tools":[{"type":"function","function":{"name":"get_weather","parameters":{"type":"object"}}}]}"""
            )
        }
        assertEquals(HttpStatusCode.OK, toolResp.status)
        val parsedTools = OpenAiJson.decodeFromString<ChatCompletionResponse>(toolResp.bodyAsText())
        assertEquals("tool_calls", parsedTools.choices[0].finishReason)
        assertEquals("get_weather", parsedTools.choices[0].message.toolCalls?.first()?.function?.name)
    }

    @Test
    fun `chat completions SSE streaming emits chunks and DONE sentinel`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val resp = client.post("/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"gemma-4-e2b","messages":[{"role":"user","content":"Hi"}],"stream":true}""")
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        val body = resp.bodyAsText()
        assertTrue(body.contains("\"object\":\"chat.completion.chunk\""))
        assertTrue(body.contains("\"reasoning_content\":\"Thinking...\""))
        assertTrue(body.contains("\"content\":\"Hello \""))
        assertTrue(body.contains("data: [DONE]"))
    }

    @Test
    fun `embeddings endpoint computes vectors`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val resp = client.post("/v1/embeddings") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"embeddinggemma","input":["alpha","beta"],"dimensions":3}""")
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        val parsed = OpenAiJson.decodeFromString<EmbeddingsResponse>(resp.bodyAsText())
        assertEquals(2, parsed.data.size)
        assertEquals(3, parsed.data[0].embedding.size)
    }

    @Test
    fun `diagnostics endpoints expose request logs and dialog traces`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val chatResp = client.post("/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"gemma-4-e2b","messages":[{"role":"user","content":"Диагностика чата"}]}""")
        }
        assertEquals(HttpStatusCode.OK, chatResp.status)

        val logsResp = client.get("/v1/diagnostics/logs?limit=10")
        assertEquals(HttpStatusCode.OK, logsResp.status)
        val logs = OpenAiJson.decodeFromString<List<ServerRequestLog>>(logsResp.bodyAsText())
        assertTrue(logs.any { it.path == "/v1/chat/completions" && it.statusCode == 200 })

        val dialogsResp = client.get("/v1/diagnostics/dialogs?limit=10")
        assertEquals(HttpStatusCode.OK, dialogsResp.status)
        val dialogs = OpenAiJson.decodeFromString<List<DialogTraceEntry>>(dialogsResp.bodyAsText())
        assertEquals(1, dialogs.size)
        assertEquals("Диагностика чата", dialogs[0].lastUserPrompt)
        assertEquals("Hello world!", dialogs[0].assistantReply)
    }

    @Test
    fun `knowledge rag, lessons, and skills HTTP endpoints roundtrip cleanly`() = testApplication {
        val deps = sampleDeps()
        application { configureOpenAiModule(deps) }

        val ingestResp = client.post("/v1/knowledge/ingest") {
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Метапознание","sourceUrl":"https://youtube.com/watch?v=abc","docType":"youtube_transcript","content":"Текст про метапознание и векторный поиск."}""")
        }
        assertEquals(HttpStatusCode.OK, ingestResp.status)
        val ingested = OpenAiJson.decodeFromString<KnowledgeIngestResult>(ingestResp.bodyAsText())
        assertEquals(1, ingested.chunksCreated)

        val searchResp = client.post("/v1/knowledge/search") {
            contentType(ContentType.Application.Json)
            setBody("""{"query":"метапознание","topK":3}""")
        }
        assertEquals(HttpStatusCode.OK, searchResp.status)
        val search = OpenAiJson.decodeFromString<KnowledgeSearchResponse>(searchResp.bodyAsText())
        assertTrue(search.hits.isNotEmpty())

        val lessonResp = client.post("/v1/knowledge/lessons") {
            contentType(ContentType.Application.Json)
            setBody("""{"triggerText":"youtube видео","ruleText":"Сохраняй транскрипт в Downloads и RAG"}""")
        }
        assertEquals(HttpStatusCode.OK, lessonResp.status)
        val lesson = OpenAiJson.decodeFromString<KnowledgeLesson>(lessonResp.bodyAsText())
        assertTrue(lesson.hasEmbedding)

        val skillResp = client.get("/v1/knowledge/skills?name=youtube_transcript_rag")
        assertEquals(HttpStatusCode.OK, skillResp.status)
        val skill = OpenAiJson.decodeFromString<KnowledgeSkill>(skillResp.bodyAsText())
        assertEquals("youtube_transcript_rag", skill.name)
    }
}
