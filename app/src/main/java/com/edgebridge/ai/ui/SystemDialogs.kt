package com.edgebridge.ai.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.edgebridge.ai.BuildConfig
import com.edgebridge.ai.core.ActiveRuntimeState
import com.edgebridge.ai.core.BackendAvailability
import com.edgebridge.ai.data.ServerConfig
import com.edgebridge.ai.server.LocalServerStatus
import com.edgebridge.ai.server.MemorySnapshotMb

@Composable
fun AboutDialog(
    serverStatus: LocalServerStatus,
    serverConfig: ServerConfig,
    runtimeState: ActiveRuntimeState,
    memory: MemorySnapshotMb,
    backendAvailability: Map<String, BackendAvailability>,
    modelCount: Int,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("О программе — EdgeBridge AI") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InfoLine("Приложение", "EdgeBridge AI")
                InfoLine("Версия", "${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
                InfoLine("Package ID", BuildConfig.APPLICATION_ID)
                InfoLine("Сборка", BuildConfig.BUILD_TYPE)
                InfoLine("Устройство / ABI", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.SUPPORTED_ABIS.joinToString()})")
                InfoLine("Android OS", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")

                HorizontalDivider()
                Text(
                    "Назначение",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Локальный офлайн-провайдер инференса для Android с OpenAI-совместимым HTTP/SSE API на 127.0.0.1. Позволяет другим приложениям на устройстве вызывать Gemma 4 и другие open-weights модели без облака.",
                    style = MaterialTheme.typography.bodySmall,
                )

                HorizontalDivider()
                Text(
                    "Живая диагностика",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                InfoLine(
                    "Сервер",
                    if (serverStatus.isRunning) "Запущен (${serverStatus.boundUrl})" else "Остановлен (${serverConfig.baseUrl()})"
                )
                InfoLine("LLM слот", "${runtimeState.loadedLlmModelId ?: "Не загружена"} (${runtimeState.llmAccelerator ?: "—"})")
                InfoLine("Embedding слот", "${runtimeState.loadedEmbeddingModelId ?: "Не загружен"} (${runtimeState.embeddingAccelerator ?: "—"})")
                InfoLine("Автосуммаризация", if (serverConfig.autoSummarizeContext) "Вкл (${(serverConfig.summarizeThresholdRatio * 100).toInt()}%)" else "Выкл")
                InfoLine("Установлено моделей", "$modelCount")
                InfoLine("RAM свободно / всего", "${memory.availableMb} MB / ${memory.totalMb} MB")
                backendAvailability.forEach { (id, info) ->
                    InfoLine("Движок $id", "${if (info.available) "Доступен" else "Не собран"} — ${info.summary}")
                }

                HorizontalDivider()
                Text(
                    "Реальные источники и разрешения",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "• Модели: локальные .litertlm / .tflite / .gguf файлы и Hugging Face Hub API (https://huggingface.co/api/models).\n" +
                        "• Инструменты: системный статус устройства, fetch_webpage (DuckDuckGo Lite / Google News RSS / прямые URL) и опциональный MCP мост Titanium Browser (127.0.0.1:8775/mcp).\n" +
                        "• Разрешения: INTERNET (локальный loopback и загрузка моделей), FOREGROUND_SERVICE / FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS, WAKE_LOCK.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        },
    )
}

@Composable
fun ReadmeDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("README — Документация проекта") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    APP_EMBEDDED_README,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        },
    )
}

@Composable
fun HelpDialog(
    serverConfig: ServerConfig,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Справка — Руководство пользователя") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HelpSection(
                    title = "1. Быстрый старт",
                    body = "Откройте вкладку «Модели» и установите рекомендованный комплект в 1 нажатие: Gemma 4 E2B (.litertlm) для чата и EmbeddingGemma 2 270M (.litertlm) для эмбеддингов (обе открыты без HF Token). Также поддерживаются .tflite (с автоматическим скачиванием sentencepiece.model) и .gguf."
                )
                HelpSection(
                    title = "2. Одновременная загрузка и автосуммаризация",
                    body = "EdgeBridge AI держит в памяти 2 независимых слота одновременно: 1 LLM-модель и 1 Embedding-модель без перезагрузки при RAG-запросах. При приближении диалога к порогу контекста (по умолчанию 72% от maxContextTokens) старые реплики автоматически сжимаются и кэшируются."
                )
                HelpSection(
                    title = "3. Чат и MCP мост браузера Titanium",
                    body = "На вкладке «Чат» нажмите значок настроек (ползунки), чтобы включить/выключить Thinking, данные устройства, fetch_webpage и MCP-мост Titanium Browser (http://127.0.0.1:8775). На вкладке «Сервер» можно задать URL моста и Bearer-токен (.bridge_token)."
                )
                HelpSection(
                    title = "4. Подключение других Android-приложений",
                    body = "Запустите сервер на вкладке «Сервер» и укажите в клиентском приложении:\n" +
                        "• Base URL: ${serverConfig.baseUrl()}\n" +
                        "• API Key: ${if (serverConfig.apiKeyEnabled) serverConfig.apiKey else "любой (или включите проверку Bearer-ключа)"}\n" +
                        "• Model: ID модели из /v1/models или \"default\"\n" +
                        "Эндпоинты: /v1/chat/completions (SSE, Thinking, Vision, Audio, Tools, JSON Schema), /v1/completions и /v1/embeddings."
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Понятно") }
        },
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun HelpSection(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(body, style = MaterialTheme.typography.bodySmall)
    }
}

private const val APP_EMBEDDED_README = """# EdgeBridge AI (v1.0.7)

Локальный OpenAI-совместимый сервер инференса для Android с двумя резидентными слотами (LLM + Embedding), локальным SQLite RAG, памятью опыта, навыками, автосуммаризацией контекста и встроенным чатом с MCP.

## Движки и форматы
1. LiteRT-LM (основной): .litertlm / .task (Gemma 4 E2B/E4B, Gemma 3, EmbeddingGemma 2). NPU / GPU / CPU.
2. LiteRT TFLite (.tflite): TFLite Interpreter (STRING и token IDs с SentencePieceTokenizer).
3. llama.cpp (.gguf): GGUF-парсер + JNI-библиотека libedgebridge_llama.so.

## Эндпоинты (127.0.0.1:8080)
- GET  /health
- GET  /v1/models, /v1/models/{id}
- POST /v1/chat/completions (SSE stream, reasoning_content, vision, audio, tools, json_schema)
- POST /v1/completions
- POST /v1/embeddings (.litertlm / .tflite / .gguf)
- POST /v1/knowledge/ingest, /v1/knowledge/search
- GET/POST /v1/knowledge/lessons, /v1/knowledge/skills, /v1/knowledge/stats
- POST /v1/files/save (сохранение файлов в Download/EdgeBridgeAI/)
- GET  /v1/diagnostics/logs, /v1/diagnostics/dialogs

## Ключевые возможности v1.0.7
- Локальная база SQLite RAG (векторизация через EmbeddingGemma + лексический fallback) для длинных транскриптов и статей.
- Память уроков опыта (векторный авто-подбор 1–2 правил под запрос) и модульные навыки (Skills по требованию).
- Экспорт заметок и транскриптов в общую папку Android Download/EdgeBridgeAI/ через MediaStore."""
