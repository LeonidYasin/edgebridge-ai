# EdgeBridge AI — Плагин для Titanium Browser (MV3)

Автономное MV3-расширение для Titanium / Kiwi Browser, которое подключается **напрямую** к локальному OpenAI API приложения **EdgeBridge AI** (`http://127.0.0.1:8080/v1`) без Python-посредников.

## Возможности
- **Мини-чат прямо поверх страницы (`overlay.js`) и Popup (`popup.html`)**: работает в Shadow DOM (не конфликтует со стилями сайта) и синхронизирует сессию в `chrome.storage.local` между переходами по страницам.
- **Контекст открытой страницы:** автоматически подхватывает URL, заголовок, заголовки `h1–h3`, выделенный фрагмент текста и видимый текст текущей вкладки (`<= 3600–4000` символов для безопасной работы в 8K контексте Gemma 4).
- **Браузерный агент (`browser_*` tools + «Быстрый агент»):**
  - `browser_read_page` — чтение текста и выделения (с поддержкой пагинации `offsetChars`, `totalTextLength`, `hasMore` для длинных страниц)
  - `browser_inspect_ui` — разметка видимых кнопок, ссылок и полей ввода короткими ID (`#0`, `#1`, …)
  - `browser_click` — клик по `#id`, CSS-селектору или тексту
  - `browser_type` — React/Vue-совместимый ввод текста + опциональный `Enter`/submit
  - `browser_scroll`, `browser_navigate`, `browser_get_links`, `browser_back`
  - `browser_get_transcript` — автоматическое раскрытие расшифровки YouTube (с автопереходом в ПК-версию и индексацией длинных видео в SQLite RAG EdgeBridge AI)
  - `rag_search`, `save_lesson`, `skill_load`, `browser_save_file` — семантический поиск по длинным документам на базе `EmbeddingGemma`, память опыта, навыки по требованию и экспорт в `Download/EdgeBridgeAI/`
- **Кнопка `💾` в шапке чата:** мгновенное (за 1–2 с, минуя LLM) сохранение всей страницы или полного транскрипта YouTube в `Download/EdgeBridgeAI/*.md` + индексация в SQLite RAG.
- **Закреплённая панель прогресса и таймер:** всегда видимый статус под тулбаром (живой секундомер, оценка `prefill` и текущий шаг) на каждом сообщении диалога.
- **Прямой SSE-стриминг через `background.js`:** запросы к `127.0.0.1:8080` идут из Service Worker, поэтому не блокируются CSP/HTTPS-ограничениями сайтов.

## Установка в Titanium Browser
1. Откройте **Меню → Расширения** (`chrome://extensions`), включите **Режим разработчика**.
2. Нажмите **«+ from .zip»** и выберите [`edgebridge-ai-titanium-ext.zip`](file:///storage/emulated/0/AntigravityWorkspace/edgebridge-ai/titanium-extension/edgebridge-ai-titanium-ext.zip) (или выберите распакованную папку `titanium-extension/`).
3. Убедитесь, что в приложении **EdgeBridge AI** запущен сервер (`127.0.0.1:8080`), затем нажмите кнопку **`💬 AI`** на любой странице или откройте расширение из меню и нажмите **«Поверх»**.
