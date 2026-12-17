const els = {
  statusDot: document.getElementById("statusDot"),
  pageSubtitle: document.getElementById("pageSubtitle"),
  overlayBtn: document.getElementById("overlayBtn"),
  saveExportBtn: document.getElementById("saveExportBtn"),
  clearBtn: document.getElementById("clearBtn"),
  settingsBtn: document.getElementById("settingsBtn"),
  modelSelect: document.getElementById("modelSelect"),
  pageChip: document.getElementById("pageChip"),
  agentChip: document.getElementById("agentChip"),
  thinkChip: document.getElementById("thinkChip"),
  settingsPanel: document.getElementById("settingsPanel"),
  baseUrlInput: document.getElementById("baseUrlInput"),
  apiKeyInput: document.getElementById("apiKeyInput"),
  fabCheckbox: document.getElementById("fabCheckbox"),
  fastAgentCheckbox: document.getElementById("fastAgentCheckbox"),
  saveCfgBtn: document.getElementById("saveCfgBtn"),
  progressBar: document.getElementById("progressBar"),
  messagesList: document.getElementById("messagesList"),
  errorBanner: document.getElementById("errorBanner"),
  promptInput: document.getElementById("promptInput"),
  sendBtn: document.getElementById("sendBtn"),
};

const state = { config: null, session: null, pageInfo: null, models: [] };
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
    els.progressBar.classList.add("hidden");
    els.progressBar.textContent = "";
    return;
  }
  els.progressBar.classList.remove("hidden");
  els.progressBar.textContent = `${formatElapsedPrefix(ses)}${ses.toolStatus || "Модель думает…"}`;
}

function syncLiveTimer(isRunning) {
  if (isRunning && !liveTickTimer) {
    liveTickTimer = setInterval(() => {
      if (!state.session?.isRunning) {
        syncLiveTimer(false);
        return;
      }
      const statusText = `${formatElapsedPrefix(state.session)}${state.session.toolStatus || "Модель думает…"}`;
      updateProgressBanner(state.session);
      const el = els.messagesList.querySelector(".live-timer");
      if (el) el.textContent = statusText;
    }, 1000);
  } else if (!isRunning && liveTickTimer) {
    clearInterval(liveTickTimer);
    liveTickTimer = null;
  }
}

function escapeHtml(str) {
  return String(str || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

async function sendBg(payload) {
  return await chrome.runtime.sendMessage(payload);
}

async function refreshConnection() {
  const res = await sendBg({ action: "eb_fetch_models" }).catch((err) => ({ ok: false, error: err?.message || String(err) }));
  if (res && res.ok) {
    state.models = res.models || [];
    els.statusDot.className = "dot online";
    const loaded = res.health?.loadedModelId || state.models[0]?.id || "готов";
    const pageTitle = state.pageInfo?.title ? ` • ${state.pageInfo.title}` : "";
    els.pageSubtitle.textContent = `${loaded}${pageTitle}`;
  } else {
    els.statusDot.className = "dot offline";
    els.pageSubtitle.textContent = res?.error || "EdgeBridge AI не запущен (127.0.0.1:8080)";
  }
  renderModels();
}

function renderModels() {
  const current = state.config?.model || "default";
  const opts = [`<option value="default">default</option>`];
  for (const m of state.models) {
    if (m.id === "default") continue;
    opts.push(`<option value="${escapeHtml(m.id)}">${escapeHtml(m.id)}</option>`);
  }
  els.modelSelect.innerHTML = opts.join("");
  els.modelSelect.value = current;
}

function render() {
  const cfg = state.config;
  const ses = state.session;
  if (!cfg || !ses) return;

  els.pageChip.classList.toggle("active", !!cfg.includePageContext);
  els.agentChip.classList.toggle("active", !!cfg.agentMode);
  els.thinkChip.classList.toggle("active", !!cfg.enableThinking);

  if (document.activeElement !== els.baseUrlInput) els.baseUrlInput.value = cfg.baseUrl || "";
  if (document.activeElement !== els.apiKeyInput) els.apiKeyInput.value = cfg.apiKey || "";
  els.fabCheckbox.checked = !!cfg.showFloatingFab;
  els.fastAgentCheckbox.checked = cfg.fastAgentMode !== false;

  if (ses.lastError) {
    els.errorBanner.classList.remove("hidden");
    els.errorBanner.textContent = ses.lastError;
  } else {
    els.errorBanner.classList.add("hidden");
  }

  if (ses.isRunning) {
    els.sendBtn.textContent = "■";
    els.sendBtn.classList.add("stop");
  } else {
    els.sendBtn.textContent = "➤";
    els.sendBtn.classList.remove("stop");
  }

  updateProgressBanner(ses);
  renderMessages(ses);
}

function renderMessages(ses) {
  const list = ses.messages || [];
  if (list.length === 0 && !ses.isRunning) {
    els.messagesList.innerHTML = `
      <div class="empty">
        <div>Чат напрямую с EdgeBridge AI без посредников.<br/>Понимает открытую страницу и умеет управлять ей как агент.</div>
        <div class="quick-row">
          <button class="chip quick" data-p="Кратко перескажи суть этой страницы">Кратко перескажи</button>
          <button class="chip quick" data-p="Найди транскрипт или субтитры видео на этой странице и перескажи главное">Транскрипт видео</button>
          <button class="chip quick" data-p="Выдели главные выводы со страницы">Главное</button>
          <button class="chip quick" data-p="Изучи кнопки и поля формы на странице и опиши их">Элементы страницы</button>
        </div>
      </div>
    `;
    els.messagesList.querySelectorAll(".quick").forEach((btn) => {
      btn.addEventListener("click", () => {
        els.promptInput.value = btn.getAttribute("data-p") || "";
        handleSend();
      });
    });
    return;
  }

  const html = [];
  for (const m of list) {
    if (m.role === "user") {
      html.push(`<div class="msg user">${escapeHtml(m.text)}</div>`);
    } else {
      const blocks = [];
      if (m.reasoning) {
        blocks.push(`<details class="meta-box"><summary>Ход мыслей</summary><pre>${escapeHtml(m.reasoning)}</pre></details>`);
      }
      if (Array.isArray(m.toolLogs) && m.toolLogs.length > 0) {
        const items = m.toolLogs
          .map((t) => `${t.toolName}(${t.argumentsJson})\n→ ${String(t.resultJson || "").slice(0, 320)}`)
          .join("\n\n");
        blocks.push(`<details class="meta-box"><summary>Браузер (${m.toolLogs.length})</summary><pre>${escapeHtml(items)}</pre></details>`);
      }
      blocks.push(`<div>${escapeHtml(m.text)}</div>`);
      html.push(`<div class="msg assistant">${blocks.join("")}</div>`);
    }
  }

  syncLiveTimer(!!ses.isRunning);
  if (ses.isRunning) {
    const live = [];
    const timerLine = `${formatElapsedPrefix(ses)}${ses.toolStatus || "Модель думает…"}`;
    live.push(`<div class="meta-box live-timer">${escapeHtml(timerLine)}</div>`);
    if (ses.streamingReasoning) live.push(`<div class="meta-box">💭 ${escapeHtml(ses.streamingReasoning.slice(-260))}</div>`);
    live.push(`<div>${escapeHtml(ses.streamingText || "Жду первый токен от GPU…")}</div>`);
    html.push(`<div class="msg assistant">${live.join("")}</div>`);
  }

  els.messagesList.innerHTML = html.join("");
  els.messagesList.scrollTop = els.messagesList.scrollHeight;
}

async function handleSend() {
  if (state.session?.isRunning) {
    await sendBg({ action: "eb_abort_run" });
    return;
  }
  const text = els.promptInput.value.trim();
  if (!text) return;
  els.promptInput.value = "";
  els.promptInput.style.height = "auto";
  state.session = Object.assign({}, state.session || {}, {
    isRunning: true,
    runStartedAt: Date.now(),
    turnStartedAt: Date.now(),
    estPrefillSec: 0,
    toolStatus: "Отправляю запрос в EdgeBridge AI…",
  });
  render();
  await sendBg({ action: "eb_send_prompt", prompt: text });
}

els.overlayBtn.addEventListener("click", async () => {
  await sendBg({ action: "eb_toggle_overlay_drawer", open: true });
  window.close();
});
els.clearBtn.addEventListener("click", () => sendBg({ action: "eb_clear_chat" }));
els.saveExportBtn.addEventListener("click", async () => {
  els.progressBar.classList.remove("hidden");
  els.progressBar.textContent = "💾 Сохраняю полный текст/транскрипт в Download и индексирую в RAG…";
  const res = await sendBg({ action: "eb_save_page_or_transcript" }).catch((e) => ({ ok: false, error: e?.message || String(e) }));
  if (res && res.ok && res.result) {
    const r = res.result;
    const chunks = r.rag?.chunksCreated || 0;
    const vecs = r.rag?.vectorsComputed || 0;
    els.progressBar.textContent = `✅ ${r.file?.relativePath || "Download"} (${r.totalChars} симв.) • RAG: ${chunks} ч. (${vecs} вект.)`;
  } else {
    els.progressBar.textContent = `Ошибка: ${res?.error || "не удалось сохранить"}`;
  }
});
els.settingsBtn.addEventListener("click", () => els.settingsPanel.classList.toggle("hidden"));
els.saveCfgBtn.addEventListener("click", async () => {
  await sendBg({
    action: "eb_update_config",
    patch: {
      baseUrl: els.baseUrlInput.value.trim(),
      apiKey: els.apiKeyInput.value.trim(),
      showFloatingFab: els.fabCheckbox.checked,
      fastAgentMode: els.fastAgentCheckbox.checked,
    },
  });
  els.settingsPanel.classList.add("hidden");
  refreshConnection();
});
els.modelSelect.addEventListener("change", () => {
  sendBg({ action: "eb_update_config", patch: { model: els.modelSelect.value } });
});
els.pageChip.addEventListener("click", () => {
  sendBg({ action: "eb_update_config", patch: { includePageContext: !state.config?.includePageContext } });
});
els.agentChip.addEventListener("click", () => {
  sendBg({ action: "eb_update_config", patch: { agentMode: !state.config?.agentMode } });
});
els.thinkChip.addEventListener("click", () => {
  sendBg({ action: "eb_update_config", patch: { enableThinking: !state.config?.enableThinking } });
});
els.sendBtn.addEventListener("click", handleSend);
els.promptInput.addEventListener("keydown", (e) => {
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
  }
});

(async () => {
  const res = await sendBg({ action: "eb_get_state" }).catch(() => null);
  if (res && res.ok) {
    state.config = res.config;
    state.session = res.session;
    state.pageInfo = res.pageInfo;
    render();
    refreshConnection();
  }
})();
