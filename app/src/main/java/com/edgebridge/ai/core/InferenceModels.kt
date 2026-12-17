package com.edgebridge.ai.core

import com.edgebridge.ai.openai.OpenAiContentParser
import com.edgebridge.ai.openai.OpenAiMessage
import com.edgebridge.ai.openai.OpenAiResponseFormat
import com.edgebridge.ai.openai.OpenAiToolCall
import com.edgebridge.ai.openai.OpenAiToolDefinition
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
enum class EngineType(val id: String, val displayName: String) {
    LITERT_LM("litert_lm", "LiteRT-LM (Google AI Edge)"),
    LITERT_TFLITE("litert_tflite", "LiteRT / TFLite (.tflite)"),
    LLAMA_CPP("llama_cpp", "llama.cpp (GGUF)"),
}

@Serializable
enum class ModelFormat(val extension: String, val displayName: String) {
    LITERTLM("litertlm", "LiteRT-LM Bundle (.litertlm)"),
    TFLITE("tflite", "LiteRT / TFLite (.tflite)"),
    GGUF("gguf", "GGUF (.gguf)"),
    UNKNOWN("bin", "Unknown"),
    ;

    companion object {
        fun fromFileName(name: String): ModelFormat {
            val lower = name.lowercase()
            return when {
                lower.endsWith(".litertlm") || lower.endsWith(".task") -> LITERTLM
                lower.endsWith(".tflite") -> TFLITE
                lower.endsWith(".gguf") -> GGUF
                else -> UNKNOWN
            }
        }
    }
}

@Serializable
enum class AcceleratorPreference(val id: String, val label: String) {
    AUTO("auto", "Auto (NPU → GPU → CPU)"),
    NPU("npu", "NPU"),
    GPU("gpu", "GPU (OpenCL / Vulkan)"),
    CPU("cpu", "CPU"),
}

@Serializable
data class ModelCapabilities(
    val supportsText: Boolean = true,
    val supportsVision: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsVideo: Boolean = false,
    val supportsThinking: Boolean = false,
    val supportsToolCalling: Boolean = false,
    val supportsStructuredOutput: Boolean = true,
    val isEmbeddingModel: Boolean = false,
    val maxContextTokens: Int = 4096,
    val embeddingDimension: Int? = null,
    val supportedAccelerators: List<String> = listOf("CPU"),
    val npuSocName: String? = null,
    val architecture: String? = null,
    val quantization: String? = null,
    val defaultTemperature: Double? = null,
    val defaultTopK: Int? = null,
    val defaultTopP: Double? = null,
    val minRuntimeVersion: String? = null,
    val inspectionError: String? = null,
) {
    fun modalityList(): List<String> = buildList {
        if (supportsText) add("text")
        if (supportsVision) add("vision")
        if (supportsAudio) add("audio")
        if (supportsVideo) add("video")
        if (isEmbeddingModel) add("embedding")
    }
}

@Serializable
data class ModelRuntimeSettings(
    val preferredAccelerator: AcceleratorPreference = AcceleratorPreference.AUTO,
    val visionAccelerator: AcceleratorPreference = AcceleratorPreference.GPU,
    val audioAccelerator: AcceleratorPreference = AcceleratorPreference.CPU,
    val contextLength: Int? = null,
    val maxOutputTokens: Int = 2048,
    val cpuThreads: Int = 4,
    val enableThinkingByDefault: Boolean = true,
    val thinkingTokenBudget: Int = -1,
    val gpuLayersForLlama: Int = 0,
    val idleUnloadMinutes: Int = 15,
)

@Serializable
data class RegisteredModel(
    val id: String,
    val displayName: String,
    val filePath: String,
    val format: ModelFormat,
    val engineType: EngineType,
    val fileSizeBytes: Long,
    val sourceRepo: String? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
    val tokenizerPath: String? = null,
    val capabilities: ModelCapabilities = ModelCapabilities(),
    val runtimeSettings: ModelRuntimeSettings = ModelRuntimeSettings(),
)

data class BackendAvailability(
    val available: Boolean,
    val summary: String,
    val details: String? = null,
)

data class NormalizedMessage(
    val role: String,
    val parts: List<OpenAiContentParser.ParsedPart>,
    val toolCalls: List<OpenAiToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    val rawKey: String,
)

data class NormalizedChatRequest(
    val modelId: String,
    val messages: List<NormalizedMessage>,
    val temperature: Double?,
    val topP: Double?,
    val topK: Int?,
    val maxTokens: Int?,
    val presencePenalty: Double?,
    val frequencyPenalty: Double?,
    val repetitionPenalty: Double?,
    val seed: Int?,
    val stopSequences: List<String>,
    val tools: List<OpenAiToolDefinition>,
    val toolChoice: JsonElement?,
    val responseFormat: OpenAiResponseFormat?,
    val enableThinking: Boolean?,
    val thinkingTokenBudget: Int?,
)

sealed interface InferenceStreamEvent {
    data class Delta(
        val text: String? = null,
        val reasoning: String? = null,
    ) : InferenceStreamEvent

    data class ToolCalls(
        val calls: List<OpenAiToolCall>,
    ) : InferenceStreamEvent

    data class Completed(
        val finishReason: String,
        val promptTokens: Int,
        val completionTokens: Int,
        val totalTimeMs: Long,
        val tokensPerSecond: Double,
    ) : InferenceStreamEvent

    data class ContextCompacted(
        val originalEstimatedTokens: Int,
        val compactedEstimatedTokens: Int,
        val summarizedMessagesCount: Int,
        val usedCache: Boolean,
    ) : InferenceStreamEvent

    data class Error(
        val message: String,
        val code: String = "inference_error",
        val statusCode: Int = 500,
    ) : InferenceStreamEvent
}

data class EmbeddingResult(
    val vectors: List<List<Float>>,
    val promptTokens: Int,
)

/** Normalizes raw OpenAI messages into structured multimodal parts + stable prefix keys. */
object ChatRequestNormalizer {
    fun normalize(request: com.edgebridge.ai.openai.ChatCompletionRequest): NormalizedChatRequest {
        val normalizedMessages = request.messages.map { msg ->
            NormalizedMessage(
                role = when (msg.role.lowercase()) {
                    "developer" -> "system"
                    else -> msg.role.lowercase()
                },
                parts = OpenAiContentParser.parseParts(msg.content),
                toolCalls = msg.toolCalls.orEmpty(),
                toolCallId = msg.toolCallId,
                name = msg.name,
                rawKey = buildMessageKey(msg),
            )
        }

        val extraThinking = request.enableThinking
            ?: parseBooleanFromExtra(request.extraBody, "enable_thinking")
            ?: when (request.reasoningEffort?.lowercase()) {
                "none", "off" -> false
                "low", "medium", "high" -> true
                else -> null
            }

        val thinkingBudget = request.thinkingBudget
            ?: when (request.reasoningEffort?.lowercase()) {
                "low" -> 512
                "medium" -> 1024
                "high" -> 2048
                else -> null
            }

        return NormalizedChatRequest(
            modelId = request.model,
            messages = normalizedMessages,
            temperature = request.temperature,
            topP = request.topP,
            topK = request.topK,
            maxTokens = request.maxCompletionTokens ?: request.maxTokens,
            presencePenalty = request.presencePenalty,
            frequencyPenalty = request.frequencyPenalty,
            repetitionPenalty = request.repetitionPenalty,
            seed = request.seed,
            stopSequences = OpenAiContentParser.extractStopSequences(request.stop),
            tools = request.tools.orEmpty(),
            toolChoice = request.toolChoice,
            responseFormat = request.responseFormat,
            enableThinking = extraThinking,
            thinkingTokenBudget = thinkingBudget,
        )
    }

    private fun parseBooleanFromExtra(extraBody: JsonElement?, key: String): Boolean? {
        val obj = extraBody as? kotlinx.serialization.json.JsonObject ?: return null
        val direct = obj[key] as? kotlinx.serialization.json.JsonPrimitive
        if (direct != null) {
            return direct.content.toBooleanStrictOrNull()
        }
        val kwargs = obj["chat_template_kwargs"] as? kotlinx.serialization.json.JsonObject
        val nested = kwargs?.get(key) as? kotlinx.serialization.json.JsonPrimitive
        return nested?.content?.toBooleanStrictOrNull()
    }

    private fun buildMessageKey(msg: OpenAiMessage): String {
        return "${msg.role}|${msg.name.orEmpty()}|${msg.toolCallId.orEmpty()}|${msg.content?.toString().orEmpty()}|${msg.toolCalls?.toString().orEmpty()}"
    }
}
