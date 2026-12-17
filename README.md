# EdgeBridge AI

Локальный OpenAI-совместимый провайдер инференса для Android, позволяющий запускать модели **Gemma 4 (E2B/E4B)**, **EmbeddingGemma** и другие open-weights LLM прямо на устройстве и предоставлять стандартный HTTP/SSE API другим Android-приложениям.

## Возможности

- **Три движка инференса (единый интерфейс `InferenceBackend`, 2 независимых резидентных слота `1 LLM + 1 Embedding`):**
  1. **LiteRT-LM (основной, `com.google.ai.edge.litertlm:litertlm-android:0.20.1`):**
     - Оптимальный формат для устройства `.litertlm` / `.task` (`gemma-4-E2B-it-gpu.litertlm`, `embeddinggemma-2-text-270m.litertlm`, `embeddinggemma-2-740m.litertlm`).
     - Аппаратное ускорение **NPU**, **GPU** (OpenCL / ML Drift) и **CPU** (XNNPACK) с автоматическим fallback.
     - **Thinking / Reasoning mode**, **Vision & Audio**, **Function Calling (`tools`)**, **Structured Output (`response_format`)**, **KV-cache reuse**, **Embeddings**.
  2. **LiteRT / TFLite (`LiteRtTfliteBackend` + `SentencePieceTokenizer`):**
     - Поддержка `.tflite` embedding-моделей (`STRING`-тензоры и `INT32`/`INT64` token IDs с `sentencepiece.model` / `tokenizer.model`, включая автоматическую докачку `sentencepiece.model` из Hugging Face).
  3. **llama.cpp / GGUF (`LlamaCppBackend` + `libedgebridge_llama.so`):**
     - Бинарный парсер GGUF v2/v3 и нативный инференс GGUF для `arm64-v8a`.

- **Автосуммаризация контекста (`ContextAutoSummarizer`):**
  - При приближении истории к настраиваемому порогу (по умолчанию `72%` от `maxContextTokens`) старые реплики сжимаются без Thinking, результат кэшируется по SHA-256 префикса, а для слишком длинных сообщений действует жёсткий `hard-trim` fallback.

- **Локальный OpenAI-совместимый сервер (Ktor CIO + Foreground Service):**
  - `127.0.0.1:8080/v1`, эндпоинты `/health`, `/v1/models`, `/v1/chat/completions`, `/v1/completions`, `/v1/embeddings`, `/v1/knowledge/*` (SQLite RAG + уроки опыта + навыки), `/v1/files/save` (`Download/EdgeBridgeAI/`), `/v1/diagnostics/logs`, `/v1/diagnostics/dialogs`.

- **SQLite RAG, память опыта, навыки и экспорт в Загрузки (`KnowledgeRagStore` + `DownloadsExporter`):**
  - Встроенный векторный индекс в SQLite на базе `EmbeddingGemma` (с честным лексическим fallback, если модель эмбеддингов не загружена) для длинных транскриптов и статей.
  - Память уроков опыта (векторный recall до 2 релевантных правил в промпт) и компактные модульные навыки (`Skills` по требованию через `skill_load`).
  - Безопасное сохранение файлов `.md` / `.txt` / `.json` / `.csv` в системную папку Android **`Download/EdgeBridgeAI/`** через `MediaStore.Downloads`.

- **Чат, рекомендации моделей и MCP мост Titanium (Jetpack Compose Material 3):**
  - Вкладка **Сервер**: управление Foreground-сервером, статус двух слотов (`LLM` + `Embedding`), панель **База знаний (SQLite RAG), Опыт и Навыки**, автосуммаризация и **Titanium Browser MCP**.
  - Вкладка **Модели**: автоподсказка рекомендованных моделей (LLM + Embedding) для устройства, загрузка из **Hugging Face Hub**, импорт `.litertlm`/`.tflite`/`.gguf` и `.model` токенизаторов.
  - Вкладка **Чат**: переработанный чат-интерфейс с `imePadding()`, **Быстрым режимом агента**, инструментами `get_device_status`, `fetch_webpage`, `rag_search`, `rag_save_lesson`, `skill_load`, `save_to_downloads`, `titanium_*` MCP.
  - Вкладка **Логи** и системное меню (**О программе**, **README**, **Справка**).
- **Плагин для Titanium Browser ([titanium-extension/](file:///storage/emulated/0/AntigravityWorkspace/edgebridge-ai/titanium-extension/README.md)):**
  - Автономное MV3-расширение (`v1.7.0`) с мини-чатом поверх страниц, ПК-режимом YouTube для расшифровок (`browser_get_transcript`), автоиндексацией в SQLite RAG, `rag_search`, `save_lesson`, `skill_load` и кнопкой **`💾`** мгновенного сохранения в `Download/EdgeBridgeAI/`.

## Сборка и тестирование

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

Собранный APK сохраняется в `app/build/outputs/apk/debug/edgebridge-ai-v1.0.7-debug.apk`.
