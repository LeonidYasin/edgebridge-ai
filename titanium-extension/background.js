const STORAGE_KEY_CONFIG = "eb_ext_config_v1";
const STORAGE_KEY_SESSION = "eb_ext_session_v1";

const DEFAULT_CONFIG = {
  baseUrl: "http://127.0.0.1:8080/v1",
  apiKey: "",
  model: "default",
  enableThinking: true,
  fastAgentMode: true,
  includePageContext: true,
  agentMode: true,
  showFloatingFab: true,
  drawerOpen: false,
  systemPrompt:
    "Ты встроенный ИИ-ассистент и браузерный агент в Titanium Browser, работающий локально через EdgeBridge AI. " +
    "Отвечай по материалам открытой страницы. Не переспрашивай и не имитируй вызов инструментов текстом (никогда не пиши 'Выполняю...' вместо реального вызова функции). " +
    "Если пользователь просит прочитать или пересказать транскрипт видео — сразу вызови browser_get_transcript (длинные видео автоматически индексируются в RAG, дальше используй rag_search(query) вместо повторного чтения начала). " +
    "Для сохранения текста/транскрипта в Download используй browser_save_file(fileName, content, saveFullTranscript). Для запоминания правила — save_lesson. " +
    "Если нужно нажать кнопку, раскрыть описание ('...ещё', 'Показать расшифровку'), прокрутить, заполнить форму или найти элемент — сразу вызови browser_inspect_ui и browser_click / browser_type шаг за шагом.",
};

const EMPTY_SESSION = {
  messages: [],
  apiHistory: [],
  isRunning: false,
  runStartedAt: null,
  turnStartedAt: null,
  estPrefillSec: 0,
  round: 0,
  streamingText: "",
  streamingReasoning: "",
  toolStatus: "",
  lastError: null,
  activePage: null,
};

const BROWSER_TOOLS = [
  {
    type: "function",
    function: {
      name: "browser_read_page",
      description:
        "Read current active Titanium tab URL, title, selected text, headings, and clean readable text.",
      parameters: {
        type: "object",
        properties: {
          maxChars: { type: "integer", description: "Max text chars to return (default 4000, max 5500)." },
          offsetChars: { type: "integer", description: "Character offset to continue reading long pages (default 0)." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_inspect_ui",
      description:
        "List visible interactive UI controls (buttons, links, inputs, tabs) with numeric target IDs (#0, #1, ...) for clicking or typing.",
      parameters: {
        type: "object",
        properties: {
          filter: { type: "string", description: "Optional keyword filter for label/placeholder." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_click",
      description:
        "Click an element by numeric ID ('#3' or '3' from browser_inspect_ui), CSS selector, or visible button/link text.",
      parameters: {
        type: "object",
        properties: {
          target: { type: "string", description: "Element '#id', CSS selector, or visible text." },
        },
        required: ["target"],
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_type",
      description:
        "Type text into an input/textarea/contenteditable element by '#id', CSS selector, or placeholder/label text.",
      parameters: {
        type: "object",
        properties: {
          target: { type: "string", description: "Input '#id', CSS selector, or placeholder substring." },
          text: { type: "string", description: "Text to enter." },
          submit: { type: "boolean", description: "Press Enter / submit after typing (default false)." },
        },
        required: ["target", "text"],
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_scroll",
      description: "Scroll the active page or chat/list container up or down and return visible excerpt.",
      parameters: {
        type: "object",
        properties: {
          direction: { type: "string", enum: ["down", "up"], description: "Scroll direction." },
          pixels: { type: "integer", description: "Scroll amount in px (default 700)." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_navigate",
      description: "Open a http:// or https:// URL in the active Titanium tab and wait for load.",
      parameters: {
        type: "object",
        properties: {
          url: { type: "string", description: "Target URL." },
        },
        required: ["url"],
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_get_links",
      description: "List visible anchor links (with #id, text, href) on the active page.",
      parameters: {
        type: "object",
        properties: {
          filter: { type: "string", description: "Optional substring filter." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_back",
      description: "Navigate back in the active tab history.",
      parameters: { type: "object", properties: {} },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_get_transcript",
      description:
        "Extract video transcript/captions on YouTube (automatically expands description, opens transcript panel, and falls back from mobile m.youtube.com to desktop www.youtube.com?app=desktop if needed).",
      parameters: {
        type: "object",
        properties: {
          maxChars: { type: "integer", description: "Max transcript chars to return (default 2200, max 2600)." },
          offsetChars: { type: "integer", description: "Offset for reading long transcripts in chunks (default 0)." },
          desktopFallback: { type: "boolean", description: "Switch m.youtube.com to desktop mode automatically if needed (default true)." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "rag_search",
      description:
        "Semantic vector search across indexed long video transcripts and articles in local EdgeBridge SQLite RAG (EmbeddingGemma).",
      parameters: {
        type: "object",
        properties: {
          query: { type: "string", description: "What topic or quote to find." },
          topK: { type: "integer", description: "Max chunks to return (default 4)." },
        },
        required: ["query"],
      },
    },
  },
  {
    type: "function",
    function: {
      name: "browser_save_file",
      description:
        "Save notes, summaries, or full extracted video transcript directly to Android Download/EdgeBridgeAI folder.",
      parameters: {
        type: "object",
        properties: {
          fileName: { type: "string", description: "Filename e.g. video-summary.md or transcript.txt" },
          content: { type: "string", description: "Text to save (can be omitted if saveFullTranscript=true)." },
          saveFullTranscript: { type: "boolean", description: "If true, saves the full cached video transcript without needing to pass all text." },
        },
      },
    },
  },
  {
    type: "function",
    function: {
      name: "save_lesson",
      description: "Save a short learned rule or user preference into SQLite experience memory.",
      parameters: {
        type: "object",
        properties: {
          trigger: { type: "string", description: "Keywords describing when this rule applies." },
          rule: { type: "string", description: "Actionable 1-2 sentence rule." },
        },
        required: ["trigger", "rule"],
      },
    },
  },
  {
    type: "function",
    function: {
      name: "skill_load",
      description: "Load full Markdown recipe for an EdgeBridge skill by name.",
      parameters: {
        type: "object",
        properties: {
          name: { type: "string", description: "Skill name." },
        },
        required: ["name"],
      },
    },
  },
];

let activeAbortController = null;
let activeRunToken = null;
let lastBroadcastMs = 0;
let lastTranscriptCache = { url: "", title: "", fullText: "", nextOffset: 0 };

function normalizeBaseUrl(raw) {
  let clean = String(raw || DEFAULT_CONFIG.baseUrl).trim().replace(/\/+$/, "");
  if (!clean) clean = DEFAULT_CONFIG.baseUrl;
  if (!clean.endsWith("/v1")) clean = `${clean}/v1`;
  return clean;
}

async function getConfig() {
  const res = await chrome.storage.local.get(STORAGE_KEY_CONFIG);
  const stored = res[STORAGE_KEY_CONFIG] || {};
  const merged = Object.assign({}, DEFAULT_CONFIG, stored);
  if (!merged.systemPrompt || !merged.systemPrompt.includes("rag_search")) {
    merged.systemPrompt = DEFAULT_CONFIG.systemPrompt;
  }
  return merged;
}

async function saveConfig(patch) {
  const next = Object.assign(await getConfig(), patch || {});
  next.baseUrl = normalizeBaseUrl(next.baseUrl);
  await chrome.storage.local.set({ [STORAGE_KEY_CONFIG]: next });
  await broadcastState();
  return next;
}

async function getSession() {
  const res = await chrome.storage.local.get(STORAGE_KEY_SESSION);
  const ses = Object.assign({}, EMPTY_SESSION, res[STORAGE_KEY_SESSION] || {});
  if (ses.isRunning && !activeRunToken) {
    // Service Worker restarted mid-request (e.g. Chromium 30s MV3 idle kill); recover cleanly.
    const recovered = Object.assign({}, ses, {
      isRunning: false,
      runStartedAt: null,
      turnStartedAt: null,
      estPrefillSec: 0,
      round: 0,
      streamingText: "",
      streamingReasoning: "",
      toolStatus: "",
      lastError: ses.lastError || "Прервано при перезапуске фонового воркера браузера — повторите запрос.",
    });
    await chrome.storage.local.set({ [STORAGE_KEY_SESSION]: recovered }).catch(() => {});
    return recovered;
  }
  return ses;
}

async function saveSession(patch, throttleBroadcast = false) {
  const cur = await getSession();
  const next = Object.assign({}, cur, patch || {});
  // Keep stored history compact enough for chrome.storage.local quota
  if (next.messages.length > 60) {
    next.messages = next.messages.slice(-60);
  }
  await chrome.storage.local.set({ [STORAGE_KEY_SESSION]: next });
  const now = Date.now();
  if (!throttleBroadcast || now - lastBroadcastMs >= 90) {
    lastBroadcastMs = now;
    await broadcastState(next);
  }
  return next;
}

async function broadcastState(sessionOverride = null) {
  const config = await getConfig();
  const session = sessionOverride || (await getSession());
  const payload = { type: "eb_state_updated", config, session };
  try {
    chrome.runtime.sendMessage(payload, () => {
      void chrome.runtime.lastError;
    });
  } catch (_) {}
  try {
    const tabs = await chrome.tabs.query({});
    for (const tab of tabs) {
      if (tab.id && tab.url && (tab.url.startsWith("http://") || tab.url.startsWith("https://"))) {
        chrome.tabs.sendMessage(tab.id, payload, () => {
          void chrome.runtime.lastError;
        });
      }
    }
  } catch (_) {}
}

async function resolveTargetTab(preferredTabId = null) {
  if (preferredTabId) {
    try {
      const t = await chrome.tabs.get(preferredTabId);
      if (t && t.id) return t;
    } catch (_) {}
  }
  const active = await chrome.tabs.query({ active: true, currentWindow: true });
  if (active && active[0]) return active[0];
  const anyActive = await chrome.tabs.query({ active: true });
  return anyActive[0] || null;
}

function wait(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitForTabComplete(tabId, timeoutMs = 8500) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    try {
      const tab = await chrome.tabs.get(tabId);
      if (tab && tab.status === "complete") {
        await wait(450);
        return tab;
      }
    } catch (_) {
      break;
    }
    await wait(300);
  }
  try {
    return await chrome.tabs.get(tabId);
  } catch (_) {
    return null;
  }
}

async function runInTab(tabId, func, args = [], world = "ISOLATED") {
  const res = await chrome.scripting.executeScript({
    target: { tabId },
    world,
    func,
    args,
  });
  return res && res[0] ? res[0].result : null;
}

// --- Injected DOM Functions (must be self-contained and skip #edgebridge-ai-host) ---

function domReadPageSnapshot(maxChars, offsetChars) {
  const HOST_ID = "edgebridge-ai-host";
  const cap = Math.min(Math.max(Number(maxChars) || 4000, 400), 5500);
  const offset = Math.max(0, Number(offsetChars) || 0);

  function isOwnUi(node) {
    if (!node) return false;
    if (node.id === HOST_ID) return true;
    return typeof node.closest === "function" && !!node.closest(`#${HOST_ID}`);
  }

  function extractCleanText(root) {
    if (!root) return "";
    const blocks = [];
    const seen = new Set();
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
      acceptNode(node) {
        if (node.nodeType === Node.ELEMENT_NODE) {
          const tag = node.tagName;
          if (node.id === HOST_ID || tag === "SCRIPT" || tag === "STYLE" || tag === "NOSCRIPT" || tag === "SVG" || tag === "TEMPLATE") {
            return NodeFilter.FILTER_REJECT;
          }
          try {
            const st = window.getComputedStyle(node);
            if (st.display === "none" || st.visibility === "hidden") {
              return NodeFilter.FILTER_REJECT;
            }
          } catch (_) {}
          return NodeFilter.FILTER_SKIP;
        }
        return NodeFilter.FILTER_ACCEPT;
      },
    });
    let totalLen = 0;
    let cur;
    while ((cur = walker.nextNode())) {
      const txt = (cur.nodeValue || "").replace(/\s+/g, " ").trim();
      if (!txt || txt.length < 2) continue;
      if (isOwnUi(cur.parentElement)) continue;
      const key = txt.slice(0, 80);
      if (seen.has(key)) continue;
      seen.add(key);
      blocks.push(txt);
      totalLen += txt.length + 1;
      if (totalLen > offset + cap + 1200) break;
    }
    const full = blocks.join("\n");
    return { fullLen: full.length, slice: full.slice(offset, offset + cap) };
  }

  const selection = (window.getSelection ? window.getSelection().toString() : "").trim().slice(0, 1500);
  const headings = Array.from(document.querySelectorAll("h1, h2, h3"))
    .filter((h) => !isOwnUi(h))
    .slice(0, 12)
    .map((h) => (h.innerText || "").trim().replace(/\s+/g, " "))
    .filter(Boolean);

  const metaDesc = document.querySelector('meta[name="description"]')?.getAttribute("content") || "";
  const extracted = extractCleanText(document.body || document.documentElement);
  const bodyText = extracted.slice;
  const totalLen = extracted.fullLen;
  const scrollPct = document.documentElement.scrollHeight > window.innerHeight
    ? Math.round((window.scrollY / (document.documentElement.scrollHeight - window.innerHeight)) * 100)
    : 100;

  return {
    url: window.location.href,
    title: document.title || "",
    metaDescription: metaDesc.slice(0, 300),
    selectedText: selection,
    headings,
    scrollPercent: Math.max(0, Math.min(100, scrollPct)),
    offset,
    textLength: bodyText.length,
    totalTextLength: totalLen,
    hasMore: offset + bodyText.length < totalLen,
    text: bodyText,
  };
}

function domInspectUi(filterText) {
  const HOST_ID = "edgebridge-ai-host";
  const filter = String(filterText || "").trim().toLowerCase();
  const selector = [
    "button",
    "a[href]",
    "input:not([type='hidden'])",
    "textarea",
    "select",
    "[role='button']",
    "[role='link']",
    "[role='tab']",
    "[role='menuitem']",
    "[contenteditable='true']",
  ].join(", ");

  const items = [];
  const all = document.querySelectorAll(selector);
  let counter = 0;
  for (const el of all) {
    if (el.id === HOST_ID || el.closest(`#${HOST_ID}`)) continue;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1) continue;
    const st = window.getComputedStyle(el);
    if (st.display === "none" || st.visibility === "hidden" || st.opacity === "0") continue;

    const ebId = `eb_${counter++}`;
    el.setAttribute("data-eb-id", ebId);

    const tag = el.tagName.toLowerCase();
    const label = (
      el.innerText ||
      el.value ||
      el.getAttribute("aria-label") ||
      el.getAttribute("placeholder") ||
      el.getAttribute("title") ||
      ""
    )
      .trim()
      .replace(/\s+/g, " ")
      .slice(0, 90);

    const typeAttr = el.getAttribute("type") || "";
    const placeholder = el.getAttribute("placeholder") || "";
    const href = tag === "a" ? (el.getAttribute("href") || "").slice(0, 90) : "";

    const haystack = `${label} ${placeholder} ${href} ${el.id || ""}`.toLowerCase();
    if (filter && !haystack.includes(filter)) continue;

    items.push({
      id: `#${ebId.slice(3)}`,
      tag,
      type: typeAttr || undefined,
      label: label || undefined,
      placeholder: placeholder && placeholder !== label ? placeholder : undefined,
      href: href || undefined,
      disabled: !!el.disabled || el.getAttribute("aria-disabled") === "true" ? true : undefined,
    });
    if (items.length >= 60) break;
  }

  return {
    url: window.location.href,
    title: document.title || "",
    count: items.length,
    elements: items,
  };
}

function domClickTarget(targetRaw) {
  const HOST_ID = "edgebridge-ai-host";
  const target = String(targetRaw || "").trim();
  if (!target) return { ok: false, error: "target is empty" };

  function isOwnUi(el) {
    return !el || el.id === HOST_ID || (typeof el.closest === "function" && !!el.closest(`#${HOST_ID}`));
  }

  let el = null;
  const numMatch = target.match(/^#?(?:eb_)?(\d+)$/i);
  if (numMatch) {
    el = document.querySelector(`[data-eb-id="eb_${numMatch[1]}"]`);
  }
  if (!el) {
    try {
      const candidate = document.querySelector(target);
      if (candidate && !isOwnUi(candidate)) el = candidate;
    } catch (_) {}
  }
  if (!el) {
    const needle = target.toLowerCase();
    const candidates = document.querySelectorAll(
      "button, a[href], [role='button'], [role='link'], [role='tab'], [role='menuitem'], input[type='submit'], input[type='button']"
    );
    for (const c of candidates) {
      if (isOwnUi(c)) continue;
      const r = c.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      const txt = ((c.innerText || c.value || "") + " " + (c.getAttribute("aria-label") || "")).toLowerCase();
      if (txt.includes(needle)) {
        el = c;
        break;
      }
    }
  }
  if (!el || isOwnUi(el)) {
    return { ok: false, error: `Element not found for target '${target}'. Run browser_inspect_ui first.` };
  }

  try {
    el.scrollIntoView({ block: "center", inline: "nearest", behavior: "instant" });
  } catch (_) {}

  const summary = (el.innerText || el.value || el.getAttribute("aria-label") || el.tagName).trim().slice(0, 80);
  try {
    el.focus();
  } catch (_) {}
  el.click();
  return { ok: true, clicked: summary, tag: el.tagName.toLowerCase() };
}

function domTypeTarget(targetRaw, textValue, shouldSubmit) {
  const HOST_ID = "edgebridge-ai-host";
  const target = String(targetRaw || "").trim();
  const text = String(textValue ?? "");

  function isOwnUi(el) {
    return !el || el.id === HOST_ID || (typeof el.closest === "function" && !!el.closest(`#${HOST_ID}`));
  }

  let el = null;
  const numMatch = target.match(/^#?(?:eb_)?(\d+)$/i);
  if (numMatch) {
    el = document.querySelector(`[data-eb-id="eb_${numMatch[1]}"]`);
  }
  if (!el && target) {
    try {
      const candidate = document.querySelector(target);
      if (candidate && !isOwnUi(candidate)) el = candidate;
    } catch (_) {}
  }
  if (!el && target) {
    const needle = target.toLowerCase();
    const inputs = document.querySelectorAll("input:not([type='hidden']), textarea, [contenteditable='true']");
    for (const inp of inputs) {
      if (isOwnUi(inp)) continue;
      const r = inp.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      const hay = (
        (inp.getAttribute("placeholder") || "") +
        " " +
        (inp.getAttribute("aria-label") || "") +
        " " +
        (inp.getAttribute("name") || "")
      ).toLowerCase();
      if (hay.includes(needle)) {
        el = inp;
        break;
      }
    }
  }
  if (!el && document.activeElement && !isOwnUi(document.activeElement)) {
    const active = document.activeElement;
    if (active.tagName === "INPUT" || active.tagName === "TEXTAREA" || active.isContentEditable) {
      el = active;
    }
  }
  if (!el || isOwnUi(el)) {
    return { ok: false, error: `Input element not found for '${target}'. Run browser_inspect_ui first.` };
  }

  try {
    el.scrollIntoView({ block: "center", behavior: "instant" });
    el.focus();
  } catch (_) {}

  if (el.isContentEditable) {
    try {
      document.execCommand("selectAll", false, null);
      if (!document.execCommand("insertText", false, text)) {
        el.innerText = text;
      }
    } catch (_) {
      el.innerText = text;
    }
    el.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: text }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  } else {
    const proto = el.tagName === "TEXTAREA" ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
    if (setter) setter.call(el, text);
    else el.value = text;
    el.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: text }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }

  if (shouldSubmit) {
    ["keydown", "keypress", "keyup"].forEach((t) => {
      el.dispatchEvent(
        new KeyboardEvent(t, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, cancelable: true })
      );
    });
    if (el.form && typeof el.form.requestSubmit === "function") {
      try {
        el.form.requestSubmit();
      } catch (_) {}
    } else if (el.form && typeof el.form.submit === "function") {
      try {
        el.form.submit();
      } catch (_) {}
    }
  }

  return { ok: true, typedLength: text.length, submitted: !!shouldSubmit };
}

function domScrollPage(direction, pixels) {
  const delta = (direction === "up" ? -1 : 1) * Math.max(120, Math.min(Number(pixels) || 700, 3000));
  const docScrollable = document.documentElement.scrollHeight > window.innerHeight + 20;
  if (docScrollable) {
    window.scrollBy({ top: delta, behavior: "smooth" });
  } else {
    let best = null;
    let bestScore = 0;
    document.querySelectorAll("div, main, section").forEach((el) => {
      if (el.closest("#edgebridge-ai-host")) return;
      const st = window.getComputedStyle(el);
      if ((st.overflowY === "auto" || st.overflowY === "scroll") && el.scrollHeight > el.clientHeight + 20) {
        const sc = el.scrollHeight * el.clientWidth;
        if (sc > bestScore) {
          bestScore = sc;
          best = el;
        }
      }
    });
    if (best) best.scrollBy({ top: delta, behavior: "smooth" });
    else window.scrollBy({ top: delta, behavior: "smooth" });
  }
  return { ok: true, scrolledBy: delta };
}

async function domExtractVideoTranscript(maxChars, offsetChars, includeFullText = false) {
  const HOST_ID = "edgebridge-ai-host";
  const cap = Math.min(Math.max(Number(maxChars) || 2200, 500), 2600);
  const offset = Math.max(0, Number(offsetChars) || 0);
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function isOwnUi(el) {
    return !el || el.id === HOST_ID || (typeof el.closest === "function" && !!el.closest(`#${HOST_ID}`));
  }

  function collectDomSegments() {
    const selectors = [
      "ytd-transcript-segment-renderer yt-formatted-string.segment-text",
      "ytd-transcript-segment-renderer .segment-text",
      "ytd-transcript-segment-renderer",
      "ytm-transcript-segment-renderer",
      "transcript-segment-view-model",
      "[class*='transcript-segment']",
      "ytm-engagement-panel-section-list-renderer [class*='cue']",
    ];
    for (const sel of selectors) {
      const nodes = Array.from(document.querySelectorAll(sel));
      if (nodes.length > 0) {
        const lines = nodes
          .map((n) => (n.innerText || n.textContent || "").replace(/\s+/g, " ").trim())
          .filter(Boolean);
        if (lines.length > 0) return lines.join(" ");
      }
    }
    return "";
  }

  function findVisibleButton(regexList, exactSelectors = []) {
    for (const sel of exactSelectors) {
      try {
        for (const el of document.querySelectorAll(sel)) {
          if (isOwnUi(el)) continue;
          const r = el.getBoundingClientRect();
          if (r.width > 0 && r.height > 0) return el;
        }
      } catch (_) {}
    }
    const candidates = document.querySelectorAll("button, [role='button'], tp-yt-paper-button, ytm-button-renderer button");
    for (const re of regexList) {
      for (const el of candidates) {
        if (isOwnUi(el)) continue;
        const r = el.getBoundingClientRect();
        if (r.width <= 0 || r.height <= 0) continue;
        const label = ((el.innerText || el.textContent || "") + " " + (el.getAttribute("aria-label") || "")).replace(/\s+/g, " ").trim();
        if (label && re.test(label)) return el;
      }
    }
    return null;
  }

  let fullText = collectDomSegments();
  let source = "dom_panel";
  let language = document.documentElement.lang || "";
  let clickedExpand = false;
  let clickedTranscriptBtn = false;

  // On YouTube mobile/desktop, expand description ("...ещё" / "...more") and click "Показать расшифровку" / "Show transcript"
  if (!fullText && window.location.hostname.includes("youtube.com")) {
    const expandBtn = findVisibleButton(
      [
        /^\.\.\.\s*(ещ[ёе]|more)$/i,
        /^(ещ[ёе]|more)$/i,
        /раскрыть описание|показать полностью|show more|expand description/i,
      ],
      [
        "#description-inline-expander #expand",
        "ytd-text-inline-expander #expand",
        "tp-yt-paper-button#expand",
        "#expand.ytd-text-inline-expander",
        "ytm-expandable-video-description-body-renderer button",
      ]
    );
    if (expandBtn) {
      try {
        expandBtn.scrollIntoView({ block: "center", behavior: "instant" });
        expandBtn.click();
        clickedExpand = true;
        await sleep(1000);
      } catch (_) {}
    }

    let trBtn = findVisibleButton(
      [/показать расшифровк|расшифровка видео|show transcript|transcript/i],
      [
        "ytd-video-description-transcript-section-renderer button",
        "ytm-video-description-transcript-section-renderer button",
        "[aria-label*='расшифров' i]",
        "[aria-label*='transcript' i]",
      ]
    );
    if (!trBtn) {
      // Scroll down slightly inside open sheet/page to reveal description transcript button
      window.scrollBy(0, 320);
      await sleep(500);
      trBtn = findVisibleButton([/показать расшифровк|расшифровка видео|show transcript|transcript/i]);
    }
    if (trBtn) {
      try {
        trBtn.scrollIntoView({ block: "center", behavior: "instant" });
        trBtn.click();
        clickedTranscriptBtn = true;
        for (let i = 0; i < 14; i++) {
          await sleep(300);
          fullText = collectDomSegments();
          if (fullText) break;
        }
      } catch (_) {}
    }
  }

  // Fallback to live in-memory playerResponse tracks (never refetch watch HTML)
  if (!fullText) {
    let tracks = null;
    try {
      const mp = document.querySelector("#movie_player");
      const pr =
        (mp && typeof mp.getPlayerResponse === "function" ? mp.getPlayerResponse() : null) ||
        window.ytInitialPlayerResponse ||
        window.ytplayer?.config?.args?.raw_player_response;
      tracks = pr?.captions?.playerCaptionsTracklistRenderer?.captionTracks || null;
    } catch (_) {}

    if (Array.isArray(tracks) && tracks.length > 0) {
      const preferred =
        tracks.find((t) => /^ru/i.test(t.languageCode) && t.kind !== "asr") ||
        tracks.find((t) => /^ru/i.test(t.languageCode)) ||
        tracks.find((t) => /^en/i.test(t.languageCode) && t.kind !== "asr") ||
        tracks.find((t) => /^en/i.test(t.languageCode)) ||
        tracks[0];
      if (preferred && preferred.baseUrl) {
        language = preferred.languageCode || "";
        const absUrl = preferred.baseUrl.startsWith("/")
          ? `${window.location.origin}${preferred.baseUrl}`
          : String(preferred.baseUrl);
        const base = absUrl.replace(/&fmt=[^&]+/g, "");
        try {
          const jsonResp = await fetch(`${base}&fmt=json3`, { credentials: "same-origin" });
          const rawJson = jsonResp.ok ? await jsonResp.text() : "";
          if (rawJson.trim()) {
            const j = JSON.parse(rawJson);
            const parts = [];
            for (const ev of j?.events || []) {
              if (!Array.isArray(ev.segs)) continue;
              const line = ev.segs.map((s) => s.utf8 || "").join("").replace(/\s+/g, " ").trim();
              if (line) parts.push(line);
            }
            fullText = parts.join(" ");
            source = "youtube_caption_json3";
          }
        } catch (_) {}

        if (!fullText) {
          try {
            const xmlResp = await fetch(base, { credentials: "same-origin" });
            const xmlText = xmlResp.ok ? await xmlResp.text() : "";
            if (xmlText.trim()) {
              const doc = new DOMParser().parseFromString(xmlText, "text/xml");
              const texts = Array.from(doc.querySelectorAll("text"))
                .map((n) => (n.textContent || "").replace(/\s+/g, " ").trim())
                .filter(Boolean);
              fullText = texts.join(" ");
              source = "youtube_caption_xml";
            }
          } catch (_) {}
        }
      }
    }
  }

  if (!fullText) {
    return {
      ok: false,
      url: window.location.href,
      title: document.title || "",
      clickedExpand,
      clickedTranscriptBtn,
      error:
        "На текущей версии страницы расшифровка не найдена. Если кнопка 'Показать расшифровку' не появилась, попробуй открыть полную ПК-версию страницы или проверь кнопки через browser_inspect_ui.",
    };
  }

  const slice = fullText.slice(offset, offset + cap);
  const res = {
    ok: true,
    url: window.location.href,
    title: document.title || "",
    source,
    language,
    offset,
    textLength: slice.length,
    totalChars: fullText.length,
    hasMore: offset + slice.length < fullText.length,
    transcript: slice,
  };
  if (includeFullText) {
    res.fullText = fullText;
  }
  return res;
}

function domGetLinks(filterText) {
  const HOST_ID = "edgebridge-ai-host";
  const filter = String(filterText || "").trim().toLowerCase();
  const links = [];
  const seen = new Set();
  for (const a of document.querySelectorAll("a[href]")) {
    if (a.closest(`#${HOST_ID}`)) continue;
    const r = a.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) continue;
    const href = a.href || "";
    const text = (a.innerText || a.getAttribute("aria-label") || "").trim().replace(/\s+/g, " ").slice(0, 90);
    if (!href || !text || seen.has(href)) continue;
    if (filter && !text.toLowerCase().includes(filter) && !href.toLowerCase().includes(filter)) continue;
    seen.add(href);
    links.push({ text, href });
    if (links.length >= 35) break;
  }
  return { url: window.location.href, count: links.length, links };
}

async function callEdgeBridgeApi(path, method = "GET", bodyObj = null, timeoutMs = 15000) {
  const cfg = await getConfig();
  const baseUrl = normalizeBaseUrl(cfg.baseUrl);
  const headers = { "Content-Type": "application/json" };
  if (cfg.apiKey && cfg.apiKey.trim()) {
    headers["Authorization"] = `Bearer ${cfg.apiKey.trim()}`;
  }
  const resp = await fetchWithTimeout(
    `${baseUrl}${path}`,
    {
      method,
      headers,
      body: bodyObj != null ? JSON.stringify(bodyObj) : undefined,
    },
    timeoutMs
  );
  const raw = await resp.text();
  const parsed = (() => {
    try {
      return JSON.parse(raw);
    } catch (_) {
      return null;
    }
  })();
  if (!resp.ok) {
    throw new Error(parsed?.error?.message || `HTTP ${resp.status}: ${raw.slice(0, 140)}`);
  }
  return parsed ?? {};
}

async function saveTextFileViaBridgeOrDownloads(fileName, content) {
  try {
    const res = await callEdgeBridgeApi("/files/save", "POST", { fileName, content }, 8000);
    if (res && res.ok) return res;
  } catch (_) {}

  if (chrome.downloads && typeof chrome.downloads.download === "function") {
    const safeName =
      String(fileName || "edgebridge-note.md")
        .replace(/[^a-zA-Zа-яА-ЯёЁ0-9._ -]+/g, "_")
        .trim() || "edgebridge-note.md";
    const dataUrl = `data:text/markdown;charset=utf-8,${encodeURIComponent(content)}`;
    const downloadId = await chrome.downloads.download({
      url: dataUrl,
      filename: `EdgeBridgeAI/${safeName}`,
      saveAs: false,
      conflictAction: "uniquify",
    });
    return {
      ok: true,
      fileName: safeName,
      relativePath: `Download/EdgeBridgeAI/${safeName}`,
      bytesWritten: content.length,
      downloadId,
    };
  }
  return { ok: false, error: "Ни EdgeBridge /v1/files/save, ни chrome.downloads недоступны." };
}

async function ingestTranscriptOrPageToRag(title, sourceUrl, docType, fullText) {
  try {
    return await callEdgeBridgeApi(
      "/knowledge/ingest",
      "POST",
      { title, sourceUrl, docType, content: fullText },
      25000
    );
  } catch (err) {
    return { error: err?.message || String(err) };
  }
}

async function fetchDynamicContextAddons(userPrompt) {
  try {
    const [skills, lessons] = await Promise.all([
      callEdgeBridgeApi("/knowledge/skills", "GET", null, 1500).catch(() => []),
      callEdgeBridgeApi("/knowledge/match_lessons", "POST", { query: userPrompt, limit: 2 }, 2000).catch(() => []),
    ]);
    return {
      skills: Array.isArray(skills) ? skills : [],
      lessons: Array.isArray(lessons) ? lessons : [],
    };
  } catch (_) {
    return { skills: [], lessons: [] };
  }
}

function sanitizeFileSlug(raw) {
  return (
    String(raw || "page")
      .replace(/^\(\d+\)\s*/, "")
      .replace(/\s*-\s*YouTube$/i, "")
      .replace(/[^a-zA-Zа-яА-ЯёЁ0-9._ -]+/g, "_")
      .trim()
      .slice(0, 64) || "edgebridge_export"
  );
}

async function saveCurrentTabContentAndIndex(senderTabId = null) {
  const tab = await resolveTargetTab(senderTabId);
  if (!tab?.id || !tab.url || !/^https?:\/\//i.test(tab.url)) {
    throw new Error("Откройте обычную веб-страницу (http/https).");
  }

  let title = tab.title || "page";
  let docType = "webpage";
  let textToSave = "";
  let trRes = null;

  if (/youtube\.com\/watch/i.test(tab.url)) {
    const rawTr = JSON.parse(await executeBrowserTool(tab.id, "browser_get_transcript", { maxChars: 2400, offsetChars: 0 }));
    trRes = rawTr;
    if (rawTr && rawTr.ok && lastTranscriptCache.fullText) {
      title = rawTr.title || title;
      docType = "youtube_transcript";
      textToSave = `# ${title}\n\nURL: ${rawTr.url || tab.url}\n\n${lastTranscriptCache.fullText}`;
    }
  }

  if (!textToSave) {
    const snap = await runInTab(tab.id, domReadPageSnapshot, [28000, 0]);
    if (!snap || !snap.text) {
      throw new Error("Не удалось извлечь текст с текущей вкладки.");
    }
    title = snap.title || title;
    textToSave = `# ${title}\n\nURL: ${snap.url}\n\n${snap.text}`;
  }

  const fileName = `${sanitizeFileSlug(title)}.md`;
  const [savedFile, ragRes] = await Promise.all([
    saveTextFileViaBridgeOrDownloads(fileName, textToSave),
    ingestTranscriptOrPageToRag(title, trRes?.url || tab.url, docType, textToSave),
  ]);

  return {
    ok: !!savedFile?.ok,
    file: savedFile,
    rag: ragRes,
    totalChars: textToSave.length,
  };
}

async function executeBrowserTool(tabId, name, rawArgs) {
  const args = typeof rawArgs === "string" ? JSON.parse(rawArgs || "{}") : rawArgs || {};
  const tab = await resolveTargetTab(tabId);
  if (!tab || !tab.id) {
    return JSON.stringify({ error: "No active browser tab found." });
  }
  const activeTabId = tab.id;
  if (tab.url && !tab.url.startsWith("http://") && !tab.url.startsWith("https://") && name !== "browser_navigate") {
    return JSON.stringify({ error: `Cannot script internal page '${tab.url}'. Navigate to an http/https URL first.` });
  }

  try {
    switch (name) {
      case "browser_read_page": {
        const snap = await runInTab(activeTabId, domReadPageSnapshot, [args.maxChars || 4000, args.offsetChars || 0]);
        return JSON.stringify(snap || { error: "Failed to read page" });
      }
      case "browser_inspect_ui": {
        const ui = await runInTab(activeTabId, domInspectUi, [args.filter || ""]);
        return JSON.stringify(ui || { error: "Failed to inspect UI" });
      }
      case "browser_click": {
        const res = await runInTab(activeTabId, domClickTarget, [args.target || ""]);
        if (res && res.ok) {
          await wait(1100);
          await waitForTabComplete(activeTabId, 6000);
          const snap = await runInTab(activeTabId, domReadPageSnapshot, [1800]);
          return JSON.stringify({ click: res, afterClickPage: snap });
        }
        return JSON.stringify(res || { ok: false, error: "Click failed" });
      }
      case "browser_type": {
        const res = await runInTab(activeTabId, domTypeTarget, [args.target || "", args.text || "", !!args.submit]);
        if (res && res.ok && args.submit) {
          await wait(1300);
          await waitForTabComplete(activeTabId, 7000);
          const snap = await runInTab(activeTabId, domReadPageSnapshot, [1800]);
          return JSON.stringify({ type: res, afterSubmitPage: snap });
        }
        return JSON.stringify(res || { ok: false, error: "Type failed" });
      }
      case "browser_scroll": {
        const res = await runInTab(activeTabId, domScrollPage, [args.direction || "down", args.pixels || 700]);
        await wait(550);
        const snap = await runInTab(activeTabId, domReadPageSnapshot, [1800]);
        return JSON.stringify({ scroll: res, pageExcerpt: snap });
      }
      case "browser_navigate": {
        const url = String(args.url || "").trim();
        if (!/^https?:\/\//i.test(url)) {
          return JSON.stringify({ error: "Only http:// and https:// URLs are allowed." });
        }
        await chrome.tabs.update(activeTabId, { url });
        await wait(700);
        await waitForTabComplete(activeTabId, 9000);
        const snap = await runInTab(activeTabId, domReadPageSnapshot, [2200]);
        return JSON.stringify({ navigatedTo: url, page: snap });
      }
      case "browser_get_links": {
        const links = await runInTab(activeTabId, domGetLinks, [args.filter || ""]);
        return JSON.stringify(links || { error: "Failed to read links" });
      }
      case "browser_back": {
        await runInTab(activeTabId, () => window.history.back(), []);
        await wait(1100);
        await waitForTabComplete(activeTabId, 6000);
        const snap = await runInTab(activeTabId, domReadPageSnapshot, [1800]);
        return JSON.stringify({ ok: true, page: snap });
      }
      case "browser_get_transcript": {
        const cap = Math.min(Number(args.maxChars) || 2200, 2600);
        const sameUrl = lastTranscriptCache.url && tab.url && tab.url.split("&app=")[0] === lastTranscriptCache.url.split("&app=")[0];
        const offset =
          args.offsetChars != null
            ? Math.max(0, Number(args.offsetChars) || 0)
            : sameUrl && lastTranscriptCache.nextOffset > 0
              ? lastTranscriptCache.nextOffset
              : 0;

        let tr = await Promise.race([
          runInTab(activeTabId, domExtractVideoTranscript, [cap, offset, true], "MAIN"),
          wait(7500).then(() => ({ ok: false, error: "Таймаут (7.5с) чтения транскрипта в этой вкладке." })),
        ]);

        const allowDesktop = args.desktopFallback !== false;
        if ((!tr || !tr.ok) && allowDesktop && tab.url && /^https?:\/\/m\.youtube\.com\/watch/i.test(tab.url)) {
          try {
            const u = new URL(tab.url);
            u.hostname = "www.youtube.com";
            u.searchParams.set("app", "desktop");
            u.searchParams.set("persist_app", "0");
            const desktopUrl = u.toString();

            await saveSession({
              toolStatus: "Переключаю YouTube в ПК-режим и ищу расшифровку…",
            });
            await chrome.tabs.update(activeTabId, { url: desktopUrl });
            await wait(1500);
            await waitForTabComplete(activeTabId, 10000);
            await wait(1800);

            tr = await Promise.race([
              runInTab(activeTabId, domExtractVideoTranscript, [cap, offset, true], "MAIN"),
              wait(8500).then(() => ({ ok: false, error: "Таймаут (8.5с) чтения расшифровки в ПК-версии." })),
            ]);
            if (tr && typeof tr === "object") {
              tr.switchedToDesktop = true;
            }
          } catch (switchErr) {
            tr = {
              ok: false,
              error: `Не удалось переключить в ПК-режим: ${switchErr?.message || String(switchErr)}`,
            };
          }
        }

        if (tr && tr.ok && typeof tr.fullText === "string") {
          const fullText = tr.fullText;
          delete tr.fullText;
          const nextCursor = offset + (tr.textLength || 0);
          lastTranscriptCache = {
            url: tr.url || tab.url || "",
            title: tr.title || tab.title || "",
            fullText,
            nextOffset: tr.hasMore ? nextCursor : 0,
          };
          tr.nextOffsetChars = tr.hasMore ? nextCursor : null;
          if (fullText.length > 3000) {
            await saveSession({ toolStatus: `Индексирую полный транскрипт (${fullText.length} симв.) в SQLite RAG…` });
            const ragInfo = await ingestTranscriptOrPageToRag(
              tr.title || tab.title || "YouTube Video",
              tr.url || tab.url || "",
              "youtube_transcript",
              fullText
            );
            if (ragInfo && !ragInfo.error) {
              tr.ragIngested = true;
              tr.ragChunks = ragInfo.chunksCreated;
              tr.ragVectors = ragInfo.vectorsComputed;
              tr.hint = "Полный транскрипт проиндексирован в RAG. Ищи нужные темы через rag_search(query) или сохрани в Загрузки через browser_save_file(saveFullTranscript=true).";
            }
          }
        }
        return JSON.stringify(tr || { ok: false, error: "Failed to read transcript" });
      }
      case "rag_search": {
        const res = await callEdgeBridgeApi(
          "/knowledge/search",
          "POST",
          { query: args.query || "", topK: args.topK || 4 },
          10000
        );
        return JSON.stringify(res);
      }
      case "browser_save_file": {
        let content = String(args.content || "");
        let fileName = String(args.fileName || "");
        if ((args.saveFullTranscript || !content.trim()) && lastTranscriptCache.fullText) {
          content = `# ${lastTranscriptCache.title || "Transcript"}\n\nURL: ${lastTranscriptCache.url}\n\n${lastTranscriptCache.fullText}`;
          if (!fileName) {
            fileName = `${sanitizeFileSlug(lastTranscriptCache.title || "transcript")}.md`;
          }
        }
        if (!content.trim()) {
          return JSON.stringify({ ok: false, error: "Empty content to save (no cached transcript either)." });
        }
        const saved = await saveTextFileViaBridgeOrDownloads(fileName || "edgebridge-note.md", content);
        return JSON.stringify(saved);
      }
      case "save_lesson": {
        const res = await callEdgeBridgeApi(
          "/knowledge/lessons",
          "POST",
          { triggerText: args.trigger || "", ruleText: args.rule || "", source: "browser_agent" },
          8000
        );
        return JSON.stringify({ ok: true, lesson: res });
      }
      case "skill_load": {
        const res = await callEdgeBridgeApi(
          `/knowledge/skills?name=${encodeURIComponent(String(args.name || ""))}`,
          "GET",
          null,
          4000
        );
        return JSON.stringify(res);
      }
      default:
        return JSON.stringify({ error: `Unknown tool: ${name}` });
    }
  } catch (err) {
    return JSON.stringify({ error: err?.message || String(err) });
  }
}

// --- EdgeBridge AI OpenAI HTTP/SSE Client ---

async function fetchWithTimeout(url, options = {}, timeoutMs = 4500) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    return await fetch(url, Object.assign({}, options, { signal: ctrl.signal }));
  } finally {
    clearTimeout(timer);
  }
}

async function fetchEdgeBridgeModels() {
  const cfg = await getConfig();
  const baseUrl = normalizeBaseUrl(cfg.baseUrl);
  const candidates = [baseUrl];
  if (baseUrl.includes("127.0.0.1")) {
    candidates.push(baseUrl.replace("127.0.0.1", "localhost"));
  } else if (baseUrl.includes("localhost")) {
    candidates.push(baseUrl.replace("localhost", "127.0.0.1"));
  }

  const headers = {};
  if (cfg.apiKey && cfg.apiKey.trim()) {
    headers["Authorization"] = `Bearer ${cfg.apiKey.trim()}`;
  }

  let lastErrorMsg = "";
  for (const candidateBase of candidates) {
    const rootUrl = candidateBase.replace(/\/v1$/, "");
    try {
      const [modelsResp, healthResp] = await Promise.all([
        fetchWithTimeout(`${candidateBase}/models`, { headers }, 4500),
        fetchWithTimeout(`${rootUrl}/health`, {}, 3500).catch(() => null),
      ]);

      if (!modelsResp.ok) {
        const errTxt = await modelsResp.text().catch(() => "");
        if (modelsResp.status === 401 || modelsResp.status === 403) {
          throw new Error(`HTTP ${modelsResp.status}: нужен верный Bearer API Key`);
        }
        throw new Error(`HTTP ${modelsResp.status}: ${errTxt.slice(0, 120)}`);
      }
      const modelsJson = await modelsResp.json();
      const healthJson = healthResp && healthResp.ok ? await healthResp.json().catch(() => null) : null;
      const list = Array.isArray(modelsJson?.data) ? modelsJson.data : [];
      const chatModels = list.filter((m) => !m?.edgebridge?.isEmbedding);
      return {
        reachable: true,
        baseUrl: candidateBase,
        models: chatModels.length > 0 ? chatModels : list,
        health: healthJson,
      };
    } catch (err) {
      if (err?.name === "AbortError") {
        lastErrorMsg = `Таймаут (4.5с) на ${candidateBase}: порт открыт, но EdgeBridge AI не отвечает (возможна заморозка в фоне — откройте приложение и снимите ограничения батареи)`;
      } else {
        lastErrorMsg = err?.message || String(err);
      }
    }
  }
  throw new Error(lastErrorMsg || `Нет ответа от ${baseUrl}`);
}

async function streamCompletionTurn(config, payload, abortSignal, roundLabel = "Генерирую ответ…") {
  const baseUrl = normalizeBaseUrl(config.baseUrl);
  const headers = { "Content-Type": "application/json" };
  if (config.apiKey && config.apiKey.trim()) {
    headers["Authorization"] = `Bearer ${config.apiKey.trim()}`;
  }

  const resp = await fetch(`${baseUrl}/chat/completions`, {
    method: "POST",
    headers,
    body: JSON.stringify(payload),
    signal: abortSignal,
  });

  if (!resp.ok) {
    const rawErr = await resp.text();
    let parsedMsg = `HTTP ${resp.status}: ${rawErr.slice(0, 180)}`;
    try {
      const obj = JSON.parse(rawErr);
      if (obj?.error?.message) parsedMsg = obj.error.message;
    } catch (_) {}
    throw new Error(parsedMsg);
  }

  const reader = resp.body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  let text = "";
  let reasoning = "";
  let firstTokenSeen = false;
  const toolCallsByIndex = new Map();

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });

    let newlineIdx;
    while ((newlineIdx = buffer.indexOf("\n")) !== -1) {
      const line = buffer.slice(0, newlineIdx).trim();
      buffer = buffer.slice(newlineIdx + 1);
      if (!line.startsWith("data:")) continue;
      const data = line.slice(5).trim();
      if (!data || data === "[DONE]") continue;

      let parsed;
      try {
        parsed = JSON.parse(data);
      } catch (_) {
        continue;
      }
      if (parsed?.error?.message) {
        throw new Error(parsed.error.message);
      }
      const delta = parsed?.choices?.[0]?.delta;
      if (!delta) continue;
      if (delta.content) text += delta.content;
      if (delta.reasoning_content) reasoning += delta.reasoning_content;
      if (Array.isArray(delta.tool_calls)) {
        for (const tc of delta.tool_calls) {
          const idx = tc.index ?? 0;
          const prev = toolCallsByIndex.get(idx) || {
            id: tc.id || `call_${idx}`,
            name: "",
            arguments: "",
          };
          toolCallsByIndex.set(idx, {
            id: tc.id || prev.id,
            name: prev.name + (tc.function?.name || ""),
            arguments: prev.arguments + (tc.function?.arguments || ""),
          });
        }
      }

      const patch = {
        streamingText: text,
        streamingReasoning: reasoning,
      };
      if (!firstTokenSeen) {
        firstTokenSeen = true;
        patch.toolStatus = roundLabel;
      }
      await saveSession(patch, firstTokenSeen && !(text.length === 0 && reasoning.length === 0));
    }
  }

  return {
    text,
    reasoning,
    toolCalls: Array.from(toolCallsByIndex.values()),
  };
}

async function runAgentChat(promptText, senderTabId = null) {
  const cur = await getSession();
  if (cur.isRunning) return;

  const trimmed = String(promptText || "").trim();
  if (!trimmed) return;

  const cfg = await getConfig();
  const tab = await resolveTargetTab(senderTabId);
  const runStartedAt = Date.now();
  const userUiMsg = {
    id: `u_${runStartedAt}`,
    role: "user",
    text: trimmed,
    pageTitle: tab?.title || null,
    pageUrl: tab?.url || null,
  };
  const nextApiHistory = [...cur.apiHistory, { role: "user", content: trimmed }];

  activeAbortController = new AbortController();
  const runToken = `run_${runStartedAt}`;
  activeRunToken = runToken;
  const keepAliveTimer = setInterval(() => {
    try {
      chrome.runtime.getPlatformInfo(() => {
        void chrome.runtime.lastError;
      });
    } catch (_) {}
  }, 15000);

  await saveSession({
    messages: [...cur.messages, userUiMsg],
    apiHistory: nextApiHistory,
    isRunning: true,
    runStartedAt,
    turnStartedAt: runStartedAt,
    estPrefillSec: 0,
    round: 1,
    streamingText: "",
    streamingReasoning: "",
    toolStatus: "Читаю активную вкладку…",
    lastError: null,
  });

  let pageSnap = null;
  if (cfg.includePageContext && tab && tab.id && tab.url && /^https?:\/\//i.test(tab.url)) {
    try {
      pageSnap = await runInTab(tab.id, domReadPageSnapshot, [2400]);
    } catch (_) {}
  }

  if (pageSnap) {
    await saveSession({
      activePage: { url: pageSnap.url, title: pageSnap.title, textLength: pageSnap.textLength },
      toolStatus: `Страница прочитана: ${pageSnap.title || pageSnap.url}`,
    });
  }

  const allReasoning = [];
  const allToolLogs = [];
  let finalText = "";

  try {
    const workingHistory = [...nextApiHistory];
    const maxRounds = cfg.agentMode ? 8 : 0;
    const dynamicAddons = cfg.agentMode ? await fetchDynamicContextAddons(trimmed) : { skills: [], lessons: [] };

    for (let round = 0; round <= maxRounds; round++) {
      if (activeAbortController.signal.aborted) break;

      const today = new Date().toISOString().slice(0, 10);
      const systemParts = [`Сегодня: ${today}.\n${cfg.systemPrompt}`];
      if (dynamicAddons.skills.length > 0) {
        systemParts.push(
          `[Доступные навыки (вызывай skill_load для детальной инструкции): ${dynamicAddons.skills.map((s) => s.name).join(", ")}]`
        );
      }
      if (dynamicAddons.lessons.length > 0) {
        systemParts.push(
          `[Выученный опыт по теме:\n${dynamicAddons.lessons.map((l) => `- (${l.triggerText}) ${l.ruleText}`).join("\n")}\n]`
        );
      }
      if (pageSnap) {
        const ctxLines = [
          `\n[Активная открытая вкладка в Titanium Browser]`,
          `URL: ${pageSnap.url}`,
          `Title: ${pageSnap.title}`,
          pageSnap.headings?.length ? `Headings: ${pageSnap.headings.join(" | ")}` : "",
          pageSnap.selectedText ? `Выделенный пользователем текст:\n"""\n${pageSnap.selectedText}\n"""` : "",
          `Текст страницы (скролл ${pageSnap.scrollPercent}%):\n"""\n${pageSnap.text}\n"""`,
        ].filter(Boolean);
        systemParts.push(ctxLines.join("\n"));
      }

      const messagesForApi = [
        { role: "system", content: systemParts.join("\n\n") },
        ...workingHistory,
      ];

      const fastAgent = cfg.fastAgentMode !== false;
      const effectiveThinking = !!cfg.enableThinking && !(fastAgent && !!cfg.agentMode);
      const payload = {
        model: cfg.model || "default",
        messages: messagesForApi,
        stream: true,
        enable_thinking: effectiveThinking,
      };
      if (cfg.agentMode) {
        payload.tools = BROWSER_TOOLS;
        payload.tool_choice = "auto";
      }

      const estPrefillSec = Math.max(4, Math.round(JSON.stringify(payload).length / 320));
      await saveSession({
        streamingText: "",
        streamingReasoning: allReasoning.join("\n"),
        turnStartedAt: Date.now(),
        estPrefillSec,
        round: round + 1,
        toolStatus: `Шаг ${round + 1}: обработка контекста (~${estPrefillSec}с до начала ответа)…`,
      });

      const turn = await streamCompletionTurn(
        cfg,
        payload,
        activeAbortController.signal,
        `Шаг ${round + 1}: генерирую ответ…`
      );
      if (turn.reasoning) allReasoning.push(turn.reasoning);

      if (!turn.toolCalls.length || !cfg.agentMode) {
        finalText = turn.text;
        workingHistory.push({ role: "assistant", content: finalText });
        break;
      }

      workingHistory.push({
        role: "assistant",
        content: turn.text || null,
        tool_calls: turn.toolCalls.map((tc, i) => ({
          id: tc.id,
          type: "function",
          index: i,
          function: { name: tc.name, arguments: tc.arguments },
        })),
      });

      for (const tc of turn.toolCalls) {
        if (activeAbortController.signal.aborted) break;
        await saveSession({
          toolStatus: `Выполняю ${tc.name}(${String(tc.arguments || "").slice(0, 70)})…`,
        });
        const output = await executeBrowserTool(tab?.id || null, tc.name, tc.arguments);
        allToolLogs.push({
          toolName: tc.name,
          argumentsJson: tc.arguments,
          resultJson: output,
        });
        workingHistory.push({
          role: "tool",
          tool_call_id: tc.id,
          name: tc.name,
          content: output,
        });
      }

      // Refresh lightweight page reference if active page changed after tool execution
      if (tab?.id) {
        try {
          pageSnap = await runInTab(tab.id, domReadPageSnapshot, [2200]);
        } catch (_) {}
      }
    }

    const latest = await getSession();
    const assistantMsg = {
      id: `a_${Date.now()}`,
      role: "assistant",
      text: finalText || (allToolLogs.length ? "Действия выполнены." : ""),
      reasoning: allReasoning.join("\n"),
      toolLogs: allToolLogs,
    };
    await saveSession({
      messages: [...latest.messages, assistantMsg],
      apiHistory: workingHistory,
      isRunning: false,
      runStartedAt: null,
      turnStartedAt: null,
      estPrefillSec: 0,
      round: 0,
      streamingText: "",
      streamingReasoning: "",
      toolStatus: "",
      activePage: pageSnap ? { url: pageSnap.url, title: pageSnap.title, textLength: pageSnap.textLength } : latest.activePage,
    });
  } catch (err) {
    const isAbort = err?.name === "AbortError";
    const latest = await getSession();
    await saveSession({
      isRunning: false,
      runStartedAt: null,
      turnStartedAt: null,
      estPrefillSec: 0,
      round: 0,
      streamingText: "",
      streamingReasoning: "",
      toolStatus: "",
      lastError: isAbort ? null : err?.message || String(err),
    });
  } finally {
    clearInterval(keepAliveTimer);
    activeAbortController = null;
    activeRunToken = null;
  }
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  (async () => {
    try {
      switch (msg?.action) {
        case "eb_get_state": {
          const config = await getConfig();
          const session = await getSession();
          const tab = await resolveTargetTab(sender?.tab?.id || null);
          let pageInfo = null;
          if (tab?.id && tab.url && /^https?:\/\//i.test(tab.url)) {
            pageInfo = await runInTab(tab.id, domReadPageSnapshot, [600]).catch(() => null);
          }
          sendResponse({ ok: true, config, session, pageInfo });
          break;
        }
        case "eb_update_config": {
          const updated = await saveConfig(msg.patch);
          sendResponse({ ok: true, config: updated });
          break;
        }
        case "eb_fetch_models": {
          const info = await fetchEdgeBridgeModels();
          sendResponse({ ok: true, ...info });
          break;
        }
        case "eb_send_prompt": {
          runAgentChat(msg.prompt, sender?.tab?.id || null);
          sendResponse({ ok: true });
          break;
        }
        case "eb_abort_run": {
          if (activeAbortController) {
            activeAbortController.abort();
          }
          activeRunToken = null;
          await saveSession({
            isRunning: false,
            runStartedAt: null,
            turnStartedAt: null,
            estPrefillSec: 0,
            round: 0,
            streamingText: "",
            streamingReasoning: "",
            toolStatus: "",
          });
          sendResponse({ ok: true });
          break;
        }
        case "eb_clear_chat": {
          if (activeAbortController) {
            activeAbortController.abort();
          }
          activeRunToken = null;
          const cleared = await saveSession(EMPTY_SESSION);
          sendResponse({ ok: true, session: cleared });
          break;
        }
        case "eb_save_page_or_transcript": {
          const out = await saveCurrentTabContentAndIndex(sender?.tab?.id || null);
          sendResponse({ ok: true, result: out });
          break;
        }
        case "eb_toggle_overlay_drawer": {
          const next = await saveConfig({ drawerOpen: msg.open ?? true });
          const tab = await resolveTargetTab(null);
          if (tab?.id && tab.url && /^https?:\/\//i.test(tab.url)) {
            chrome.tabs.sendMessage(tab.id, { type: "eb_open_drawer", open: next.drawerOpen }, () => {
              void chrome.runtime.lastError;
            });
          }
          sendResponse({ ok: true, config: next });
          break;
        }
        default:
          sendResponse({ ok: false, error: "Unknown action" });
      }
    } catch (err) {
      sendResponse({ ok: false, error: err?.message || String(err) });
    }
  })();
  return true;
});
