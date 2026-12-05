package com.edgebridge.ai.ui

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edgebridge.ai.EdgeBridgeApp
import com.edgebridge.ai.core.ActiveRuntimeState
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.ModelRuntimeSettings
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.data.ActiveDownloadState
import com.edgebridge.ai.data.HfModelSummary
import com.edgebridge.ai.data.HfSiblingFile
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.data.ServerRequestLog
import com.edgebridge.ai.openai.ChatCompletionChunk
import com.edgebridge.ai.openai.OpenAiErrorResponse
import com.edgebridge.ai.server.EdgeInferenceService
import com.edgebridge.ai.server.LocalServerStatus
import com.edgebridge.ai.server.MemorySnapshotMb
import com.edgebridge.ai.server.OpenAiJson
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class PlaygroundToolLog(
    val toolName: String,
    val argumentsJson: String,
    val resultJson: String,
)

data class PlaygroundChatMessage(
    val id: String,
    val role: String,
    val text: String,
    val reasoning: String = "",
    val imageLabel: String? = null,
    val toolLogs: List<PlaygroundToolLog> = emptyList(),
)

data class PlaygroundState(
    val selectedModelId: String? = null,
    val prompt: String = "",
    val systemPrompt: String = "You are a helpful on-device AI assistant. Use tools when live device or internet data is needed.",
    val enableThinking: Boolean = true,
    val enableDeviceTools: Boolean = true,
    val enableWebTools: Boolean = true,
    val enforceJsonOutput: Boolean = false,
    val attachedImageBase64: String? = null,
    val attachedImageMime: String? = null,
    val attachedImageLabel: String? = null,
    val isRunning: Boolean = false,
    val chatMessages: List<PlaygroundChatMessage> = emptyList(),
    val apiHistory: List<JsonObject> = emptyList(),
    val streamingResponseText: String = "",
    val streamingReasoningText: String = "",
    val streamingToolStatus: String = "",
    val lastRawRequest: String = "",
    val lastError: String? = null,
)

data class HfBrowserState(
    val query: String = "gemma-4",
    val author: String = "litert-community",
    val isLoading: Boolean = false,
    val repos: List<HfModelSummary> = emptyList(),
    val selectedRepoId: String? = null,
    val repoFiles: List<HfSiblingFile> = emptyList(),
    val isLoadingFiles: Boolean = false,
    val error: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as EdgeBridgeApp).container

    val serverStatus: StateFlow<LocalServerStatus> = EdgeInferenceService.status
    val serverConfig: StateFlow<ServerConfig> = container.serverConfigStore.config
    val models: StateFlow<List<RegisteredModel>> = container.modelRegistryStore.models
    val runtimeState: StateFlow<ActiveRuntimeState> = container.coordinator.state
    val downloads: StateFlow<List<ActiveDownloadState>> = container.downloadManager.downloads
    val logs: StateFlow<List<ServerRequestLog>> = container.serverLogStore.logs

    private val _memorySnapshot = MutableStateFlow(
        EdgeInferenceService.readDeviceMemorySnapshot(application)
    )
    val memorySnapshot: StateFlow<MemorySnapshotMb> = _memorySnapshot.asStateFlow()

    private val _backendAvailability = MutableStateFlow<Map<String, BackendAvailability>>(emptyMap())
    val backendAvailability: StateFlow<Map<String, BackendAvailability>> = _backendAvailability.asStateFlow()

    private val _uiNotice = MutableStateFlow<String?>(null)
    val uiNotice: StateFlow<String?> = _uiNotice.asStateFlow()

    private val _playground = MutableStateFlow(PlaygroundState())
    val playground: StateFlow<PlaygroundState> = _playground.asStateFlow()

    private val _hfBrowser = MutableStateFlow(HfBrowserState())
    val hfBrowser: StateFlow<HfBrowserState> = _hfBrowser.asStateFlow()

    private val playgroundClient = OkHttpClient.Builder()
        .readTimeout(120, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private val toolExecutor = PlaygroundToolExecutor(application)

    private var playgroundJob: Job? = null

    init {
        viewModelScope.launch {
            _backendAvailability.value = container.coordinator.availabilitySnapshot()
        }
        viewModelScope.launch {
            while (isActive) {
                _memorySnapshot.value = EdgeInferenceService.readDeviceMemorySnapshot(getApplication())
                delay(2500L)
            }
        }
    }

    fun clearNotice() {
        _uiNotice.value = null
    }

    fun toggleServer() {
        val ctx = getApplication<Application>()
        if (serverStatus.value.isRunning) {
            EdgeInferenceService.stop(ctx)
        } else {
            EdgeInferenceService.start(ctx)
        }
    }

    fun updateServerPort(portText: String) {
        val parsed = portText.toIntOrNull() ?: return
        if (parsed !in 1024..65535) {
            _uiNotice.value = "Порт должен быть в диапазоне 1024..65535"
            return
        }
        viewModelScope.launch {
            container.serverConfigStore.update { it.copy(port = parsed) }
            _uiNotice.value = "Порт обновлён ($parsed). Перезапустите сервер, если он уже запущен."
        }
    }

    fun setApiKeyEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.serverConfigStore.update { it.copy(apiKeyEnabled = enabled) }
        }
    }

    fun regenerateApiKey() {
        viewModelScope.launch {
            val fresh = container.serverConfigStore.generateApiKey()
            container.serverConfigStore.update { it.copy(apiKey = fresh) }
        }
    }

    fun updateHuggingFaceToken(token: String) {
        viewModelScope.launch {
            container.serverConfigStore.update { it.copy(huggingFaceToken = token.trim()) }
            _uiNotice.value = "Hugging Face токен сохранён локально"
        }
    }

    fun setDefaultModel(modelId: String?) {
        viewModelScope.launch {
            container.serverConfigStore.update { it.copy(defaultModelId = modelId) }
        }
    }

    fun importLocalModel(uri: Uri) {
        viewModelScope.launch {
            _uiNotice.value = "Импорт и анализ модели…"
            runCatching {
                container.modelRegistryStore.importFromUri(uri)
            }.onSuccess { imported ->
                _uiNotice.value = "Модель добавлена: ${imported.displayName}"
            }.onFailure { err ->
                _uiNotice.value = "Ошибка импорта: ${err.message}"
            }
        }
    }

    fun preloadModel(model: RegisteredModel) {
        viewModelScope.launch {
            _uiNotice.value = "Загрузка ${model.displayName} в память…"
            runCatching {
                container.coordinator.preload(model)
            }.onSuccess {
                _uiNotice.value = "Модель ${model.displayName} активна (${runtimeState.value.activeAccelerator})"
            }.onFailure { err ->
                _uiNotice.value = "Ошибка загрузки: ${err.message}"
            }
        }
    }

    fun unloadCurrentModel() {
        viewModelScope.launch {
            container.coordinator.unloadAll()
            _uiNotice.value = "Модель выгружена из памяти"
        }
    }

    fun updateModelSettings(modelId: String, settings: ModelRuntimeSettings) {
        viewModelScope.launch {
            container.modelRegistryStore.updateRuntimeSettings(modelId, settings)
            _uiNotice.value = "Настройки модели сохранены"
        }
    }

    fun removeModel(modelId: String) {
        viewModelScope.launch {
            container.modelRegistryStore.removeModel(modelId, deleteFile = true)
            _uiNotice.value = "Модель удалена"
        }
    }

    fun searchHuggingFace(query: String, author: String) {
        _hfBrowser.value = _hfBrowser.value.copy(
            query = query,
            author = author,
            isLoading = true,
            error = null,
            selectedRepoId = null,
            repoFiles = emptyList(),
        )
        viewModelScope.launch {
            runCatching {
                container.huggingFaceClient.searchModels(
                    query = query,
                    author = author.ifBlank { null },
                    token = serverConfig.value.huggingFaceToken,
                )
            }.onSuccess { repos ->
                _hfBrowser.value = _hfBrowser.value.copy(isLoading = false, repos = repos)
            }.onFailure { err ->
                _hfBrowser.value = _hfBrowser.value.copy(
                    isLoading = false,
                    error = err.message ?: "Ошибка запроса к Hugging Face",
                )
            }
        }
    }

    fun loadHfRepoFiles(repoId: String) {
        _hfBrowser.value = _hfBrowser.value.copy(
            selectedRepoId = repoId,
            isLoadingFiles = true,
            repoFiles = emptyList(),
            error = null,
        )
        viewModelScope.launch {
            runCatching {
                container.huggingFaceClient.listRepoModelFiles(
                    repoId = repoId,
                    token = serverConfig.value.huggingFaceToken,
                )
            }.onSuccess { files ->
                _hfBrowser.value = _hfBrowser.value.copy(isLoadingFiles = false, repoFiles = files)
            }.onFailure { err ->
                _hfBrowser.value = _hfBrowser.value.copy(
                    isLoadingFiles = false,
                    error = err.message ?: "Не удалось получить файлы репозитория",
                )
            }
        }
    }

    fun downloadHfFile(repoId: String, file: HfSiblingFile) {
        container.downloadManager.startDownload(
            url = file.downloadUrl(repoId),
            fileName = file.rfilename,
            sourceRepo = repoId,
            bearerToken = serverConfig.value.huggingFaceToken,
        )
        _uiNotice.value = "Скачивание ${file.rfilename.substringAfterLast('/')} начато"
    }

    fun downloadDirectUrl(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            _uiNotice.value = "Укажите корректный HTTP/HTTPS URL файла .litertlm или .gguf"
            return
        }
        val guessedName = trimmed.substringBefore('?').substringAfterLast('/')
            .ifBlank { "downloaded-model.litertlm" }
        container.downloadManager.startDownload(
            url = trimmed,
            fileName = guessedName,
            sourceRepo = null,
            bearerToken = serverConfig.value.huggingFaceToken,
        )
        _uiNotice.value = "Скачивание $guessedName начато"
    }

    fun cancelDownload(id: String) = container.downloadManager.cancel(id)

    fun retryDownload(id: String) {
        container.downloadManager.retry(id, bearerToken = serverConfig.value.huggingFaceToken)
        _uiNotice.value = "Возобновление загрузки…"
    }

    fun dismissDownload(id: String) = container.downloadManager.dismiss(id, deletePartialFile = true)

    fun clearLogs() = container.serverLogStore.clear()

    // --- Playground controls ---

    fun updatePlayground(transform: (PlaygroundState) -> PlaygroundState) {
        _playground.value = transform(_playground.value)
    }

    fun attachPlaygroundImage(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val cr = getApplication<Application>().contentResolver
                val mime = cr.getType(uri) ?: "image/jpeg"
                val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Cannot read selected image")
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                _playground.value = _playground.value.copy(
                    attachedImageBase64 = b64,
                    attachedImageMime = mime,
                    attachedImageLabel = "${bytes.size / 1024} KB ($mime)",
                )
            }.onFailure { err ->
                _uiNotice.value = "Ошибка чтения изображения: ${err.message}"
            }
        }
    }

    fun clearPlaygroundImage() {
        _playground.value = _playground.value.copy(
            attachedImageBase64 = null,
            attachedImageMime = null,
            attachedImageLabel = null,
        )
    }

    fun clearPlaygroundChat() {
        if (_playground.value.isRunning) return
        _playground.value = _playground.value.copy(
            chatMessages = emptyList(),
            apiHistory = emptyList(),
            streamingResponseText = "",
            streamingReasoningText = "",
            streamingToolStatus = "",
            lastError = null,
        )
    }

    fun runPlaygroundRequest() {
        val state = _playground.value
        if (state.isRunning) return
        val status = serverStatus.value
        if (!status.isRunning || status.boundUrl == null) {
            _playground.value = state.copy(
                lastError = "Сначала запустите локальный сервер на вкладке «Сервер»."
            )
            return
        }
        val modelId = state.selectedModelId
            ?: serverConfig.value.defaultModelId
            ?: models.value.firstOrNull()?.id
        if (modelId == null) {
            _playground.value = state.copy(
                lastError = "Нет установленных моделей. Импортируйте или скачайте .litertlm / .gguf модель."
            )
            return
        }
        if (state.prompt.isBlank() && state.attachedImageBase64 == null) {
            _playground.value = state.copy(lastError = "Введите запрос или прикрепите изображение.")
            return
        }

        val userPromptText = state.prompt.trim()
        val userImageLabel = state.attachedImageLabel
        val userMessageJson = buildUserMessageJson(state)

        val userUiMsg = PlaygroundChatMessage(
            id = "u-${System.currentTimeMillis()}",
            role = "user",
            text = userPromptText.ifEmpty { "(изображение)" },
            imageLabel = userImageLabel,
        )

        val workingApiHistory = state.apiHistory.toMutableList().apply {
            add(userMessageJson)
        }

        _playground.value = state.copy(
            prompt = "",
            attachedImageBase64 = null,
            attachedImageMime = null,
            attachedImageLabel = null,
            isRunning = true,
            chatMessages = state.chatMessages + userUiMsg,
            apiHistory = workingApiHistory.toList(),
            streamingResponseText = "",
            streamingReasoningText = "",
            streamingToolStatus = "",
            lastError = null,
        )

        playgroundJob = viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val allToolLogs = mutableListOf<PlaygroundToolLog>()
                val allReasoning = StringBuilder()
                var finalAnswerText = ""

                try {
                    val maxToolRounds = 4
                    for (round in 0..maxToolRounds) {
                        if (!isActive) break
                        val payloadJson = buildPlaygroundPayload(
                            modelId = modelId,
                            state = _playground.value,
                            history = workingApiHistory,
                        )
                        _playground.value = _playground.value.copy(
                            lastRawRequest = payloadJson,
                            streamingResponseText = "",
                            streamingReasoningText = allReasoning.toString(),
                        )

                        val turnResult = executeStreamingChatTurn(payloadJson)
                        if (turnResult.reasoning.isNotEmpty()) {
                            if (allReasoning.isNotEmpty()) allReasoning.appendLine()
                            allReasoning.append(turnResult.reasoning)
                        }

                        if (turnResult.toolCalls.isEmpty() ||
                            (!_playground.value.enableDeviceTools && !_playground.value.enableWebTools)
                        ) {
                            finalAnswerText = turnResult.text
                            val assistantApiMsg = buildJsonObject {
                                put("role", JsonPrimitive("assistant"))
                                put("content", JsonPrimitive(finalAnswerText))
                            }
                            workingApiHistory.add(assistantApiMsg)
                            break
                        }

                        // Record assistant tool_calls turn in API history
                        val toolCallsJsonArray = buildJsonArray {
                            turnResult.toolCalls.forEachIndexed { idx, tc ->
                                add(
                                    buildJsonObject {
                                        put("id", JsonPrimitive(tc.id))
                                        put("type", JsonPrimitive("function"))
                                        put("index", JsonPrimitive(idx))
                                        put(
                                            "function",
                                            buildJsonObject {
                                                put("name", JsonPrimitive(tc.name))
                                                put("arguments", JsonPrimitive(tc.arguments))
                                            }
                                        )
                                    }
                                )
                            }
                        }
                        workingApiHistory.add(
                            buildJsonObject {
                                put("role", JsonPrimitive("assistant"))
                                if (turnResult.text.isNotEmpty()) {
                                    put("content", JsonPrimitive(turnResult.text))
                                }
                                put("tool_calls", toolCallsJsonArray)
                            }
                        )

                        // Execute each requested tool locally and append role="tool" responses
                        for (tc in turnResult.toolCalls) {
                            _playground.value = _playground.value.copy(
                                streamingToolStatus = "Вызов ${tc.name}(${tc.arguments})…"
                            )
                            val toolOutput = toolExecutor.execute(tc.name, tc.arguments)
                            allToolLogs.add(
                                PlaygroundToolLog(
                                    toolName = tc.name,
                                    argumentsJson = tc.arguments,
                                    resultJson = toolOutput,
                                )
                            )
                            workingApiHistory.add(
                                buildJsonObject {
                                    put("role", JsonPrimitive("tool"))
                                    put("tool_call_id", JsonPrimitive(tc.id))
                                    put("name", JsonPrimitive(tc.name))
                                    put("content", JsonPrimitive(toolOutput))
                                }
                            )
                        }
                    }

                    val assistantUiMsg = PlaygroundChatMessage(
                        id = "a-${System.currentTimeMillis()}",
                        role = "assistant",
                        text = finalAnswerText,
                        reasoning = allReasoning.toString(),
                        toolLogs = allToolLogs,
                    )
                    _playground.value = _playground.value.copy(
                        chatMessages = _playground.value.chatMessages + assistantUiMsg,
                        apiHistory = workingApiHistory.toList(),
                        streamingResponseText = "",
                        streamingReasoningText = "",
                        streamingToolStatus = "",
                    )
                } catch (t: Throwable) {
                    _playground.value = _playground.value.copy(
                        lastError = t.message ?: "Request failed",
                        streamingResponseText = "",
                        streamingReasoningText = "",
                        streamingToolStatus = "",
                    )
                } finally {
                    _playground.value = _playground.value.copy(isRunning = false)
                }
            }
        }
    }

    private data class PendingToolCall(
        val id: String,
        val name: String,
        val arguments: String,
    )

    private data class TurnStreamResult(
        val text: String,
        val reasoning: String,
        val toolCalls: List<PendingToolCall>,
    )

    private suspend fun executeStreamingChatTurn(payloadJson: String): TurnStreamResult =
        withContext(Dispatchers.IO) {
            val cfg = serverConfig.value
            val reqBuilder = Request.Builder()
                .url("${cfg.baseUrl()}/chat/completions")
                .post(payloadJson.toRequestBody("application/json".toMediaType()))
            if (cfg.apiKeyEnabled && cfg.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${cfg.apiKey}")
            }

            playgroundClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    val parsedMsg = runCatching {
                        OpenAiJson.decodeFromString<OpenAiErrorResponse>(errText).error.message
                    }.getOrElse { "HTTP ${resp.code}: $errText" }
                    error(parsedMsg)
                }

                val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream()))
                val textBuf = StringBuilder()
                val reasoningBuf = StringBuilder()
                val toolCallsByIndex = linkedMapOf<Int, PendingToolCall>()

                while (isActive) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    if (data.isEmpty()) continue

                    val errChunk = runCatching {
                        OpenAiJson.decodeFromString<OpenAiErrorResponse>(data)
                    }.getOrNull()
                    if (errChunk != null) {
                        error(errChunk.error.message)
                    }

                    val chunk = runCatching {
                        OpenAiJson.decodeFromString<ChatCompletionChunk>(data)
                    }.getOrNull() ?: continue

                    val delta = chunk.choices.firstOrNull()?.delta ?: continue
                    delta.content?.let { textBuf.append(it) }
                    delta.reasoningContent?.let { reasoningBuf.append(it) }
                    delta.toolCalls?.forEach { tcDelta ->
                        val prev = toolCallsByIndex[tcDelta.index]
                        val mergedId = tcDelta.id ?: prev?.id ?: "call_${tcDelta.index}"
                        val mergedName = (prev?.name.orEmpty()) + (tcDelta.function?.name.orEmpty())
                        val mergedArgs = (prev?.arguments.orEmpty()) + (tcDelta.function?.arguments.orEmpty())
                        toolCallsByIndex[tcDelta.index] = PendingToolCall(
                            id = mergedId,
                            name = mergedName,
                            arguments = mergedArgs,
                        )
                    }

                    _playground.value = _playground.value.copy(
                        streamingResponseText = textBuf.toString(),
                        streamingReasoningText = reasoningBuf.toString(),
                    )
                }

                TurnStreamResult(
                    text = textBuf.toString(),
                    reasoning = reasoningBuf.toString(),
                    toolCalls = toolCallsByIndex.values.toList(),
                )
            }
        }

    fun cancelPlaygroundRequest() {
        playgroundJob?.cancel()
        viewModelScope.launch {
            container.coordinator.cancelActive()
            _playground.value = _playground.value.copy(
                isRunning = false,
                streamingToolStatus = "",
            )
        }
    }

    private fun buildUserMessageJson(state: PlaygroundState): JsonObject {
        val userContentElement = if (state.attachedImageBase64 != null) {
            buildJsonArray {
                if (state.prompt.isNotBlank()) {
                    add(
                        buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(state.prompt.trim()))
                        }
                    )
                }
                add(
                    buildJsonObject {
                        put("type", JsonPrimitive("image_url"))
                        put(
                            "image_url",
                            buildJsonObject {
                                put(
                                    "url",
                                    JsonPrimitive("data:${state.attachedImageMime ?: "image/jpeg"};base64,${state.attachedImageBase64}")
                                )
                            }
                        )
                    }
                )
            }
        } else {
            JsonPrimitive(state.prompt.trim())
        }
        return buildJsonObject {
            put("role", JsonPrimitive("user"))
            put("content", userContentElement)
        }
    }

    private fun buildPlaygroundPayload(
        modelId: String,
        state: PlaygroundState,
        history: List<JsonObject>,
    ): String {
        val effectiveSystemPrompt = buildString {
            if (state.systemPrompt.isNotBlank()) {
                append(state.systemPrompt.trim())
            }
            if (state.enableWebTools && !state.enforceJsonOutput) {
                if (isNotEmpty()) append("\n\n")
                append(
                    "To search the internet, call fetch_webpage(url) using search engines:\n" +
                        "- Web search: https://lite.duckduckgo.com/lite/?q=<URL_ENCODED_QUERY>\n" +
                        "- Recent news: https://news.google.com/rss/search?q=<URL_ENCODED_QUERY>&hl=ru&gl=RU&ceid=RU:ru\n" +
                        "- You can also fetch any URL from the search results using fetch_webpage(url) to read full details."
                )
            }
        }

        val messages = buildJsonArray {
            if (effectiveSystemPrompt.isNotBlank()) {
                add(
                    buildJsonObject {
                        put("role", JsonPrimitive("system"))
                        put("content", JsonPrimitive(effectiveSystemPrompt))
                    }
                )
            }
            history.forEach { add(it) }
        }

        val toolsArray = toolExecutor.buildOpenAiToolSchemas(
            enableDeviceTools = state.enableDeviceTools,
            enableWebTools = state.enableWebTools,
        )

        val root = buildJsonObject {
            put("model", JsonPrimitive(modelId))
            put("messages", messages)
            put("stream", JsonPrimitive(true))
            put("enable_thinking", JsonPrimitive(state.enableThinking))
            if (state.enforceJsonOutput) {
                put(
                    "response_format",
                    buildJsonObject {
                        put("type", JsonPrimitive("json_schema"))
                        put(
                            "json_schema",
                            buildJsonObject {
                                put("name", JsonPrimitive("structured_reply"))
                                put(
                                    "schema",
                                    buildJsonObject {
                                        put("type", JsonPrimitive("object"))
                                        put(
                                            "properties",
                                            buildJsonObject {
                                                put("summary", buildJsonObject { put("type", JsonPrimitive("string")) })
                                                put("confidence", buildJsonObject { put("type", JsonPrimitive("number")) })
                                            }
                                        )
                                        put("required", JsonArray(listOf(JsonPrimitive("summary"))))
                                    }
                                )
                            }
                        )
                    }
                )
            }
            if (toolsArray.isNotEmpty() && !state.enforceJsonOutput) {
                put("tools", toolsArray)
                put("tool_choice", JsonPrimitive("auto"))
            }
        }
        return root.toString()
    }
}
