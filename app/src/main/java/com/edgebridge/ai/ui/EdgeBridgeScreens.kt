package com.edgebridge.ai.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.edgebridge.ai.core.AcceleratorPreference
import com.edgebridge.ai.core.ActiveRuntimeState
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.core.EngineType
import com.edgebridge.ai.core.ModelFormat
import com.edgebridge.ai.core.ModelRuntimeSettings
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.data.ActiveDownloadState
import com.edgebridge.ai.data.DownloadPhase
import com.edgebridge.ai.data.KnowledgeDocument
import com.edgebridge.ai.data.KnowledgeLesson
import com.edgebridge.ai.data.KnowledgeSkill
import com.edgebridge.ai.data.KnowledgeStats
import com.edgebridge.ai.data.RecommendedModelSpec
import com.edgebridge.ai.data.RecommendedModelsCatalog
import com.edgebridge.ai.data.RecommendedRole
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.data.ServerRequestLog
import com.edgebridge.ai.server.LocalServerStatus
import com.edgebridge.ai.server.MemorySnapshotMb
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AppTab(val label: String) {
    SERVER("Сервер"),
    MODELS("Модели"),
    CHAT("Чат"),
    LOGS("Логи"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EdgeBridgeMainScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val serverStatus by viewModel.serverStatus.collectAsStateWithLifecycle()
    val serverConfig by viewModel.serverConfig.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val memory by viewModel.memorySnapshot.collectAsStateWithLifecycle()
    val availability by viewModel.backendAvailability.collectAsStateWithLifecycle()
    val playground by viewModel.playground.collectAsStateWithLifecycle()
    val hfBrowser by viewModel.hfBrowser.collectAsStateWithLifecycle()
    val titaniumHealth by viewModel.titaniumHealth.collectAsStateWithLifecycle()
    val knowledgeStats by viewModel.knowledgeStats.collectAsStateWithLifecycle()
    val knowledgeDocuments by viewModel.knowledgeDocuments.collectAsStateWithLifecycle()
    val knowledgeLessons by viewModel.knowledgeLessons.collectAsStateWithLifecycle()
    val knowledgeSkills by viewModel.knowledgeSkills.collectAsStateWithLifecycle()
    val uiNotice by viewModel.uiNotice.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showReadme by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var showHfDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<RegisteredModel?>(null) }
    var tokenizerTargetModelId by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiNotice) {
        val msg = uiNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearNotice()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.toggleServer()
    }

    val importModelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.importLocalModel(uri)
    }

    val importTokenizerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val modelId = tokenizerTargetModelId
        tokenizerTargetModelId = null
        if (uri != null && modelId != null) {
            viewModel.attachTokenizerToModel(modelId, uri)
        }
    }

    val importTitaniumTokenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.importTitaniumTokenFromUri(uri)
    }

    val attachImageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.attachPlaygroundImage(uri)
    }

    val startServerWithPermissionCheck: () -> Unit = {
        if (!serverStatus.isRunning &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.toggleServer()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("EdgeBridge AI", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            if (serverStatus.isRunning) "OpenAI API: ${serverStatus.boundUrl}" else "Локальный OpenAI-сервер остановлен",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (serverStatus.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Системное меню")
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("О программе") },
                                onClick = {
                                    menuExpanded = false
                                    showAbout = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("README") },
                                onClick = {
                                    menuExpanded = false
                                    showReadme = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Справка") },
                                onClick = {
                                    menuExpanded = false
                                    showHelp = true
                                },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEachIndexed { idx, tab ->
                    val icon = when (tab) {
                        AppTab.SERVER -> Icons.Default.Memory
                        AppTab.MODELS -> Icons.Default.CloudDownload
                        AppTab.CHAT -> Icons.AutoMirrored.Filled.Send
                        AppTab.LOGS -> Icons.Default.Terminal
                    }
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            when (AppTab.entries[selectedTab]) {
                AppTab.SERVER -> ServerTab(
                    serverStatus = serverStatus,
                    serverConfig = serverConfig,
                    runtimeState = runtimeState,
                    memory = memory,
                    availability = availability,
                    models = models,
                    titaniumHealth = titaniumHealth,
                    onToggleServer = startServerWithPermissionCheck,
                    onUpdatePort = viewModel::updateServerPort,
                    onSetApiKeyEnabled = viewModel::setApiKeyEnabled,
                    onRegenerateApiKey = viewModel::regenerateApiKey,
                    onUpdateHfToken = viewModel::updateHuggingFaceToken,
                    onUpdateAutoSummarize = viewModel::updateAutoSummarizeConfig,
                    onUpdateTitaniumBridge = viewModel::updateTitaniumBridgeConfig,
                    onRefreshTitaniumBridge = viewModel::refreshTitaniumBridge,
                    onImportTitaniumToken = { importTitaniumTokenLauncher.launch(arrayOf("*/*")) },
                    onUnloadSlot = viewModel::unloadModelSlot,
                    onUnloadAll = viewModel::unloadCurrentModel,
                    knowledgeStats = knowledgeStats,
                    knowledgeDocuments = knowledgeDocuments,
                    knowledgeLessons = knowledgeLessons,
                    knowledgeSkills = knowledgeSkills,
                    onDeleteKnowledgeDocument = viewModel::deleteKnowledgeDocument,
                    onDeleteKnowledgeLesson = viewModel::deleteKnowledgeLesson,
                    onAddManualLesson = viewModel::addManualLesson,
                    onCopyText = { label, value -> copyToClipboard(context, label, value) },
                )
                AppTab.MODELS -> ModelsTab(
                    models = models,
                    downloads = downloads,
                    runtimeState = runtimeState,
                    defaultModelId = serverConfig.defaultModelId,
                    availability = availability,
                    hasHfToken = serverConfig.huggingFaceToken.isNotBlank(),
                    onImportLocal = { importModelLauncher.launch(arrayOf("*/*")) },
                    onImportTokenizer = { modelId ->
                        tokenizerTargetModelId = modelId
                        importTokenizerLauncher.launch(arrayOf("*/*"))
                    },
                    onOpenHuggingFace = {
                        showHfDialog = true
                        if (hfBrowser.repos.isEmpty() && !hfBrowser.isLoading) {
                            viewModel.searchHuggingFace(hfBrowser.query, hfBrowser.author)
                        }
                    },
                    onDownloadRecommended = viewModel::downloadRecommendedModel,
                    onPreload = viewModel::preloadModel,
                    onUnloadSlot = viewModel::unloadModelSlot,
                    onSetDefault = viewModel::setDefaultModel,
                    onEditSettings = { editingModel = it },
                    onDeleteModel = { viewModel.removeModel(it.id) },
                    onCancelDownload = viewModel::cancelDownload,
                    onRetryDownload = viewModel::retryDownload,
                    onDismissDownload = viewModel::dismissDownload,
                )
                AppTab.CHAT -> ChatTab(
                    playground = playground,
                    models = models,
                    defaultModelId = serverConfig.defaultModelId,
                    serverRunning = serverStatus.isRunning,
                    runtimeState = runtimeState,
                    titaniumHealth = titaniumHealth,
                    autoSummarizeEnabled = serverConfig.autoSummarizeContext,
                    onUpdate = viewModel::updatePlayground,
                    onToggleTitaniumTools = viewModel::setTitaniumToolsEnabled,
                    onStartServer = startServerWithPermissionCheck,
                    onGoToModels = { selectedTab = AppTab.MODELS.ordinal },
                    onAttachImage = { attachImageLauncher.launch(arrayOf("image/*")) },
                    onClearImage = viewModel::clearPlaygroundImage,
                    onClearChat = viewModel::clearPlaygroundChat,
                    onSend = viewModel::runPlaygroundRequest,
                    onCancel = viewModel::cancelPlaygroundRequest,
                    onCopyText = { label, value ->
                        copyToClipboard(context, label, value)
                    },
                )
                AppTab.LOGS -> LogsTab(
                    logs = logs,
                    onClear = viewModel::clearLogs,
                )
            }
        }
    }

    if (showAbout) {
        AboutDialog(
            serverStatus = serverStatus,
            serverConfig = serverConfig,
            runtimeState = runtimeState,
            memory = memory,
            backendAvailability = availability,
            modelCount = models.size,
            onDismiss = { showAbout = false },
        )
    }
    if (showReadme) {
        ReadmeDialog(onDismiss = { showReadme = false })
    }
    if (showHelp) {
        HelpDialog(serverConfig = serverConfig, onDismiss = { showHelp = false })
    }
    if (showHfDialog) {
        HuggingFaceBrowserDialog(
            state = hfBrowser,
            onSearch = viewModel::searchHuggingFace,
            onSelectRepo = viewModel::loadHfRepoFiles,
            onDownloadFile = { repoId, file ->
                viewModel.downloadHfFile(repoId, file)
                showHfDialog = false
            },
            onDownloadDirectUrl = { url ->
                viewModel.downloadDirectUrl(url)
                showHfDialog = false
            },
            onDismiss = { showHfDialog = false },
        )
    }
    editingModel?.let { target ->
        ModelSettingsDialog(
            model = target,
            onSave = { settings ->
                viewModel.updateModelSettings(target.id, settings)
                editingModel = null
            },
            onDismiss = { editingModel = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerTab(
    serverStatus: LocalServerStatus,
    serverConfig: ServerConfig,
    runtimeState: ActiveRuntimeState,
    memory: MemorySnapshotMb,
    availability: Map<String, BackendAvailability>,
    models: List<RegisteredModel>,
    titaniumHealth: TitaniumBridgeHealth,
    onToggleServer: () -> Unit,
    onUpdatePort: (String) -> Unit,
    onSetApiKeyEnabled: (Boolean) -> Unit,
    onRegenerateApiKey: () -> Unit,
    onUpdateHfToken: (String) -> Unit,
    onUpdateAutoSummarize: (Boolean, Int, Int) -> Unit,
    onUpdateTitaniumBridge: (String, String) -> Unit,
    onRefreshTitaniumBridge: () -> Unit,
    onImportTitaniumToken: () -> Unit,
    onUnloadSlot: (isEmbedding: Boolean) -> Unit,
    onUnloadAll: () -> Unit,
    knowledgeStats: KnowledgeStats,
    knowledgeDocuments: List<KnowledgeDocument>,
    knowledgeLessons: List<KnowledgeLesson>,
    knowledgeSkills: List<KnowledgeSkill>,
    onDeleteKnowledgeDocument: (Long) -> Unit,
    onDeleteKnowledgeLesson: (Long) -> Unit,
    onAddManualLesson: (String, String) -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var portInput by remember(serverConfig.port) { mutableStateOf(serverConfig.port.toString()) }
    var hfTokenInput by remember(serverConfig.huggingFaceToken) { mutableStateOf(serverConfig.huggingFaceToken) }
    var bridgeUrlInput by remember(serverConfig.titaniumBridgeUrl) { mutableStateOf(serverConfig.titaniumBridgeUrl) }
    var bridgeTokenInput by remember(serverConfig.titaniumBridgeToken) { mutableStateOf(serverConfig.titaniumBridgeToken) }
    var lessonTriggerInput by remember { mutableStateOf("") }
    var lessonRuleInput by remember { mutableStateOf("") }
    val currentThresholdPct = kotlin.math.round(serverConfig.summarizeThresholdRatio * 100).toInt()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (serverStatus.isRunning) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (serverStatus.isRunning) "OpenAI-сервер активен" else "OpenAI-сервер остановлен",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                serverStatus.boundUrl ?: serverConfig.baseUrl(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        IconButton(onClick = { onCopyText("Base URL", serverConfig.baseUrl()) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Копировать URL")
                        }
                    }

                    serverStatus.error?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    Button(
                        onClick = onToggleServer,
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (serverStatus.isRunning) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    ) {
                        Icon(
                            if (serverStatus.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(if (serverStatus.isRunning) "Остановить сервер" else "Запустить Foreground-сервер")
                    }
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Состояние рантайма и памяти (2 слота)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "LLM слот: ${runtimeState.loadedLlmModelId ?: "не загружена"} (${runtimeState.llmEngineType?.displayName ?: "—"} / ${runtimeState.llmAccelerator ?: "—"})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Embedding слот: ${runtimeState.loadedEmbeddingModelId ?: "не загружен"} (${runtimeState.embeddingEngineType?.displayName ?: "—"} / ${runtimeState.embeddingAccelerator ?: "—"})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("RAM свободно: ${memory.availableMb} MB из ${memory.totalMb} MB", style = MaterialTheme.typography.bodySmall)
                    runtimeState.lastCompactionNote?.let { note ->
                        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (runtimeState.loadedLlmModelId != null) {
                            OutlinedButton(onClick = { onUnloadSlot(false) }) { Text("Выгрузить LLM") }
                        }
                        if (runtimeState.loadedEmbeddingModelId != null) {
                            OutlinedButton(onClick = { onUnloadSlot(true) }) { Text("Выгрузить Embedding") }
                        }
                        if (runtimeState.loadedLlmModelId != null && runtimeState.loadedEmbeddingModelId != null) {
                            OutlinedButton(onClick = onUnloadAll) { Text("Выгрузить все") }
                        }
                    }
                    HorizontalDivider()
                    availability.forEach { (engineId, info) ->
                        Text(
                            "• $engineId: ${info.summary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (info.available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Автосуммаризация контекста", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Сжимает старые реплики при заполнении окна (кэшируется + hard-trim защита)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = serverConfig.autoSummarizeContext,
                            onCheckedChange = { enabled ->
                                onUpdateAutoSummarize(enabled, currentThresholdPct, serverConfig.keepRecentMessagesCount)
                            },
                        )
                    }
                    if (serverConfig.autoSummarizeContext) {
                        Text("Порог срабатывания: $currentThresholdPct%", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(60, 72, 80).forEach { pct ->
                                FilterChip(
                                    selected = kotlin.math.abs(currentThresholdPct - pct) <= 4,
                                    onClick = { onUpdateAutoSummarize(true, pct, serverConfig.keepRecentMessagesCount) },
                                    label = { Text("$pct%") },
                                )
                            }
                        }
                        Text("Сохранять свежих сообщений: ${serverConfig.keepRecentMessagesCount}", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(4, 6, 8).forEach { keep ->
                                FilterChip(
                                    selected = serverConfig.keepRecentMessagesCount == keep,
                                    onClick = { onUpdateAutoSummarize(true, currentThresholdPct, keep) },
                                    label = { Text("$keep") },
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Браузер Titanium (MCP мост)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (titaniumHealth.reachable) {
                                    "Активен • ext ${titaniumHealth.extensionVersion ?: "?"} • polls: ${titaniumHealth.pollCount}"
                                } else {
                                    "Офлайн (${titaniumHealth.errorMessage ?: "запустите bridge_server.py"})"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (titaniumHealth.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onRefreshTitaniumBridge) {
                            Icon(Icons.Default.Refresh, contentDescription = "Проверить мост Titanium")
                        }
                    }
                    titaniumHealth.lastPageUrl?.let { url ->
                        Text(
                            "Активная вкладка: ${titaniumHealth.lastPageTitle ?: ""} ($url)",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedTextField(
                        value = bridgeUrlInput,
                        onValueChange = { bridgeUrlInput = it },
                        label = { Text("URL моста (по умолчанию http://127.0.0.1:8775)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = bridgeTokenInput,
                        onValueChange = { bridgeTokenInput = it },
                        label = { Text("Bearer токен (.bridge_token)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onImportTitaniumToken, modifier = Modifier.weight(1f)) {
                            Text("Файл .bridge_token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Button(
                            onClick = { onUpdateTitaniumBridge(bridgeUrlInput, bridgeTokenInput) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Сохранить и тест", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "База знаний (SQLite RAG), Опыт и Навыки",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Документов: ${knowledgeStats.documentsCount} • Чанков: ${knowledgeStats.chunksCount} (векторов: ${knowledgeStats.vectorizedChunksCount}) • Уроков: ${knowledgeStats.lessonsCount} • Навыков: ${knowledgeStats.skillsCount}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Embedding-модель: ${knowledgeStats.activeEmbeddingModelId ?: "не загружена (лексический fallback)"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (knowledgeSkills.isNotEmpty()) {
                        Text(
                            "Навыки: ${knowledgeSkills.joinToString(", ") { it.name }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (knowledgeDocuments.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Документы в RAG:", style = MaterialTheme.typography.labelMedium)
                        knowledgeDocuments.take(5).forEach { doc ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${doc.title} (${doc.chunkCount} ч., ${doc.totalChars} симв.)",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(onClick = { onDeleteKnowledgeDocument(doc.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Удалить документ", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    if (knowledgeLessons.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Уроки опыта (${knowledgeLessons.size}):", style = MaterialTheme.typography.labelMedium)
                        knowledgeLessons.take(5).forEach { lesson ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "[${lesson.triggerText}] ${lesson.ruleText}",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(onClick = { onDeleteKnowledgeLesson(lesson.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Удалить правило", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    OutlinedTextField(
                        value = lessonTriggerInput,
                        onValueChange = { lessonTriggerInput = it },
                        label = { Text("Триггер урока (например: YouTube конспект)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = lessonRuleInput,
                        onValueChange = { lessonRuleInput = it },
                        label = { Text("Правило опыта для агента") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            onAddManualLesson(lessonTriggerInput, lessonRuleInput)
                            lessonTriggerInput = ""
                            lessonRuleInput = ""
                        },
                        enabled = lessonRuleInput.isNotBlank(),
                    ) {
                        Text("Сохранить урок в память")
                    }
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Настройки подключения", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("Порт (127.0.0.1)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = { onUpdatePort(portInput) }) {
                            Text("Сохранить")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Проверка Bearer API Key", style = MaterialTheme.typography.bodyMedium)
                            Text("Защищает эндпоинты от произвольных локальных клиентов", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = serverConfig.apiKeyEnabled,
                            onCheckedChange = onSetApiKeyEnabled,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            serverConfig.apiKey,
                            modifier = Modifier.weight(1f),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { onCopyText("API Key", serverConfig.apiKey) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Копировать ключ")
                        }
                        IconButton(onClick = onRegenerateApiKey) {
                            Icon(Icons.Default.Refresh, contentDescription = "Перегенерировать ключ")
                        }
                    }

                    HorizontalDivider()
                    OutlinedTextField(
                        value = hfTokenInput,
                        onValueChange = { hfTokenInput = it },
                        label = { Text("Hugging Face Token (опционально для gated Gemma)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = { onUpdateHfToken(hfTokenInput) }) {
                        Text("Сохранить HF Token")
                    }
                }
            }
        }

        item {
            val sampleModel = serverConfig.defaultModelId ?: models.firstOrNull()?.id ?: "default"
            val curlSnippet = """
                curl ${serverConfig.baseUrl()}/chat/completions \
                  -H "Content-Type: application/json" \
                  ${if (serverConfig.apiKeyEnabled) "-H \"Authorization: Bearer ${serverConfig.apiKey}\" \\\n  " else ""}-d '{"model":"$sampleModel","messages":[{"role":"user","content":"Привет!"}],"stream":true}'
            """.trimIndent()
            Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Пример вызова для других приложений", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = { onCopyText("curl", curlSnippet) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Копировать пример")
                        }
                    }
                    Text(
                        curlSnippet,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelsTab(
    models: List<RegisteredModel>,
    downloads: List<ActiveDownloadState>,
    runtimeState: ActiveRuntimeState,
    defaultModelId: String?,
    availability: Map<String, BackendAvailability>,
    hasHfToken: Boolean,
    onImportLocal: () -> Unit,
    onImportTokenizer: (String) -> Unit,
    onOpenHuggingFace: () -> Unit,
    onDownloadRecommended: (RecommendedModelSpec) -> Unit,
    onPreload: (RegisteredModel) -> Unit,
    onUnloadSlot: (isEmbedding: Boolean) -> Unit,
    onSetDefault: (String?) -> Unit,
    onEditSettings: (RegisteredModel) -> Unit,
    onDeleteModel: (RegisteredModel) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onDismissDownload: (String) -> Unit,
) {
    val hasLlmInstalled = models.any { !it.capabilities.isEmbeddingModel }
    val hasEmbeddingInstalled = models.any { it.capabilities.isEmbeddingModel }
    var showRecommendedMore by rememberSaveable { mutableStateOf(!hasLlmInstalled || !hasEmbeddingInstalled) }
    var showSecondaryVariants by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onOpenHuggingFace, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Hugging Face")
                }
                OutlinedButton(onClick = onImportLocal, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Импорт файла")
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (!hasLlmInstalled || !hasEmbeddingInstalled) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Рекомендовано для этого устройства",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                when {
                                    !hasLlmInstalled && !hasEmbeddingInstalled -> "Оптимальный комплект (.litertlm): чат-модель + эмбеддинги"
                                    !hasEmbeddingInstalled -> "Добавьте компактный EmbeddingGemma 2 для RAG (работает в памяти вместе с LLM)"
                                    !hasLlmInstalled -> "Установите Gemma 4 E2B (.litertlm) для чата и агентов"
                                    else -> "Оба типа моделей (LLM + Embedding) установлены"
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { showRecommendedMore = !showRecommendedMore }) {
                            Text(if (showRecommendedMore) "Скрыть" else "Показать")
                        }
                    }

                    if (showRecommendedMore) {
                        val primary = RecommendedModelsCatalog.entries.filter { it.isPrimaryRecommendation }
                        val secondary = RecommendedModelsCatalog.entries.filterNot { it.isPrimaryRecommendation }

                        primary.forEach { spec ->
                            RecommendedModelRow(
                                spec = spec,
                                isInstalled = models.any { spec.matchesInstalledFile(it.filePath, it.sourceRepo) },
                                activeDownload = downloads.firstOrNull { it.fileName.equals(spec.fileName, ignoreCase = true) },
                                hasHfToken = hasHfToken,
                                onDownload = { onDownloadRecommended(spec) },
                            )
                        }

                        TextButton(
                            onClick = { showSecondaryVariants = !showSecondaryVariants },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                if (showSecondaryVariants) {
                                    "Скрыть доп. варианты (.litertlm и .tflite)"
                                } else {
                                    "Ещё варианты (Gemma 4 E4B, EmbeddingGemma 740M, .tflite)"
                                }
                            )
                        }

                        if (showSecondaryVariants) {
                            secondary.forEach { spec ->
                                RecommendedModelRow(
                                    spec = spec,
                                    isInstalled = models.any { spec.matchesInstalledFile(it.filePath, it.sourceRepo) },
                                    activeDownload = downloads.firstOrNull { it.fileName.equals(spec.fileName, ignoreCase = true) },
                                    hasHfToken = hasHfToken,
                                    onDownload = { onDownloadRecommended(spec) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (downloads.isNotEmpty()) {
            items(downloads, key = { it.id }) { dl ->
                Card {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(dl.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(dl.phase.name, style = MaterialTheme.typography.labelSmall)
                        }
                        if (dl.phase == DownloadPhase.DOWNLOADING) {
                            val frac = dl.progressFraction
                            if (frac != null) {
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Text(
                                "${dl.bytesDownloaded / (1024 * 1024)} MB" +
                                    if (dl.totalBytes > 0) " / ${dl.totalBytes / (1024 * 1024)} MB" else "",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            dl.errorMessage?.let {
                                Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { onCancelDownload(dl.id) }) { Text("Отменить") }
                        } else if (dl.phase == DownloadPhase.INSPECTING) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Анализ модели…", style = MaterialTheme.typography.labelSmall)
                        } else {
                            if (dl.bytesDownloaded > 0 && dl.phase != DownloadPhase.COMPLETED) {
                                Text(
                                    "Скачано: ${dl.bytesDownloaded / (1024 * 1024)} MB" +
                                        if (dl.totalBytes > 0) " / ${dl.totalBytes / (1024 * 1024)} MB" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            dl.errorMessage?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (dl.phase == DownloadPhase.FAILED || dl.phase == DownloadPhase.CANCELLED) {
                                    Button(onClick = { onRetryDownload(dl.id) }) {
                                        Text(if (dl.bytesDownloaded > 0) "Докачать" else "Повторить")
                                    }
                                }
                                TextButton(onClick = { onDismissDownload(dl.id) }) {
                                    Text(if (dl.phase == DownloadPhase.COMPLETED) "Скрыть" else "Удалить")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (models.isEmpty()) {
            item {
                Card {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Модели ещё не добавлены", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Скачайте рекомендованные модели выше или импортируйте локальный файл .litertlm / .tflite / .gguf с устройства.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        } else {
            items(models, key = { it.id }) { model ->
                val isLoaded = runtimeState.isModelLoaded(model.id)
                val loadedAccel = runtimeState.acceleratorFor(model.id)
                val isDefault = defaultModelId == model.id
                val llamaAvailable = availability[EngineType.LLAMA_CPP.id]?.available == true

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (isLoaded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(model.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    "ID: ${model.id} • ${model.fileSizeBytes / (1024 * 1024)} MB • ${model.engineType.displayName}",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            IconButton(onClick = { onEditSettings(model) }) {
                                Icon(Icons.Default.Settings, contentDescription = "Настройки модели")
                            }
                            IconButton(onClick = { onDeleteModel(model) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Удалить")
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AssistChip(onClick = {}, label = { Text(model.format.extension.uppercase()) })
                            AssistChip(onClick = {}, label = { Text("ctx ${model.capabilities.maxContextTokens}") })
                            if (model.capabilities.supportsVision) AssistChip(onClick = {}, label = { Text("Vision") })
                            if (model.capabilities.supportsAudio) AssistChip(onClick = {}, label = { Text("Audio") })
                            if (model.capabilities.supportsThinking) AssistChip(onClick = {}, label = { Text("Thinking") })
                            if (model.capabilities.supportsToolCalling) AssistChip(onClick = {}, label = { Text("Tools") })
                            if (model.capabilities.isEmbeddingModel) AssistChip(onClick = {}, label = { Text("Embedding") })
                            if (model.format == ModelFormat.TFLITE) {
                                AssistChip(
                                    onClick = { onImportTokenizer(model.id) },
                                    label = {
                                        Text(if (model.tokenizerPath != null) "Tokenizer ✓" else "Подключить .model")
                                    },
                                )
                            }
                            model.capabilities.quantization?.let { q -> AssistChip(onClick = {}, label = { Text(q) }) }
                            model.capabilities.npuSocName?.let { soc -> AssistChip(onClick = {}, label = { Text("NPU: $soc") }) }
                        }

                        if (model.engineType == EngineType.LLAMA_CPP && !llamaAvailable) {
                            Text(
                                "GGUF-заголовок проанализирован (${model.capabilities.architecture ?: "unknown"}). Для запуска инференса GGUF требуется сборка libedgebridge_llama.so с llama.cpp.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }

                        model.capabilities.inspectionError?.let { err ->
                            Text("Заметка инспекции: $err", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isLoaded) {
                                OutlinedButton(onClick = { onUnloadSlot(model.capabilities.isEmbeddingModel) }) {
                                    Text("Выгрузить (${loadedAccel ?: "OK"})")
                                }
                            } else {
                                Button(onClick = { onPreload(model) }) {
                                    Text("Загрузить")
                                }
                            }
                            if (!model.capabilities.isEmbeddingModel) {
                                FilterChip(
                                    selected = isDefault,
                                    onClick = { onSetDefault(if (isDefault) null else model.id) },
                                    label = { Text(if (isDefault) "По умолчанию ✓" else "Сделать default") },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecommendedModelRow(
    spec: RecommendedModelSpec,
    isInstalled: Boolean,
    activeDownload: ActiveDownloadState?,
    hasHfToken: Boolean,
    onDownload: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(spec.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${spec.badge} • ~${spec.approxSizeMb} MB" +
                            if (spec.requiresHfToken && !hasHfToken) " • Нужен HF Token" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (spec.requiresHfToken && !hasHfToken) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
                when {
                    isInstalled -> AssistChip(onClick = {}, label = { Text("Скачана ✓") })
                    activeDownload?.phase == DownloadPhase.DOWNLOADING -> Text(
                        "${activeDownload.bytesDownloaded / (1024 * 1024)} MB",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    else -> Button(
                        onClick = onDownload,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Скачать", maxLines = 1, softWrap = false)
                    }
                }
            }
            Text(spec.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LogsTab(
    logs: List<ServerRequestLog>,
    onClear: () -> Unit,
) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Журнал HTTP-запросов (${logs.size})", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onClear, enabled = logs.isNotEmpty()) { Text("Очистить") }
        }
        if (logs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Пока нет запросов к локальному OpenAI API", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(logs, key = { it.id }) { log ->
                    Card {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "${log.method} ${log.path} → ${log.statusCode}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (log.statusCode in 200..299) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                )
                                Text(formatter.format(Date(log.timestampMs)), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(
                                "Model: ${log.modelId ?: "—"} • ${log.durationMs} ms • prompt ${log.promptTokens} tok • out ${log.completionTokens} tok" +
                                    if (log.tokensPerSecond > 0) " (${String.format(Locale.US, "%.1f", log.tokensPerSecond)} tok/s)" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            log.errorMessage?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HuggingFaceBrowserDialog(
    state: HfBrowserState,
    onSearch: (String, String) -> Unit,
    onSelectRepo: (String) -> Unit,
    onDownloadFile: (String, com.edgebridge.ai.data.HfSiblingFile) -> Unit,
    onDownloadDirectUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(state.query) { mutableStateOf(state.query) }
    var author by remember(state.author) { mutableStateOf(state.author) }
    var directUrl by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hugging Face Hub") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = author,
                        onValueChange = { author = it },
                        label = { Text("Author") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Поиск") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Button(
                    onClick = { onSearch(query, author) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Найти репозитории")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = directUrl,
                        onValueChange = { directUrl = it },
                        label = { Text("Или прямой URL .litertlm / .tflite / .gguf") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { if (directUrl.isNotBlank()) onDownloadDirectUrl(directUrl) }) {
                        Text("Скачать")
                    }
                }

                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                if (state.isLoading || state.isLoadingFiles) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (state.selectedRepoId != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(state.selectedRepoId, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onSearch(query, author) }) { Text("Назад") }
                    }
                    state.companionTokenizer?.let { tok ->
                        Text(
                            "Обнаружен токенизатор ${tok.rfilename} — скачается автоматически для .tflite.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!state.isLoadingFiles && state.repoFiles.isEmpty()) {
                            item {
                                Text("Файлы .litertlm / .task / .tflite / .gguf не найдены в этом репозитории.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        items(state.repoFiles) { file ->
                            Card {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(file.rfilename, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                        file.size?.let { sz ->
                                            Text("${sz / (1024 * 1024)} MB", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    Button(onClick = { onDownloadFile(state.selectedRepoId, file) }) {
                                        Text("Скачать")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(state.repos) { repo ->
                            Card(onClick = { onSelectRepo(repo.id) }) {
                                Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                    Text(repo.id, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text("Downloads: ${repo.downloads} • Likes: ${repo.likes}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        },
    )
}

@Composable
private fun ModelSettingsDialog(
    model: RegisteredModel,
    onSave: (ModelRuntimeSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var settings by remember(model.id) { mutableStateOf(model.runtimeSettings) }
    var ctxInput by remember(model.id) {
        mutableStateOf((model.runtimeSettings.contextLength ?: model.capabilities.maxContextTokens).toString())
    }
    var maxOutInput by remember(model.id) {
        mutableStateOf(model.runtimeSettings.maxOutputTokens.toString())
    }
    var threadsInput by remember(model.id) {
        mutableStateOf(model.runtimeSettings.cpuThreads.toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки: ${model.displayName}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Основной ускоритель", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AcceleratorPreference.entries.forEach { pref ->
                        FilterChip(
                            selected = settings.preferredAccelerator == pref,
                            onClick = { settings = settings.copy(preferredAccelerator = pref) },
                            label = { Text(pref.name) },
                        )
                    }
                }

                OutlinedTextField(
                    value = ctxInput,
                    onValueChange = { ctxInput = it.filter(Char::isDigit) },
                    label = { Text("Context length (maxNumTokens)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxOutInput,
                    onValueChange = { maxOutInput = it.filter(Char::isDigit) },
                    label = { Text("Max output tokens") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = threadsInput,
                    onValueChange = { threadsInput = it.filter(Char::isDigit) },
                    label = { Text("CPU threads") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Thinking по умолчанию", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.enableThinkingByDefault,
                        onCheckedChange = { settings = settings.copy(enableThinkingByDefault = it) },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val updated = settings.copy(
                        contextLength = ctxInput.toIntOrNull()?.coerceAtLeast(256),
                        maxOutputTokens = maxOutInput.toIntOrNull()?.coerceAtLeast(64) ?: 2048,
                        cpuThreads = threadsInput.toIntOrNull()?.coerceIn(1, 16) ?: 4,
                    )
                    onSave(updated)
                }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, value))
}
