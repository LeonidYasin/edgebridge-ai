(() => {
  if (window !== window.top) return;
  const HOST_ID = "edgebridge-ai-host";
  if (document.getElementById(HOST_ID)) return;

  const host = document.createElement("div");
  host.id = HOST_ID;
  host.style.cssText = "all: initial; position: fixed; z-index: 2147483647;";

  const shadow = host.attachShadow({ mode: "open" });

  const style = document.createElement("style");
  style.textContent = `
    :host {
      all: initial;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      color: #f1f5f9;
    }
    * { box-sizing: border-box; }
    .eb-fab {
      position: fixed;
      right: 12px;
      bottom: 76px;
      z-index: 2147483647;
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 8px 13px;
      border-radius: 999px;
      border: 1px solid rgba(94, 234, 212, 0.55);
      background: linear-gradient(135deg, #1e1b4b, #0f766e);
      color: #f8fafc;
      font-size: 12px;
      font-weight: 600;
      box-shadow: 0 6px 20px rgba(0,0,0,0.45);
      cursor: pointer;
      touch-action: manipulation;
    }
    .eb-fab.running {
      border-color: #38bdf8;
      box-shadow: 0 0 0 3px rgba(56, 189, 248, 0.35), 0 6px 20px rgba(0,0,0,0.45);
    }
    .eb-fab.hidden { display: none; }

    .eb-drawer {
      position: fixed;
      left: 8px;
      right: 8px;
      bottom: 8px;
      max-width: 440px;
      margin: 0 auto;
      height: min(64dvh, 520px);
      max-height: calc(100dvh - 16px);
      display: none;
      flex-direction: column;
      background: #0f172a;
      border: 1px solid #334155;
      border-radius: 16px;
      box-shadow: 0 12px 36px rgba(0,0,0,0.65);
      overflow: hidden;
      z-index: 2147483647;
    }
    .eb-drawer.open { display: flex; }

    .eb-header {
      display: flex;
      align-items: center;
      gap: 6px;
      padding: 8px 10px;
      background: #1e293b;
      border-bottom: 1px solid #334155;
    }
    .eb-dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: #64748b;
      flex-shrink: 0;
    }
    .eb-dot.online { background: #22c55e; }
    .eb-dot.offline { background: #ef4444; }
    .eb-title {
      font-size: 13px;
      font-weight: 700;
      color: #f8fafc;
      flex: 1;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }
    .eb-icon-btn {
      background: #334155;
      color: #e2e8f0;
      border: none;
      border-radius: 8px;
      padding: 5px 8px;
      font-size: 12px;
      cursor: pointer;
    }
    .eb-icon-btn:hover { background: #475569; }

    .eb-bar {
      display: flex;
      flex-wrap: wrap;
      gap: 6px;
      padding: 6px 10px;
      background: #131c31;
      border-bottom: 1px solid #1e293b;
      align-items: center;
    }
    .eb-chip {
      font-size: 11px;
      padding: 3px 8px;
      border-radius: 999px;
      border: 1px solid #334155;
      background: #1e293b;
      color: #cbd5e1;
      cursor: pointer;
    }
    .eb-chip.active {
      background: #0f766e;
      border-color: #14b8a6;
      color: #ffffff;
    }
    .eb-select {
      background: #1e293b;
      color: #e2e8f0;
      border: 1px solid #334155;
      border-radius: 8px;
      padding: 3px 6px;
      font-size: 11px;
      max-width: 140px;
    }

    .eb-settings {
      display: none;
      padding: 10px;
      background: #162033;
      border-bottom: 1px solid #334155;
      flex-direction: column;
      gap: 8px;
      font-size: 12px;
    }
    .eb-settings.open { display: flex; }
    .eb-progress {
      display: none;
      padding: 6px 10px;
      background: #0c192c;
      border-bottom: 1px solid #1e3a5f;
      color: #7dd3fc;
      font-size: 11px;
      line-height: 1.35;
      align-items: center;
      gap: 7px;
    }
    .eb-progress.active { display: flex; }
    .eb-spinner {
      width: 10px;
      height: 10px;
      border-radius: 50%;
      border: 2px solid #38bdf8;
      border-top-color: transparent;
      flex-shrink: 0;
      animation: eb-spin 0.9s linear infinite;
    }
    @keyframes eb-spin {
      to { transform: rotate(360deg); }
    }
    .eb-input {
      width: 100%;
      background: #0f172a;
      color: #f8fafc;
      border: 1px solid #334155;
      border-radius: 8px;
      padding: 6px 8px;
      font-size: 12px;
    }

    .eb-messages {
      flex: 1;
      overflow-y: auto;
      padding: 10px;
      display: flex;
      flex-direction: column;
      gap: 8px;
    }
    .eb-empty {
      margin: auto 0;
      text-align: center;
      color: #94a3b8;
      font-size: 12px;
      display: flex;
      flex-direction: column;
      gap: 8px;
    }
    .eb-quick-row {
      display: flex;
      flex-wrap: wrap;
      gap: 6px;
      justify-content: center;
    }
    .eb-msg {
      max-width: 90%;
      padding: 8px 10px;
      border-radius: 12px;
      font-size: 13px;
      line-height: 1.4;
      word-break: break-word;
      white-space: pre-wrap;
    }
    .eb-msg.user {
      align-self: flex-end;
      background: #1d4ed8;
      color: #eff6ff;
      border-bottom-right-radius: 4px;
    }
    .eb-msg.assistant {
      align-self: flex-start;
      background: #1e293b;
      color: #f1f5f9;
      border-bottom-left-radius: 4px;
      border: 1px solid #334155;
    }
    .eb-meta-box {
      margin-bottom: 6px;
      background: rgba(15, 23, 42, 0.7);
      border: 1px solid #334155;
      border-radius: 8px;
      padding: 4px 7px;
      font-size: 11px;
      color: #94a3b8;
    }
    .eb-meta-box summary {
      cursor: pointer;
      color: #5eead4;
      font-weight: 600;
    }
    .eb-meta-box pre {
      margin: 4px 0 0;
      white-space: pre-wrap;
      font-size: 10px;
      max-height: 120px;
      overflow-y: auto;
    }
    .eb-msg-actions {
      display: flex;
      justify-content: flex-end;
      margin-top: 4px;
    }
    .eb-copy-btn {
      background: transparent;
      border: none;
      color: #94a3b8;
      font-size: 11px;
      cursor: pointer;
      padding: 2px 4px;
    }
    .eb-error {
      background: #7f1d1d;
      color: #fecaca;
      padding: 6px 10px;
      font-size: 11px;
    }

    .eb-composer {
      display: flex;
      gap: 6px;
      padding: 8px;
      background: #1e293b;
      border-top: 1px solid #334155;
      align-items: flex-end;
    }
    .eb-textarea {
      flex: 1;
      background: #0f172a;
      color: #f8fafc;
      border: 1px solid #334155;
      border-radius: 12px;
      padding: 8px 10px;
      font-size: 13px;
      font-family: inherit;
      resize: none;
      max-height: 92px;
      min-height: 36px;
    }
    .eb-send-btn {
      background: #0d9488;
      color: #ffffff;
      border: none;
      border-radius: 12px;
      padding: 9px 12px;
      font-size: 13px;
      font-weight: 700;
      cursor: pointer;
      flex-shrink: 0;
    }
    .eb-send-btn.stop { background: #dc2626; }
  `;

  shadow.appendChild(style);

  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    if (attrs) {
      for (const [k, v] of Object.entries(attrs)) {
        if (k === "className") el.className = v;
        else if (k === "text") el.textContent = v;
        else if (k === "style") el.setAttribute("style", v);
        else if (k === "checked") el.checked = !!v;
        else if (k === "type") el.type = v;
        else if (k === "rows") el.rows = v;
        else if (k === "placeholder") el.placeholder = v;
        else if (k === "value") el.value = v;
        else el.setAttribute(k, v);
      }
    }
    for (const child of children) {
      if (child == null || child === false) continue;
      el.appendChild(typeof child === "string" ? document.createTextNode(child) : child);
    }
    return el;
  }

  const fab = h("button", { className: "eb-fab", id: "ebFab", type: "button", text: "💬 AI" });
  const dot = h("span", { className: "eb-dot", id: "ebDot" });
  const titleEl = h("span", { className: "eb-title", id: "ebTitle", text: "EdgeBridge AI" });
  const clearBtn = h("button", { className: "eb-icon-btn", id: "ebClearBtn", type: "button", title: "Новый чат", text: "↺" });
  const saveExportBtn = h("button", { className: "eb-icon-btn", id: "ebSaveExportBtn", type: "button", title: "Сохранить текст/транскрипт в Загрузки и RAG", text: "💾" });
  const settingsBtn = h("button", { className: "eb-icon-btn", id: "ebSettingsBtn", type: "button", title: "Настройки", text: "⚙" });
  const minBtn = h("button", { className: "eb-icon-btn", id: "ebMinBtn", type: "button", title: "Свернуть", text: "✕" });
  const modelSelect = h("select", { className: "eb-select", id: "ebModelSelect" });
  const pageChip = h("button", { className: "eb-chip", id: "ebPageChip", type: "button", text: "Страница" });
  const agentChip = h("button", { className: "eb-chip", id: "ebAgentChip", type: "button", text: "Агент" });
  const thinkChip = h("button", { className: "eb-chip", id: "ebThinkChip", type: "button", text: "Thinking" });
  const baseUrlInput = h("input", { className: "eb-input", id: "ebBaseUrl", placeholder: "http://127.0.0.1:8080/v1" });
  const apiKeyInput = h("input", { className: "eb-input", id: "ebApiKey", type: "password", placeholder: "API Key (если включён)" });
  const fabToggle = h("input", { type: "checkbox", id: "ebFabToggle" });
  const fastAgentToggle = h("input", { type: "checkbox", id: "ebFastAgentToggle" });
  const saveCfgBtn = h("button", { className: "eb-send-btn", id: "ebSaveCfgBtn", type: "button", style: "padding:5px 10px;font-size:12px;", text: "Сохранить" });
  const settingsPanel = h(
    "div",
    { className: "eb-settings", id: "ebSettingsPanel" },
    baseUrlInput,
    apiKeyInput,
    h(
      "div",
      { style: "display:flex;gap:8px;align-items:center;justify-content:space-between;" },
      h("label", { style: "display:flex;gap:6px;align-items:center;" }, fabToggle, " Кнопка на странице"),
      saveCfgBtn
    ),
    h("label", { style: "display:flex;gap:6px;align-items:center;" }, fastAgentToggle, " Быстрый агент (ускорение шагов в браузере)")
  );
  const progressBox = h("div", { className: "eb-progress", id: "ebProgress" });
  const messagesBox = h("div", { className: "eb-messages", id: "ebMessages" });
  const errorBox = h("div", { className: "eb-error", id: "ebError", style: "display:none;" });
  const inputBox = h("textarea", { className: "eb-textarea", id: "ebInput", rows: 1, placeholder: "Спроси о странице или дай задание агенту…" });
  const sendBtn = h("button", { className: "eb-send-btn", id: "ebSendBtn", type: "button", text: "➤" });
  const drawer = h(
    "div",
    { className: "eb-drawer", id: "ebDrawer" },
    h("div", { className: "eb-header" }, dot, titleEl, saveExportBtn, clearBtn, settingsBtn, minBtn),
    h("div", { className: "eb-bar" }, modelSelect, pageChip, agentChip, thinkChip),
    settingsPanel,
    progressBox,
    messagesBox,
    errorBox,
    h("div", { className: "eb-composer" }, inputBox, sendBtn)
  );
  const root = h("div", null, fab, drawer);
  shadow.appendChild(root);

  const els = {
    fab,
    drawer,
    dot,
    title: titleEl,
    saveExportBtn,
    clearBtn,
    settingsBtn,
    minBtn,
    modelSelect,
    pageChip,
    agentChip,
    thinkChip,
    settingsPanel,
    baseUrl: baseUrlInput,
    apiKey: apiKeyInput,
    fabToggle,
    fastAgentToggle,
    saveCfgBtn,
    progress: progressBox,
    messages: messagesBox,
    error: errorBox,
    input: inputBox,
    sendBtn,
  };

  let state = { config: null, session: null, models: [], connError: null };
  let liveTickTimer = null;

  function formatElapsedPrefix(ses) {
    if (!ses || !ses.isRunning || !ses.runStartedAt) return "";
    const sec = Math.max(0, Math.floor((Date.now() - ses.runStartedAt) / 1000));
    const turnSec = ses.turnStartedAt ? Math.max(0, Math.floor((Date.now() - ses.turnStartedAt) / 1000)) : sec;
    const est = ses.estPrefillSec && !ses.streamingText && !ses.streamingReasoning ? ` (~${ses.estPrefillSec}с prefill, ш.${turnSec}с)` : "";
    return `⏱ ${sec}с${est} • `;
  }

  function updateProgressBanner(ses) {
    if (!ses || !ses.isRunning) {
      els.progress.classList.remove("active");
      els.progress.replaceChildren();
      return;
    }
    const statusText = `${formatElapsedPrefix(ses)}${ses.toolStatus || "Модель думает…"}`;
    els.progress.classList.add("active");
    let textNode = els.progress.querySelector(".eb-progress-text");
    if (!textNode) {
      textNode = h("span", { className: "eb-progress-text" });
      els.progress.replaceChildren(h("span", { className: "eb-spinner" }), textNode);
    }
    textNode.textContent = statusText;
  }

  function syncLiveTimer(isRunning) {
    if (isRunning && !liveTickTimer) {
      liveTickTimer = setInterval(() => {
        if (!state.session?.isRunning) {
          syncLiveTimer(false);
          return;
        }
        const prefix = formatElapsedPrefix(state.session);
        const statusText = `${prefix}${state.session.toolStatus || "Gemma отвечает…"}`;
        els.title.textContent = statusText;
        els.fab.textContent = `⏳ ${Math.max(0, Math.floor((Date.now() - (state.session.runStartedAt || Date.now())) / 1000))}с`;
        updateProgressBanner(state.session);
        const liveMeta = els.messages.querySelector(".eb-live-timer");
        if (liveMeta) liveMeta.textContent = statusText;
      }, 1000);
    } else if (!isRunning && liveTickTimer) {
      clearInterval(liveTickTimer);
      liveTickTimer = null;
    }
  }

  function sendMsg(payload) {
    return new Promise((resolve) => {
      try {
        if (!chrome.runtime?.id) {
          resolve({ ok: false, error: "Extension context invalidated" });
          return;
        }
        chrome.runtime.sendMessage(payload, (resp) => {
          const err = chrome.runtime.lastError;
          resolve(err ? { ok: false, error: err.message } : resp || { ok: false });
        });
      } catch (e) {
        resolve({ ok: false, error: String(e) });
      }
    });
  }

  async function refreshModels() {
    const res = await sendMsg({ action: "eb_fetch_models" });
    if (res && res.ok && Array.isArray(res.models)) {
      state.models = res.models;
      state.connError = null;
      els.dot.className = "eb-dot online";
    } else {
      state.connError = res?.error || "EdgeBridge AI недоступен (127.0.0.1:8080)";
      els.dot.className = "eb-dot offline";
    }
    renderModelSelect();
    render();
  }

  function renderModelSelect() {
    const currentModel = state.config?.model || "default";
    const options = [h("option", { value: "default", text: "default" })];
    for (const m of state.models) {
      if (m.id === "default") continue;
      options.push(h("option", { value: m.id, text: m.id }));
    }
    els.modelSelect.replaceChildren(...options);
    els.modelSelect.value = currentModel;
  }

  function render() {
    const cfg = state.config;
    const ses = state.session;
    if (!cfg || !ses) return;

    els.drawer.classList.toggle("open", !!cfg.drawerOpen);
    els.fab.classList.toggle("hidden", !!cfg.drawerOpen || !cfg.showFloatingFab);
    els.fab.classList.toggle("running", !!ses.isRunning);
    const totalSec = ses.runStartedAt ? Math.max(0, Math.floor((Date.now() - ses.runStartedAt) / 1000)) : 0;
    els.fab.textContent = ses.isRunning ? `⏳ ${totalSec}с` : "💬 AI";

    els.pageChip.classList.toggle("active", !!cfg.includePageContext);
    els.agentChip.classList.toggle("active", !!cfg.agentMode);
    els.thinkChip.classList.toggle("active", !!cfg.enableThinking);

    if (document.activeElement !== els.baseUrl) els.baseUrl.value = cfg.baseUrl || "";
    if (document.activeElement !== els.apiKey) els.apiKey.value = cfg.apiKey || "";
    els.fabToggle.checked = !!cfg.showFloatingFab;
    els.fastAgentToggle.checked = cfg.fastAgentMode !== false;

    const liveLabel = ses.isRunning
      ? `${formatElapsedPrefix(ses)}${ses.toolStatus || "Gemma отвечает…"}`
      : `EdgeBridge • ${window.location.hostname}`;
    els.title.textContent = liveLabel;
    updateProgressBanner(ses);
    syncLiveTimer(!!ses.isRunning);

    const bannerError = ses.lastError || state.connError;
    if (bannerError) {
      els.error.style.display = "block";
      els.error.textContent = bannerError;
    } else {
      els.error.style.display = "none";
    }

    if (ses.isRunning) {
      els.sendBtn.textContent = "■";
      els.sendBtn.classList.add("stop");
    } else {
      els.sendBtn.textContent = "➤";
      els.sendBtn.classList.remove("stop");
    }

    renderMessages(ses);
  }

  function renderMessages(ses) {
    const list = ses.messages || [];
    if (list.length === 0 && !ses.isRunning) {
      const quickPrompts = [
        ["Кратко перескажи", "Кратко перескажи суть этой страницы"],
        ["Транскрипт видео", "Найди транскрипт или субтитры видео на этой странице и перескажи главное"],
        ["Главное", "Выдели ключевые факты и цифры со страницы"],
        ["Выделенное", "Объясни выделенный текст простыми словами"],
        ["Элементы страницы", "Изучи элементы управления на этой странице через browser_inspect_ui и подскажи, что здесь можно сделать"],
      ];
      const quickRow = h(
        "div",
        { className: "eb-quick-row" },
        ...quickPrompts.map(([label, prompt]) => {
          const btn = h("button", { className: "eb-chip quick", type: "button", text: label });
          btn.addEventListener("click", () => {
            els.input.value = prompt;
            handleSend();
          });
          return btn;
        })
      );
      els.messages.replaceChildren(
        h("div", { className: "eb-empty" }, h("div", { text: "Локальный чат с Gemma 4 по материалам открытой страницы" }), quickRow)
      );
      return;
    }

    const nodes = [];
    for (const m of list) {
      if (m.role === "user") {
        nodes.push(h("div", { className: "eb-msg user", text: m.text || "" }));
      } else {
        const blocks = [];
        if (m.reasoning) {
          blocks.push(
            h("details", { className: "eb-meta-box" }, h("summary", { text: "Ход мыслей" }), h("pre", { text: m.reasoning }))
          );
        }
        if (Array.isArray(m.toolLogs) && m.toolLogs.length > 0) {
          const items = m.toolLogs
            .map((t) => `${t.toolName}(${t.argumentsJson})\n→ ${String(t.resultJson || "").slice(0, 320)}`)
            .join("\n\n");
          blocks.push(
            h("details", { className: "eb-meta-box" }, h("summary", { text: `Браузер (${m.toolLogs.length})` }), h("pre", { text: items }))
          );
        }
        blocks.push(h("div", { text: m.text || "" }));
        const copyBtn = h("button", { className: "eb-copy-btn", type: "button", text: "Копировать" });
        copyBtn.addEventListener("click", () => {
          navigator.clipboard?.writeText(m.text || "");
          copyBtn.textContent = "Скопировано ✓";
        });
        blocks.push(h("div", { className: "eb-msg-actions" }, copyBtn));
        nodes.push(h("div", { className: "eb-msg assistant" }, ...blocks));
      }
    }

    if (ses.isRunning) {
      const liveParts = [];
      const timerLine = `${formatElapsedPrefix(ses)}${ses.toolStatus || "Модель думает…"}`;
      liveParts.push(h("div", { className: "eb-meta-box eb-live-timer", text: timerLine }));
      if (ses.streamingReasoning) {
        liveParts.push(h("div", { className: "eb-meta-box", text: `💭 ${ses.streamingReasoning.slice(-260)}` }));
      }
      liveParts.push(h("div", { text: ses.streamingText || "Жду первый токен от GPU…" }));
      nodes.push(h("div", { className: "eb-msg assistant" }, ...liveParts));
    }

    els.messages.replaceChildren(...nodes);
    els.messages.scrollTop = els.messages.scrollHeight;
  }

  async function handleSend() {
    if (state.session?.isRunning) {
      await sendMsg({ action: "eb_abort_run" });
      return;
    }
    const text = els.input.value.trim();
    if (!text) return;
    els.input.value = "";
    els.input.style.height = "auto";
    state.session = Object.assign({}, state.session || {}, {
      isRunning: true,
      runStartedAt: Date.now(),
      turnStartedAt: Date.now(),
      estPrefillSec: 0,
      toolStatus: "Отправляю запрос в EdgeBridge AI…",
    });
    render();
    await sendMsg({ action: "eb_send_prompt", prompt: text });
  }

  // Event wiring
  els.fab.addEventListener("click", async () => {
    await sendMsg({ action: "eb_update_config", patch: { drawerOpen: true } });
    refreshModels();
  });
  els.minBtn.addEventListener("click", () => {
    sendMsg({ action: "eb_update_config", patch: { drawerOpen: false } });
  });
  els.clearBtn.addEventListener("click", () => sendMsg({ action: "eb_clear_chat" }));
  els.saveExportBtn.addEventListener("click", async () => {
    els.progress.classList.add("active");
    els.progress.textContent = "💾 Извлекаю полный текст/транскрипт, сохраняю в Download и индексирую в RAG…";
    const res = await sendMsg({ action: "eb_save_page_or_transcript" });
    if (res && res.ok && res.result) {
      const r = res.result;
      const chunks = r.rag?.chunksCreated || 0;
      const vecs = r.rag?.vectorsComputed || 0;
      els.progress.textContent = `✅ Сохранено в ${r.file?.relativePath || "Download"} (${r.totalChars} симв.) • RAG: ${chunks} чанков (${vecs} векторов)`;
      setTimeout(() => updateProgressBanner(state.session), 5000);
    } else {
      els.progress.classList.remove("active");
      state.connError = res?.error || "Не удалось сохранить";
      render();
    }
  });
  els.settingsBtn.addEventListener("click", () => {
    els.settingsPanel.classList.toggle("open");
  });
  els.saveCfgBtn.addEventListener("click", async () => {
    await sendMsg({
      action: "eb_update_config",
      patch: {
        baseUrl: els.baseUrl.value.trim(),
        apiKey: els.apiKey.value.trim(),
        showFloatingFab: els.fabToggle.checked,
        fastAgentMode: els.fastAgentToggle.checked,
      },
    });
    els.settingsPanel.classList.remove("open");
    refreshModels();
  });
  els.modelSelect.addEventListener("change", () => {
    sendMsg({ action: "eb_update_config", patch: { model: els.modelSelect.value } });
  });
  els.pageChip.addEventListener("click", () => {
    sendMsg({ action: "eb_update_config", patch: { includePageContext: !state.config?.includePageContext } });
  });
  els.agentChip.addEventListener("click", () => {
    sendMsg({ action: "eb_update_config", patch: { agentMode: !state.config?.agentMode } });
  });
  els.thinkChip.addEventListener("click", () => {
    sendMsg({ action: "eb_update_config", patch: { enableThinking: !state.config?.enableThinking } });
  });
  els.sendBtn.addEventListener("click", handleSend);
  els.input.addEventListener("input", () => {
    els.input.style.height = "auto";
    els.input.style.height = `${Math.min(els.input.scrollHeight, 92)}px`;
  });
  els.input.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      handleSend();
    }
  });

  chrome.runtime.onMessage.addListener((msg) => {
    if (msg?.type === "eb_state_updated") {
      state.config = msg.config;
      state.session = msg.session;
      render();
    } else if (msg?.type === "eb_open_drawer") {
      if (state.config) state.config.drawerOpen = !!msg.open;
      render();
      if (msg.open) refreshModels();
    }
  });

  async function init() {
    if (!document.body) {
      setTimeout(init, 200);
      return;
    }
    document.body.appendChild(host);
    const res = await sendMsg({ action: "eb_get_state" });
    if (res && res.ok) {
      state.config = res.config;
      state.session = res.session;
      render();
      refreshModels();
    }
  }

  init();
})();
