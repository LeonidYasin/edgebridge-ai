package com.edgebridge.ai.engine.litertlm

import com.edgebridge.ai.core.NormalizedMessage

/**
 * Pure Kotlin prefix-matching helper to decide whether an active LiteRT-LM Conversation
 * (and its KV-cache) can be reused for an incoming stateless OpenAI messages[] array.
 */
data class ConversationSignature(
    val modelId: String,
    val systemPromptKey: String,
    val toolsKey: String,
    val responseFormatKey: String,
    val thinkingKey: String,
    val samplerKey: String,
)

data class CachedTurnHistory(
    val signature: ConversationSignature,
    val messageKeys: List<String>,
)

sealed interface SessionMatchDecision {
    data class ReuseAndSendDelta(val nextMessageIndex: Int) : SessionMatchDecision
    data object RecreateFromScratch : SessionMatchDecision
}

object ConversationReusePolicy {
    fun evaluate(
        cached: CachedTurnHistory?,
        incomingSignature: ConversationSignature,
        incomingNonSystemMessages: List<NormalizedMessage>,
    ): SessionMatchDecision {
        if (cached == null) return SessionMatchDecision.RecreateFromScratch
        if (cached.signature != incomingSignature) return SessionMatchDecision.RecreateFromScratch
        if (incomingNonSystemMessages.isEmpty()) return SessionMatchDecision.RecreateFromScratch

        val cachedCount = cached.messageKeys.size
        // We expect the client to send all previous turns plus 1 new user/tool message.
        if (incomingNonSystemMessages.size != cachedCount + 1) {
            return SessionMatchDecision.RecreateFromScratch
        }

        for (i in 0 until cachedCount) {
            if (cached.messageKeys[i] != incomingNonSystemMessages[i].rawKey) {
                return SessionMatchDecision.RecreateFromScratch
            }
        }
        return SessionMatchDecision.ReuseAndSendDelta(nextMessageIndex = cachedCount)
    }
}
