package com.edgebridge.ai.server

import com.edgebridge.ai.BuildConfig
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.ChatRequestNormalizer
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.data.DialogToolTrace
import com.edgebridge.ai.data.DialogTraceEntry
import com.edgebridge.ai.data.DownloadsExporter
import com.edgebridge.ai.data.KnowledgeRagStore
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.data.ServerLogStore
import com.edgebridge.ai.openai.ChatChoice
import com.edgebridge.ai.openai.ChatChunkChoice
import com.edgebridge.ai.openai.ChatCompletionChunk
import com.edgebridge.ai.openai.ChatCompletionRequest
import com.edgebridge.ai.openai.ChatCompletionResponse
import com.edgebridge.ai.openai.ChatDelta
import com.edgebridge.ai.openai.EdgeBridgeModelMetadata
import com.edgebridge.ai.openai.EmbeddingObject
import com.edgebridge.ai.openai.EmbeddingUsage
import com.edgebridge.ai.openai.EmbeddingsRequest
import com.edgebridge.ai.openai.EmbeddingsResponse
import com.edgebridge.ai.openai.HealthResponse
import com.edgebridge.ai.openai.LegacyCompletionChoice
import com.edgebridge.ai.openai.LegacyCompletionRequest
import com.edgebridge.ai.openai.LegacyCompletionResponse
import com.edgebridge.ai.openai.OpenAiAssistantMessage
import com.edgebridge.ai.openai.OpenAiContentParser
import com.edgebridge.ai.openai.OpenAiErrorBody
import com.edgebridge.ai.openai.OpenAiErrorResponse
import com.edgebridge.ai.openai.OpenAiMessage
import com.edgebridge.ai.openai.OpenAiModelObject
import com.edgebridge.ai.openai.OpenAiModelsListResponse
import com.edgebridge.ai.openai.OpenAiToolCall
import com.edgebridge.ai.openai.OpenAiToolCallDelta
import com.edgebridge.ai.openai.OpenAiToolCallFunctionDelta
import com.edgebridge.ai.openai.OpenAiUsage
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

data class MemorySnapshotMb(
    val availableMb: Long,
    val totalMb: Long,
)

class OpenAiServerDependencies(
    val coordinator: BackendCoordinator,
    val modelsProvider: () -> List<RegisteredModel>,
    val configProvider: () -> ServerConfig,
    val logStore: ServerLogStore,
    val memoryProvider: () -> MemorySnapshotMb,
    val startedAtMs: Long = System.currentTimeMillis(),
    val knowledgeStore: KnowledgeRagStore? = null,
    val downloadsExporter: DownloadsExporter? = null,
)

@Serializable
data class KnowledgeIngestRequest(
    val title: String,
    val sourceUrl: String = "",
    val docType: String = "note",
    val content: String,
)

@Serializable
data class KnowledgeSearchRequest(
    val query: String,
    val topK: Int = 5,
    val docId: Long? = null,
)

@Serializable
data class KnowledgeLessonRequest(
    val triggerText: String = "",
    val ruleText: String,
    val source: String = "agent",
)

@Serializable
data class KnowledgeMatchLessonsRequest(
    val query: String,
    val limit: Int = 2,
)

@Serializable
data class KnowledgeSkillRequest(
    val name: String,
    val summary: String,
    val instructions: String,
)

@Serializable
data class KnowledgeSkillSummaryDto(
    val name: String,
    val summary: String,
    val isBuiltIn: Boolean,
)

@Serializable
data class SaveFileRequest(
    val fileName: String,
    val content: String,
)

val OpenAiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

fun Application.configureOpenAiModule(deps: OpenAiServerDependencies) {
    install(ContentNegotiation) {
        json(OpenAiJson)
    }

    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.ContentType)
        allowHeader(HttpHeaders.Authorization)
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Options)
    }

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            call.respondOpenAiError(
                status = HttpStatusCode.InternalServerError,
                message = cause.message ?: "Internal server error",
                type = "server_error",
                code = "internal_error",
            )
        }
    }

    routing {
        get("/health") {
            val cfg = deps.configProvider()
            val runtime = deps.coordinator.state.value
            val mem = deps.memoryProvider()
            val availability = deps.coordinator.availabilitySnapshot().mapValues { it.value.available }
            val uptime = ((System.currentTimeMillis() - deps.startedAtMs) / 1000L).coerceAtLeast(0L)
            call.respond(
                HealthResponse(
                    status = "ok",
                    version = BuildConfig.VERSION_NAME,
                    boundAddress = cfg.baseUrl(),
                    loadedModelId = runtime.loadedModelId,
                    activeEngine = runtime.activeEngine?.id,
                    activeAccelerator = runtime.activeAccelerator,
                    loadedEmbeddingModelId = runtime.loadedEmbeddingModelId,
                    embeddingEngine = runtime.embeddingEngineType?.id,
                    embeddingAccelerator = runtime.embeddingAccelerator,
                    availableEngines = availability,
                    uptimeSeconds = uptime,
                    availableMemoryMb = mem.availableMb,
                    totalMemoryMb = mem.totalMb,
                )
            )
        }

        get("/v1/diagnostics/logs") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50
            call.respond(deps.logStore.logs.value.take(limit))
        }

        get("/v1/diagnostics/dialogs") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 30) ?: 15
            call.respond(deps.logStore.dialogs.value.take(limit))
        }

        get("/v1/models") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val runtime = deps.coordinator.state.value
            val models = deps.modelsProvider().map { model ->
                toOpenAiModelObject(model, runtime.isModelLoaded(model.id), runtime.acceleratorFor(model.id))
            }
            call.respond(OpenAiModelsListResponse(data = models))
        }

        get("/v1/models/{modelId}") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val modelId = call.parameters["modelId"].orEmpty()
            val model = resolveModel(modelId, deps)
            if (model == null) {
                call.respondOpenAiError(
                    status = HttpStatusCode.NotFound,
                    message = "Model '$modelId' not found. Import or download a model in EdgeBridge AI.",
                    type = "invalid_request_error",
                    code = "model_not_found",
                )
                return@get
            }
            val runtime = deps.coordinator.state.value
            call.respond(
                toOpenAiModelObject(model, runtime.isModelLoaded(model.id), runtime.acceleratorFor(model.id))
            )
        }

        post("/v1/chat/completions") {
            val startedMs = System.currentTimeMillis()
            val cfg = deps.configProvider()
            if (!call.verifyAuth(cfg)) {
                deps.logStore.record("POST", "/v1/chat/completions", null, 401, 0, errorMessage = "Unauthorized")
                return@post
            }

            val rawBody = call.receiveText()
            val request = runCatching {
                OpenAiJson.decodeFromString<ChatCompletionRequest>(rawBody)
            }.getOrElse { err ->
                val msg = "Invalid JSON payload for /v1/chat/completions: ${err.message}"
                deps.logStore.record("POST", "/v1/chat/completions", null, 400, 0, errorMessage = msg)
                call.respondOpenAiError(HttpStatusCode.BadRequest, msg, code = "invalid_json")
                return@post
            }

            val model = resolveModel(request.model, deps)
            if (model == null) {
                val msg = "Model '${request.model}' is not registered in EdgeBridge AI."
                deps.logStore.record("POST", "/v1/chat/completions", request.model, 404, 0, errorMessage = msg)
                call.respondOpenAiError(
                    HttpStatusCode.NotFound,
                    msg,
                    code = "model_not_found",
                    param = "model",
                )
                return@post
            }

            if (request.messages.isEmpty()) {
                val msg = "messages array must not be empty."
                deps.logStore.record("POST", "/v1/chat/completions", model.id, 400, 0, errorMessage = msg)
                call.respondOpenAiError(HttpStatusCode.BadRequest, msg, param = "messages")
                return@post
            }

            val normalized = ChatRequestNormalizer.normalize(request)
            val completionId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(20)}"
            val createdSec = System.currentTimeMillis() / 1000L

            val lastUserPrompt = request.messages.lastOrNull { it.role.equals("user", ignoreCase = true) }
                ?.let { OpenAiContentParser.extractPlainText(it.content).take(600) }
                .orEmpty()
            val lastToolSnippet = request.messages.lastOrNull { it.role.equals("tool", ignoreCase = true) }
                ?.let { OpenAiContentParser.extractPlainText(it.content).take(400) }
                .orEmpty()

            if (request.stream) {
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.response.header(HttpHeaders.Connection, "keep-alive")
                var promptTokens = 0
                var completionTokens = 0
                var tps = 0.0
                var streamError: String? = null
                val traceTextBuf = StringBuilder()
                val traceReasonBuf = StringBuilder()
                val traceToolCalls = mutableListOf<OpenAiToolCall>()
                var traceCompacted = false
                var finalFinishReason = "stop"

                call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                    val roleChunk = ChatCompletionChunk(
                        id = completionId,
                        created = createdSec,
                        model = model.id,
                        choices = listOf(ChatChunkChoice(delta = ChatDelta(role = "assistant"))),
                    )
                    write("data: ${OpenAiJson.encodeToString(roleChunk)}\n\n")
                    flush()

                    deps.coordinator.streamChatCompletion(model, normalized).collect { event ->
                        when (event) {
                            is InferenceStreamEvent.Delta -> {
                                event.text?.let { if (traceTextBuf.length < 1200) traceTextBuf.append(it) }
                                event.reasoning?.let { if (traceReasonBuf.length < 600) traceReasonBuf.append(it) }
                                if (!event.text.isNullOrEmpty() || !event.reasoning.isNullOrEmpty()) {
                                    val chunk = ChatCompletionChunk(
                                        id = completionId,
                                        created = createdSec,
                                        model = model.id,
                                        choices = listOf(
                                            ChatChunkChoice(
                                                delta = ChatDelta(
                                                    content = event.text,
                                                    reasoningContent = event.reasoning,
                                                )
                                            )
                                        ),
                                    )
                                    write("data: ${OpenAiJson.encodeToString(chunk)}\n\n")
                                    flush()
                                }
                            }
                            is InferenceStreamEvent.ToolCalls -> {
                                traceToolCalls.addAll(event.calls)
                                val deltas = event.calls.mapIndexed { idx, tc ->
                                    OpenAiToolCallDelta(
                                        index = tc.index ?: idx,
                                        id = tc.id,
                                        type = tc.type,
                                        function = OpenAiToolCallFunctionDelta(
                                            name = tc.function.name,
                                            arguments = tc.function.arguments,
                                        ),
                                    )
                                }
                                val chunk = ChatCompletionChunk(
                                    id = completionId,
                                    created = createdSec,
                                    model = model.id,
                                    choices = listOf(
                                        ChatChunkChoice(delta = ChatDelta(toolCalls = deltas))
                                    ),
                                )
                                write("data: ${OpenAiJson.encodeToString(chunk)}\n\n")
                                flush()
                            }
                            is InferenceStreamEvent.ContextCompacted -> {
                                traceCompacted = true
                            }
                            is InferenceStreamEvent.Completed -> {
                                finalFinishReason = event.finishReason
                                promptTokens = event.promptTokens
                                completionTokens = event.completionTokens
                                tps = event.tokensPerSecond
                                val endChunk = ChatCompletionChunk(
                                    id = completionId,
                                    created = createdSec,
                                    model = model.id,
                                    choices = listOf(
                                        ChatChunkChoice(
                                            delta = ChatDelta(),
                                            finishReason = finalFinishReason,
                                        )
                                    ),
                                    usage = if (request.streamOptions?.includeUsage != false) {
                                        OpenAiUsage(
                                            promptTokens = promptTokens,
                                            completionTokens = completionTokens,
                                            totalTokens = promptTokens + completionTokens,
                                        )
                                    } else {
                                        null
                                    },
                                )
                                write("data: ${OpenAiJson.encodeToString(endChunk)}\n\n")
                                flush()
                            }
                            is InferenceStreamEvent.Error -> {
                                streamError = event.message
                                val errPayload = OpenAiErrorResponse(
                                    error = OpenAiErrorBody(message = event.message, code = event.code)
                                )
                                write("data: ${OpenAiJson.encodeToString(errPayload)}\n\n")
                                flush()
                            }
                        }
                    }

                    write("data: [DONE]\n\n")
                    flush()
                }

                val durMs = System.currentTimeMillis() - startedMs
                val stCode = if (streamError == null) 200 else 500
                deps.logStore.record(
                    method = "POST",
                    path = "/v1/chat/completions",
                    modelId = model.id,
                    statusCode = stCode,
                    durationMs = durMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    tokensPerSecond = tps,
                    stream = true,
                    errorMessage = streamError,
                )
                deps.logStore.recordDialog { id, ts ->
                    DialogTraceEntry(
                        id = id,
                        timestampMs = ts,
                        modelId = model.id,
                        stream = true,
                        statusCode = stCode,
                        durationMs = durMs,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        tokensPerSecond = tps,
                        messageCount = request.messages.size,
                        toolsCount = normalized.tools.size,
                        enableThinking = normalized.enableThinking,
                        wasCompacted = traceCompacted,
                        finishReason = finalFinishReason,
                        lastUserPrompt = lastUserPrompt,
                        lastToolOutputSnippet = lastToolSnippet,
                        reasoningSnippet = traceReasonBuf.toString().take(400),
                        assistantReply = traceTextBuf.toString().take(1000),
                        toolCalls = traceToolCalls.map { DialogToolTrace(it.function.name, it.function.arguments.take(300)) },
                        errorMessage = streamError,
                    )
                }
            } else {
                val textBuf = StringBuilder()
                val reasoningBuf = StringBuilder()
                val toolCalls = mutableListOf<OpenAiToolCall>()
                var finishReason = "stop"
                var promptTokens = 0
                var completionTokens = 0
                var tps = 0.0
                var traceCompacted = false
                var errorEvent: InferenceStreamEvent.Error? = null

                deps.coordinator.streamChatCompletion(model, normalized).collect { event ->
                    when (event) {
                        is InferenceStreamEvent.Delta -> {
                            event.text?.let { textBuf.append(it) }
                            event.reasoning?.let { reasoningBuf.append(it) }
                        }
                        is InferenceStreamEvent.ToolCalls -> toolCalls.addAll(event.calls)
                        is InferenceStreamEvent.ContextCompacted -> traceCompacted = true
                        is InferenceStreamEvent.Completed -> {
                            finishReason = event.finishReason
                            promptTokens = event.promptTokens
                            completionTokens = event.completionTokens
                            tps = event.tokensPerSecond
                        }
                        is InferenceStreamEvent.Error -> errorEvent = event
                    }
                }

                val err = errorEvent
                if (err != null) {
                    val status = HttpStatusCode.fromValue(err.statusCode)
                    val durMs = System.currentTimeMillis() - startedMs
                    deps.logStore.record(
                        method = "POST",
                        path = "/v1/chat/completions",
                        modelId = model.id,
                        statusCode = err.statusCode,
                        durationMs = durMs,
                        errorMessage = err.message,
                    )
                    deps.logStore.recordDialog { id, ts ->
                        DialogTraceEntry(
                            id = id,
                            timestampMs = ts,
                            modelId = model.id,
                            stream = false,
                            statusCode = err.statusCode,
                            durationMs = durMs,
                            messageCount = request.messages.size,
                            toolsCount = normalized.tools.size,
                            enableThinking = normalized.enableThinking,
                            wasCompacted = traceCompacted,
                            lastUserPrompt = lastUserPrompt,
                            lastToolOutputSnippet = lastToolSnippet,
                            errorMessage = err.message,
                        )
                    }
                    call.respondOpenAiError(status, err.message, code = err.code)
                    return@post
                }

                val response = ChatCompletionResponse(
                    id = completionId,
                    created = createdSec,
                    model = model.id,
                    choices = listOf(
                        ChatChoice(
                            message = OpenAiAssistantMessage(
                                content = if (toolCalls.isNotEmpty() && textBuf.isEmpty()) null else textBuf.toString(),
                                reasoningContent = reasoningBuf.toString().takeIf { it.isNotEmpty() },
                                toolCalls = toolCalls.takeIf { it.isNotEmpty() },
                            ),
                            finishReason = finishReason,
                        )
                    ),
                    usage = OpenAiUsage(
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        totalTokens = promptTokens + completionTokens,
                    ),
                )
                val durMs = System.currentTimeMillis() - startedMs
                deps.logStore.record(
                    method = "POST",
                    path = "/v1/chat/completions",
                    modelId = model.id,
                    statusCode = 200,
                    durationMs = durMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    tokensPerSecond = tps,
                    stream = false,
                )
                deps.logStore.recordDialog { id, ts ->
                    DialogTraceEntry(
                        id = id,
                        timestampMs = ts,
                        modelId = model.id,
                        stream = false,
                        statusCode = 200,
                        durationMs = durMs,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        tokensPerSecond = tps,
                        messageCount = request.messages.size,
                        toolsCount = normalized.tools.size,
                        enableThinking = normalized.enableThinking,
                        wasCompacted = traceCompacted,
                        finishReason = finishReason,
                        lastUserPrompt = lastUserPrompt,
                        lastToolOutputSnippet = lastToolSnippet,
                        reasoningSnippet = reasoningBuf.toString().take(400),
                        assistantReply = textBuf.toString().take(1000),
                        toolCalls = toolCalls.map { DialogToolTrace(it.function.name, it.function.arguments.take(300)) },
                    )
                }
                call.respond(response)
            }
        }

        post("/v1/completions") {
            val startedMs = System.currentTimeMillis()
            if (!call.verifyAuth(deps.configProvider())) return@post

            val rawBody = call.receiveText()
            val req = runCatching {
                OpenAiJson.decodeFromString<LegacyCompletionRequest>(rawBody)
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }

            val model = resolveModel(req.model, deps)
            if (model == null) {
                call.respondOpenAiError(
                    HttpStatusCode.NotFound,
                    "Model '${req.model}' not found.",
                    code = "model_not_found",
                )
                return@post
            }

            val promptText = OpenAiContentParser.extractInputStrings(req.prompt).joinToString("\n")
            val chatReq = ChatCompletionRequest(
                model = model.id,
                messages = listOf(OpenAiMessage(role = "user", content = JsonPrimitive(promptText))),
                temperature = req.temperature,
                topP = req.topP,
                topK = req.topK,
                maxTokens = req.maxTokens,
                stop = req.stop,
                seed = req.seed,
            )
            val normalized = ChatRequestNormalizer.normalize(chatReq)
            val textBuf = StringBuilder()
            var finishReason = "stop"
            var promptTokens = 0
            var completionTokens = 0
            var tps = 0.0
            var errEvent: InferenceStreamEvent.Error? = null

            deps.coordinator.streamChatCompletion(model, normalized).collect { event ->
                when (event) {
                    is InferenceStreamEvent.Delta -> event.text?.let { textBuf.append(it) }
                    is InferenceStreamEvent.Completed -> {
                        finishReason = event.finishReason
                        promptTokens = event.promptTokens
                        completionTokens = event.completionTokens
                        tps = event.tokensPerSecond
                    }
                    is InferenceStreamEvent.Error -> errEvent = event
                    is InferenceStreamEvent.ToolCalls,
                    is InferenceStreamEvent.ContextCompacted -> Unit
                }
            }

            val err = errEvent
            if (err != null) {
                call.respondOpenAiError(HttpStatusCode.fromValue(err.statusCode), err.message, code = err.code)
                return@post
            }

            deps.logStore.record(
                method = "POST",
                path = "/v1/completions",
                modelId = model.id,
                statusCode = 200,
                durationMs = System.currentTimeMillis() - startedMs,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                tokensPerSecond = tps,
            )
            call.respond(
                LegacyCompletionResponse(
                    id = "cmpl-${UUID.randomUUID().toString().replace("-", "").take(16)}",
                    created = System.currentTimeMillis() / 1000L,
                    model = model.id,
                    choices = listOf(
                        LegacyCompletionChoice(text = textBuf.toString(), finishReason = finishReason)
                    ),
                    usage = OpenAiUsage(promptTokens, completionTokens, promptTokens + completionTokens),
                )
            )
        }

        post("/v1/embeddings") {
            val startedMs = System.currentTimeMillis()
            if (!call.verifyAuth(deps.configProvider())) return@post

            val rawBody = call.receiveText()
            val req = runCatching {
                OpenAiJson.decodeFromString<EmbeddingsRequest>(rawBody)
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }

            val model = resolveModel(req.model, deps)
            if (model == null) {
                call.respondOpenAiError(
                    HttpStatusCode.NotFound,
                    "Model '${req.model}' not found.",
                    code = "model_not_found",
                )
                return@post
            }

            val inputs = OpenAiContentParser.extractInputStrings(req.input)
            if (inputs.isEmpty()) {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "input must not be empty.", param = "input")
                return@post
            }

            val result = try {
                deps.coordinator.computeEmbeddings(model, inputs, req.dimensions)
            } catch (t: Throwable) {
                val msg = t.message ?: "Embedding computation failed"
                deps.logStore.record("POST", "/v1/embeddings", model.id, 500, System.currentTimeMillis() - startedMs, errorMessage = msg)
                call.respondOpenAiError(HttpStatusCode.InternalServerError, msg, code = "embedding_error")
                return@post
            }

            deps.logStore.record(
                method = "POST",
                path = "/v1/embeddings",
                modelId = model.id,
                statusCode = 200,
                durationMs = System.currentTimeMillis() - startedMs,
                promptTokens = result.promptTokens,
            )
            call.respond(
                EmbeddingsResponse(
                    data = result.vectors.mapIndexed { idx, vec ->
                        EmbeddingObject(embedding = vec, index = idx)
                    },
                    model = model.id,
                    usage = EmbeddingUsage(result.promptTokens, result.promptTokens),
                )
            )
        }

        // --- Knowledge RAG, Experience Lessons, Skills & Downloads APIs ---

        get("/v1/knowledge/stats") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val ks = deps.knowledgeStore
            if (ks == null) {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@get
            }
            call.respond(ks.stats.value)
        }

        get("/v1/knowledge/documents") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val ks = deps.knowledgeStore
            if (ks == null) {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@get
            }
            call.respond(ks.documents.value)
        }

        delete("/v1/knowledge/documents/{id}") {
            if (!call.verifyAuth(deps.configProvider())) return@delete
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@delete
            }
            val id = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid document id")
                return@delete
            }
            val ok = ks.deleteDocument(id)
            call.respond(mapOf("deleted" to ok, "id" to id))
        }

        post("/v1/knowledge/ingest") {
            val startedMs = System.currentTimeMillis()
            if (!call.verifyAuth(deps.configProvider())) return@post
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<KnowledgeIngestRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            if (req.content.isBlank()) {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "content must not be blank", param = "content")
                return@post
            }
            val res = ks.ingestDocument(req.title, req.sourceUrl, req.docType, req.content)
            deps.logStore.record(
                method = "POST",
                path = "/v1/knowledge/ingest",
                modelId = res.embeddingModelId,
                statusCode = 200,
                durationMs = System.currentTimeMillis() - startedMs,
                promptTokens = res.chunksCreated,
            )
            call.respond(res)
        }

        post("/v1/knowledge/search") {
            if (!call.verifyAuth(deps.configProvider())) return@post
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<KnowledgeSearchRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            call.respond(ks.searchChunks(req.query, req.topK, req.docId))
        }

        get("/v1/knowledge/lessons") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@get
            }
            call.respond(ks.lessons.value)
        }

        post("/v1/knowledge/lessons") {
            if (!call.verifyAuth(deps.configProvider())) return@post
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<KnowledgeLessonRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            if (req.ruleText.isBlank()) {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "ruleText must not be blank", param = "ruleText")
                return@post
            }
            call.respond(ks.saveLesson(req.triggerText, req.ruleText, req.source))
        }

        post("/v1/knowledge/match_lessons") {
            if (!call.verifyAuth(deps.configProvider())) return@post
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<KnowledgeMatchLessonsRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            call.respond(ks.matchLessons(req.query, req.limit))
        }

        delete("/v1/knowledge/lessons/{id}") {
            if (!call.verifyAuth(deps.configProvider())) return@delete
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@delete
            }
            val id = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid lesson id")
                return@delete
            }
            call.respond(mapOf("deleted" to ks.deleteLesson(id), "id" to id))
        }

        get("/v1/knowledge/skills") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@get
            }
            val name = call.request.queryParameters["name"]?.trim()
            if (!name.isNullOrEmpty()) {
                val skill = ks.getSkill(name)
                if (skill == null) {
                    call.respondOpenAiError(HttpStatusCode.NotFound, "Skill '$name' not found")
                    return@get
                }
                call.respond(skill)
                return@get
            }
            val full = call.request.queryParameters["full"] == "true"
            if (full) {
                call.respond(ks.skills.value)
            } else {
                call.respond(ks.skills.value.map { KnowledgeSkillSummaryDto(it.name, it.summary, it.isBuiltIn) })
            }
        }

        post("/v1/knowledge/skills") {
            if (!call.verifyAuth(deps.configProvider())) return@post
            val ks = deps.knowledgeStore ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "KnowledgeStore is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<KnowledgeSkillRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            if (req.name.isBlank() || req.instructions.isBlank()) {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "name and instructions are required")
                return@post
            }
            call.respond(ks.saveSkill(req.name, req.summary, req.instructions))
        }

        post("/v1/files/save") {
            if (!call.verifyAuth(deps.configProvider())) return@post
            val exporter = deps.downloadsExporter ?: run {
                call.respondOpenAiError(HttpStatusCode.ServiceUnavailable, "DownloadsExporter is not configured.")
                return@post
            }
            val req = runCatching {
                OpenAiJson.decodeFromString<SaveFileRequest>(call.receiveText())
            }.getOrElse { err ->
                call.respondOpenAiError(HttpStatusCode.BadRequest, "Invalid JSON: ${err.message}")
                return@post
            }
            if (req.content.isBlank()) {
                call.respondOpenAiError(HttpStatusCode.BadRequest, "content must not be blank", param = "content")
                return@post
            }
            val res = exporter.saveTextToDownloads(req.fileName, req.content)
            deps.logStore.record(
                method = "POST",
                path = "/v1/files/save",
                modelId = res.fileName,
                statusCode = if (res.ok) 200 else 500,
                durationMs = 0,
                errorMessage = res.error,
            )
            call.respond(if (res.ok) HttpStatusCode.OK else HttpStatusCode.InternalServerError, res)
        }
    }
}

private fun resolveModel(requestedId: String, deps: OpenAiServerDependencies): RegisteredModel? {
    val models = deps.modelsProvider()
    if (requestedId.equals("default", ignoreCase = true) || requestedId.equals("local", ignoreCase = true)) {
        val defaultId = deps.configProvider().defaultModelId
        if (!defaultId.isNullOrBlank()) {
            models.firstOrNull { it.id == defaultId }?.let { return it }
        }
        return models.firstOrNull()
    }
    return models.firstOrNull { it.id.equals(requestedId, ignoreCase = true) }
        ?: models.firstOrNull { it.displayName.equals(requestedId, ignoreCase = true) }
}

private fun toOpenAiModelObject(
    model: RegisteredModel,
    isLoaded: Boolean,
    activeAccelerator: String?,
): OpenAiModelObject {
    return OpenAiModelObject(
        id = model.id,
        created = model.addedAtMs / 1000L,
        edgebridge = EdgeBridgeModelMetadata(
            engine = model.engineType.id,
            format = model.format.extension,
            loaded = isLoaded,
            activeAccelerator = if (isLoaded) activeAccelerator else null,
            modalities = model.capabilities.modalityList(),
            supportsThinking = model.capabilities.supportsThinking,
            supportsTools = model.capabilities.supportsToolCalling,
            supportsStructuredOutput = model.capabilities.supportsStructuredOutput,
            isEmbedding = model.capabilities.isEmbeddingModel,
            maxContextTokens = model.capabilities.maxContextTokens,
        ),
    )
}

private suspend fun ApplicationCall.verifyAuth(config: ServerConfig): Boolean {
    if (!config.apiKeyEnabled || config.apiKey.isBlank()) return true
    val authHeader = request.headers[HttpHeaders.Authorization]
    val token = authHeader?.removePrefix("Bearer ")?.trim()
    if (token != config.apiKey) {
        respondOpenAiError(
            status = HttpStatusCode.Unauthorized,
            message = "Invalid or missing Bearer API key.",
            type = "authentication_error",
            code = "invalid_api_key",
        )
        return false
    }
    return true
}

private suspend fun ApplicationCall.respondOpenAiError(
    status: HttpStatusCode,
    message: String,
    type: String = "invalid_request_error",
    param: String? = null,
    code: String? = null,
) {
    respond(
        status,
        OpenAiErrorResponse(
            error = OpenAiErrorBody(
                message = message,
                type = type,
                param = param,
                code = code,
            )
        ),
    )
}
