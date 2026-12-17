package com.edgebridge.ai.engine.llamacpp

import android.content.ComponentCallbacks2
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.EmbeddingResult
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.InferenceBackend
import com.edgebridge.ai.core.InferenceStreamEvent
import com.edgebridge.ai.core.ModelCapabilities
import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.openai.OpenAiContentParser
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class LlamaCppBackend : InferenceBackend {

    override val engineType: EngineType = EngineType.LLAMA_CPP

    private val lock = Mutex()
    private var loadedModel: RegisteredModel? = null
    private var nativeHandle: Long = 0L

    override suspend fun checkAvailability(): BackendAvailability {
        val available = LlamaNativeBridge.isNativeAvailable()
        return if (available) {
            BackendAvailability(
                available = true,
                summary = "llama.cpp JNI active",
                details = "GGUF inference ready (ARM64 NEON + optional Vulkan offload).",
            )
        } else {
            BackendAvailability(
                available = false,
                summary = "GGUF inspector ready; native C++ runtime not bundled",
                details = "Inspects .gguf headers now; drop llama.cpp under app/src/main/cpp/third_party/llama.cpp to enable libedgebridge_llama.so.",
            )
        }
    }

    override suspend fun inspectModel(filePath: String): ModelCapabilities = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            return@withContext ModelCapabilities(inspectionError = "GGUF file does not exist: $filePath")
        }
        try {
            val meta = GgufMetadataParser.parseFile(file)
            ModelCapabilities(
                supportsText = true,
                supportsVision = meta.supportsVision,
                supportsAudio = false,
                supportsVideo = false,
                supportsThinking = meta.supportsThinkingTemplate,
                supportsToolCalling = meta.supportsToolTemplate,
                supportsStructuredOutput = true,
                isEmbeddingModel = meta.architecture?.contains("bert", ignoreCase = true) == true ||
                    meta.architecture?.contains("nomic", ignoreCase = true) == true,
                maxContextTokens = meta.contextLength ?: 4096,
                embeddingDimension = meta.embeddingLength,
                supportedAccelerators = listOf("CPU", "GPU"),
                architecture = meta.architecture,
                quantization = meta.quantizationLabel,
            )
        } catch (t: Throwable) {
            ModelCapabilities(
                inspectionError = t.message ?: "Failed to parse GGUF header",
            )
        }
    }

    override suspend fun ensureLoaded(model: RegisteredModel) {
        lock.withLock {
            if (!LlamaNativeBridge.isNativeAvailable()) {
                throw IllegalStateException(
                    "llama.cpp native runtime (libedgebridge_llama.so) is not built into this APK. " +
                        "See app/src/main/cpp/CMakeLists.txt to compile llama.cpp."
                )
            }
            if (loadedModel?.id == model.id && nativeHandle != 0L) return
            unloadLocked()
            val handle = withContext(Dispatchers.IO) {
                LlamaNativeBridge.nativeLoadModel(
                    modelPath = model.filePath,
                    contextLength = model.runtimeSettings.contextLength ?: model.capabilities.maxContextTokens,
                    threads = model.runtimeSettings.cpuThreads.coerceIn(1, 16),
                    gpuLayers = model.runtimeSettings.gpuLayersForLlama,
                )
            }
            if (handle == 0L) {
                throw IllegalStateException("llama.cpp failed to load GGUF model: ${model.filePath}")
            }
            nativeHandle = handle
            loadedModel = model
        }
    }

    override suspend fun unload() {
        lock.withLock {
            unloadLocked()
        }
    }

    override fun loadedModelId(): String? = loadedModel?.id

    override fun loadedLlmModelId(): String? =
        loadedModel?.takeUnless { it.capabilities.isEmbeddingModel }?.id

    override fun loadedEmbeddingModelId(): String? =
        loadedModel?.takeIf { it.capabilities.isEmbeddingModel }?.id

    override fun activeAcceleratorName(): String? {
        val model = loadedModel ?: return null
        return if (model.runtimeSettings.gpuLayersForLlama > 0) "GPU+CPU" else "CPU"
    }

    override fun llmAcceleratorName(): String? =
        if (loadedLlmModelId() != null) activeAcceleratorName() else null

    override fun embeddingAcceleratorName(): String? =
        if (loadedEmbeddingModelId() != null) activeAcceleratorName() else null

    override suspend fun unloadLlm() {
        lock.withLock {
            if (loadedModel?.capabilities?.isEmbeddingModel != true) {
                unloadLocked()
            }
        }
    }

    override suspend fun unloadEmbedding() {
        lock.withLock {
            if (loadedModel?.capabilities?.isEmbeddingModel == true) {
                unloadLocked()
            }
        }
    }

    override fun streamChatCompletion(
        model: RegisteredModel,
        request: NormalizedChatRequest,
    ): Flow<InferenceStreamEvent> = callbackFlow {
        if (!LlamaNativeBridge.isNativeAvailable()) {
            trySend(
                InferenceStreamEvent.Error(
                    message = "llama.cpp native library (libedgebridge_llama.so) is not bundled yet. " +
                        "Use a .litertlm model with LiteRT-LM or build app/src/main/cpp with llama.cpp.",
                    code = "llama_cpp_native_unavailable",
                    statusCode = 501,
                )
            )
            close()
            return@callbackFlow
        }

        try {
            ensureLoaded(model)
        } catch (t: Throwable) {
            trySend(
                InferenceStreamEvent.Error(
                    message = t.message ?: "Failed to load GGUF model",
                    code = "llama_cpp_load_error",
                    statusCode = 500,
                )
            )
            close()
            return@callbackFlow
        }

        val handle = nativeHandle
        val messagesJson = JsonArray(
            request.messages.map { msg ->
                buildJsonObject {
                    put("role", JsonPrimitive(msg.role))
                    put(
                        "content",
                        JsonPrimitive(
                            msg.parts.filterIsInstance<OpenAiContentParser.ParsedPart.Text>()
                                .joinToString("\n") { it.text }
                        )
                    )
                }
            }
        ).toString()

        val startMs = System.currentTimeMillis()
        LlamaNativeBridge.nativeGenerateChat(
            handle = handle,
            promptJson = messagesJson,
            temperature = (request.temperature ?: 0.7).toFloat(),
            topP = (request.topP ?: 0.95).toFloat(),
            topK = request.topK ?: 40,
            maxTokens = request.maxTokens ?: model.runtimeSettings.maxOutputTokens,
            seed = request.seed ?: 0,
            callback = object : LlamaNativeBridge.StreamCallback {
                override fun onToken(text: String) {
                    trySend(InferenceStreamEvent.Delta(text = text))
                }

                override fun onCompleted(promptTokens: Int, completionTokens: Int, finishReason: String) {
                    val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    val tps = completionTokens * 1000.0 / elapsedMs.toDouble()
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

                override fun onError(message: String) {
                    trySend(InferenceStreamEvent.Error(message = message, code = "llama_cpp_runtime_error"))
                    close()
                }
            },
        )

        awaitClose {
            if (nativeHandle != 0L) {
                runCatching { LlamaNativeBridge.nativeCancel(nativeHandle) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun computeEmbeddings(
        model: RegisteredModel,
        inputs: List<String>,
        dimensions: Int?,
    ): EmbeddingResult = withContext(Dispatchers.IO) {
        ensureLoaded(model)
        val vectors = inputs.map { text ->
            val raw = LlamaNativeBridge.nativeComputeEmbedding(nativeHandle, text, normalize = true)
            if (dimensions != null && dimensions < raw.size) {
                raw.take(dimensions)
            } else {
                raw.toList()
            }
        }
        val promptTokens = inputs.sumOf { (it.length / 4).coerceAtLeast(1) }
        EmbeddingResult(vectors = vectors, promptTokens = promptTokens)
    }

    override suspend fun cancelActive() {
        if (LlamaNativeBridge.isNativeAvailable() && nativeHandle != 0L) {
            runCatching { LlamaNativeBridge.nativeCancel(nativeHandle) }
        }
    }

    override suspend fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            unload()
        }
    }

    private fun unloadLocked() {
        if (LlamaNativeBridge.isNativeAvailable() && nativeHandle != 0L) {
            runCatching { LlamaNativeBridge.nativeFreeModel(nativeHandle) }
        }
        nativeHandle = 0L
        loadedModel = null
    }
}
