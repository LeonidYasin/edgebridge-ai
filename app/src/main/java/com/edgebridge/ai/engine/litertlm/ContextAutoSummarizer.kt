package com.edgebridge.ai.engine.litertlm

import com.edgebridge.ai.core.NormalizedChatRequest
import com.edgebridge.ai.core.NormalizedMessage
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.openai.OpenAiContentParser
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

data class CompactionResult(
    val request: NormalizedChatRequest,
    val wasCompacted: Boolean,
    val originalEstimatedTokens: Int,
    val compactedEstimatedTokens: Int,
    val summarizedMessagesCount: Int,
    val usedCache: Boolean,
)

/**
 * Automatically summarizes older conversation turns when prompt history approaches the model's
 * `maxContextTokens`, caches the summary by prefix digest, and applies a hard-trim safety fallback
 * so inference requests never fail with context-window overflow.
 */
class ContextAutoSummarizer(
    private val maxCacheEntries: Int = 48,
) {
    private val summaryCache = object : LinkedHashMap<String, String>(maxCacheEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > maxCacheEntries
        }
    }

    suspend fun compactIfNeeded(
        model: RegisteredModel,
        request: NormalizedChatRequest,
        enabled: Boolean,
        thresholdRatio: Double = 0.72,
        keepRecentMessages: Int = 6,
        summarizeCall: suspend (NormalizedChatRequest) -> String,
    ): CompactionResult {
        val contextLimit = (model.runtimeSettings.contextLength ?: model.capabilities.maxContextTokens)
            .coerceAtLeast(512)
        val originalTokens = estimateRequestTokens(request)

        // Reserve budget for output generation + template overhead.
        val reservedOutput = min(
            request.maxTokens ?: model.runtimeSettings.maxOutputTokens,
            contextLimit / 3,
        ).coerceAtLeast(256)
        val hardInputBudget = (contextLimit - reservedOutput).coerceAtLeast(384)
        val softTriggerBudget = min(
            hardInputBudget,
            (contextLimit * thresholdRatio.coerceIn(0.45, 0.9)).toInt(),
        ).coerceAtLeast(384)

        if (!enabled || originalTokens <= softTriggerBudget) {
            // Even if summarization is disabled or below trigger, still prevent hard overflow if single input > hardInputBudget.
            if (originalTokens > hardInputBudget) {
                val hardTrimmed = hardTrimRequest(request, hardInputBudget)
                val trimmedTok = estimateRequestTokens(hardTrimmed)
                return CompactionResult(
                    request = hardTrimmed,
                    wasCompacted = trimmedTok < originalTokens,
                    originalEstimatedTokens = originalTokens,
                    compactedEstimatedTokens = trimmedTok,
                    summarizedMessagesCount = 0,
                    usedCache = false,
                )
            }
            return CompactionResult(
                request = request,
                wasCompacted = false,
                originalEstimatedTokens = originalTokens,
                compactedEstimatedTokens = originalTokens,
                summarizedMessagesCount = 0,
                usedCache = false,
            )
        }

        val systemMsgs = request.messages.filter { it.role == "system" }
        val nonSystem = request.messages.filter { it.role != "system" }
        val splitIndex = chooseSplitIndex(nonSystem, keepRecentMessages.coerceAtLeast(2))

        if (splitIndex <= 0) {
            val hardTrimmed = hardTrimRequest(request, hardInputBudget)
            val trimmedTok = estimateRequestTokens(hardTrimmed)
            return CompactionResult(
                request = hardTrimmed,
                wasCompacted = trimmedTok < originalTokens,
                originalEstimatedTokens = originalTokens,
                compactedEstimatedTokens = trimmedTok,
                summarizedMessagesCount = 0,
                usedCache = false,
            )
        }

        val olderPrefix = nonSystem.subList(0, splitIndex)
        val recentTail = nonSystem.subList(splitIndex, nonSystem.size)
        val cacheKey = buildPrefixHash(model.id, olderPrefix)

        var usedCache = false
        val summaryText = synchronized(summaryCache) { summaryCache[cacheKey] }?.also {
            usedCache = true
        } ?: run {
            val generated = generateRecursiveSummary(
                model = model,
                messagesToSummarize = olderPrefix,
                budgetTokens = (softTriggerBudget * 0.7).toInt().coerceAtLeast(512),
                summarizeCall = summarizeCall,
            )
            if (generated.isNotBlank()) {
                synchronized(summaryCache) {
                    summaryCache[cacheKey] = generated
                }
            }
            generated
        }

        val compactedMessages = buildList {
            addAll(systemMsgs)
            if (summaryText.isNotBlank()) {
                val summaryUser = NormalizedMessage(
                    role = "user",
                    parts = listOf(
                        OpenAiContentParser.ParsedPart.Text(
                            "[Автоконспект предыдущего диалога (${olderPrefix.size} сообщ.)]:\n$summaryText"
                        )
                    ),
                    rawKey = "auto_summary_u|$cacheKey",
                )
                val summaryAck = NormalizedMessage(
                    role = "assistant",
                    parts = listOf(OpenAiContentParser.ParsedPart.Text("Принято, учитываю этот контекст и продолжаю диалог.")),
                    rawKey = "auto_summary_a|$cacheKey",
                )
                add(summaryUser)
                add(summaryAck)
            }
            addAll(recentTail)
        }

        var compactedReq = request.copy(messages = compactedMessages)
        if (estimateRequestTokens(compactedReq) > hardInputBudget) {
            compactedReq = hardTrimRequest(compactedReq, hardInputBudget)
        }
        val finalTokens = estimateRequestTokens(compactedReq)

        return CompactionResult(
            request = compactedReq,
            wasCompacted = true,
            originalEstimatedTokens = originalTokens,
            compactedEstimatedTokens = finalTokens,
            summarizedMessagesCount = olderPrefix.size,
            usedCache = usedCache,
        )
    }

    private suspend fun generateRecursiveSummary(
        model: RegisteredModel,
        messagesToSummarize: List<NormalizedMessage>,
        budgetTokens: Int,
        summarizeCall: suspend (NormalizedChatRequest) -> String,
    ): String {
        val transcriptLines = messagesToSummarize.map { msg ->
            val textBody = msg.parts.filterIsInstance<OpenAiContentParser.ParsedPart.Text>()
                .joinToString("\n") { it.text }
                .trim()
                .take(1800)
            val toolNote = if (msg.toolCalls.isNotEmpty()) {
                " [tool_calls: ${msg.toolCalls.joinToString { it.function.name }}]"
            } else {
                ""
            }
            val roleLabel = when (msg.role) {
                "user" -> "USER"
                "assistant" -> "ASSISTANT"
                "tool" -> "TOOL(${msg.name ?: "fn"})"
                else -> msg.role.uppercase()
            }
            "$roleLabel$toolNote: $textBody"
        }.filter { it.isNotBlank() }

        if (transcriptLines.isEmpty()) return ""

        // Chunk transcript so even the summarization call stays safely inside context window.
        val maxCharsPerChunk = ((budgetTokens * 2.5).toInt()).coerceIn(1500, 12000)
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()
        for (line in transcriptLines) {
            if (cur.isNotEmpty() && cur.length + line.length + 1 > maxCharsPerChunk) {
                chunks.add(cur.toString())
                cur.clear()
            }
            cur.appendLine(line.take(maxCharsPerChunk))
        }
        if (cur.isNotEmpty()) chunks.add(cur.toString())

        var rollingSummary = ""
        for (chunk in chunks) {
            val prompt = buildString {
                if (rollingSummary.isNotBlank()) {
                    appendLine("Текущий конспект предыдущей части:")
                    appendLine(rollingSummary)
                    appendLine()
                }
                appendLine("Сделай краткий, но точный конспект диалога ниже (на языке диалога).")
                appendLine("Сохрани: цели пользователя, важные факты, числа, URL/пути/имена, результаты инструментов и принятые решения.")
                appendLine("Без воды и вступлений, до 10-12 пунктов:")
                appendLine("---")
                appendLine(chunk)
            }
            val req = NormalizedChatRequest(
                modelId = model.id,
                messages = listOf(
                    NormalizedMessage(
                        role = "system",
                        parts = listOf(OpenAiContentParser.ParsedPart.Text("You are a concise memory-compaction assistant.")),
                        rawKey = "sys_compact",
                    ),
                    NormalizedMessage(
                        role = "user",
                        parts = listOf(OpenAiContentParser.ParsedPart.Text(prompt)),
                        rawKey = "u_compact_${chunk.hashCode()}",
                    ),
                ),
                temperature = 0.2,
                topP = 0.9,
                topK = 20,
                maxTokens = 450,
                presencePenalty = null,
                frequencyPenalty = null,
                repetitionPenalty = null,
                seed = 42,
                stopSequences = emptyList(),
                tools = emptyList(),
                toolChoice = null,
                responseFormat = null,
                enableThinking = false,
                thinkingTokenBudget = 0,
            )
            val reply = runCatching { summarizeCall(req) }.getOrNull().orEmpty().trim()
            rollingSummary = if (reply.isNotBlank()) reply else fallbackExtractBullets(chunk)
        }
        return rollingSummary
    }

    private fun fallbackExtractBullets(chunk: String): String {
        return chunk.lines()
            .filter { it.isNotBlank() }
            .take(8)
            .joinToString("\n") { "- ${it.take(180)}" }
    }

    internal fun chooseSplitIndex(nonSystem: List<NormalizedMessage>, keepRecent: Int): Int {
        if (nonSystem.size <= keepRecent + 1) return 0
        var candidate = (nonSystem.size - keepRecent).coerceAtLeast(1)
        // Walk backwards until landing on a genuine "user" boundary so tool_calls/tool pairs are never orphaned.
        while (candidate > 0 && nonSystem[candidate].role != "user") {
            candidate--
        }
        return candidate
    }

    internal fun hardTrimRequest(request: NormalizedChatRequest, budgetTokens: Int): NormalizedChatRequest {
        val systemMsgs = request.messages.filter { it.role == "system" }
        var nonSystem = request.messages.filter { it.role != "system" }.toMutableList()
        val toolTokens = estimateToolsTokens(request)

        // Step 1: Drop oldest user-aligned chunks while still keeping the latest user message(s).
        while (nonSystem.size > 2 && estimateMessagesTokens(systemMsgs + nonSystem) + toolTokens > budgetTokens) {
            var dropEnd = 1
            while (dropEnd < nonSystem.size - 1 && nonSystem[dropEnd].role != "user") {
                dropEnd++
            }
            if (dropEnd >= nonSystem.size - 1) break
            nonSystem = nonSystem.subList(dropEnd, nonSystem.size).toMutableList()
        }

        // Step 2: If single remaining turn / tool outputs still exceed budget, truncate oversized text parts.
        val currentTokens = estimateMessagesTokens(systemMsgs + nonSystem) + toolTokens
        if (currentTokens > budgetTokens && nonSystem.isNotEmpty()) {
            val availableChars = max(600, ((budgetTokens - estimateMessagesTokens(systemMsgs) - toolTokens) * 2.8).toInt())
            val perMsgCap = max(350, availableChars / nonSystem.size)
            nonSystem = nonSystem.mapIndexed { idx, msg ->
                val isLast = idx == nonSystem.lastIndex
                val cap = if (isLast) max(perMsgCap, availableChars / 2) else perMsgCap
                val trimmedParts = msg.parts.map { part ->
                    if (part is OpenAiContentParser.ParsedPart.Text && part.text.length > cap) {
                        OpenAiContentParser.ParsedPart.Text(part.text.take(cap) + "\n…[truncated to fit context]")
                    } else {
                        part
                    }
                }
                msg.copy(parts = trimmedParts)
            }.toMutableList()
        }

        return request.copy(messages = systemMsgs + nonSystem)
    }

    private fun buildPrefixHash(modelId: String, prefix: List<NormalizedMessage>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(modelId.toByteArray())
        for (m in prefix) {
            digest.update(0)
            digest.update(m.rawKey.toByteArray())
        }
        return digest.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun estimateRequestTokens(request: NormalizedChatRequest): Int {
            return estimateMessagesTokens(request.messages) + estimateToolsTokens(request)
        }

        fun estimateMessagesTokens(messages: List<NormalizedMessage>): Int {
            return messages.sumOf { msg ->
                var chars = 18
                for (part in msg.parts) {
                    when (part) {
                        is OpenAiContentParser.ParsedPart.Text -> chars += part.text.length
                        is OpenAiContentParser.ParsedPart.ImageData,
                        is OpenAiContentParser.ParsedPart.ImagePath -> chars += 800 // ~260 tokens
                        is OpenAiContentParser.ParsedPart.AudioData,
                        is OpenAiContentParser.ParsedPart.AudioPath -> chars += 600
                    }
                }
                for (tc in msg.toolCalls) {
                    chars += tc.function.name.length + tc.function.arguments.length + 24
                }
                // Conservative ~3 chars/token for Cyrillic + JSON + code.
                (chars / 3) + 4
            }
        }

        private fun estimateToolsTokens(request: NormalizedChatRequest): Int {
            if (request.tools.isEmpty()) return 0
            val toolChars = request.tools.sumOf { t ->
                (t.function.name.length + (t.function.description?.length ?: 0) + (t.function.parameters?.toString()?.length ?: 0) + 24)
            }
            return (toolChars / 3) + 16
        }
    }
}
