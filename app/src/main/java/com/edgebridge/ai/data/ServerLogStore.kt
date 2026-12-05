package com.edgebridge.ai.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

class ServerLogStore {
    private val _logs = MutableStateFlow<List<ServerRequestLog>>(emptyList())
    val logs: StateFlow<List<ServerRequestLog>> = _logs.asStateFlow()

    private var counter = 0L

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
    fun clear() {
        _logs.value = emptyList()
    }
}
