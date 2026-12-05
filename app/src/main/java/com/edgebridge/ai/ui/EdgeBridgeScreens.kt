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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.edgebridge.ai.core.ModelRuntimeSettings
import com.edgebridge.ai.core.RegisteredModel
import com.edgebridge.ai.data.ActiveDownloadState
import com.edgebridge.ai.data.DownloadPhase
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
    PLAYGROUND("Тест API"),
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
    val uiNotice by viewModel.uiNotice.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showReadme by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var showHfDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<RegisteredModel?>(null) }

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

    val attachImageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.attachPlaygroundImage(uri)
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
                        AppTab.PLAYGROUND -> Icons.Default.Send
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
                .padding(padding),
        ) {
            when (AppTab.entries[selectedTab]) {
                AppTab.SERVER -> ServerTab(
                    serverStatus = serverStatus,
                    serverConfig = serverConfig,
                    runtimeState = runtimeState,
                    memory = memory,
                    availability = availability,
                    models = models,
                    onToggleServer = {
                        if (!serverStatus.isRunning &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            viewModel.toggleServer()
                        }
                    },
                    onUpdatePort = viewModel::updateServerPort,
                    onSetApiKeyEnabled = viewModel::setApiKeyEnabled,
                    onRegenerateApiKey = viewModel::regenerateApiKey,
                    onUpdateHfToken = viewModel::updateHuggingFaceToken,
                    onUnloadModel = viewModel::unloadCurrentModel,
                    onCopyText = { label, value -> copyToClipboard(context, label, value) },
                )
                AppTab.MODELS -> ModelsTab(
                    models = models,
                    downloads = downloads,
                    runtimeState = runtimeState,
                    defaultModelId = serverConfig.defaultModelId,
                    availability = availability,
                    onImportLocal = { importModelLauncher.launch(arrayOf("*/*")) },
                    onOpenHuggingFace = {
                        showHfDialog = true
                        if (hfBrowser.repos.isEmpty() && !hfBrowser.isLoading) {
                            viewModel.searchHuggingFace(hfBrowser.query, hfBrowser.author)
                        }
                    },
                    onPreload = viewModel::preloadModel,
                    onUnload = viewModel::unloadCurrentModel,
                    onSetDefault = viewModel::setDefaultModel,
                    onEditSettings = { editingModel = it },
                    onDeleteModel = { viewModel.removeModel(it.id) },
                    onCancelDownload = viewModel::cancelDownload,
                    onRetryDownload = viewModel::retryDownload,
                    onDismissDownload = viewModel::dismissDownload,
                )
                AppTab.PLAYGROUND -> PlaygroundTab(
                    playground = playground,
                    models = models,
                    defaultModelId = serverConfig.defaultModelId,
                    serverRunning = serverStatus.isRunning,
                    onUpdate = viewModel::updatePlayground,
                    onAttachImage = { attachImageLauncher.launch(arrayOf("image/*")) },
                    onClearImage = viewModel::clearPlaygroundImage,
                    onClearChat = viewModel::clearPlaygroundChat,
                    onSend = viewModel::runPlaygroundRequest,
                    onCancel = viewModel::cancelPlaygroundRequest,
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

@Composable
private fun ServerTab(
    serverStatus: LocalServerStatus,
    serverConfig: ServerConfig,
    runtimeState: ActiveRuntimeState,
    memory: MemorySnapshotMb,
    availability: Map<String, BackendAvailability>,
    models: List<RegisteredModel>,
    onToggleServer: () -> Unit,
    onUpdatePort: (String) -> Unit,
    onSetApiKeyEnabled: (Boolean) -> Unit,
    onRegenerateApiKey: () -> Unit,
    onUpdateHfToken: (String) -> Unit,
    onUnloadModel: () -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var portInput by remember(serverConfig.port) { mutableStateOf(serverConfig.port.toString()) }
    var hfTokenInput by remember(serverConfig.huggingFaceToken) { mutableStateOf(serverConfig.huggingFaceToken) }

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
                    Text("Состояние рантайма и памяти", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("Активная модель: ${runtimeState.loadedModelId ?: "не загружена"}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Движок / Ускоритель: ${runtimeState.activeEngine?.displayName ?: "—"} (${runtimeState.activeAccelerator ?: "—"})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("RAM свободно: ${memory.availableMb} MB из ${memory.totalMb} MB", style = MaterialTheme.typography.bodySmall)
                    if (runtimeState.loadedModelId != null) {
                        OutlinedButton(onClick = onUnloadModel) {
                            Text("Выгрузить модель из памяти")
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
    onImportLocal: () -> Unit,
    onOpenHuggingFace: () -> Unit,
    onPreload: (RegisteredModel) -> Unit,
    onUnload: () -> Unit,
    onSetDefault: (String?) -> Unit,
    onEditSettings: (RegisteredModel) -> Unit,
    onDeleteModel: (RegisteredModel) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onDismissDownload: (String) -> Unit,
) {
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
                            "Скачайте модель формата .litertlm (например, Gemma 4 E2B/E4B из litert-community) или импортируйте локальный файл .litertlm / .gguf с устройства.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        } else {
            items(models, key = { it.id }) { model ->
                val isLoaded = runtimeState.loadedModelId == model.id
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
                            Text("Предупреждение инспекции: $err", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isLoaded) {
                                OutlinedButton(onClick = onUnload) {
                                    Text("Выгрузить (${runtimeState.activeAccelerator ?: "OK"})")
                                }
                            } else {
                                Button(onClick = { onPreload(model) }) {
                                    Text("Загрузить")
                                }
                            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaygroundTab(
    playground: PlaygroundState,
    models: List<RegisteredModel>,
    defaultModelId: String?,
    serverRunning: Boolean,
    onUpdate: ((PlaygroundState) -> PlaygroundState) -> Unit,
    onAttachImage: () -> Unit,
    onClearImage: () -> Unit,
    onClearChat: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val activeModelId = playground.selectedModelId ?: defaultModelId ?: models.firstOrNull()?.id
    var showModelMenu by remember { mutableStateOf(false) }
    var showSystemPrompt by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!serverRunning) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(
                    "Сервер остановлен. Вкладка «Тест API» отправляет реальные HTTP/SSE запросы на 127.0.0.1 — запустите сервер на вкладке «Сервер».",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(onClick = { showModelMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Модель: ${activeModelId ?: "не выбрана"}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(expanded = showModelMenu, onDismissRequest = { showModelMenu = false }) {
                    models.forEach { m ->
                        DropdownMenuItem(
                            text = { Text("${m.displayName} (${m.id})") },
                            onClick = {
                                onUpdate { it.copy(selectedModelId = m.id) }
                                showModelMenu = false
                            },
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onClearChat,
                enabled = !playground.isRunning && playground.chatMessages.isNotEmpty(),
            ) {
                Text("Новый чат", maxLines = 1, softWrap = false)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Сообщений в сессии: ${playground.chatMessages.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { showSystemPrompt = !showSystemPrompt }) {
                Text(if (showSystemPrompt) "Скрыть System" else "System prompt")
            }
        }

        if (showSystemPrompt) {
            OutlinedTextField(
                value = playground.systemPrompt,
                onValueChange = { txt -> onUpdate { it.copy(systemPrompt = txt) } },
                label = { Text("System prompt") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = playground.enableThinking,
                onClick = { onUpdate { it.copy(enableThinking = !it.enableThinking) } },
                label = { Text("Thinking", maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = playground.enableDeviceTools,
                onClick = { onUpdate { it.copy(enableDeviceTools = !it.enableDeviceTools) } },
                label = { Text("Устройство", maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = playground.enableWebTools,
                onClick = { onUpdate { it.copy(enableWebTools = !it.enableWebTools) } },
                label = { Text("Интернет", maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = playground.enforceJsonOutput,
                onClick = { onUpdate { it.copy(enforceJsonOutput = !it.enforceJsonOutput) } },
                label = { Text("JSON Schema", maxLines = 1, softWrap = false) },
            )
        }

        // Chat history timeline
        playground.chatMessages.forEach { msg ->
            if (msg.role == "user") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Вы", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        msg.imageLabel?.let { img ->
                            Text("📎 $img", style = MaterialTheme.typography.labelSmall)
                        }
                        Text(msg.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Ассистент", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        if (msg.reasoning.isNotBlank()) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                                    Text("Thinking", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                    Text(msg.reasoning, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        msg.toolLogs.forEach { log ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                                    Text(
                                        "🔧 ${log.toolName}(${log.argumentsJson})",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        log.resultJson.take(280),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                        if (msg.text.isNotBlank()) {
                            Text(msg.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        if (playground.isRunning) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ассистент печатает…", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    }
                    if (playground.streamingToolStatus.isNotBlank()) {
                        Text(playground.streamingToolStatus, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                    if (playground.streamingReasoningText.isNotBlank()) {
                        Text(playground.streamingReasoningText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    if (playground.streamingResponseText.isNotBlank()) {
                        Text(playground.streamingResponseText, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        playground.lastError?.let { err ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(err, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        OutlinedTextField(
            value = playground.prompt,
            onValueChange = { txt -> onUpdate { it.copy(prompt = txt) } },
            label = { Text("Сообщение пользователя") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 5,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onAttachImage) {
                Icon(Icons.Default.AttachFile, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(
                    playground.attachedImageLabel ?: "Фото (Vision)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (playground.attachedImageBase64 != null) {
                TextButton(onClick = onClearImage) { Text("Убрать", maxLines = 1, softWrap = false) }
            }
            Spacer(Modifier.weight(1f))
            if (playground.isRunning) {
                Button(
                    onClick = onCancel,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Стоп", maxLines = 1, softWrap = false)
                }
            } else {
                Button(onClick = onSend) {
                    Icon(Icons.Default.Send, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Отправить", maxLines = 1, softWrap = false)
                }
            }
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
                        label = { Text("Или прямой URL .litertlm / .gguf") },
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
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!state.isLoadingFiles && state.repoFiles.isEmpty()) {
                            item {
                                Text("Файлы .litertlm / .task / .gguf не найдены в этом репозитории.", style = MaterialTheme.typography.bodySmall)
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
