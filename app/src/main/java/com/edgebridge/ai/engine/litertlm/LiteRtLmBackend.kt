package com.edgebridge.ai.engine.litertlm

import android.content.ComponentCallbacks2
import android.content.Context
import com.edgebridge.ai.core.AcceleratorPreference
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.EmbeddingResult
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.InferenceBackend
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.ModelCapabilities
import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.NormalizedMessage
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.openai.OpenAiContentParser
import com.edgebridge.ai.openai.OpenAiResponseFormat
import com.edgebridge.ai.openai.OpenAiToolCall
import com.edgebridge.ai.openai.OpenAiToolCallFunction
import com.edgebridge.ai.openai.OpenAiToolDefinition
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BackendType
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolChoice
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class LiteRtLmBackend(
    private val context: Context,
) : InferenceBackend {

    override val engineType: EngineType = EngineType.LITERT_LM

    private val llmMutex = Mutex()
    private val embeddingMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private var loadedLlmModel: RegisteredModel? = null
    private var llmEngine: Engine? = null
    private var llmAcceleratorLabel: String? = null

    private var loadedEmbeddingModel: RegisteredModel? = null
    private var embeddingEngine: EmbeddingEngine? = null
    private var embeddingAcceleratorLabel: String? = null

    private var activeConversation: Conversation? = null
    private var cachedHistory: CachedTurnHistory? = null

    @Volatile
    private var activeGeneratingConversation: Conversation? = null

    override suspend fun checkAvailability(): BackendAvailability {
        return BackendAvailability(
            available = true,
            summary = "LiteRT-LM Android SDK active",
            details = "Supports .litertlm bundles (Gemma 4/3, Qwen, Llama, Phi, EmbeddingGemma) with NPU/GPU/CPU.",
        )
    }

    override suspend fun inspectModel(filePath: String): ModelCapabilities = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            return@withContext ModelCapabilities(inspectionError = "Model file does not exist: $filePath")
        }
        try {
            ModelInfo.from(file.absolutePath).use { info ->
                val modalities = info.inputModalities()
                val backends = info.supportedBackends(Modality.TEXT).map { it.name }
                val socName = info.socName(Modality.TEXT)
                val maxContext = info.maxContextTokens().takeIf { it > 0 } ?: 4096
                val minRuntime = info.minRuntimeVersion()

                when (info) {
                    is ModelInfo.Llm -> {
                        val sampler = runCatching { info.defaultSamplerParams() }.getOrNull()
                        ModelCapabilities(
                            supportsText = modalities.text,
                            supportsVision = modalities.vision,
                            supportsAudio = modalities.audio,
                            supportsVideo = modalities.video,
                            supportsThinking = runCatching { info.supportsThinking() }.getOrDefault(false),
                            supportsToolCalling = runCatching { info.supportsFunctionCalling() }.getOrDefault(false),
                            supportsStructuredOutput = true,
                            isEmbeddingModel = false,
                            maxContextTokens = maxContext,
                            supportedAccelerators = backends.ifEmpty { listOf("CPU") },
                            npuSocName = socName,
                            defaultTemperature = sampler?.temperature?.toDouble(),
                            defaultTopK = sampler?.topK,
                            defaultTopP = sampler?.topP?.toDouble(),
                            minRuntimeVersion = minRuntime,
                        )
                    }
                    is ModelInfo.Embedding -> {
                        ModelCapabilities(
                            supportsText = modalities.text,
                            supportsVision = modalities.vision,
                            supportsAudio = modalities.audio,
                            supportsVideo = modalities.video,
                            isEmbeddingModel = true,
                            maxContextTokens = maxContext,
                            embeddingDimension = info.dimension(),
                            supportedAccelerators = backends.ifEmpty { listOf("CPU") },
                            npuSocName = socName,
                            minRuntimeVersion = minRuntime,
                        )
                    }
                    is ModelInfo.Unknown -> {
                        ModelCapabilities(
                            supportsText = modalities.text,
                            supportsVision = modalities.vision,
                            supportsAudio = modalities.audio,
                            supportsVideo = modalities.video,
                            maxContextTokens = maxContext,
                            supportedAccelerators = backends.ifEmpty { listOf("CPU") },
                            npuSocName = socName,
                            minRuntimeVersion = minRuntime,
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            ModelCapabilities(
                inspectionError = t.message ?: "Failed to inspect .litertlm metadata",
            )
        }
    }

    override suspend fun ensureLoaded(model: RegisteredModel) {
        if (model.capabilities.isEmbeddingModel) {
            embeddingMutex.withLock {
                if (loadedEmbeddingModel?.id == model.id && embeddingEngine != null) return
                unloadEmbeddingLocked()
                withContext(Dispatchers.IO) {
                    loadEmbeddingModelLocked(model)
                }
            }
        } else {
            llmMutex.withLock {
                if (loadedLlmModel?.id == model.id && llmEngine != null) return
                unloadLlmLocked()
                withContext(Dispatchers.IO) {
                    loadLlmModelLocked(model)
                }
            }
        }
    }

    override suspend fun unload() {
        llmMutex.withLock { unloadLlmLocked() }
        embeddingMutex.withLock { unloadEmbeddingLocked() }
    }

    override suspend fun unloadLlm() {
        llmMutex.withLock { unloadLlmLocked() }
    }

    override suspend fun unloadEmbedding() {
        embeddingMutex.withLock { unloadEmbeddingLocked() }
    }

    override fun loadedModelId(): String? = loadedLlmModel?.id ?: loadedEmbeddingModel?.id

    override fun loadedLlmModelId(): String? = loadedLlmModel?.id

    override fun loadedEmbeddingModelId(): String? = loadedEmbeddingModel?.id

    override fun activeAcceleratorName(): String? = llmAcceleratorLabel ?: embeddingAcceleratorLabel

    override fun llmAcceleratorName(): String? = llmAcceleratorLabel

    override fun embeddingAcceleratorName(): String? = embeddingAcceleratorLabel

    override fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent> = callbackFlow {
        val engine = llmMutex.withLock {
            if (loadedLlmModel?.id != model.id || llmEngine == null) {
                unloadLlmLocked()
                loadLlmModelLocked(model)
            }
            llmEngine
        }

        if (engine == null) {
            trySend(
                InferenceStreamEvent.Error(
                    message = "Model ${model.id} is an embedding model and cannot serve chat completions.",
                    code = "model_not_chat",
                    statusCode = 400,
                )
            )
            close()
            return@callbackFlow
        }

        val nonSystemMessages = request.messages.filter { it.role != "system" }
        if (nonSystemMessages.isEmpty()) {
            trySend(
                InferenceStreamEvent.Error(
                    message = "Request must contain at least one non-system message.",
                    code = "invalid_messages",
                    statusCode = 400,
                )
            )
            close()
            return@callbackFlow
        }

        val systemText = request.messages
            .filter { it.role == "system" }
            .joinToString("\n\n") { OpenAiContentPartsText(it.parts) }
            .trim()

        val effectiveMaxOut = (request.maxTokens ?: model.runtimeSettings.maxOutputTokens).coerceAtLeast(1)
        val enableThinking = request.enableThinking ?: model.runtimeSettings.enableThinkingByDefault
        val requestedBudget = request.thinkingTokenBudget ?: model.runtimeSettings.thinkingTokenBudget
        val thinkingBudget = if (enableThinking && requestedBudget < 0 && effectiveMaxOut <= 4096) {
            // Reserve at least 1/3 of maxOutputTokens for the final user-visible answer.
            ((effectiveMaxOut * 2) / 3).coerceAtLeast(64)
        } else {
            requestedBudget
        }

        val samplerConfig = SamplerConfig(
            topK = (request.topK ?: model.capabilities.defaultTopK ?: 40).coerceAtLeast(1),
            topP = (request.topP ?: model.capabilities.defaultTopP ?: 0.95).coerceIn(0.0, 1.0),
            temperature = (request.temperature ?: model.capabilities.defaultTemperature ?: 0.7).coerceAtLeast(0.0),
            seed = request.seed ?: 0,
        )

        val signature = ConversationSignature(
            modelId = model.id,
            systemPromptKey = systemText,
            toolsKey = request.tools.toString(),
            responseFormatKey = request.responseFormat?.toString().orEmpty(),
            thinkingKey = "$enableThinking:$thinkingBudget",
            samplerKey = samplerConfig.toString(),
        )

        val reuseDecision = ConversationReusePolicy.evaluate(
            cached = cachedHistory,
            incomingSignature = signature,
            incomingNonSystemMessages = nonSystemMessages,
        )

        val toolCallIdToName = buildToolCallNameIndex(nonSystemMessages)

        val conversation: Conversation = try {
            llmMutex.withLock {
                when (reuseDecision) {
                    is SessionMatchDecision.ReuseAndSendDelta -> {
                        val existing = activeConversation
                        if (existing != null && existing.isAlive) {
                            existing
                        } else {
                            createFreshConversation(
                                engine = engine,
                                model = model,
                                systemText = systemText,
                                initialHistory = nonSystemMessages.dropLast(1),
                                toolCallIdToName = toolCallIdToName,
                                request = request,
                                samplerConfig = samplerConfig,
                                enableThinking = enableThinking,
                                thinkingBudget = thinkingBudget,
                            ).also { activeConversation = it }
                        }
                    }
                    SessionMatchDecision.RecreateFromScratch -> {
                        closeConversationLocked()
                        createFreshConversation(
                            engine = engine,
                            model = model,
                            systemText = systemText,
                            initialHistory = nonSystemMessages.dropLast(1),
                            toolCallIdToName = toolCallIdToName,
                            request = request,
                            samplerConfig = samplerConfig,
                            enableThinking = enableThinking,
                            thinkingBudget = thinkingBudget,
                        ).also { activeConversation = it }
                    }
                }
            }
        } catch (t: Throwable) {
            trySend(
                InferenceStreamEvent.Error(
                    message = "Failed to prepare LiteRT-LM conversation: ${t.message ?: t::class.simpleName}",
                    code = "conversation_init_error",
                    statusCode = 500,
                )
            )
            close()
            return@callbackFlow
        }

        val lastMessage = toLiteRtMessage(nonSystemMessages.last(), toolCallIdToName)
        val repetitionPenalty = if (
            request.repetitionPenalty != null ||
            request.presencePenalty != null ||
            request.frequencyPenalty != null
        ) {
            RepetitionPenaltyConfig(
                repetitionPenalty = request.repetitionPenalty?.toFloat()?.coerceAtLeast(1.0f),
                presencePenalty = request.presencePenalty?.toFloat(),
                frequencyPenalty = request.frequencyPenalty?.toFloat(),
            )
        } else {
            null
        }

        val responseFormat = mapResponseFormat(request.responseFormat)
        val toolChoice = mapToolChoice(request.toolChoice)
        val thinkingConfig = ThinkingConfig(
            enableThinking = enableThinking,
            thinkingTokenBudget = thinkingBudget,
        )
        val extraContext = mapOf<String, Any>(
            "enable_thinking" to enableThinking,
        )

        val tokensBefore = runCatching { conversation.getTokenCount() }.getOrDefault(0)
        val startMs = System.currentTimeMillis()
        val textAccumulator = StringBuilder()
        val reasoningAccumulator = StringBuilder()
        val collectedToolCalls = mutableListOf<OpenAiToolCall>()
        val stopSequences = request.stopSequences
        var stoppedBySequence = false
        var chunkCounter = 0

        activeGeneratingConversation = conversation

        try {
            conversation.sendMessageAsync(
                message = lastMessage,
                callback = object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (stoppedBySequence) return

                        val thoughtChunk = message.channels["thought"] ?: message.channels["thinking"]
                        if (!thoughtChunk.isNullOrEmpty()) {
                            reasoningAccumulator.append(thoughtChunk)
                            trySend(InferenceStreamEvent.Delta(reasoning = thoughtChunk))
                        }

                        val textChunk = message.contents.toString()
                        if (textChunk.isNotEmpty()) {
                            chunkCounter++
                            if (stopSequences.isEmpty()) {
                                textAccumulator.append(textChunk)
                                trySend(InferenceStreamEvent.Delta(text = textChunk))
                            } else {
                                val prevLen = textAccumulator.length
                                textAccumulator.append(textChunk)
                                val combined = textAccumulator.toString()
                                val hit = stopSequences
                                    .mapNotNull { seq ->
                                        val idx = combined.indexOf(seq)
                                        if (idx >= 0) idx else null
                                    }
                                    .minOrNull()
                                if (hit != null) {
                                    stoppedBySequence = true
                                    val allowedDelta = combined.substring(prevLen, hit.coerceAtLeast(prevLen))
                                    if (allowedDelta.isNotEmpty()) {
                                        trySend(InferenceStreamEvent.Delta(text = allowedDelta))
                                    }
                                    textAccumulator.setLength(hit)
                                    runCatching { conversation.cancelProcess() }
                                } else {
                                    trySend(InferenceStreamEvent.Delta(text = textChunk))
                                }
                            }
                        }

                        if (message.toolCalls.isNotEmpty()) {
                            val mappedCalls = message.toolCalls.mapIndexed { idx, call ->
                                OpenAiToolCall(
                                    id = "call_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                                    type = "function",
                                    function = OpenAiToolCallFunction(
                                        name = call.name,
                                        arguments = mapToJsonObject(call.arguments).toString(),
                                    ),
                                    index = idx,
                                )
                            }
                            collectedToolCalls.addAll(mappedCalls)
                            trySend(InferenceStreamEvent.ToolCalls(mappedCalls))
                        }
                    }

                    @OptIn(ExperimentalApi::class)
                    override fun onDone() {
                        activeGeneratingConversation = null
                        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        val benchmark = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
                        val tokensAfter = runCatching { conversation.getTokenCount() }.getOrDefault(tokensBefore)
                        val toolCallChars = collectedToolCalls.sumOf { it.function.name.length + it.function.arguments.length + 12 }
                        val textAndThoughtEstimate = (estimateTokenCount(
                            textAccumulator.toString() + reasoningAccumulator.toString()
                        ) + (toolCallChars / 3)).coerceAtLeast(chunkCounter.coerceAtLeast(1))

                        val completionTokens = benchmark?.lastDecodeTokenCount?.takeIf { it > 0 }
                            ?: textAndThoughtEstimate
                        val promptTokens = benchmark?.lastPrefillTokenCount?.takeIf { it > 0 }
                            ?: tokensBefore.takeIf { it > 0 }
                            ?: ContextAutoSummarizer.estimateRequestTokens(request)
                        val tps = benchmark?.lastDecodeTokensPerSecond?.takeIf { it > 0.0 }
                            ?: (completionTokens * 1000.0 / elapsedMs.toDouble())

                        val finishReason = when {
                            collectedToolCalls.isNotEmpty() -> "tool_calls"
                            stoppedBySequence -> "stop"
                            request.maxTokens != null && completionTokens >= request.maxTokens -> "length"
                            else -> "stop"
                        }

                        // Record assistant response in turn cache so next turn can reuse KV cache.
                        val assistantKey = buildAssistantCacheKey(
                            text = textAccumulator.toString(),
                            toolCalls = collectedToolCalls,
                        )
                        cachedHistory = CachedTurnHistory(
                            signature = signature,
                            messageKeys = nonSystemMessages.map { it.rawKey } + assistantKey,
                        )

                        trySend(
                            InferenceStreamEvent.Completed(
                                finishReason = finishReason,
                                promptTokens = promptTokens,
                                completionTokens = completionTokens,
                                totalTimeMs = elapsedMs,
                                tokensPerSecond = tps,
                            )
                        )
                        close()
                    }

                    override fun onError(throwable: Throwable) {
                        activeGeneratingConversation = null
                        if (stoppedBySequence) {
                            onDone()
                            return
                        }
                        // Invalidate conversation cache on native error to stay clean
                        cachedHistory = null
                        trySend(
                            InferenceStreamEvent.Error(
                                message = throwable.message ?: "LiteRT-LM generation error",
                                code = "litertlm_runtime_error",
                                statusCode = 500,
                            )
                        )
                        close()
                    }
                },
                extraContext = extraContext,
                repetitionPenaltyConfig = repetitionPenalty,
                maxOutputToken = request.maxTokens ?: model.runtimeSettings.maxOutputTokens,
                thinkingConfig = thinkingConfig,
                responseFormat = responseFormat,
                toolChoice = toolChoice,
            )
        } catch (t: Throwable) {
            activeGeneratingConversation = null
            cachedHistory = null
            trySend(
                InferenceStreamEvent.Error(
                    message = t.message ?: "Failed to dispatch inference request",
                    code = "litertlm_dispatch_error",
                    statusCode = 500,
                )
            )
            close()
        }

        awaitClose {
            if (activeGeneratingConversation === conversation) {
                runCatching { conversation.cancelProcess() }
                activeGeneratingConversation = null
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult = withContext(Dispatchers.IO) {
        val embEngine = embeddingMutex.withLock {
            if (loadedEmbeddingModel?.id != model.id || embeddingEngine == null) {
                unloadEmbeddingLocked()
                loadEmbeddingModelLocked(model)
            }
            embeddingEngine
        } ?: throw IllegalStateException(
            "Model ${model.id} is not an embedding model (or failed to initialize EmbeddingEngine)."
        )

        val options = EmbeddingOptions(
            normalize = true,
            outputSize = dimensions,
        )
        val batch = inputs.map { listOf(InputData.Text(it)) }
        val responses = embEngine.computeEmbeddingBatchAsync(batch, options)
        val vectors = responses.map { it.embedding.toList() }
        val tokenEstimate = inputs.sumOf { estimateTokenCount(it) }
        EmbeddingResult(vectors = vectors, promptTokens = tokenEstimate)
    }

    override suspend fun cancelActive() {
        activeGeneratingConversation?.let { conv ->
            runCatching { conv.cancelProcess() }
        }
    }

    override suspend fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            unload()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            llmMutex.withLock {
                closeConversationLocked()
            }
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun loadEmbeddingModelLocked(model: RegisteredModel) {
        val cacheDir = File(context.cacheDir, "litertlm_cache/${model.id}").apply { mkdirs() }
        val candidates = resolveAcceleratorCandidates(model)
        var lastError: Throwable? = null
        for ((label, backend) in candidates) {
            try {
                val cfg = EmbeddingEngineConfig(
                    modelPath = model.filePath,
                    backend = backend,
                    visionBackend = if (model.capabilities.supportsVision) Backend.GPU() else null,
                    audioBackend = if (model.capabilities.supportsAudio) Backend.CPU(model.runtimeSettings.cpuThreads) else null,
                    cacheDir = cacheDir.absolutePath,
                )
                val engine = EmbeddingEngine(cfg)
                engine.initialize()
                embeddingEngine = engine
                loadedEmbeddingModel = model
                embeddingAcceleratorLabel = label
                return
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IllegalStateException(
            "Unable to initialize EmbeddingEngine for ${model.displayName}: ${lastError?.message}",
            lastError,
        )
    }

    @OptIn(ExperimentalApi::class)
    private fun loadLlmModelLocked(model: RegisteredModel) {
        if (model.capabilities.isEmbeddingModel) {
            throw IllegalStateException("Model ${model.displayName} is an embedding model and cannot be loaded as an LLM.")
        }
        val cacheDir = File(context.cacheDir, "litertlm_cache/${model.id}").apply { mkdirs() }
        val candidates = resolveAcceleratorCandidates(model)
        ExperimentalFlags.enableBenchmark = true
        var lastError: Throwable? = null
        for ((label, backend) in candidates) {
            try {
                val visionBackend = if (model.capabilities.supportsVision) {
                    toLiteRtBackend(model.runtimeSettings.visionAccelerator, model.runtimeSettings.cpuThreads)
                } else {
                    null
                }
                val audioBackend = if (model.capabilities.supportsAudio) {
                    toLiteRtBackend(model.runtimeSettings.audioAccelerator, model.runtimeSettings.cpuThreads)
                } else {
                    null
                }
                val cfg = EngineConfig(
                    modelPath = model.filePath,
                    backend = backend,
                    visionBackend = visionBackend,
                    audioBackend = audioBackend,
                    maxNumTokens = model.runtimeSettings.contextLength ?: model.capabilities.maxContextTokens,
                    cacheDir = cacheDir.absolutePath,
                )
                val engine = Engine(cfg)
                engine.initialize()
                llmEngine = engine
                loadedLlmModel = model
                llmAcceleratorLabel = label
                return
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IllegalStateException(
            "Unable to initialize LiteRT-LM Engine for ${model.displayName}: ${lastError?.message}",
            lastError,
        )
    }

    @OptIn(ExperimentalApi::class)
    private fun createFreshConversation(
        engine: Engine,
        model: RegisteredModel,
        systemText: String,
        initialHistory: List<NormalizedMessage>,
        toolCallIdToName: Map<String, String>,
        request: NormalizedChatRequest,
        samplerConfig: SamplerConfig,
        enableThinking: Boolean,
        thinkingBudget: Int,
    ): Conversation {
        ExperimentalFlags.enableConversationConstrainedDecoding =
            request.tools.isNotEmpty() || request.responseFormat != null

        val toolsProviders = buildToolProviders(request.tools)
        val initialLiteRtMessages = initialHistory.map { msg ->
            toLiteRtMessage(msg, toolCallIdToName)
        }

        val config = ConversationConfig(
            systemInstruction = systemText.takeIf { it.isNotEmpty() }?.let { Contents.of(it) },
            initialMessages = initialLiteRtMessages,
            tools = toolsProviders,
            samplerConfig = samplerConfig,
            automaticToolCalling = false,
            extraContext = mapOf("enable_thinking" to enableThinking),
            maxOutputToken = request.maxTokens ?: model.runtimeSettings.maxOutputTokens,
            thinkingConfig = ThinkingConfig(
                enableThinking = enableThinking,
                thinkingTokenBudget = thinkingBudget,
            ),
            enableResponseFormat = request.responseFormat != null &&
                request.responseFormat.type != "text",
        )
        return engine.createConversation(config)
    }

    private fun buildToolProviders(tools: List<OpenAiToolDefinition>): List<ToolProvider> {
        return tools.map { toolDef ->
            val schemaObject = kotlinx.serialization.json.buildJsonObject {
                put("name", JsonPrimitive(toolDef.function.name))
                toolDef.function.description?.let { put("description", JsonPrimitive(it)) }
                toolDef.function.parameters?.let { put("parameters", it) }
            }.toString()

            tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString(): String = schemaObject
                override fun execute(paramsJsonString: String): String {
                    // External OpenAI clients execute tools themselves (automaticToolCalling = false).
                    return "{}"
                }
            })
        }
    }

    private fun mapToolChoice(toolChoice: JsonElement?): ToolChoice? {
        if (toolChoice == null) return null
        return when (toolChoice) {
            is JsonPrimitive -> when (toolChoice.contentOrNull?.lowercase()) {
                "auto" -> ToolChoice.Auto
                "none" -> ToolChoice.None
                "required" -> ToolChoice.Required
                else -> null
            }
            is JsonObject -> {
                val fnName = toolChoice["function"]
                    ?.jsonObject
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                if (!fnName.isNullOrBlank()) ToolChoice.ForcedFunction(fnName) else null
            }
            else -> null
        }
    }

    private fun mapResponseFormat(format: OpenAiResponseFormat?): ResponseFormat? {
        if (format == null) return null
        return when (format.type.lowercase()) {
            "json_object" -> ResponseFormat.json("""{"type":"object"}""")
            "json_schema" -> {
                val schemaStr = format.jsonSchema?.schema?.toString() ?: """{"type":"object"}"""
                ResponseFormat.json(schemaStr)
            }
            else -> null
        }
    }

    private fun toLiteRtMessage(
        msg: NormalizedMessage,
        toolCallIdToName: Map<String, String>,
    ): Message {
        val contentList = msg.parts.mapNotNull { part ->
            when (part) {
                is OpenAiContentParser.ParsedPart.Text -> Content.Text(part.text)
                is OpenAiContentParser.ParsedPart.ImageData -> Content.ImageBytes(part.bytes)
                is OpenAiContentParser.ParsedPart.ImagePath -> Content.ImageFile(part.path)
                is OpenAiContentParser.ParsedPart.AudioData -> Content.AudioBytes(part.bytes)
                is OpenAiContentParser.ParsedPart.AudioPath -> Content.AudioFile(part.path)
            }
        }
        val contents = if (contentList.isEmpty()) Contents.of("") else Contents.of(contentList)

        return when (msg.role) {
            "system" -> Message.system(contents)
            "assistant" -> {
                val calls = msg.toolCalls.map { tc ->
                    val argsMap = parseJsonStringToMap(tc.function.arguments)
                    ToolCall(tc.function.name, argsMap)
                }
                Message.model(contents = contents, toolCalls = calls)
            }
            "tool" -> {
                val toolName = msg.name
                    ?: msg.toolCallId?.let { toolCallIdToName[it] }
                    ?: "tool"
                val rawText = OpenAiContentPartsText(msg.parts)
                val parsedPayload: Any? = runCatching {
                    val elem = json.parseToJsonElement(rawText)
                    jsonElementToKotlinValue(elem)
                }.getOrElse { rawText }
                Message.tool(Contents.of(Content.ToolResponse(name = toolName, response = parsedPayload)))
            }
            else -> Message.user(contents)
        }
    }

    private fun buildToolCallNameIndex(messages: List<NormalizedMessage>): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (msg in messages) {
            for (tc in msg.toolCalls) {
                map[tc.id] = tc.function.name
            }
        }
        return map
    }

    private fun resolveAcceleratorCandidates(model: RegisteredModel): List<Pair<String, Backend>> {
        val threads = model.runtimeSettings.cpuThreads.coerceIn(1, 16)
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val supported = model.capabilities.supportedAccelerators.map { it.uppercase() }

        return when (model.runtimeSettings.preferredAccelerator) {
            AcceleratorPreference.NPU -> listOf(
                "NPU" to Backend.NPU(nativeLibDir),
                "GPU" to Backend.GPU(),
                "CPU" to Backend.CPU(threads),
            )
            AcceleratorPreference.GPU -> listOf(
                "GPU" to Backend.GPU(),
                "CPU" to Backend.CPU(threads),
            )
            AcceleratorPreference.CPU -> listOf(
                "CPU" to Backend.CPU(threads),
            )
            AcceleratorPreference.AUTO -> buildList {
                if (supported.contains(BackendType.NPU.name)) {
                    add("NPU" to Backend.NPU(nativeLibDir))
                }
                if (supported.contains(BackendType.GPU.name) || supported.isEmpty()) {
                    add("GPU" to Backend.GPU())
                }
                add("CPU" to Backend.CPU(threads))
            }
        }
    }

    private fun toLiteRtBackend(pref: AcceleratorPreference, cpuThreads: Int): Backend {
        val threads = cpuThreads.coerceIn(1, 16)
        return when (pref) {
            AcceleratorPreference.NPU -> Backend.NPU(context.applicationInfo.nativeLibraryDir)
            AcceleratorPreference.GPU, AcceleratorPreference.AUTO -> Backend.GPU()
            AcceleratorPreference.CPU -> Backend.CPU(threads)
        }
    }

    private fun unloadLlmLocked() {
        closeConversationLocked()
        runCatching { llmEngine?.close() }
        llmEngine = null
        loadedLlmModel = null
        llmAcceleratorLabel = null
    }

    private fun unloadEmbeddingLocked() {
        runCatching { embeddingEngine?.close() }
        embeddingEngine = null
        loadedEmbeddingModel = null
        embeddingAcceleratorLabel = null
    }

    private fun closeConversationLocked() {
        cachedHistory = null
        activeGeneratingConversation = null
        activeConversation?.let { conv ->
            if (conv.isAlive) {
                runCatching { conv.close() }
            }
        }
        activeConversation = null
    }

    private fun OpenAiContentPartsText(parts: List<OpenAiContentParser.ParsedPart>): String {
        return parts.filterIsInstance<OpenAiContentParser.ParsedPart.Text>()
            .joinToString("\n") { it.text }
    }

    private fun buildAssistantCacheKey(text: String, toolCalls: List<OpenAiToolCall>): String {
        return "assistant|||$text|${toolCalls}"
    }

    private fun parseJsonStringToMap(raw: String): Map<String, Any?> {
        if (raw.isBlank()) return emptyMap()
        val parsed = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyMap()
        return parsed.entries.associate { (k, v) -> k to jsonElementToKotlinValue(v) }
    }

    private fun jsonElementToKotlinValue(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonPrimitive -> {
            if (element.isString) element.content
            else element.booleanOrNull ?: element.longOrNull ?: element.doubleOrNull ?: element.content
        }
        is JsonArray -> element.map { jsonElementToKotlinValue(it) }
        is JsonObject -> element.entries.associate { (k, v) -> k to jsonElementToKotlinValue(v) }
    }

    private fun mapToJsonObject(map: Map<String, Any?>): JsonObject {
        return kotlinx.serialization.json.buildJsonObject {
            for ((key, value) in map) {
                put(key, kotlinValueToJsonElement(value))
            }
        }
    }

    private fun kotlinValueToJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Map<*, *> -> kotlinx.serialization.json.buildJsonObject {
            for ((k, v) in value) {
                if (k != null) put(k.toString(), kotlinValueToJsonElement(v))
            }
        }
        is Iterable<*> -> kotlinx.serialization.json.buildJsonArray {
            for (item in value) add(kotlinValueToJsonElement(item))
        }
        else -> JsonPrimitive(value.toString())
    }

    private fun estimateTokenCount(text: String): Int {
        if (text.isBlank()) return 0
        return (text.length / 4).coerceAtLeast(1)
    }
}
