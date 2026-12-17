package com.edgebridge.ai.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.edgebridge.ai.core.ActiveRuntimeState
import com.edgebridge.ai.core.RegisteredModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatTab(
    playground: PlaygroundState,
    models: List<RegisteredModel>,
    defaultModelId: String?,
    serverRunning: Boolean,
    runtimeState: ActiveRuntimeState,
    titaniumHealth: TitaniumBridgeHealth,
    autoSummarizeEnabled: Boolean,
    onUpdate: ((PlaygroundState) -> PlaygroundState) -> Unit,
    onToggleTitaniumTools: (Boolean) -> Unit,
    onStartServer: () -> Unit,
    onGoToModels: () -> Unit,
    onAttachImage: () -> Unit,
    onClearImage: () -> Unit,
    onClearChat: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    val chatModels = remember(models) { models.filter { !it.capabilities.isEmbeddingModel } }
    val selectedModel = remember(playground.selectedModelId, defaultModelId, chatModels, models) {
        val targetId = playground.selectedModelId
            ?: defaultModelId?.takeIf { def -> models.any { it.id == def && !it.capabilities.isEmbeddingModel } }
            ?: chatModels.firstOrNull()?.id
            ?: models.firstOrNull()?.id
        models.firstOrNull { it.id == targetId }
    }
    val maxContext = (selectedModel?.runtimeSettings?.contextLength ?: selectedModel?.capabilities?.maxContextTokens ?: 8192)
        .coerceAtLeast(512)
    val contextFraction = (playground.estimatedPromptTokens.toFloat() / maxContext.toFloat()).coerceIn(0f, 1f)

    var showModelMenu by remember { mutableStateOf(false) }
    var showOptionsDialog by remember { mutableStateOf(false) }
    var showRawRequestDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    // Auto-scroll smoothly when new messages arrive or tokens stream in.
    LaunchedEffect(
        playground.chatMessages.size,
        playground.isRunning,
        playground.streamingResponseText.length,
        playground.streamingToolStatus,
    ) {
        val totalItems = playground.chatMessages.size + if (playground.isRunning) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Pinned compact header with model selector, server status, and context meter.
        Surface(
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { showModelMenu = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                selectedModel?.displayName ?: "Выберите модель",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = showModelMenu, onDismissRequest = { showModelMenu = false }) {
                            val listToShow = chatModels.ifEmpty { models }
                            if (listToShow.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Нет моделей — скачать в «Модели»") },
                                    onClick = {
                                        showModelMenu = false
                                        onGoToModels()
                                    },
                                )
                            } else {
                                listToShow.forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text("${m.displayName} (${m.format.extension})") },
                                        onClick = {
                                            onUpdate { it.copy(selectedModelId = m.id) }
                                            showModelMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (!serverRunning) {
                        Button(
                            onClick = onStartServer,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Запуск", maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    IconButton(onClick = { showOptionsDialog = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Параметры чата и инструменты")
                    }
                    IconButton(
                        onClick = onClearChat,
                        enabled = !playground.isRunning && playground.chatMessages.isNotEmpty(),
                    ) {
                        Icon(Icons.Default.AddComment, contentDescription = "Новый чат")
                    }
                }

                // Slim context budget meter
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LinearProgressIndicator(
                        progress = { contextFraction },
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = if (contextFraction > 0.72f) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "~${playground.estimatedPromptTokens} / $maxContext tok" +
                            if (autoSummarizeEnabled) " • автосжатие" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                runtimeState.lastCompactionNote?.let { note ->
                    Text(
                        note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Scrollable message timeline
        if (playground.chatMessages.isEmpty() && !playground.isRunning) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Локальный чат с моделью",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (selectedModel == null) {
                            "Модели ещё не установлены. Скачайте рекомендованную Gemma 4 E2B (.litertlm) на вкладке «Модели»."
                        } else {
                            "Активны инструменты: " + buildList {
                                if (playground.enableDeviceTools) add("Устройство")
                                if (playground.enableWebTools) add("Интернет")
                                if (playground.enableTitaniumTools) add("Titanium MCP")
                                if (playground.enableThinking) add("Thinking")
                            }.joinToString(" • ").ifBlank { "Чистый чат" }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (selectedModel == null) {
                        Button(onClick = onGoToModels) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Перейти к рекомендованным моделям")
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val quickPrompts = buildList {
                                add("Какая погода в Москве сейчас?")
                                add("Свежие новости технологий")
                                add("Заряд батареи и свободная RAM")
                                if (playground.enableTitaniumTools) {
                                    add("Прочитай текущую вкладку в Titanium")
                                }
                            }
                            quickPrompts.forEach { sample ->
                                AssistChip(
                                    onClick = { onUpdate { it.copy(prompt = sample) } },
                                    label = { Text(sample, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(playground.chatMessages, key = { it.id }) { msg ->
                    ChatMessageBubble(
                        message = msg,
                        onCopy = { txt -> onCopyText("Сообщение", txt) },
                    )
                }

                if (playground.isRunning) {
                    item(key = "streaming-bubble") {
                        StreamingAssistantBubble(
                            toolStatus = playground.streamingToolStatus,
                            reasoningText = playground.streamingReasoningText,
                            responseText = playground.streamingResponseText,
                        )
                    }
                }
            }
        }

        // Error strip (dismissible)
        playground.lastError?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onUpdate { it.copy(lastError = null) } },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Закрыть ошибку",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        // Pinned bottom composer
        Surface(
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                playground.attachedImageLabel?.let { img ->
                    AssistChip(
                        onClick = onClearImage,
                        label = { Text("📎 $img") },
                        trailingIcon = {
                            Icon(Icons.Default.Close, contentDescription = "Убрать", modifier = Modifier.size(16.dp))
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    IconButton(
                        onClick = onAttachImage,
                        enabled = !playground.isRunning,
                    ) {
                        Icon(Icons.Default.AttachFile, contentDescription = "Прикрепить фото (Vision)")
                    }

                    OutlinedTextField(
                        value = playground.prompt,
                        onValueChange = { txt -> onUpdate { it.copy(prompt = txt) } },
                        placeholder = { Text("Напишите сообщение…") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(22.dp),
                        minLines = 1,
                        maxLines = 5,
                    )

                    if (playground.isRunning) {
                        FilledIconButton(
                            onClick = onCancel,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                            ),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Стоп")
                        }
                    } else {
                        FilledIconButton(
                            onClick = onSend,
                            enabled = playground.prompt.isNotBlank() || playground.attachedImageBase64 != null,
                            shape = CircleShape,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить")
                        }
                    }
                }
            }
        }
    }

    if (showOptionsDialog) {
        ChatOptionsDialog(
            playground = playground,
            titaniumHealth = titaniumHealth,
            onUpdate = onUpdate,
            onToggleTitanium = onToggleTitaniumTools,
            onShowRawRequest = {
                showOptionsDialog = false
                showRawRequestDialog = true
            },
            onDismiss = { showOptionsDialog = false },
        )
    }

    if (showRawRequestDialog) {
        AlertDialog(
            onDismissRequest = { showRawRequestDialog = false },
            title = { Text("Последний запрос /v1/chat/completions") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            playground.lastRawRequest.ifBlank { "Запросы ещё не отправлялись." },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (playground.lastRawRequest.isNotBlank()) {
                            onCopyText("JSON запрос", playground.lastRawRequest)
                        }
                        showRawRequestDialog = false
                    }
                ) { Text("Копировать") }
            },
            dismissButton = {
                TextButton(onClick = { showRawRequestDialog = false }) { Text("Закрыть") }
            },
        )
    }
}

@Composable
private fun ChatMessageBubble(
    message: PlaygroundChatMessage,
    onCopy: (String) -> Unit,
) {
    val isUser = message.role == "user"
    var expandReasoning by remember(message.id) { mutableStateOf(false) }
    var expandTools by remember(message.id) { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Card(
            shape = if (isUser) {
                RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
            } else {
                RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
            },
            colors = CardDefaults.cardColors(
                containerColor = if (isUser) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ),
            modifier = Modifier.widthIn(max = 330.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                message.imageLabel?.let { img ->
                    Text("📎 $img", style = MaterialTheme.typography.labelSmall)
                }

                if (!isUser && message.reasoning.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandReasoning = !expandReasoning },
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Ход мыслей (${message.reasoning.length} симв.)",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(
                                    if (expandReasoning) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            AnimatedVisibility(visible = expandReasoning) {
                                SelectionContainer {
                                    Text(
                                        message.reasoning,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (!isUser && message.toolLogs.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandTools = !expandTools },
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Инструменты (${message.toolLogs.size}): ${message.toolLogs.joinToString { it.toolName }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    if (expandTools) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            AnimatedVisibility(visible = expandTools) {
                                Column(
                                    modifier = Modifier.padding(top = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    message.toolLogs.forEach { log ->
                                        Text(
                                            "→ ${log.toolName}(${log.argumentsJson})",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        Text(
                                            log.resultJson.take(360),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (message.text.isNotBlank()) {
                    SelectionContainer {
                        Text(message.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                if (!isUser && message.text.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(
                            onClick = { onCopy(message.text) },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Копировать ответ",
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    toolStatus: String,
    reasoningText: String,
    responseText: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Card(
            shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.widthIn(max = 330.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Модель отвечает…", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
                if (toolStatus.isNotBlank()) {
                    Text(
                        toolStatus,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (reasoningText.isNotBlank()) {
                    Text(
                        "💭 " + reasoningText.takeLast(320),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                if (responseText.isNotBlank()) {
                    Text(responseText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ChatOptionsDialog(
    playground: PlaygroundState,
    titaniumHealth: TitaniumBridgeHealth,
    onUpdate: ((PlaygroundState) -> PlaygroundState) -> Unit,
    onToggleTitanium: (Boolean) -> Unit,
    onShowRawRequest: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Параметры чата и инструменты") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = playground.systemPrompt,
                    onValueChange = { txt -> onUpdate { it.copy(systemPrompt = txt) } },
                    label = { Text("System prompt") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )

                HorizontalDivider()

                OptionSwitchRow(
                    title = "Thinking (ход мыслей)",
                    subtitle = "Модель рассуждает перед ответом (reasoning_content)",
                    checked = playground.enableThinking,
                    onCheckedChange = { v -> onUpdate { it.copy(enableThinking = v) } },
                )
                OptionSwitchRow(
                    title = "Быстрый режим агента",
                    subtitle = "Ускоряет шаги с инструментами (отключает длинный Thinking во время tool calling, быстрее в ~4–6×)",
                    checked = playground.fastToolCalling,
                    onCheckedChange = { v -> onUpdate { it.copy(fastToolCalling = v) } },
                )
                OptionSwitchRow(
                    title = "Инструмент устройства",
                    subtitle = "Заряд батареи, RAM, локальное время",
                    checked = playground.enableDeviceTools,
                    onCheckedChange = { v -> onUpdate { it.copy(enableDeviceTools = v) } },
                )
                OptionSwitchRow(
                    title = "Интернет (fetch_webpage)",
                    subtitle = "Поиск через DuckDuckGo Lite / Google News RSS и чтение URL",
                    checked = playground.enableWebTools,
                    onCheckedChange = { v -> onUpdate { it.copy(enableWebTools = v) } },
                )
                OptionSwitchRow(
                    title = "Браузер Titanium (MCP мост)",
                    subtitle = if (titaniumHealth.reachable) {
                        "Мост активен (polls: ${titaniumHealth.pollCount}, ext ${titaniumHealth.extensionVersion ?: "?"})"
                    } else {
                        "Мост не отвечает на :8775 — проверьте настройки на вкладке «Сервер»"
                    },
                    checked = playground.enableTitaniumTools,
                    onCheckedChange = onToggleTitanium,
                )
                OptionSwitchRow(
                    title = "База RAG, Навыки и Загрузки",
                    subtitle = "Поиск в SQLite (EmbeddingGemma), память уроков, Skills и сохранение в Download/",
                    checked = playground.enableKnowledgeTools,
                    onCheckedChange = { v -> onUpdate { it.copy(enableKnowledgeTools = v) } },
                )
                OptionSwitchRow(
                    title = "Строгий JSON Schema",
                    subtitle = "Принудительный structured output (отключает tools)",
                    checked = playground.enforceJsonOutput,
                    onCheckedChange = { v -> onUpdate { it.copy(enforceJsonOutput = v) } },
                )

                OutlinedButton(
                    onClick = onShowRawRequest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Показать последний Raw JSON")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Готово") }
        },
    )
}

@Composable
private fun OptionSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
