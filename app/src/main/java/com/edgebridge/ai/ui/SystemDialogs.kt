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
                InfoLine("Активная модель", runtimeState.loadedModelId ?: "Не загружена")
                InfoLine("Бэкенд / Ускоритель", "${runtimeState.activeEngine?.displayName ?: "—"} / ${runtimeState.activeAccelerator ?: "—"}")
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
                    "• Модели: локальные .litertlm/.gguf файлы и Hugging Face Hub API (https://huggingface.co/api/models).\n" +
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
                    body = "Откройте вкладку «Модели» и импортируйте локальный файл .litertlm (например, Gemma 4 E2B/E4B) или скачайте его напрямую из Hugging Face (litert-community). Для закрытых моделей Gemma укажите свой Hugging Face Token на вкладке «Сервер»."
                )
                HelpSection(
                    title = "2. Запуск OpenAI-сервера",
                    body = "На вкладке «Сервер» нажмите «Запустить сервер». Foreground-сервис поднимет локальный HTTP/SSE сервер на ${serverConfig.baseUrl()}. Для стабильной работы в фоне отключите оптимизацию батареи для EdgeBridge AI в настройках Android."
                )
                HelpSection(
                    title = "3. Подключение других Android-приложений",
                    body = "В клиентском приложении (чат, агент, IDE, переводчик) укажите:\n" +
                        "• Base URL: ${serverConfig.baseUrl()}\n" +
                        "• API Key: ${if (serverConfig.apiKeyEnabled) serverConfig.apiKey else "любой (или включите проверку Bearer-ключа)"}\n" +
                        "• Model: ID модели из /v1/models или \"default\"\n" +
                        "Примечание: если клиент работает под Android 9+, в его network_security_config должно быть разрешено HTTP-подключение к 127.0.0.1."
                )
                HelpSection(
                    title = "4. Полный функционал моделей",
                    body = "• Streaming (SSE): stream: true.\n" +
                        "• Thinking / Reasoning: enable_thinking: true или reasoning_effort (\"low\"/\"medium\"/\"high\") — ход мыслей возвращается в поле reasoning_content.\n" +
                        "• Vision & Audio: передавайте image_url (data:image/...;base64,...) или input_audio в массиве content.\n" +
                        "• Function Calling (Tools): передавайте tools + tool_choice — сервер вернёт finish_reason=\"tool_calls\" и примет role=\"tool\" обратно.\n" +
                        "• Structured Output: response_format (json_object или json_schema).\n" +
                        "• Embeddings: POST /v1/embeddings для embedding-моделей (.litertlm)."
                )
                HelpSection(
                    title = "5. Второй бэкенд (llama.cpp / GGUF)",
                    body = "Парсер заголовков GGUF работает сразу и отображает архитектуру, квантизацию и размер контекста. Чтобы включить сам инференс GGUF через llama.cpp, поместите исходники llama.cpp в app/src/main/cpp/third_party/llama.cpp и соберите нативную библиотеку libedgebridge_llama.so."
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

private const val APP_EMBEDDED_README = """# EdgeBridge AI

Локальный OpenAI-совместимый сервер инференса для Android.

## Движки
1. LiteRT-LM (основной): .litertlm / .task (Gemma 4 E2B/E4B, Gemma 3, Qwen, Llama, Phi, EmbeddingGemma). Поддержка NPU (Qualcomm/MediaTek/Tensor), GPU (OpenCL) и CPU (XNNPACK).
2. llama.cpp (второй бэкенд): GGUF-парсер заголовков + JNI-контракт libedgebridge_llama.so.

## Эндпоинты (127.0.0.1:8080)
- GET  /health
- GET  /v1/models
- GET  /v1/models/{id}
- POST /v1/chat/completions (SSE stream, reasoning_content, vision, audio, tools, json_schema)
- POST /v1/completions
- POST /v1/embeddings

## Безопасность и память
- Привязка по умолчанию только к 127.0.0.1 + опциональный Bearer API Key.
- Сериализация запросов через Mutex, переиспользование KV-кэша Conversation при совпадении префикса истории, реакция на onTrimMemory()."""
