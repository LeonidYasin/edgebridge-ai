package com.edgebridge.ai.openai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<OpenAiMessage>,
    val stream: Boolean = false,
    val temperature: Double? = null,
    @SerialName("top_p") val topP: Double? = null,
    @SerialName("top_k") val topK: Int? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    @SerialName("max_completion_tokens") val maxCompletionTokens: Int? = null,
    @SerialName("presence_penalty") val presencePenalty: Double? = null,
    @SerialName("frequency_penalty") val frequencyPenalty: Double? = null,
    @SerialName("repetition_penalty") val repetitionPenalty: Double? = null,
    val seed: Int? = null,
    val stop: JsonElement? = null,
    val tools: List<OpenAiToolDefinition>? = null,
    @SerialName("tool_choice") val toolChoice: JsonElement? = null,
    @SerialName("response_format") val responseFormat: OpenAiResponseFormat? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @SerialName("enable_thinking") val enableThinking: Boolean? = null,
    @SerialName("thinking_budget") val thinkingBudget: Int? = null,
    @SerialName("stream_options") val streamOptions: StreamOptions? = null,
    @SerialName("extra_body") val extraBody: JsonObject? = null,
    val user: String? = null,
)

@Serializable
data class StreamOptions(
    @SerialName("include_usage") val includeUsage: Boolean = true,
)

@Serializable
data class OpenAiMessage(
    val role: String,
    val content: JsonElement? = null,
    val name: String? = null,
    @SerialName("tool_calls") val toolCalls: List<OpenAiToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
)

@Serializable
data class OpenAiToolDefinition(
    val type: String = "function",
    val function: OpenAiFunctionDefinition,
)

@Serializable
data class OpenAiFunctionDefinition(
    val name: String,
    val description: String? = null,
    val parameters: JsonObject? = null,
    val strict: Boolean? = null,
)

@Serializable
data class OpenAiToolCall(
    val id: String,
    val type: String = "function",
    val function: OpenAiToolCallFunction,
    val index: Int? = null,
)

@Serializable
data class OpenAiToolCallFunction(
    val name: String,
    val arguments: String,
)

@Serializable
data class OpenAiResponseFormat(
    val type: String,
    @SerialName("json_schema") val jsonSchema: OpenAiJsonSchema? = null,
)

@Serializable
data class OpenAiJsonSchema(
    val name: String? = null,
    val description: String? = null,
    val schema: JsonObject? = null,
    val strict: Boolean? = null,
)

@Serializable
data class ChatCompletionResponse(
    val id: String,
    val `object`: String = "chat.completion",
    val created: Long,
    val model: String,
    val choices: List<ChatChoice>,
    val usage: OpenAiUsage? = null,
    @SerialName("system_fingerprint") val systemFingerprint: String? = null,
)

@Serializable
data class ChatChoice(
    val index: Int = 0,
    val message: OpenAiAssistantMessage,
    @SerialName("finish_reason") val finishReason: String,
)

@Serializable
data class OpenAiAssistantMessage(
    val role: String = "assistant",
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    @SerialName("tool_calls") val toolCalls: List<OpenAiToolCall>? = null,
)

@Serializable
data class ChatCompletionChunk(
    val id: String,
    val `object`: String = "chat.completion.chunk",
    val created: Long,
    val model: String,
    val choices: List<ChatChunkChoice>,
    val usage: OpenAiUsage? = null,
)

@Serializable
data class ChatChunkChoice(
    val index: Int = 0,
    val delta: ChatDelta,
    @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
data class ChatDelta(
    val role: String? = null,
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    @SerialName("tool_calls") val toolCalls: List<OpenAiToolCallDelta>? = null,
)

@Serializable
data class OpenAiToolCallDelta(
    val index: Int = 0,
    val id: String? = null,
    val type: String? = null,
    val function: OpenAiToolCallFunctionDelta? = null,
)

@Serializable
data class OpenAiToolCallFunctionDelta(
    val name: String? = null,
    val arguments: String? = null,
)

@Serializable
data class OpenAiUsage(
    @SerialName("prompt_tokens") val promptTokens: Int,
    @SerialName("completion_tokens") val completionTokens: Int,
    @SerialName("total_tokens") val totalTokens: Int,
)

@Serializable
data class LegacyCompletionRequest(
    val model: String,
    val prompt: JsonElement,
    val stream: Boolean = false,
    val temperature: Double? = null,
    @SerialName("top_p") val topP: Double? = null,
    @SerialName("top_k") val topK: Int? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    val stop: JsonElement? = null,
    val seed: Int? = null,
)

@Serializable
data class LegacyCompletionResponse(
    val id: String,
    val `object`: String = "text_completion",
    val created: Long,
    val model: String,
    val choices: List<LegacyCompletionChoice>,
    val usage: OpenAiUsage? = null,
)

@Serializable
data class LegacyCompletionChoice(
    val text: String,
    val index: Int = 0,
    @SerialName("finish_reason") val finishReason: String,
)

@Serializable
data class EmbeddingsRequest(
    val model: String,
    val input: JsonElement,
    @SerialName("encoding_format") val encodingFormat: String? = "float",
    val dimensions: Int? = null,
)

@Serializable
data class EmbeddingsResponse(
    val `object`: String = "list",
    val data: List<EmbeddingObject>,
    val model: String,
    val usage: EmbeddingUsage,
)

@Serializable
data class EmbeddingObject(
    val `object`: String = "embedding",
    val embedding: List<Float>,
    val index: Int,
)

@Serializable
data class EmbeddingUsage(
    @SerialName("prompt_tokens") val promptTokens: Int,
    @SerialName("total_tokens") val totalTokens: Int,
)

@Serializable
data class OpenAiModelsListResponse(
    val `object`: String = "list",
    val data: List<OpenAiModelObject>,
)

@Serializable
data class OpenAiModelObject(
    val id: String,
    val `object`: String = "model",
    val created: Long,
    @SerialName("owned_by") val ownedBy: String = "edgebridge-local",
    val edgebridge: EdgeBridgeModelMetadata? = null,
)

@Serializable
data class EdgeBridgeModelMetadata(
    val engine: String,
    val format: String,
    val loaded: Boolean,
    val activeAccelerator: String? = null,
    val modalities: List<String>,
    val supportsThinking: Boolean,
    val supportsTools: Boolean,
    val supportsStructuredOutput: Boolean,
    val isEmbedding: Boolean,
    val maxContextTokens: Int,
)

@Serializable
data class OpenAiErrorResponse(
    val error: OpenAiErrorBody,
)

@Serializable
data class OpenAiErrorBody(
    val message: String,
    val type: String = "invalid_request_error",
    val param: String? = null,
    val code: String? = null,
)

@Serializable
data class HealthResponse(
    val status: String,
    val version: String,
    val boundAddress: String,
    val loadedModelId: String? = null,
    val activeEngine: String? = null,
    val activeAccelerator: String? = null,
    val loadedEmbeddingModelId: String? = null,
    val embeddingEngine: String? = null,
    val embeddingAccelerator: String? = null,
    val availableEngines: Map<String, Boolean> = emptyMap(),
    val uptimeSeconds: Long,
    val availableMemoryMb: Long,
    val totalMemoryMb: Long,
)

/** Helpers to extract text / multimodal parts from OpenAI message content. */
object OpenAiContentParser {

    sealed interface ParsedPart {
        data class Text(val text: String) : ParsedPart
        data class ImageData(val bytes: ByteArray, val mimeType: String) : ParsedPart
        data class ImagePath(val path: String) : ParsedPart
        data class AudioData(val bytes: ByteArray, val format: String) : ParsedPart
        data class AudioPath(val path: String) : ParsedPart
    }

    fun parseParts(content: JsonElement?): List<ParsedPart> {
        if (content == null) return emptyList()
        if (content is JsonPrimitive) {
            val text = content.contentOrNull
            return if (!text.isNullOrEmpty()) listOf(ParsedPart.Text(text)) else emptyList()
        }
        if (content !is JsonArray) return emptyList()

        val result = mutableListOf<ParsedPart>()
        for (element in content) {
            val obj = element as? JsonObject ?: continue
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: continue
            when (type) {
                "text", "input_text" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrEmpty()) result.add(ParsedPart.Text(text))
                }
                "image_url" -> {
                    val urlObj = obj["image_url"]
                    val url = when (urlObj) {
                        is JsonPrimitive -> urlObj.contentOrNull
                        is JsonObject -> urlObj["url"]?.jsonPrimitive?.contentOrNull
                        else -> null
                    }
                    if (!url.isNullOrBlank()) {
                        parseImageUrl(url)?.let { result.add(it) }
                    }
                }
                "input_audio" -> {
                    val audioObj = obj["input_audio"]?.jsonObject
                    val data = audioObj?.get("data")?.jsonPrimitive?.contentOrNull
                    val format = audioObj?.get("format")?.jsonPrimitive?.contentOrNull ?: "wav"
                    if (!data.isNullOrBlank()) {
                        decodeBase64(data)?.let { result.add(ParsedPart.AudioData(it, format)) }
                    }
                }
                "audio_url" -> {
                    val urlObj = obj["audio_url"]
                    val url = when (urlObj) {
                        is JsonPrimitive -> urlObj.contentOrNull
                        is JsonObject -> urlObj["url"]?.jsonPrimitive?.contentOrNull
                        else -> null
                    }
                    if (!url.isNullOrBlank()) {
                        parseAudioUrl(url)?.let { result.add(it) }
                    }
                }
            }
        }
        return result
    }

    fun extractPlainText(content: JsonElement?): String {
        return parseParts(content)
            .filterIsInstance<ParsedPart.Text>()
            .joinToString("\n") { it.text }
    }

    fun extractStopSequences(stop: JsonElement?): List<String> {
        if (stop == null) return emptyList()
        return when (stop) {
            is JsonPrimitive -> stop.contentOrNull?.takeIf { it.isNotEmpty() }?.let(::listOf) ?: emptyList()
            is JsonArray -> stop.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty) }
            else -> emptyList()
        }
    }

    fun extractInputStrings(input: JsonElement): List<String> {
        return when (input) {
            is JsonPrimitive -> listOf(input.content)
            is JsonArray -> input.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
    }

    private fun parseImageUrl(url: String): ParsedPart? {
        if (url.startsWith("data:")) {
            val commaIndex = url.indexOf(',')
            if (commaIndex <= 5) return null
            val header = url.substring(5, commaIndex)
            val mimeType = header.substringBefore(';').ifBlank { "image/jpeg" }
            val payload = url.substring(commaIndex + 1)
            val bytes = decodeBase64(payload) ?: return null
            return ParsedPart.ImageData(bytes, mimeType)
        }
        if (url.startsWith("file://")) {
            return ParsedPart.ImagePath(url.removePrefix("file://"))
        }
        return null
    }

    private fun parseAudioUrl(url: String): ParsedPart? {
        if (url.startsWith("data:")) {
            val commaIndex = url.indexOf(',')
            if (commaIndex <= 5) return null
            val header = url.substring(5, commaIndex)
            val format = header.substringAfter('/', "wav").substringBefore(';')
            val payload = url.substring(commaIndex + 1)
            val bytes = decodeBase64(payload) ?: return null
            return ParsedPart.AudioData(bytes, format)
        }
        if (url.startsWith("file://")) {
            return ParsedPart.AudioPath(url.removePrefix("file://"))
        }
        return null
    }

    private fun decodeBase64(raw: String): ByteArray? {
        return try {
            java.util.Base64.getDecoder().decode(raw.trim())
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
