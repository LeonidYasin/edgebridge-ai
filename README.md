# EdgeBridge AI

Локальный OpenAI-совместимый провайдер инференса для Android, позволяющий запускать модели **Gemma 4 (E2B/E4B)** и другие open-weights LLM прямо на устройстве и предоставлять стандартный HTTP/SSE API другим Android-приложениям.

## Возможности

- **Два бэкенда инференса (единый интерфейс `InferenceBackend`):**
  1. **LiteRT-LM (основной, `com.google.ai.edge.litertlm:litertlm-android:0.20.1`):**
     - Поддержка `.litertlm` / `.task` моделей (Gemma 4 E2B/E4B, Gemma 3, Qwen, Llama, Phi, EmbeddingGemma).
     - Аппаратное ускорение **NPU** (Qualcomm QNN, MediaTek APU, Google Tensor), **GPU** (OpenCL / ML Drift) и **CPU** (XNNPACK) с автоматическим fallback.
     - **Thinking / Reasoning mode:** `ThinkingConfig` + `extraContext["enable_thinking"]` → поле `reasoning_content` в ответах и SSE-чанках.
     - **Мультимодальность:** `image_url` (`data:image/...;base64,...`, `file://`) и `input_audio` для vision/audio моделей.
     - **Function Calling (`tools` / `tool_choice`):** через `OpenApiTool` с `automaticToolCalling = false`, возвратом `finish_reason = "tool_calls"` и приёмом `role = "tool"`.
     - **Structured Output (`response_format`):** `json_object` и `json_schema` (constrained decoding).
     - **Переиспользование KV-кэша:** сопоставление префикса stateless-массива `messages[]` с активной сессией `Conversation`.
     - **Embeddings:** `/v1/embeddings` через `EmbeddingEngine`.
  2. **llama.cpp / GGUF (второй бэкенд):**
     - Встроенный бинарный парсер GGUF v2/v3 заголовков (`GgufMetadataParser`) для инспекции архитектуры, квантизации, длины контекста и шаблонов.
     - Скомпилированная нативная JNI-библиотека `libedgebridge_llama.so` (`arm64-v8a`, с оптимизациями KleidiAI/ARM и Jinja-шаблонизатором `llama-common`, [llama_bridge.cpp](file:///storage/emulated/0/AntigravityWorkspace/edgebridge-ai/app/src/main/cpp/llama_bridge.cpp) + [CMakeLists.txt](file:///storage/emulated/0/AntigravityWorkspace/edgebridge-ai/app/src/main/cpp/CMakeLists.txt)).

- **Локальный OpenAI-совместимый сервер (Ktor CIO + Foreground Service):**
  - Привязка к `127.0.0.1:<port>` (по умолчанию `8080`).
  - Опциональная проверка `Authorization: Bearer <apiKey>`.
  - Эндпоинты:
    - `GET /health`
    - `GET /v1/models`, `GET /v1/models/{modelId}`
    - `POST /v1/chat/completions` (`stream: true/false`)
    - `POST /v1/completions`
    - `POST /v1/embeddings`

- **Управление моделями и UI (Jetpack Compose Material 3):**
  - Вкладка **Сервер**: запуск/остановка Foreground-сервиса, порт, API-ключ, HF-токен, диагностика RAM/ускорителя.
  - Вкладка **Модели**: импорт локальных `.litertlm`/`.gguf` файлов, поиск и скачивание из **Hugging Face Hub** (`litert-community` и любые репозитории), настройка ускорителя/контекста.
  - Вкладка **Тест API**: многоходовый чат с памятью сессии и агентным циклом (`get_device_status` + `fetch_webpage` с вызовом поисковиков DuckDuckGo Lite / Google News RSS, фото, Thinking, JSON Schema).
  - Вкладка **Логи**: реальный журнал запросов, латентности и скорости генерации (`tok/s`).
  - **Системное меню** (верхняя панель): **О программе**, **README**, **Справка**.

## Сборка и тестирование

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

Собранный APK сохраняется в `app/build/outputs/apk/debug/edgebridge-ai-v1.0.0-debug.apk`.
