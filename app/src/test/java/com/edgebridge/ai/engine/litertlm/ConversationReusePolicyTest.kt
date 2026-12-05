package com.edgebridge.ai.engine.litertlm

import com.edgebridge.ai.core.NormalizedMessage
import com.edgebridge.ai.openai.OpenAiContentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationReusePolicyTest {

    private val baseSignature = ConversationSignature(
        modelId = "gemma4-e2b",
        systemPromptKey = "You are helpful.",
        toolsKey = "[]",
        responseFormatKey = "",
        thinkingKey = "true:-1",
        samplerKey = "SamplerConfig(40,0.95,0.7,0)",
    )

    private fun msg(role: String, text: String): NormalizedMessage = NormalizedMessage(
        role = role,
        parts = listOf(OpenAiContentParser.ParsedPart.Text(text)),
        rawKey = "$role|||$text|",
    )

    @Test
    fun `reuses conversation when incoming messages cleanly extend cached prefix`() {
        val m0 = msg("user", "Hello")
        val m1 = msg("assistant", "Hi there!")
        val m2 = msg("user", "How are you?")

        val cached = CachedTurnHistory(
            signature = baseSignature,
            messageKeys = listOf(m0.rawKey, m1.rawKey),
        )

        val decision = ConversationReusePolicy.evaluate(
            cached = cached,
            incomingSignature = baseSignature,
            incomingNonSystemMessages = listOf(m0, m1, m2),
        )

        assertTrue(decision is SessionMatchDecision.ReuseAndSendDelta)
        assertEquals(2, (decision as SessionMatchDecision.ReuseAndSendDelta).nextMessageIndex)
    }

    @Test
    fun `recreates conversation when history is edited or signature changes`() {
        val m0 = msg("user", "Hello")
        val m1 = msg("assistant", "Hi there!")
        val m2 = msg("user", "Next")

        val cached = CachedTurnHistory(
            signature = baseSignature,
            messageKeys = listOf(m0.rawKey, m1.rawKey),
        )

        val editedDecision = ConversationReusePolicy.evaluate(
            cached = cached,
            incomingSignature = baseSignature,
            incomingNonSystemMessages = listOf(msg("user", "Different"), m1, m2),
        )
        assertEquals(SessionMatchDecision.RecreateFromScratch, editedDecision)

        val changedSigDecision = ConversationReusePolicy.evaluate(
            cached = cached,
            incomingSignature = baseSignature.copy(thinkingKey = "false:-1"),
            incomingNonSystemMessages = listOf(m0, m1, m2),
        )
        assertEquals(SessionMatchDecision.RecreateFromScratch, changedSigDecision)
    }
}
