package com.edgebridge.ai.data

import android.content.Context
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ServerConfig(
    val port: Int = 8080,
    val bindHost: String = "127.0.0.1",
    val apiKeyEnabled: Boolean = false,
    val apiKey: String = "",
    val defaultModelId: String? = null,
    val huggingFaceToken: String = "",
    val autoSummarizeContext: Boolean = true,
    val summarizeThresholdRatio: Double = 0.72,
    val keepRecentMessagesCount: Int = 6,
    val titaniumBridgeUrl: String = "http://127.0.0.1:8775",
    val titaniumBridgeToken: String = "",
) {
    fun baseUrl(): String = "http://$bindHost:$port/v1"
}

class ServerConfigStore(context: Context) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
    private val configFile = File(context.filesDir, "edgebridge_config.json")

    private val _config = MutableStateFlow(loadInitial())
    val config: StateFlow<ServerConfig> = _config.asStateFlow()

    private fun loadInitial(): ServerConfig {
        if (!configFile.exists()) {
            val initial = ServerConfig(apiKey = generateApiKey())
            runCatching { configFile.writeText(json.encodeToString(initial)) }
            return initial
        }
        return runCatching {
            val loaded = json.decodeFromString<ServerConfig>(configFile.readText())
            if (loaded.apiKey.isBlank()) loaded.copy(apiKey = generateApiKey()) else loaded
        }.getOrElse {
            ServerConfig(apiKey = generateApiKey())
        }
    }

    suspend fun update(transform: (ServerConfig) -> ServerConfig) {
        val next = transform(_config.value)
        _config.value = next
        withContext(Dispatchers.IO) {
            configFile.writeText(json.encodeToString(next))
        }
    }

    fun generateApiKey(): String {
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "eb-local-$hex"
    }
}
