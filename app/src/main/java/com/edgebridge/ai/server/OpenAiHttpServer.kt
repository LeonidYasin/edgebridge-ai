package com.edgebridge.ai.server

import com.edgebridge.ai.BuildConfig
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.ChatRequestNormalizer
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.RegisteredModel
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
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.util.UUID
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
                    availableEngines = availability,
                    uptimeSeconds = uptime,
                    availableMemoryMb = mem.availableMb,
                    totalMemoryMb = mem.totalMb,
                )
            )
        }

        get("/v1/models") {
            if (!call.verifyAuth(deps.configProvider())) return@get
            val runtime = deps.coordinator.state.value
            val models = deps.modelsProvider().map { model ->
                toOpenAiModelObject(model, runtime.loadedModelId == model.id, runtime.activeAccelerator)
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
                toOpenAiModelObject(model, runtime.loadedModelId == model.id, runtime.activeAccelerator)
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

            if (request.stream) {
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.response.header(HttpHeaders.Connection, "keep-alive")
                var promptTokens = 0
                var completionTokens = 0
                var tps = 0.0
                var streamError: String? = null

                call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                    val roleChunk = ChatCompletionChunk(
                        id = completionId,
                        created = createdSec,
                        model = model.id,
                        choices = listOf(ChatChunkChoice(delta = ChatDelta(role = "assistant"))),
                    )
                    write("data: ${OpenAiJson.encodeToString(roleChunk)}\n\n")
                    flush()

                    var finalFinishReason = "stop"
                    deps.coordinator.streamChatCompletion(model, normalized).collect { event ->
                        when (event) {
                            is InferenceStreamEvent.Delta -> {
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

                deps.logStore.record(
                    method = "POST",
                    path = "/v1/chat/completions",
                    modelId = model.id,
                    statusCode = if (streamError == null) 200 else 500,
                    durationMs = System.currentTimeMillis() - startedMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    tokensPerSecond = tps,
                    stream = true,
                    errorMessage = streamError,
                )
            } else {
                val textBuf = StringBuilder()
                val reasoningBuf = StringBuilder()
                val toolCalls = mutableListOf<OpenAiToolCall>()
                var finishReason = "stop"
                var promptTokens = 0
                var completionTokens = 0
                var tps = 0.0
                var errorEvent: InferenceStreamEvent.Error? = null

                deps.coordinator.streamChatCompletion(model, normalized).collect { event ->
                    when (event) {
                        is InferenceStreamEvent.Delta -> {
                            event.text?.let { textBuf.append(it) }
                            event.reasoning?.let { reasoningBuf.append(it) }
                        }
                        is InferenceStreamEvent.ToolCalls -> toolCalls.addAll(event.calls)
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
                    deps.logStore.record(
                        method = "POST",
                        path = "/v1/chat/completions",
                        modelId = model.id,
                        statusCode = err.statusCode,
                        durationMs = System.currentTimeMillis() - startedMs,
                        errorMessage = err.message,
                    )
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
                deps.logStore.record(
                    method = "POST",
                    path = "/v1/chat/completions",
                    modelId = model.id,
                    statusCode = 200,
                    durationMs = System.currentTimeMillis() - startedMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    tokensPerSecond = tps,
                    stream = false,
                )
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
                    is InferenceStreamEvent.ToolCalls -> Unit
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
