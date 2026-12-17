package com.edgebridge.ai.engine.litertlm

import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.ModelCapabilities
import com.edgebridge.ai.core.ModelFormat
import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.NormalizedMessage
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.openai.OpenAiContentParser
import com.edgebridge.ai.openai.OpenAiToolCall
import com.edgebridge.ai.openai.OpenAiToolCallFunction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextAutoSummarizerTest {

    private fun testModel(maxCtx: Int = 1024) = RegisteredModel(
        id = "gemma-4-test",
        displayName = "Gemma 4 Test",
        filePath = "/tmp/test.litertlm",
        format = ModelFormat.LITERTLM,
        engineType = EngineType.LITERT_LM,
        fileSizeBytes = 100L,
        capabilities = ModelCapabilities(maxContextTokens = maxCtx),
    )

    private fun msg(role: String, text: String, toolCalls: List<OpenAiToolCall> = emptyList(), toolCallId: String? = null) =
        NormalizedMessage(
            role = role,
            parts = listOf(OpenAiContentParser.ParsedPart.Text(text)),
            toolCalls = toolCalls,
            toolCallId = toolCallId,
            rawKey = "$role|$text|${toolCallId.orEmpty()}",
        )

    private fun req(messages: List<NormalizedMessage>) = NormalizedChatRequest(
        modelId = "gemma-4-test",
        messages = messages,
        temperature = null,
        topP = null,
        topK = null,
        maxTokens = 256,
        presencePenalty = null,
        frequencyPenalty = null,
        repetitionPenalty = null,
        seed = null,
        stopSequences = emptyList(),
        tools = emptyList(),
        toolChoice = null,
        responseFormat = null,
        enableThinking = null,
        thinkingTokenBudget = null,
    )

    @Test
    fun `skips summarization when request is under soft threshold`() = runBlocking {
        val summarizer = ContextAutoSummarizer()
        var calls = 0
        val input = req(
            listOf(
                msg("system", "Be helpful."),
                msg("user", "Привет"),
                msg("assistant", "Здравствуйте!"),
                msg("user", "Как дела?"),
            )
        )
        val result = summarizer.compactIfNeeded(
            model = testModel(4096),
            request = input,
            enabled = true,
            thresholdRatio = 0.72,
            keepRecentMessages = 2,
        ) {
            calls++
            "summary"
        }

        assertFalse(result.wasCompacted)
        assertEquals(0, calls)
        assertEquals(4, result.request.messages.size)
    }

    @Test
    fun `summarizes older turns and reuses LRU cache on subsequent turn`() = runBlocking {
        val summarizer = ContextAutoSummarizer()
        var calls = 0
        val longBody = "Детали проекта EdgeBridge AI и длинное техническое описание: ".repeat(18)
        val baseHistory = listOf(
            msg("system", "System rules"),
            msg("user", "Ход 1: $longBody"),
            msg("assistant", "Ответ 1: $longBody"),
            msg("user", "Ход 2: $longBody"),
            msg("assistant", "Ответ 2: $longBody"),
            msg("user", "Свежий вопрос пользователя"),
        )

        val first = summarizer.compactIfNeeded(
            model = testModel(1024),
            request = req(baseHistory),
            enabled = true,
            thresholdRatio = 0.65,
            keepRecentMessages = 2,
        ) {
            calls++
            "Сводка: обсудили проект EdgeBridge AI."
        }

        assertTrue(first.wasCompacted)
        assertFalse(first.usedCache)
        assertTrue(calls >= 1)
        val callsAfterFirst = calls
        assertTrue(first.compactedEstimatedTokens < first.originalEstimatedTokens)
        assertEquals("system", first.request.messages.first().role)
        assertEquals("Свежий вопрос пользователя", (first.request.messages.last().parts.first() as OpenAiContentParser.ParsedPart.Text).text)

        // Next turn keeps same older prefix -> must hit cache without extra LLM summarization call.
        val nextHistory = baseHistory + listOf(
            msg("assistant", "Свежий ответ"),
            msg("user", "Ещё один вопрос"),
        )
        val second = summarizer.compactIfNeeded(
            model = testModel(1024),
            request = req(nextHistory),
            enabled = true,
            thresholdRatio = 0.65,
            keepRecentMessages = 4,
        ) {
            calls++
            "should not recompute"
        }

        assertTrue(second.wasCompacted)
        assertTrue(second.usedCache)
        assertEquals(callsAfterFirst, calls)
    }

    @Test
    fun `aligns split boundary on user turn to avoid orphaning tool responses`() {
        val summarizer = ContextAutoSummarizer()
        val toolCall = OpenAiToolCall("c1", function = OpenAiToolCallFunction("fetch_webpage", "{}"))
        val nonSystem = listOf(
            msg("user", "Q1"),
            msg("assistant", "A1"),
            msg("user", "Q2"),
            msg("assistant", "", toolCalls = listOf(toolCall)),
            msg("tool", "{\"status\":200}", toolCallId = "c1"),
            msg("assistant", "A2"),
        )

        // keepRecent = 3 would land at index 3 (assistant tool_calls) -> must walk back to index 2 ("user").
        val split = summarizer.chooseSplitIndex(nonSystem, keepRecent = 3)
        assertEquals("user", nonSystem[split].role)
        assertEquals(2, split)
    }

    @Test
    fun `hard trims oversized single message when summarization cannot shrink prefix`() = runBlocking {
        val summarizer = ContextAutoSummarizer()
        val giant = "0123456789".repeat(600) // ~6000 chars (~2000 tokens) > 1024 ctx
        val result = summarizer.compactIfNeeded(
            model = testModel(1024),
            request = req(listOf(msg("user", giant))),
            enabled = true,
            thresholdRatio = 0.72,
            keepRecentMessages = 4,
        ) { "" }

        assertTrue(result.wasCompacted)
        assertTrue(result.compactedEstimatedTokens <= 800)
        val trimmedText = (result.request.messages.first().parts.first() as OpenAiContentParser.ParsedPart.Text).text
        assertTrue(trimmedText.contains("truncated to fit context"))
    }
}
