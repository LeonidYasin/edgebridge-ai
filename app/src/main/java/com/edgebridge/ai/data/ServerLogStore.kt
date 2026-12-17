package com.edgebridge.ai.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class ServerRequestLog(
    val id: Long,
    val timestampMs: Long,
    val method: String,
    val path: String,
    val modelId: String?,
    val statusCode: Int,
    val durationMs: Long,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val tokensPerSecond: Double = 0.0,
    val stream: Boolean = false,
    val errorMessage: String? = null,
)

@Serializable
data class DialogToolTrace(
    val name: String,
    val arguments: String,
)

@Serializable
data class DialogTraceEntry(
    val id: Long,
    val timestampMs: Long,
    val modelId: String,
    val stream: Boolean,
    val statusCode: Int,
    val durationMs: Long,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val tokensPerSecond: Double = 0.0,
    val messageCount: Int = 0,
    val toolsCount: Int = 0,
    val enableThinking: Boolean? = null,
    val wasCompacted: Boolean = false,
    val finishReason: String? = null,
    val lastUserPrompt: String = "",
    val lastToolOutputSnippet: String = "",
    val reasoningSnippet: String = "",
    val assistantReply: String = "",
    val toolCalls: List<DialogToolTrace> = emptyList(),
    val errorMessage: String? = null,
)

class ServerLogStore {
    private val _logs = MutableStateFlow<List<ServerRequestLog>>(emptyList())
    val logs: StateFlow<List<ServerRequestLog>> = _logs.asStateFlow()

    private val _dialogs = MutableStateFlow<List<DialogTraceEntry>>(emptyList())
    val dialogs: StateFlow<List<DialogTraceEntry>> = _dialogs.asStateFlow()

    private var counter = 0L
    private var dialogCounter = 0L

    @Synchronized
    fun record(
        method: String,
        path: String,
        modelId: String?,
        statusCode: Int,
        durationMs: Long,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        tokensPerSecond: Double = 0.0,
        stream: Boolean = false,
        errorMessage: String? = null,
    ) {
        counter++
        val entry = ServerRequestLog(
            id = counter,
            timestampMs = System.currentTimeMillis(),
            method = method,
            path = path,
            modelId = modelId,
            statusCode = statusCode,
            durationMs = durationMs,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            tokensPerSecond = tokensPerSecond,
            stream = stream,
            errorMessage = errorMessage,
        )
        _logs.value = (listOf(entry) + _logs.value).take(200)
    }

    @Synchronized
    fun recordDialog(entryBuilder: (id: Long, timestampMs: Long) -> DialogTraceEntry) {
        dialogCounter++
        val entry = entryBuilder(dialogCounter, System.currentTimeMillis())
        _dialogs.value = (listOf(entry) + _dialogs.value).take(30)
    }

    @Synchronized
    fun clear() {
        _logs.value = emptyList()
        _dialogs.value = emptyList()
    }
}
