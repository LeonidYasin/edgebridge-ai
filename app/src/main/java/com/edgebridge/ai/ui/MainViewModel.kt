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
import com.edgebridge.ai.data.KnowledgeDocument
import com.edgebridge.ai.data.KnowledgeLesson
import com.edgebridge.ai.data.KnowledgeSkill
import com.edgebridge.ai.data.KnowledgeStats
import com.edgebridge.ai.data.RecommendedModelSpec
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.data.ServerRequestLog
import com.edgebridge.ai.engine.litertlm.ContextAutoSummarizer
import com.edgebridge.ai.openai.ChatCompletionChunk
import com.edgebridge.ai.openai.OpenAiErrorResponse
import com.edgebridge.ai.server.EdgeInferenceService
import com.edgebridge.ai.server.LocalServerStatus
import com.edgebridge.ai.server.MemorySnapshotMb
import com.edgebridge.ai.server.OpenAiJson
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    val systemPrompt: String = "You are a helpful on-device AI assistant. Use tools when live device, internet, or browser data is needed.",
    val enableThinking: Boolean = true,
    val fastToolCalling: Boolean = true,
    val enableDeviceTools: Boolean = true,
    val enableWebTools: Boolean = true,
    val enableTitaniumTools: Boolean = false,
    val enableKnowledgeTools: Boolean = true,
    val enforceJsonOutput: Boolean = false,
    val attachedImageBase64: String? = null,
    val attachedImageMime: String? = null,
    val attachedImageLabel: String? = null,
    val isRunning: Boolean = false,
    val chatMessages: List<PlaygroundChatMessage> = emptyList(),
    val apiHistory: List<JsonObject> = emptyList(),
    val estimatedPromptTokens: Int = 0,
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
    val companionTokenizer: HfSiblingFile? = null,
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
    val knowledgeStats: StateFlow<KnowledgeStats> = container.knowledgeStore.stats
    val knowledgeDocuments: StateFlow<List<KnowledgeDocument>> = container.knowledgeStore.documents
    val knowledgeLessons: StateFlow<List<KnowledgeLesson>> = container.knowledgeStore.lessons
    val knowledgeSkills: StateFlow<List<KnowledgeSkill>> = container.knowledgeStore.skills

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

    private val _titaniumHealth = MutableStateFlow(TitaniumBridgeHealth(reachable = false))
    val titaniumHealth: StateFlow<TitaniumBridgeHealth> = _titaniumHealth.asStateFlow()

    private val playgroundClient = OkHttpClient.Builder()
        .readTimeout(120, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private val toolExecutor = PlaygroundToolExecutor(
        context = application,
        knowledgeStore = container.knowledgeStore,
        downloadsExporter = container.downloadsExporter,
    )

    private var playgroundJob: Job? = null

    init {
        viewModelScope.launch {
            _backendAvailability.value = container.coordinator.availabilitySnapshot()
            refreshTitaniumBridge()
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

    fun updateAutoSummarizeConfig(
        enabled: Boolean,
        thresholdPercent: Int,
        keepRecentMessages: Int,
    ) {
        val ratio = (thresholdPercent.coerceIn(50, 90) / 100.0)
        val keep = keepRecentMessages.coerceIn(2, 16)
        viewModelScope.launch {
            container.serverConfigStore.update {
                it.copy(
                    autoSummarizeContext = enabled,
                    summarizeThresholdRatio = ratio,
                    keepRecentMessagesCount = keep,
                )
            }
            _uiNotice.value = if (enabled) {
                "Автосуммаризация включена ($thresholdPercent%, сохранять $keep сообщ.)"
            } else {
                "Автосуммаризация отключена (работает только жёсткая защита от переполнения)"
            }
        }
    }

    fun updateTitaniumBridgeConfig(url: String, token: String) {
        val normalizedUrl = TitaniumMcpClient.normalizeBaseUrl(url)
        viewModelScope.launch {
            container.serverConfigStore.update {
                it.copy(
                    titaniumBridgeUrl = normalizedUrl,
                    titaniumBridgeToken = token.trim(),
                )
            }
            refreshTitaniumBridge()
            _uiNotice.value = "Настройки Titanium MCP сохранены"
        }
    }

    fun refreshTitaniumBridge() {
        viewModelScope.launch {
            val cfg = serverConfig.value
            val health = toolExecutor.titaniumMcpClient.checkHealth(cfg.titaniumBridgeUrl)
            _titaniumHealth.value = health
            if (health.reachable) {
                runCatching {
                    toolExecutor.titaniumMcpClient.listTools(
                        baseUrl = cfg.titaniumBridgeUrl,
                        bearerToken = cfg.titaniumBridgeToken,
                        forceRefresh = true,
                    )
                }
            }
        }
    }

    fun importTitaniumTokenFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val cr = getApplication<Application>().contentResolver
                val tok = cr.openInputStream(uri)?.bufferedReader()?.use { it.readText().trim() }
                    ?: error("Не удалось прочитать .bridge_token")
                require(tok.length >= 16) { "Файл не похож на Bearer-токен (.bridge_token)" }
                container.serverConfigStore.update { it.copy(titaniumBridgeToken = tok) }
                refreshTitaniumBridge()
            }.onSuccess {
                _uiNotice.value = "Bearer-токен Titanium MCP импортирован"
            }.onFailure { err ->
                _uiNotice.value = "Ошибка импорта токена: ${err.message}"
            }
        }
    }

    fun setDefaultModel(modelId: String?) {
        viewModelScope.launch {
            container.serverConfigStore.update { it.copy(defaultModelId = modelId) }
        }
    }

    fun attachTokenizerToModel(modelId: String, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                container.modelRegistryStore.attachTokenizerFromUri(modelId, uri)
            }.onSuccess { updated ->
                _uiNotice.value = "Токенизатор подключён к ${updated.displayName}"
            }.onFailure { err ->
                _uiNotice.value = "Ошибка подключения токенизатора: ${err.message}"
            }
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
                val acc = runtimeState.value.acceleratorFor(model.id)
                _uiNotice.value = "Модель ${model.displayName} активна ($acc)"
            }.onFailure { err ->
                _uiNotice.value = "Ошибка загрузки: ${err.message}"
            }
        }
    }

    fun unloadModelSlot(isEmbedding: Boolean) {
        viewModelScope.launch {
            if (isEmbedding) {
                container.coordinator.unloadEmbedding()
                _uiNotice.value = "Embedding-модель выгружена"
            } else {
                container.coordinator.unloadLlm()
                _uiNotice.value = "LLM-модель выгружена"
            }
        }
    }

    fun unloadCurrentModel() {
        viewModelScope.launch {
            container.coordinator.unloadAll()
            _uiNotice.value = "Все модели выгружены из памяти"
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
            companionTokenizer = null,
            error = null,
        )
        viewModelScope.launch {
            runCatching {
                container.huggingFaceClient.listRepoModelFiles(
                    repoId = repoId,
                    token = serverConfig.value.huggingFaceToken,
                )
            }.onSuccess { result ->
                _hfBrowser.value = _hfBrowser.value.copy(
                    isLoadingFiles = false,
                    repoFiles = result.modelFiles,
                    companionTokenizer = result.companionTokenizer,
                )
            }.onFailure { err ->
                _hfBrowser.value = _hfBrowser.value.copy(
                    isLoadingFiles = false,
                    error = err.message ?: "Не удалось получить файлы репозитория",
                )
            }
        }
    }

    fun downloadHfFile(repoId: String, file: HfSiblingFile) {
        val companion = if (file.rfilename.lowercase().endsWith(".tflite")) {
            _hfBrowser.value.companionTokenizer
        } else {
            null
        }
        val companionDestName = companion?.let {
            "${file.rfilename.substringAfterLast('/').substringBeforeLast('.')}.sentencepiece.model"
        }
        container.downloadManager.startDownload(
            url = file.downloadUrl(repoId),
            fileName = file.rfilename,
            sourceRepo = repoId,
            bearerToken = serverConfig.value.huggingFaceToken,
            companionUrl = companion?.downloadUrl(repoId),
            companionFileName = companionDestName,
        )
        _uiNotice.value = "Скачивание ${file.rfilename.substringAfterLast('/')} начато"
    }

    fun downloadRecommendedModel(spec: RecommendedModelSpec) {
        val companionDestName = spec.companionTokenizerFile?.let {
            "${spec.fileName.substringBeforeLast('.')}.sentencepiece.model"
        }
        container.downloadManager.startDownload(
            url = spec.downloadUrl(),
            fileName = spec.fileName,
            sourceRepo = spec.repoId,
            bearerToken = serverConfig.value.huggingFaceToken,
            companionUrl = spec.companionDownloadUrl(),
            companionFileName = companionDestName,
        )
        _uiNotice.value = "Скачивание ${spec.title} начато"
    }

    fun downloadDirectUrl(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            _uiNotice.value = "Укажите корректный HTTP/HTTPS URL файла .litertlm, .tflite или .gguf"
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

    fun deleteKnowledgeDocument(docId: Long) {
        viewModelScope.launch {
            container.knowledgeStore.deleteDocument(docId)
            _uiNotice.value = "Документ удалён из базы знаний"
        }
    }

    fun deleteKnowledgeLesson(lessonId: Long) {
        viewModelScope.launch {
            container.knowledgeStore.deleteLesson(lessonId)
            _uiNotice.value = "Правило опыта удалено"
        }
    }

    fun addManualLesson(trigger: String, rule: String) {
        if (rule.isBlank()) return
        viewModelScope.launch {
            runCatching {
                container.knowledgeStore.saveLesson(triggerText = trigger, ruleText = rule, source = "user")
            }.onSuccess {
                _uiNotice.value = "Урок сохранён в память"
            }.onFailure { err ->
                _uiNotice.value = err.message ?: "Не удалось сохранить урок"
            }
        }
    }

    // --- Playground controls ---

    fun updatePlayground(transform: (PlaygroundState) -> PlaygroundState) {
        _playground.value = transform(_playground.value)
    }

    fun setTitaniumToolsEnabled(enabled: Boolean) {
        _playground.value = _playground.value.copy(enableTitaniumTools = enabled)
        if (enabled) {
            refreshTitaniumBridge()
        }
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
            estimatedPromptTokens = 0,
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
        val chatCandidates = models.value.filter { !it.capabilities.isEmbeddingModel }
        val modelId = state.selectedModelId
            ?: serverConfig.value.defaultModelId?.takeIf { def -> models.value.any { it.id == def && !it.capabilities.isEmbeddingModel } }
            ?: chatCandidates.firstOrNull()?.id
            ?: models.value.firstOrNull()?.id
        if (modelId == null) {
            _playground.value = state.copy(
                lastError = "Нет установленных моделей. Скачайте Gemma 4 или импортируйте файл."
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
                    val recalledLessons = if (state.enableKnowledgeTools && !state.enforceJsonOutput) {
                        runCatching { container.knowledgeStore.matchLessons(userPromptText, limit = 2) }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val maxToolRounds = 6
                    for (round in 0..maxToolRounds) {
                        if (!isActive) break
                        val curState = _playground.value
                        val payloadJson = buildPlaygroundPayload(
                            modelId = modelId,
                            state = curState,
                            history = workingApiHistory,
                            recalledLessons = recalledLessons,
                        )
                        val estTok = (payloadJson.length / 3).coerceAtLeast(1)
                        _playground.value = curState.copy(
                            lastRawRequest = payloadJson,
                            estimatedPromptTokens = estTok,
                            streamingResponseText = "",
                            streamingReasoningText = allReasoning.toString(),
                        )

                        val turnResult = executeStreamingChatTurn(payloadJson)
                        if (turnResult.reasoning.isNotEmpty()) {
                            if (allReasoning.isNotEmpty()) allReasoning.appendLine()
                            allReasoning.append(turnResult.reasoning)
                        }

                        val anyToolsEnabled = curState.enableDeviceTools ||
                            curState.enableWebTools ||
                            curState.enableTitaniumTools ||
                            curState.enableKnowledgeTools
                        if (turnResult.toolCalls.isEmpty() || !anyToolsEnabled) {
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

                        // Execute each requested tool locally (or via Titanium MCP) and append role="tool" responses
                        val cfg = serverConfig.value
                        for (tc in turnResult.toolCalls) {
                            _playground.value = _playground.value.copy(
                                streamingToolStatus = "Вызов ${tc.name}(${tc.arguments.take(80)})…"
                            )
                            val toolOutput = toolExecutor.execute(
                                name = tc.name,
                                argumentsJson = tc.arguments,
                                titaniumBridgeUrl = cfg.titaniumBridgeUrl,
                                titaniumBridgeToken = cfg.titaniumBridgeToken,
                            )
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

                    val finalEstTokens = (workingApiHistory.toString().length / 3).coerceAtLeast(1)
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
                        estimatedPromptTokens = finalEstTokens,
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
        recalledLessons: List<KnowledgeLesson> = emptyList(),
    ): String {
        val todayDate = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())
        val effectiveSystemPrompt = buildString {
            if (state.systemPrompt.isNotBlank()) {
                append(state.systemPrompt.trim())
            }
            if ((state.enableWebTools || state.enableTitaniumTools || state.enableKnowledgeTools) && !state.enforceJsonOutput) {
                if (isNotEmpty()) append("\n\n")
                append("Current local date: $todayDate.")
            }
            if (state.enableKnowledgeTools && !state.enforceJsonOutput) {
                val skillList = container.knowledgeStore.skills.value.joinToString(", ") { it.name }
                if (isNotEmpty()) append("\n\n")
                append("Local Knowledge & Memory: use rag_search for saved documents/transcripts, save_to_downloads for saving files, rag_save_lesson to remember user rules, and skill_load(name) for recipes [$skillList].")
                if (recalledLessons.isNotEmpty()) {
                    append("\nRelevant learned lessons:\n")
                    recalledLessons.forEach { lesson ->
                        append("- [${lesson.triggerText}]: ${lesson.ruleText}\n")
                    }
                }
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
            if (state.enableTitaniumTools && !state.enforceJsonOutput) {
                if (isNotEmpty()) append("\n\n")
                append(
                    "To control the user's live Titanium Android browser, use the titanium_* MCP tools:\n" +
                        "- Prefer opening direct search/info URLs with titanium_navigate (e.g. https://lite.duckduckgo.com/lite/?q=..., https://wttr.in/Moscow?lang=ru, or target site) without inventing past dates.\n" +
                        "- If a page is still loading after titanium_navigate, call titanium_snapshot(refresh=true) to read the updated tab.\n" +
                        "- Use titanium_inspect_ui, titanium_click_text, titanium_type, titanium_scroll, and titanium_get_links to interact with pages."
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
            enableTitaniumTools = state.enableTitaniumTools,
            enableKnowledgeTools = state.enableKnowledgeTools,
        )
        val effectiveThinking = state.enableThinking &&
            !(state.fastToolCalling && toolsArray.isNotEmpty() && !state.enforceJsonOutput)

        val root = buildJsonObject {
            put("model", JsonPrimitive(modelId))
            put("messages", messages)
            put("stream", JsonPrimitive(true))
            put("enable_thinking", JsonPrimitive(effectiveThinking))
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
