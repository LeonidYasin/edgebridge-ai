package com.edgebridge.ai.openai

import com.edgebridge.ai.core.ChatRequestNormalizer
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiContentParserAndNormalizerTest {

    @Test
    fun `parses multimodal text, base64 image, and input audio parts`() {
        val imgBytes = byteArrayOf(1, 2, 3, 4)
        val audioBytes = byteArrayOf(9, 8, 7)
        val imgB64 = Base64.getEncoder().encodeToString(imgBytes)
        val audioB64 = Base64.getEncoder().encodeToString(audioBytes)

        val contentArray = buildJsonArray {
            add(buildJsonObject {
                put("type", JsonPrimitive("text"))
                put("text", JsonPrimitive("Describe this"))
            })
            add(buildJsonObject {
                put("type", JsonPrimitive("image_url"))
                put("image_url", buildJsonObject {
                    put("url", JsonPrimitive("data:image/png;base64,$imgB64"))
                })
            })
            add(buildJsonObject {
                put("type", JsonPrimitive("input_audio"))
                put("input_audio", buildJsonObject {
                    put("data", JsonPrimitive(audioB64))
                    put("format", JsonPrimitive("wav"))
                })
            })
        }

        val parts = OpenAiContentParser.parseParts(contentArray)
        assertEquals(3, parts.size)
        assertEquals("Describe this", (parts[0] as OpenAiContentParser.ParsedPart.Text).text)
        assertArrayEquals(imgBytes, (parts[1] as OpenAiContentParser.ParsedPart.ImageData).bytes)
        assertEquals("image/png", (parts[1] as OpenAiContentParser.ParsedPart.ImageData).mimeType)
        assertArrayEquals(audioBytes, (parts[2] as OpenAiContentParser.ParsedPart.AudioData).bytes)
        assertEquals("wav", (parts[2] as OpenAiContentParser.ParsedPart.AudioData).format)
    }

    @Test
    fun `normalizes developer role, stop sequences, and extra_body enable_thinking`() {
        val req = ChatCompletionRequest(
            model = "gemma4-e2b",
            messages = listOf(
                OpenAiMessage(role = "developer", content = JsonPrimitive("Be concise")),
                OpenAiMessage(role = "user", content = JsonPrimitive("Hi")),
            ),
            stop = JsonArray(listOf(JsonPrimitive("END"), JsonPrimitive("STOP"))),
            extraBody = buildJsonObject {
                put("chat_template_kwargs", buildJsonObject {
                    put("enable_thinking", JsonPrimitive(false))
                })
            },
        )

        val normalized = ChatRequestNormalizer.normalize(req)
        assertEquals("system", normalized.messages[0].role)
        assertEquals(listOf("END", "STOP"), normalized.stopSequences)
        assertFalse(normalized.enableThinking!!)
    }

    @Test
    fun `normalizes reasoning_effort to thinking budget`() {
        val req = ChatCompletionRequest(
            model = "gemma4-e4b",
            messages = listOf(OpenAiMessage(role = "user", content = JsonPrimitive("Solve x+2=5"))),
            reasoningEffort = "medium",
        )
        val normalized = ChatRequestNormalizer.normalize(req)
        assertTrue(normalized.enableThinking == true)
        assertEquals(1024, normalized.thinkingTokenBudget)
    }
}
