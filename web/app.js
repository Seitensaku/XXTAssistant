/* XxtAssistant Responsive Frontend (shared by PC WebView2, Mobile WebView, and Browser) */

const CLI_CHECK_TIMEOUT_MS = 10000;

const API_PROVIDER_SPECS = {
  deepseek: {
    target: "deepseek",
    providerName: "DeepSeek API",
    displayName: "DeepSeek API",
    keyField: "deepseek_api_key",
    modelField: "deepseek_model",
    effortField: "deepseek_reasoning_effort",
    presetKey: "deepseek_models",
    defaultModel: "deepseek-chat",
    keyEl: "cfgDsKey",
    modelEl: "cfgDsModel",
    effortEl: "cfgDsEffort",
    effortRowEl: "rowDsEffort",
    summaryEl: "summaryDeepseek",
    statusEl: "statusDeepseek",
    refreshBtn: "btnRefreshDs",
    checkBtn: "btnCheckDeepseek",
    preferFlashOnCheck: true,
  },
  qwen: {
    target: "qwen",
    providerName: "千问 API",
    displayName: "千问 API",
    keyField: "qwen_api_key",
    modelField: "qwen_model",
    effortField: "qwen_reasoning_effort",
    presetKey: "qwen_models",
    defaultModel: "qwen-plus",
    keyEl: "cfgQwenKey",
    modelEl: "cfgQwenModel",
    effortEl: "cfgQwenEffort",
    effortRowEl: "rowQwenEffort",
    summaryEl: "summaryQwen",
    statusEl: "statusQwen",
    refreshBtn: "btnRefreshQwen",
    checkBtn: "btnCheckQwen",
    preferFlashOnCheck: false,
  },
  zhipu: {
    target: "zhipu",
    providerName: "智谱 API",
    displayName: "智谱 API",
    keyField: "zhipu_api_key",
    modelField: "zhipu_model",
    effortField: "zhipu_reasoning_effort",
    presetKey: "zhipu_models",
    defaultModel: "glm-4.5-flash",
    keyEl: "cfgZhipuKey",
    modelEl: "cfgZhipuModel",
    effortEl: "cfgZhipuEffort",
    effortRowEl: "rowZhipuEffort",
    summaryEl: "summaryZhipu",
    statusEl: "statusZhipu",
    refreshBtn: "btnRefreshZhipu",
    checkBtn: "btnCheckZhipu",
    preferFlashOnCheck: false,
  },
  doubao: {
    target: "doubao",
    providerName: "豆包 API",
    displayName: "豆包 API",
    keyField: "doubao_api_key",
    modelField: "doubao_model",
    effortField: "doubao_reasoning_effort",
    presetKey: "doubao_models",
    defaultModel: "doubao-seed-1-6-flash-250615",
    keyEl: "cfgDoubaoKey",
    modelEl: "cfgDoubaoModel",
    effortEl: "cfgDoubaoEffort",
    effortRowEl: "rowDoubaoEffort",
    summaryEl: "summaryDoubao",
    statusEl: "statusDoubao",
    refreshBtn: "btnRefreshDoubao",
    checkBtn: "btnCheckDoubao",
    preferFlashOnCheck: false,
  },
  kimi: {
    target: "kimi",
    providerName: "Kimi API",
    displayName: "Kimi API",
    keyField: "kimi_api_key",
    modelField: "kimi_model",
    effortField: "kimi_reasoning_effort",
    presetKey: "kimi_models",
    defaultModel: "kimi-k2.5",
    keyEl: "cfgKimiKey",
    modelEl: "cfgKimiModel",
    effortEl: "cfgKimiEffort",
    effortRowEl: "rowKimiEffort",
    summaryEl: "summaryKimi",
    statusEl: "statusKimi",
    refreshBtn: "btnRefreshKimi",
    checkBtn: "btnCheckKimi",
    preferFlashOnCheck: false,
  },
  minimax: {
    target: "minimax",
    providerName: "MiniMax API",
    displayName: "MiniMax API",
    regionField: "minimax_region",
    regionEl: "cfgMinimaxRegion",
    defaultRegion: "cn",
    keyField: "minimax_api_key",
    modelField: "minimax_model",
    effortField: "minimax_reasoning_effort",
    presetKey: "minimax_models",
    defaultModel: "MiniMax-M4",
    keyEl: "cfgMinimaxKey",
    modelEl: "cfgMinimaxModel",
    effortEl: "cfgMinimaxEffort",
    effortRowEl: "rowMinimaxEffort",
    summaryEl: "summaryMinimax",
    statusEl: "statusMinimax",
    refreshBtn: "btnRefreshMinimax",
    checkBtn: "btnCheckMinimax",
    preferFlashOnCheck: false,
  },
  custom: {
    target: "custom",
    providerName: "自定义 API",
    displayName: "自定义 API",
    baseUrlField: "custom_base_url",
    keyField: "custom_api_key",
    modelField: "custom_model",
    effortField: "custom_reasoning_effort",
    visionField: "custom_vision",
    presetKey: "custom_models",
    defaultModel: "",
    baseUrlEl: "cfgCustomBaseUrl",
    keyEl: "cfgCustomKey",
    modelEl: "cfgCustomModel",
    effortEl: "cfgCustomEffort",
    effortRowEl: "rowCustomEffort",
    visionEl: "cfgCustomVision",
    summaryEl: "summaryCustom",
    statusEl: "statusCustom",
    refreshBtn: "btnRefreshCustom",
    checkBtn: "btnCheckCustom",
    preferFlashOnCheck: false,
  },
};

const API_PROVIDER_TARGETS = Object.keys(API_PROVIDER_SPECS);
const PROVIDER_NAME_TO_API_TARGET = Object.fromEntries(
  API_PROVIDER_TARGETS.map((t) => [API_PROVIDER_SPECS[t].providerName, t])
);
const PROVIDER_NAME_TO_CLI_TARGET = {
  "Antigravity (Gemini)": "agy",
  "Codex (ChatGPT)": "codex",
  "Claude Code (Claude)": "claude",
};

const state = {
  bootstrapped: false,
  config: {},
  presets: {},
  apiModels: { deepseek: [], qwen: [], zhipu: [], doubao: [], kimi: [], minimax: [], custom: [] },
  apiModelProfiles: { deepseek: {}, qwen: {}, zhipu: {}, doubao: {}, kimi: {}, minimax: {}, custom: {} },
  probingApiProfile: {},
  checkingApi: { deepseek: false, qwen: false, zhipu: false, doubao: false, kimi: false, minimax: false, custom: false },
  lastCheckedApiKey: { deepseek: "", qwen: "", zhipu: "", doubao: "", kimi: "", minimax: "", custom: "" },
  apiAutoCheckTimer: { deepseek: null, qwen: null, zhipu: null, doubao: null, kimi: null, minimax: null, custom: null },
  agyOrder: [],
  agyGroups: {},
  cliModels: { agy: { order: [], groups: {} }, claude: [], codex: [] },
  codexDefaults: { model: "", effort: "" },
  cliModelsLoaded: { agy: false, claude: false, codex: false },
  loadingCliModels: { agy: false, claude: false, codex: false },
  agyDaemon: { status: "idle", message: "" },
  portableClis: {},
  cliAuthHints: { agy: { logged_in: false, message: "" }, claude: { logged_in: false, message: "" }, codex: { logged_in: false, message: "" } },
  checkingCli: { agy: false, claude: false, codex: false },
  installingCli: { agy: false, claude: false, codex: false },
  uninstallArmed: { agy: 0, claude: 0, codex: 0 },
  solving: false,
  pageMode: { mode: "other", label: "浏览模式", detail: "请进入学习通章节、作业或考试页面" },
  activeAccount: "",
  accountLoggedIn: false,
  activeAccountUid: "",
  activeAccountName: "",
  accountSwitching: false,
  pendingNewAccountLogin: null,
  pendingAccountAuthError: null,
  authErrorRevealTimer: null,
  authErrorFocusTimer: null,
  lastAccountProbeAt: 0,
  taskStartedAtMs: 0,
  stopwatchTimer: null,
  cliCheckedOnce: false,
  authTarget: "",
  authLastUrl: "",
  signActivities: [],
  signSignedIds: {},
  signHistory: [],
  signHistoryDetailCourse: "",
  browserMuted: true,
  wallpaper: createWallpaperState(),
};

const $ = (id) => document.getElementById(id);

function applyTheme(themeOrInfo) {
  const root = document.documentElement;
  if (themeOrInfo && typeof themeOrInfo === "object") {
    const mode = themeOrInfo.theme === "dark" || themeOrInfo.theme === "light"
      ? themeOrInfo.theme
      : (window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light");
    if (themeOrInfo.platform) {
      root.dataset.platform = String(themeOrInfo.platform);
    }
    root.dataset.theme = mode;
    root.dataset.mica = themeOrInfo.transparent ? "on" : "off";
    syncMaterialAppearance();
    if (typeof themeOrInfo.animations === "boolean") {
      root.dataset.motion = themeOrInfo.animations ? "on" : "reduced";
    }

    const cssVars = [
      ["--primary", themeOrInfo.primary],
      ["--primary-hover", themeOrInfo.primary_hover],
      ["--text-accent", themeOrInfo.text_accent],
      ["--on-primary", themeOrInfo.on_primary],
      ["--primary-rgb", themeOrInfo.primary_rgb],
    ];
    for (const [k, v] of cssVars) {
      if (v) root.style.setProperty(k, String(v));
      else root.style.removeProperty(k);
    }
    return;
  }

  if (themeOrInfo === "dark" || themeOrInfo === "light") {
    root.dataset.theme = themeOrInfo;
  } else {
    const prefersDark = window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches;
    root.dataset.theme = prefersDark ? "dark" : "light";
  }
}

async function api(path, method = "GET", body = null, signal = null) {
  const opts = { method, headers: {} };
  if (signal) opts.signal = signal;
  if (body !== null) {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  const resp = await fetch(path, opts);
  const data = await resp.json();
  if (!resp.ok || data.ok === false) {
    throw new Error(data.error || data.message || `请求失败 (${resp.status})`);
  }
  return data;
}

let toastTimer = null;
function showToast(msg) {
  const el = $("toast");
  if (!el) return;
  el.textContent = msg;
  el.classList.remove("hidden");
  // Force reflow so rapid consecutive toasts restart cleanly
  void el.offsetWidth;
  el.classList.add("toast-visible");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    el.classList.remove("toast-visible");
  }, 3000);
}
window.showToast = showToast;

let modalCloseTimer = null;
function openAuthModal() {
  const modal = $("modalAuth");
  if (!modal) return;
  clearTimeout(modalCloseTimer);
  modal.classList.remove("modal-closing", "hidden");
}

function closeAuthModal() {
  const modal = $("modalAuth");
  if (!modal || modal.classList.contains("hidden")) return;
  clearTimeout(modalCloseTimer);
  const reduced =
    document.documentElement.dataset.motion === "reduced" ||
    (window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches);
  if (reduced) {
    modal.classList.remove("modal-closing");
    modal.classList.add("hidden");
    return;
  }
  modal.classList.add("modal-closing");
  modalCloseTimer = setTimeout(() => {
    modal.classList.add("hidden");
    modal.classList.remove("modal-closing");
  }, 175);
}

function appendLogLine(ts, message, level = "info") {
  const box = $("logBox");
  const div = document.createElement("div");
  div.className = `log-line ${level}`;
  div.textContent = `[${ts}] ${message}`;
  box.appendChild(div);
  box.scrollTop = box.scrollHeight;
}

function splitAgyModelId(modelId) {
  const mid = (modelId || "").trim();
  const m = mid.match(/^(.*?)-(low|medium|high|xhigh|max)$/i);
  if (m) return { baseId: m[1], effort: m[2].toLowerCase() };
  return { baseId: mid, effort: "" };
}

function formatStopwatch(ms) {
  const totalSec = Math.max(0, ms / 1000);
  const mins = Math.floor(totalSec / 60);
  const secs = Math.floor(totalSec % 60);
  const tenths = Math.floor((totalSec * 10) % 10);
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}.${tenths}`;
}

function updateStopwatchDisplay() {
  if (!state.solving || !state.taskStartedAtMs) return;
  $("stopwatchClock").textContent = formatStopwatch(Date.now() - state.taskStartedAtMs);
}

function getExamTimedSubmitMinutes() {
  const raw = ($("inputExamSubmitMinutes")?.value || "").trim();
  const n = Number(raw);
  if (!Number.isFinite(n) || n <= 0) return null;
  return Math.min(300, n);
}

function updateChapterMuteButton() {
  const btn = $("btnChapterMute");
  if (!btn) return;
  const muted = !!state.browserMuted;
  btn.classList.toggle("is-muted", muted);
  btn.setAttribute("aria-pressed", muted ? "true" : "false");
  btn.textContent = muted ? "已开启软件静音" : "开启软件静音";
}

function syncActionButtonsVisibility() {
  const mode = (state.pageMode && state.pageMode.mode) || "other";
  const isChapter = mode === "chapter";
  const isExam = mode === "exam";
  const isHomework = mode === "homework";
  const isBrowse = !isChapter && !isExam && !isHomework;
  $("taskActionStack")?.classList.toggle("hidden", isBrowse && !state.solving);
  $("btnSolve").classList.toggle("hidden", state.solving || isBrowse);
  // 章节模式下静音按钮始终可见（刷课途中也可随时切换静音/取消静音）
  $("chapterMuteRow")?.classList.toggle("hidden", !isChapter);
  $("chapterActionGroup").classList.toggle("hidden", state.solving || !isChapter);
  // “填完自动提交”仅作业模式保留，考试模式改用定时自动交卷
  $("examAutoSubmitRow")?.classList.toggle("hidden", state.solving || !isHomework);
  $("examTimedSubmitBox")?.classList.toggle("hidden", state.solving || !isExam);
  $("btnPauseSolve")?.classList.toggle("hidden", !state.solving);
  if ($("btnPauseSolve")) {
    $("btnPauseSolve").textContent = state.paused ? "▶ 继续当前任务" : "❚❚ 暂停当前任务";
    $("btnPauseSolve").classList.toggle("btn-primary", !!state.paused);
  }
  $("btnStopSolve").classList.toggle("hidden", !state.solving);
  $("stopwatchBox").classList.toggle("hidden", !state.solving);
}

function updateSolveButtonText() {
  const mode = (state.pageMode && state.pageMode.mode) || "other";
  const isChapter = mode === "chapter";
  const autoSub = mode === "homework" && !!$("chkExamAutoSubmit")?.checked;
  const timedSub = mode === "exam" && !!$("chkExamTimedSubmit")?.checked;
  const mins = getExamTimedSubmitMinutes();
  const solveBtn = $("btnSolve");
  if (mode === "exam") {
    solveBtn.textContent = timedSub
      ? (mins ? `▶ 开始考试作答（${mins} 分钟后自动交卷）` : "▶ 开始考试作答（定时自动交卷）")
      : "▶ 开始考试作答（不自动提交）";
  } else if (mode === "homework") {
    solveBtn.textContent = autoSub
      ? "▶ 开始作业作答（填完自动提交）"
      : "▶ 开始作业作答（不自动提交）";
  } else if (isChapter) {
    solveBtn.textContent = "仅识别并填写当前页题目（不自动提交）";
  } else {
    solveBtn.textContent = "▶ 提取当前页面题目并自动作答";
  }
  $("btnChapterAuto").classList.toggle("btn-success", isChapter);
  $("btnChapterAuto").classList.toggle("btn-secondary", !isChapter);
  solveBtn.classList.toggle("btn-primary", !isChapter);
  solveBtn.classList.toggle("btn-secondary", isChapter);
}

function applyPageMode(info) {
  if (!info || !info.mode) return;
  state.pageMode = info;
  const pill = $("modePill");
  pill.className = `mode-pill mode-${info.mode}`;
  pill.textContent = info.label || "浏览模式";
  $("modeDetail").textContent = info.detail || "";
  updateSolveButtonText();
  syncActionButtonsVisibility();
}

function setSolveUi(taskState) {
  const isObj = taskState && typeof taskState === "object";
  const running = isObj ? !!taskState.running : !!taskState;
  const paused = isObj ? !!(taskState.paused && running) : false;
  state.solving = running;
  state.paused = paused;
  wpSyncPlayback();
  syncActionButtonsVisibility();

  if (running) {
    const serverStart = isObj && taskState.started_at ? Number(taskState.started_at) * 1000 : 0;
    if (serverStart > 0) {
      if (!state.taskStartedAtMs || Math.abs(state.taskStartedAtMs - serverStart) > 2000) {
        state.taskStartedAtMs = serverStart;
      }
    } else if (!state.taskStartedAtMs) {
      state.taskStartedAtMs = Date.now();
    }
    const lbl = paused
      ? "任务已暂停（点击继续恢复）"
      : ((isObj && taskState.stage_label) || "任务执行中...");
    $("stopwatchStage").textContent = lbl;
    updateStopwatchDisplay();
    if (paused) {
      if (state.stopwatchTimer) {
        clearInterval(state.stopwatchTimer);
        state.stopwatchTimer = null;
      }
    } else if (!state.stopwatchTimer) {
      state.stopwatchTimer = setInterval(updateStopwatchDisplay, 100);
    }
  } else {
    if (state.stopwatchTimer) {
      clearInterval(state.stopwatchTimer);
      state.stopwatchTimer = null;
    }
    state.taskStartedAtMs = 0;
  }
}

function populateSelect(sel, options, selectedValue) {
  sel.innerHTML = "";
  for (const opt of options) {
    const o = document.createElement("option");
    o.value = opt.value;
    o.textContent = opt.label;
    sel.appendChild(o);
  }
  const hasVal = options.some((o) => o.value === selectedValue);
  sel.value = hasVal ? selectedValue : (options[0] ? options[0].value : "");
}

function populateApiModelSelect(target, models, selectedModel) {
  const spec = API_PROVIDER_SPECS[target];
  if (!spec) return;
  const uniq = [];
  const seen = new Set();
  for (const m of models || []) {
    const s = (m || "").trim();
    if (s && !seen.has(s)) {
      seen.add(s);
      uniq.push(s);
    }
  }
  const sel = (selectedModel || spec.defaultModel).trim();
  if (sel && !seen.has(sel)) {
    uniq.push(sel);
  }
  state.apiModels[target] = uniq;
  const selEl = $(spec.modelEl);
  if (selEl) {
    if (selEl.tagName === "INPUT") {
      const dl = $("customModelDatalist");
      if (dl) {
        dl.innerHTML = uniq.map((m) => `<option value="${escapeHtml(m)}"></option>`).join("");
      }
      if (sel || !selEl.value) {
        selEl.value = sel || spec.defaultModel || "";
      }
    } else {
      populateSelect(
        selEl,
        uniq.map((m) => ({ value: m, label: m })),
        sel || spec.defaultModel
      );
    }
  }
}

function isProviderConfigured(providerName) {
  const apiTarget = PROVIDER_NAME_TO_API_TARGET[providerName];
  if (apiTarget) {
    const spec = API_PROVIDER_SPECS[apiTarget];
    const domVal = $(spec.keyEl)?.value;
    const key = String(domVal !== undefined ? domVal : (state.config?.[spec.keyField] || "")).trim();
    if (apiTarget === "custom") {
      const baseDom = $(spec.baseUrlEl)?.value;
      const baseUrl = String(baseDom !== undefined ? baseDom : (state.config?.[spec.baseUrlField] || "")).trim();
      const modelDom = $(spec.modelEl)?.value;
      const modelVal = String(modelDom !== undefined ? modelDom : (state.config?.[spec.modelField] || "")).trim();
      return key.length > 0 && baseUrl.length > 0 && modelVal.length > 0;
    }
    return key.length > 0;
  }
  const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[providerName];
  if (cliTarget) {
    return Boolean(state.cliAuthHints?.[cliTarget]?.logged_in);
  }
  return true;
}

function getAvailableProviders() {
  const all = Array.isArray(state.presets.ai_providers) && state.presets.ai_providers.length
    ? state.presets.ai_providers
    : [
        "DeepSeek API",
        "Antigravity (Gemini)",
        "Codex (ChatGPT)",
        "千问 API",
        "智谱 API",
        "豆包 API",
        "Kimi API",
        "MiniMax API",
        "Claude Code (Claude)",
        "自定义 API",
      ];
  return all.filter((p) => isProviderConfigured(p));
}

const EFFORT_DISPLAY_LABELS = {
  none: "关闭思考",
  off: "关闭思考 (Off)",
  enabled: "开启思考",
  minimal: "极低 (Minimal)",
  low: "低 (Low)",
  medium: "中 (Medium)",
  high: "高 (High)",
  xhigh: "极高 (XHigh)",
  max: "最高 (Max)",
  ultra: "极限 (Ultra)",
};

const _inflightThinkingProbes = new Map();

async function probeApiModelThinkingProfile(target, model, { forceRefresh = false } = {}) {
  const t = String(target || "").trim().toLowerCase();
  const spec = API_PROVIDER_SPECS[t];
  const mid = String(model || "").trim();
  if (!spec || !mid) return null;
  const key = String($(spec.keyEl)?.value || state.config?.[spec.keyField] || "").trim();
  const baseUrl = spec.baseUrlEl
    ? String($(spec.baseUrlEl)?.value || state.config?.[spec.baseUrlField] || "").trim()
    : "";
  const regionVal = spec.regionEl
    ? String($(spec.regionEl)?.value || state.config?.[spec.regionField] || spec.defaultRegion || "cn").trim().toLowerCase()
    : "";
  if (!key) return null;
  if (t === "custom" && !baseUrl) return null;

  const existing = state.apiModelProfiles?.[t]?.[mid];
  if (!forceRefresh && existing && existing.probed) {
    return existing;
  }

  const inflightKey = `${t}|${mid}`;
  if (_inflightThinkingProbes.has(inflightKey)) {
    return _inflightThinkingProbes.get(inflightKey);
  }

  const task = (async () => {
    state.probingApiProfile[t] = mid;
    syncActiveAiSelectCard();
    try {
      const prevEff = String($(spec.effortEl)?.value || state.config?.[spec.effortField] || "").trim().toLowerCase();
      const payload = {
        target: t,
        model: mid,
        api_key: key,
        base_url: baseUrl || undefined,
        region: regionVal || undefined,
        force_refresh: Boolean(forceRefresh),
      };
      if (spec.regionField && regionVal) {
        payload[spec.regionField] = regionVal;
      }
      const res = await api("/api/models/thinking-profile", "POST", payload);
      if (res && res.ok && res.profile && typeof res.profile === "object") {
        if (!state.apiModelProfiles[t]) state.apiModelProfiles[t] = {};
        state.apiModelProfiles[t][mid] = res.profile;
        syncApiEffortUi(t, mid, prevEff);
        syncActiveAiSelectCard();
        updateEngineDetail();
        const nextEff = String($(spec.effortEl)?.value || "").trim().toLowerCase();
        if (nextEff !== prevEff && state.bootstrapped) {
          saveConfigQuiet(false).catch(() => {});
        }
        return res.profile;
      }
      return null;
    } catch (_) {
      return null;
    } finally {
      if (state.probingApiProfile[t] === mid) {
        delete state.probingApiProfile[t];
      }
      _inflightThinkingProbes.delete(inflightKey);
      syncActiveAiSelectCard();
    }
  })();

  _inflightThinkingProbes.set(inflightKey, task);
  return task;
}

function getClientApiModelThinkingProfile(target, modelId) {
  const t = String(target || "").trim().toLowerCase();
  const mid = String(modelId || "").trim();
  const cachedMap = state.apiModelProfiles?.[t] || {};
  if (mid && cachedMap[mid]) return cachedMap[mid];
  const m = mid.toLowerCase();
  if (!m) {
    return { supported: false, configurable: false, fixed_label: "", efforts: [], default: "" };
  }
  const fixedOn = (label = "固定开启思考") => ({
    supported: true,
    configurable: false,
    fixed_label: label,
    efforts: [],
    default: "",
  });
  const toggle = (def = "enabled") => ({
    supported: true,
    configurable: true,
    fixed_label: "",
    efforts: [
      { value: "none", label: "关闭思考" },
      { value: "enabled", label: "开启思考" },
    ],
    default: def,
  });
  // 多档位模型的默认档位：默认开启思考，绝不落在「关闭思考」(none / off) 上
  const pickDefaultLevel = (levels, def) => {
    const clean = (Array.isArray(levels) ? levels : []).filter((lv) => lv && lv !== "none" && lv !== "off");
    if (clean.includes(def)) return def;
    return clean[0] || (Array.isArray(levels) && levels[0] ? levels[0] : "");
  };
  const multi = (levels, def = "medium") => ({
    supported: true,
    configurable: levels.length >= 2,
    fixed_label: "",
    efforts: levels.map((lv) => ({ value: lv, label: EFFORT_DISPLAY_LABELS[lv] || lv })),
    default: pickDefaultLevel(levels, def),
  });
  const none = () => ({ supported: false, configurable: false, fixed_label: "", efforts: [], default: "" });

  if (t === "deepseek") {
    if (m.includes("reasoner")) return fixedOn();
    if (m === "deepseek-chat" || m.startsWith("deepseek-v3") || m.startsWith("deepseek-v4") || m.startsWith("deepseek-flash")) {
      return toggle("enabled");
    }
    return none();
  }
  if (t === "qwen") {
    if (m.startsWith("qwq") || m.includes("-thinking") || m.endsWith("thinking")) return fixedOn();
    if (m.includes("-instruct")) return none();
    if (m.startsWith("qwen3") || m.startsWith("qwen-plus") || m.startsWith("qwen-flash") || m.startsWith("qwen-turbo")) {
      return toggle("enabled");
    }
    return none();
  }
  if (t === "zhipu") {
    if (m.startsWith("glm-z1") || m.includes("-thinking")) return fixedOn();
    if (m.startsWith("glm-4.5") || m.startsWith("glm-4.6") || m.startsWith("glm-4.7") || m.startsWith("glm-5")) {
      return toggle("enabled");
    }
    return none();
  }
  if (t === "doubao") {
    if (m.includes("thinking")) return fixedOn();
    if (
      m.startsWith("doubao-seed-1-6") ||
      m.startsWith("doubao-seed-1.6") ||
      m.startsWith("doubao-seed-1-8") ||
      m.startsWith("doubao-seed-1.8") ||
      m.startsWith("doubao-seed-2")
    ) {
      return multi(["minimal", "low", "medium", "high"], "medium");
    }
    return none();
  }
  if (t === "kimi") {
    if (m.includes("thinking")) return fixedOn();
    if (m.startsWith("kimi-k2.5")) return toggle("enabled");
    return none();
  }
  if (t === "minimax") {
    if (m.startsWith("minimax-m4") || m.startsWith("minimax-m3")) {
      return multi(["low", "medium", "high", "xhigh", "max"], "medium");
    }
    if (m.startsWith("minimax-m2") || m.startsWith("minimax-m1") || m.includes("thinking") || m.includes("reasoner")) {
      return toggle("enabled");
    }
    return none();
  }
  if (/^(?:openai\/)?(?:o1|o3|o4-mini)(?:$|[-_])/.test(m)) return multi(["low", "medium", "high"], "medium");
  if (/^(?:openai\/)?gpt-5(?:$|[-_.])/.test(m)) return multi(["minimal", "low", "medium", "high"], "medium");
  if (/(?:^|\/)minimax-m[34]/.test(m)) return multi(["low", "medium", "high", "xhigh", "max"], "medium");
  if (m.includes("reasoner") || /(?:^|\/)qwq/.test(m) || m.includes("-thinking") || /(?:^|\/)glm-z1/.test(m)) {
    return fixedOn();
  }
  if (
    /(?:^|\/)deepseek-chat/.test(m) ||
    /(?:^|\/)glm-4\.[567]/.test(m) ||
    /(?:^|\/)kimi-k2\.5/.test(m) ||
    /(?:^|\/)minimax-m[12]/.test(m) ||
    (/(?:^|\/)qwen3/.test(m) && !m.includes("-instruct"))
  ) {
    return toggle("enabled");
  }
  return none();
}

function syncApiEffortUi(target, selectedModel = null, preferredEffort = null) {
  const spec = API_PROVIDER_SPECS[target];
  if (!spec) return null;
  const model = selectedModel !== null
    ? String(selectedModel || "").trim()
    : String($(spec.modelEl)?.value || state.config?.[spec.modelField] || spec.defaultModel || "").trim();
  const profile = getClientApiModelThinkingProfile(target, model);
  const rowEl = spec.effortRowEl ? $(spec.effortRowEl) : null;
  const effSel = spec.effortEl ? $(spec.effortEl) : null;
  const pref = preferredEffort !== null
    ? String(preferredEffort || "").trim().toLowerCase()
    : String(effSel?.value || state.config?.[spec.effortField] || "").trim().toLowerCase();

  if (profile.configurable && Array.isArray(profile.efforts) && profile.efforts.length > 0) {
    rowEl?.classList.remove("hidden");
    if (effSel) {
      effSel.disabled = false;
      const valid = profile.efforts.some((o) => o.value === pref) ? pref : (profile.default || profile.efforts[0].value);
      populateSelect(effSel, profile.efforts, valid);
    }
  } else {
    rowEl?.classList.add("hidden");
    if (effSel) {
      populateSelect(effSel, [], "");
      effSel.value = "";
      effSel.disabled = true;
    }
  }
  return profile;
}

function formatEffortDisplay(effort, fixedLabel = "") {
  if (fixedLabel) return fixedLabel;
  const ef = String(effort || "").trim().toLowerCase();
  if (!ef) return "";
  return EFFORT_DISPLAY_LABELS[ef] || state.presets?.agy_effort_labels?.[ef] || ef;
}

let _aiSettingsSavedScrollTop = 0;
let _aiSubViewBackState = { active: false, progress: 0, edge: 0, rafId: 0 };

function _isAndroidAiSubViewHost() {
  return Boolean(
    window.AndroidSubViewBridge || window.AndroidAppUpdateBridge || window.AndroidDebugLogBridge,
  );
}

function _ensureAiSubViewScrim() {
  let scrim = document.getElementById("aiSubViewBackScrim");
  if (!scrim) {
    scrim = document.createElement("div");
    scrim.id = "aiSubViewBackScrim";
    scrim.style.cssText =
      "position:fixed;inset:0;z-index:58;background:#000;opacity:0;pointer-events:none;will-change:opacity;";
    document.body.appendChild(scrim);
  }
  return scrim;
}

function _removeAiSubViewScrim() {
  const scrim = document.getElementById("aiSubViewBackScrim");
  if (scrim) scrim.remove();
  const veil = document.getElementById("aiSubViewColorVeil");
  if (veil) veil.remove();
}

function _resetAiSubViewInlineStyles(sub) {
  if (!sub) return;
  sub.style.position = "";
  sub.style.inset = "";
  sub.style.zIndex = "";
  sub.style.overflow = "";
  sub.style.padding = "";
  sub.style.background = "";
  sub.style.borderRadius = "";
  sub.style.border = "";
  sub.style.boxSizing = "";
  sub.style.transform = "";
  sub.style.transformOrigin = "";
  sub.style.clipPath = "";
  sub.style.opacity = "";
  sub.style.transition = "";
  sub.style.pointerEvents = "";
  sub.style.willChange = "";
}

// Evaluate cubic-bezier(0.20, 0.20, 0.45, 1.0) (linear start slope 1.0 + gentle cushioned landing tail)
function _evalSoftLinearEaseOut(x) {
  const t = Math.max(0, Math.min(1, x));
  let u = t;
  for (let i = 0; i < 4; i++) {
    const inv = 1 - u;
    const bx = 3 * inv * inv * u * 0.20 + 3 * inv * u * u * 0.45 + u * u * u;
    const dbx = 3 * inv * inv * 0.20 + 6 * inv * u * (0.45 - 0.20) + 3 * u * u * (1 - 0.45);
    if (Math.abs(dbx) < 1e-5) break;
    u = Math.max(0, Math.min(1, u - (bx - t) / dbx));
  }
  const inv = 1 - u;
  return 3 * inv * inv * u * 0.20 + 3 * inv * u * u * 1.0 + u * u * u;
}

function openAiSettingsSubView() {
  if (_aiSubViewBackState.rafId) {
    cancelAnimationFrame(_aiSubViewBackState.rafId);
    _aiSubViewBackState.rafId = 0;
  }
  _aiSubViewBackState.active = false;
  _aiSubViewBackState.progress = 0;
  _removeAiSubViewScrim();

  const tc = document.querySelector(".tab-content");
  if (tc) _aiSettingsSavedScrollTop = tc.scrollTop || 0;

  const isAndroid = _isAndroidAiSubViewHost();
  const main = $("settingsMainView");
  const sub = $("aiSettingsSubView");
  if (main) {
    main.classList.remove("subview-anim-back");
    main.classList.add("hidden");
  }
  if (sub) {
    _resetAiSubViewInlineStyles(sub);
    sub.classList.remove("hidden", "subview-anim-enter");
    if (isAndroid) {
      void sub.offsetWidth;
      sub.classList.add("subview-anim-enter");
    }
  }
  document.querySelectorAll("#aiSettingsSubView .ai-card").forEach((c) => c.classList.add("collapsed"));
  if (tc) tc.scrollTop = 0;
  try {
    window.AndroidSubViewBridge?.setAiSettingsOpen?.(true);
  } catch (_) {}
}

function _applyAiSubViewPredictivePreview(progress, edge) {
  if (!_isAndroidAiSubViewHost()) return;
  const main = $("settingsMainView");
  const sub = $("aiSettingsSubView");
  if (!sub || sub.classList.contains("hidden")) return;
  if (_aiSubViewBackState.rafId) {
    cancelAnimationFrame(_aiSubViewBackState.rafId);
    _aiSubViewBackState.rafId = 0;
  }
  const p = Math.max(0, Math.min(1, Number(progress) || 0));
  const e = Number(edge) || 0;
  if (!_aiSubViewBackState.active && p > 0.001) {
    _aiSubViewBackState.active = true;
    if (main) {
      main.classList.remove("hidden", "subview-anim-back");
    }
    const tc = document.querySelector(".tab-content");
    if (tc) tc.scrollTop = _aiSettingsSavedScrollTop;
    const bgColor = getComputedStyle(document.body).backgroundColor || "#121216";
    sub.classList.remove("subview-anim-enter");
    sub.style.position = "fixed";
    sub.style.inset = "0";
    sub.style.zIndex = "60";
    sub.style.overflow = "hidden";
    sub.style.padding = "12px 14px";
    sub.style.boxSizing = "border-box";
    sub.style.background = bgColor;
    sub.style.transformOrigin = "50% 50%";
    sub.style.transition = "none";
    sub.style.willChange = "transform, clip-path, opacity";
  }
  _aiSubViewBackState.progress = p;
  _aiSubViewBackState.edge = e;
  if (!_aiSubViewBackState.active) return;

  const easedP = 1 - (1 - p) * (1 - p);
  const s = 1 - 0.13 * easedP;
  const dir = e === 0 ? 1 : -1;
  const shiftX = dir * 26 * easedP;
  sub.style.transform = `translate3d(${shiftX.toFixed(2)}px, 0px, 0px) scale(${s.toFixed(4)})`;
  sub.style.borderRadius = `${(24 * Math.min(1, easedP * 1.4)).toFixed(1)}px`;
  sub.style.border = `1px solid rgba(255, 255, 255, ${(0.16 * easedP).toFixed(3)})`;
  const scrim = _ensureAiSubViewScrim();
  scrim.style.opacity = (0.28 * (1 - 0.5 * easedP)).toFixed(3);
}

function _cancelAiSubViewPredictiveBack() {
  if (!_isAndroidAiSubViewHost()) return;
  const main = $("settingsMainView");
  const sub = $("aiSettingsSubView");
  if (!_aiSubViewBackState.active || !sub) return;
  _aiSubViewBackState.active = false;
  _aiSubViewBackState.progress = 0;
  sub.style.transition = "transform 220ms cubic-bezier(0.22, 1, 0.36, 1), border-radius 220ms ease-out";
  sub.style.transform = "translate3d(0px, 0px, 0px) scale(1)";
  sub.style.borderRadius = "0px";
  sub.style.border = "1px solid transparent";
  const scrim = document.getElementById("aiSubViewBackScrim");
  if (scrim) {
    scrim.style.transition = "opacity 200ms ease-out";
    scrim.style.opacity = "0";
  }
  window.setTimeout(() => {
    if (_aiSubViewBackState.active || _aiSubViewBackState.rafId) return;
    _removeAiSubViewScrim();
    _resetAiSubViewInlineStyles(sub);
    if (main && !sub.classList.contains("hidden")) {
      main.classList.add("hidden");
    }
  }, 230);
}

function closeAiSettingsSubView(animate = true) {
  const main = $("settingsMainView");
  const sub = $("aiSettingsSubView");
  const wasOpen = Boolean(sub && !sub.classList.contains("hidden"));
  if (_aiSubViewBackState.rafId) {
    cancelAnimationFrame(_aiSubViewBackState.rafId);
    _aiSubViewBackState.rafId = 0;
  }

  try {
    window.AndroidSubViewBridge?.setAiSettingsOpen?.(false);
  } catch (_) {}

  if (!wasOpen || !animate || !_isAndroidAiSubViewHost() || !sub || !main) {
    _aiSubViewBackState.active = false;
    _aiSubViewBackState.progress = 0;
    _removeAiSubViewScrim();
    _resetAiSubViewInlineStyles(sub);
    if (sub) {
      sub.classList.remove("subview-anim-enter");
      sub.classList.add("hidden");
    }
    if (main) {
      main.classList.remove("hidden", "subview-anim-back");
    }
    const tcRestore = document.querySelector(".tab-content");
    if (wasOpen && tcRestore) tcRestore.scrollTop = _aiSettingsSavedScrollTop;
    return;
  }

  // Reveal Settings underneath so we can measure the exact target "AI 引擎设置" entry card rect
  const vw = window.innerWidth || 360;
  const vh = window.innerHeight || 780;
  const fromPredictive = _aiSubViewBackState.active && _aiSubViewBackState.progress > 0.001;
  const pAtRelease = _aiSubViewBackState.progress;
  const edgeAtRelease = _aiSubViewBackState.edge;
  _aiSubViewBackState.active = false;
  _aiSubViewBackState.progress = 0;

  main.classList.remove("hidden", "subview-anim-back");
  const tc = document.querySelector(".tab-content");
  if (tc) tc.scrollTop = _aiSettingsSavedScrollTop;

  const entryCard = $("aiCardSettingsEntry");
  const targetRectRaw = entryCard ? entryCard.getBoundingClientRect() : null;
  const hasVisibleTarget = Boolean(
    targetRectRaw &&
      targetRectRaw.width > 40 &&
      targetRectRaw.height > 20 &&
      targetRectRaw.bottom > 0 &&
      targetRectRaw.top < vh,
  );

  // Compute exact starting container rect (either shrunken preview card or fullscreen)
  let fromRect;
  let fromCorner = 0;
  let fromScrim = 0.24;
  if (fromPredictive) {
    const easedP = 1 - (1 - pAtRelease) * (1 - pAtRelease);
    const s = 1 - 0.13 * easedP;
    const dir = edgeAtRelease === 0 ? 1 : -1;
    const shiftX = dir * 26 * easedP;
    const sw = vw * s;
    const sh = vh * s;
    const left = (vw - sw) * 0.5 + shiftX;
    const top = (vh - sh) * 0.5;
    fromRect = { left, top, right: left + sw, bottom: top + sh, width: sw, height: sh };
    fromCorner = 24;
    fromScrim = 0.28 * (1 - 0.5 * easedP);
  } else {
    fromRect = { left: 0, top: 0, right: vw, bottom: vh, width: vw, height: vh };
    fromCorner = 0;
    fromScrim = 0.24;
  }

  const toRect = hasVisibleTarget
    ? {
        left: targetRectRaw.left,
        top: targetRectRaw.top,
        right: targetRectRaw.right,
        bottom: targetRectRaw.bottom,
        width: targetRectRaw.width,
        height: targetRectRaw.height,
      }
    : {
        left: vw * 0.06,
        top: vh * 0.08,
        right: vw * 0.94,
        bottom: vh * 0.34,
        width: vw * 0.88,
        height: vh * 0.26,
      };

  const bgColor = getComputedStyle(document.body).backgroundColor || "#121216";
  const targetCardBg =
    (entryCard && getComputedStyle(entryCard).backgroundColor) || bgColor;
  sub.classList.remove("subview-anim-enter");
  sub.style.position = "fixed";
  sub.style.inset = "0";
  sub.style.zIndex = "60";
  sub.style.overflow = "hidden";
  sub.style.padding = "12px 14px";
  sub.style.boxSizing = "border-box";
  sub.style.background = bgColor;
  sub.style.transformOrigin = "0 0";
  sub.style.transition = "none";
  sub.style.pointerEvents = "none";
  sub.style.borderRadius = "0px";
  sub.style.border = "none";
  sub.style.willChange = "transform, clip-path, opacity";

  // Uniform color veil matching the exact "AI 引擎设置" entry card fill color so the collapsing
  // subview smoothly morphs into the target card color before dissolving (zero brightness flash!)
  let veil = document.getElementById("aiSubViewColorVeil");
  if (!veil) {
    veil = document.createElement("div");
    veil.id = "aiSubViewColorVeil";
    sub.appendChild(veil);
  }
  veil.style.cssText =
    `position:absolute;inset:0;z-index:99;pointer-events:none;background:${targetCardBg};opacity:0;will-change:opacity;`;

  const scrim = _ensureAiSubViewScrim();
  scrim.style.transition = "none";
  scrim.style.opacity = fromScrim.toFixed(3);

  const durationMs = 300;
  const startTime = performance.now();
  const lerpVal = (a, b, t) => a + (b - a) * t;

  const step = (now) => {
    const raw = Math.min(1, Math.max(0, (now - startTime) / durationMs));
    // Nearly-linear main travel + gentle cushioned landing tail matching native collapse
    const u = _evalSoftLinearEaseOut(raw);
    const cornerU = Math.min(1, u * 1.4);

    const curLeft = lerpVal(fromRect.left, toRect.left, u);
    const curTop = lerpVal(fromRect.top, toRect.top, u);
    const curRight = lerpVal(fromRect.right, toRect.right, u);
    const curBottom = lerpVal(fromRect.bottom, toRect.bottom, u);
    const curW = Math.max(1, curRight - curLeft);
    const curH = Math.max(1, curBottom - curTop);
    const curCorner = lerpVal(fromCorner, 18, cornerU);

    // CSS clip-path operates in local pre-transform coords: with transform-origin: 0 0,
    // scale(s = curW / vw) + translate3d(curLeft, curTop) maps local [0..vw, 0..curH/s]
    // to exact screen rect [curLeft..curRight, curTop..curBottom]!
    const s = Math.max(0.1, curW / vw);
    const localBottomClip = Math.max(0, vh - curH / s);
    const localCorner = curCorner / s;
    sub.style.clipPath = `inset(0px 0px ${localBottomClip.toFixed(1)}px 0px round ${localCorner.toFixed(1)}px)`;
    sub.style.transform = `translate3d(${curLeft.toFixed(1)}px, ${curTop.toFixed(1)}px, 0px) scale(${s.toFixed(4)})`;
    // Uniform color mask washes 0 -> 1 over 0..0.50, holds 100% opaque 0.50..0.58, then dissolves smoothly into entryCard
    const veilAlpha = raw < 0.50 ? raw / 0.50 : 1;
    veil.style.opacity = veilAlpha.toFixed(3);
    sub.style.opacity = (raw < 0.58 ? 1 : Math.max(0, 1 - (raw - 0.58) / 0.42)).toFixed(3);
    scrim.style.opacity = (fromScrim * (1 - u)).toFixed(3);

    if (raw < 1) {
      _aiSubViewBackState.rafId = requestAnimationFrame(step);
    } else {
      _aiSubViewBackState.rafId = 0;
      _removeAiSubViewScrim();
      _resetAiSubViewInlineStyles(sub);
      sub.classList.add("hidden");
    }
  };
  _aiSubViewBackState.rafId = requestAnimationFrame(step);
}
window.__neoCloseAiSettingsSubView = () => closeAiSettingsSubView(true);
window.__neoSetAiSubViewBackProgress = (p, edge) => _applyAiSubViewPredictivePreview(p, edge);
window.__neoCancelAiSubViewBack = () => _cancelAiSubViewPredictiveBack();
window.__neoIsAiSettingsSubViewOpen = () => !$("aiSettingsSubView")?.classList.contains("hidden");

function syncCliModelVisibility(target) {
  const cap = capTarget(target);
  const loggedIn = Boolean(state.cliAuthHints?.[target]?.logged_in);
  const modelRow = $(`row${cap}Model`);
  const effortRow = $(`row${cap}Effort`);
  let hasModels = false;

  if (target === "agy") {
    hasModels = loggedIn && Array.isArray(state.agyOrder) && state.agyOrder.length > 0;
  } else {
    const list = Array.isArray(state.cliModels?.[target]) ? state.cliModels[target] : [];
    hasModels = loggedIn && list.length > 0;
  }

  modelRow?.classList.toggle("hidden", !hasModels);
  if (!hasModels) {
    effortRow?.classList.add("hidden");
    return false;
  }

  if (target === "agy") {
    const baseId = $("cfgAgyModel")?.value || "";
    const grp = state.agyGroups?.[baseId];
    const named = grp && grp.efforts ? Object.keys(grp.efforts).filter((k) => k) : [];
    effortRow?.classList.toggle("hidden", named.length === 0);
  } else {
    const list = state.cliModels[target] || [];
    const mid = $(`cfg${cap}Model`)?.value || "";
    const found = list.find((p) => p.id === mid) || list[0];
    const realEffs = ((found && found.efforts) || []).filter((e) => e);
    effortRow?.classList.toggle("hidden", realEffs.length === 0);
  }
  return true;
}

async function refreshCliModels(target, { silent = false } = {}) {
  const cap = capTarget(target);
  const btn = $(`btnRefresh${cap}`);
  state.loadingCliModels[target] = true;
  syncActiveAiSelectCard();
  if (btn) {
    btn.disabled = true;
    btn.textContent = "刷新中...";
  }
  try {
    const payload = {
      target,
      [`${target}_path`]: $(`cfg${cap}Path`)?.value.trim() || target,
      [`${target}_source`]: $(`cfg${cap}Source`)?.value || "auto",
    };
    const res = await api("/api/models/refresh", "POST", payload);
    state.cliModelsLoaded[target] = true;
    if (target === "agy") {
      const cur = resolveSelectedAgy();
      state.cliModels.agy = { order: res.order || [], groups: res.groups || {} };
      syncAgyModels(res.order || [], res.groups || {}, cur.model || state.config.agy_model || "", cur.effort || state.config.agy_effort || "");
      if (!silent) showToast(`agy 已刷新 ${(res.order || []).length} 个模型`);
    } else if (target === "codex") {
      const models = Array.isArray(res.models) ? res.models : [];
      if (res.defaults && typeof res.defaults === "object") {
        state.codexDefaults = {
          model: String(res.defaults.model || "").trim(),
          effort: String(res.defaults.effort || "").trim().toLowerCase(),
        };
      }
      state.presets.codex_models = models;
      state.cliModels.codex = models;
      syncCodexModels(
        models,
        $("cfgCodexModel")?.value || state.config.codex_model || "",
        $("cfgCodexEffort")?.value || state.config.codex_effort || "",
        { persistIfAutoPicked: true }
      );
      if (!silent) showToast(`Codex 已刷新 ${models.filter((m) => m && m.id).length} 个模型`);
    } else if (target === "claude") {
      const models = Array.isArray(res.models) ? res.models : [];
      state.presets.claude_models = models;
      state.cliModels.claude = models;
      syncPresetCli(
        $("cfgClaudeModel"),
        $("cfgClaudeEffort"),
        models,
        $("cfgClaudeModel")?.value || state.config.claude_model || "",
        $("cfgClaudeEffort")?.value || state.config.claude_effort || "",
        "默认（跟随 claude 设置）"
      );
      if (!silent) showToast(`Claude 已刷新 ${models.length} 个模型`);
    }
    syncCliModelVisibility(target);
    syncActiveAiSelectCard();
    updateEngineDetail();
    return true;
  } catch (e) {
    if (!silent) showToast(e.message);
    return false;
  } finally {
    state.loadingCliModels[target] = false;
    if (btn) {
      btn.disabled = false;
      btn.textContent = "刷新";
    }
    syncActiveAiSelectCard();
  }
}

function populateProviderDropdown(sel, preferredProvider = "", emptyLabel = "暂无可用引擎（请先在设置中配置 API 或登录账号）") {
  if (!sel) return { available: [], selected: "" };
  const avail = getAvailableProviders();
  if (!avail.length) {
    sel.disabled = true;
    populateSelect(sel, [{ value: "", label: emptyLabel }], "");
    return { available: [], selected: "" };
  }
  sel.disabled = false;
  const target = avail.includes(preferredProvider) ? preferredProvider : avail[0];
  populateSelect(
    sel,
    avail.map((p) => ({ value: p, label: p })),
    target
  );
  return { available: avail, selected: target };
}

function syncActiveAiSelectCard() {
  const provSel = $("cfgActiveProviderSelect");
  const modelRow = $("rowActiveModel");
  const modelSel = $("cfgActiveModel");
  const modelInp = $("cfgActiveModelInput");
  const effortRow = $("rowActiveEffort");
  const effortSel = $("cfgActiveEffort");
  const hintEl = $("activeAiHint");
  const sumSel = $("summaryAiSelect");
  const sumSettings = $("summaryAiSettings");
  if (!provSel) return;

  const avail = getAvailableProviders();
  if (sumSettings) {
    sumSettings.textContent = avail.length ? `已配置 ${avail.length} 个引擎` : "去配置 CLI / API";
  }

  const preferred = $("selectProvider")?.value || state.config.ai_provider || "";
  const { selected } = populateProviderDropdown(
    provSel,
    preferred,
    "暂无可用引擎（请先进入「AI 引擎设置」配置）"
  );

  const loadingRow = $("activeAiLoadingRow");
  const loadingText = $("activeAiLoadingText");
  let activeLoadingMsg = "";
  if (selected) {
    const ltApi = PROVIDER_NAME_TO_API_TARGET[selected];
    const ltCli = PROVIDER_NAME_TO_CLI_TARGET[selected];
    if (ltApi && state.checkingApi?.[ltApi]) {
      activeLoadingMsg = "正在连接并加载可用模型...";
    } else if (ltApi && state.probingApiProfile?.[ltApi]) {
      activeLoadingMsg = "正在自动识别该模型支持的思考深度...";
    } else if (ltCli && state.loadingCliModels?.[ltCli]) {
      activeLoadingMsg = "正在加载可用模型与思考深度...";
    } else if (ltCli === "agy" && state.agyDaemon?.status === "starting") {
      activeLoadingMsg = state.agyDaemon?.message || "正在后台启动 Antigravity 引擎（首次较慢，请稍候）...";
    }
  }
  if (loadingRow) {
    loadingRow.classList.toggle("hidden", !activeLoadingMsg);
    if (loadingText && activeLoadingMsg) {
      loadingText.textContent = activeLoadingMsg;
    }
  }

  if (!selected) {
    modelRow?.classList.add("hidden");
    effortRow?.classList.add("hidden");
    if (hintEl) {
      hintEl.className = "status-text warn";
      hintEl.textContent = "尚未配置可用引擎，请点击下方「AI 引擎设置」填写 API Key 或登录 CLI 账号。";
      hintEl.classList.remove("hidden");
    }
    if (sumSel) sumSel.textContent = "未配置";
    return;
  }

  const apiTarget = PROVIDER_NAME_TO_API_TARGET[selected];
  if (apiTarget) {
    const spec = API_PROVIDER_SPECS[apiTarget];
    const underlyingSel = $(spec.modelEl);
    const curModel = String(underlyingSel?.value || state.config[spec.modelField] || spec.defaultModel || "").trim();
    const models = state.apiModels[apiTarget]?.length ? state.apiModels[apiTarget] : (state.presets[spec.presetKey] || []);
    modelRow?.classList.remove("hidden");
    if (apiTarget === "custom") {
      modelSel?.classList.add("hidden");
      modelSel?.closest(".fluent-select-wrap")?.classList.add("hidden");
      modelInp?.classList.remove("hidden");
      if (modelInp && modelInp.value !== curModel) modelInp.value = curModel;
    } else {
      modelInp?.classList.add("hidden");
      modelSel?.classList.remove("hidden");
      modelSel?.closest(".fluent-select-wrap")?.classList.remove("hidden");
      const opts = [...new Set([...models, curModel].filter(Boolean))].map((m) => ({ value: m, label: m }));
      if (modelSel) populateSelect(modelSel, opts, curModel);
    }

    const profile = getClientApiModelThinkingProfile(apiTarget, curModel);
    const curEff = String($(spec.effortEl)?.value || state.config[spec.effortField] || profile.default || "").trim().toLowerCase();
    if (profile.configurable && Array.isArray(profile.efforts) && profile.efforts.length > 0) {
      effortRow?.classList.remove("hidden");
      if (effortSel) {
        const validEff = profile.efforts.some((o) => o.value === curEff) ? curEff : (profile.default || profile.efforts[0].value);
        populateSelect(effortSel, profile.efforts, validEff);
      }
      if (hintEl) hintEl.classList.add("hidden");
    } else {
      effortRow?.classList.add("hidden");
      if (hintEl) {
        if (profile.fixed_label) {
          hintEl.className = "status-text";
          hintEl.textContent = `当前模型思考模式：${profile.fixed_label}`;
          hintEl.classList.remove("hidden");
        } else {
          hintEl.classList.add("hidden");
        }
      }
    }
    if (sumSel) sumSel.textContent = curModel ? `${selected} · ${curModel}` : selected;
    return;
  }

  const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[selected];
  if (cliTarget) {
    const cap = capTarget(cliTarget);
    modelInp?.classList.add("hidden");
    modelSel?.classList.remove("hidden");
    modelSel?.closest(".fluent-select-wrap")?.classList.remove("hidden");
    const hasModels = syncCliModelVisibility(cliTarget);
    if (!hasModels) {
      modelRow?.classList.add("hidden");
      effortRow?.classList.add("hidden");
      if (hintEl) {
        if (state.loadingCliModels?.[cliTarget]) {
          hintEl.classList.add("hidden");
        } else {
          hintEl.className = "status-text";
          hintEl.textContent = "已登录，点击下方「AI 引擎设置」可刷新获取可用模型与思考深度。";
          hintEl.classList.remove("hidden");
        }
      }
      if (sumSel) {
        sumSel.textContent = state.loadingCliModels?.[cliTarget] ? `${selected} · 加载中...` : selected;
      }
      return;
    }
    modelRow?.classList.remove("hidden");
    const srcModelSel = $(`cfg${cap}Model`);
    const srcEffSel = $(`cfg${cap}Effort`);
    const mOpts = Array.from(srcModelSel?.options || []).map((o) => ({ value: o.value, label: o.textContent || o.label || o.value }));
    if (modelSel) populateSelect(modelSel, mOpts, srcModelSel?.value || "");

    const effHidden = $(`row${cap}Effort`)?.classList.contains("hidden");
    if (effHidden) {
      effortRow?.classList.add("hidden");
    } else {
      effortRow?.classList.remove("hidden");
      const eOpts = Array.from(srcEffSel?.options || []).map((o) => ({ value: o.value, label: o.textContent || o.label || o.value }));
      if (effortSel) populateSelect(effortSel, eOpts, srcEffSel?.value || "");
    }
    if (hintEl) hintEl.classList.add("hidden");
    const activeLabel = srcModelSel?.options?.[srcModelSel.selectedIndex]?.textContent || state.config[`${cliTarget}_model`] || selected;
    if (sumSel) sumSel.textContent = `${selected} · ${activeLabel}`;
    return;
  }

  modelRow?.classList.add("hidden");
  effortRow?.classList.add("hidden");
  if (hintEl) hintEl.classList.add("hidden");
  if (sumSel) sumSel.textContent = selected;
}

function refreshAvailableProviderSelects({ syncConfig = false } = {}) {
  const sel = $("selectProvider");
  const prevCfgProv = state.config.ai_provider || "";
  const { available, selected } = populateProviderDropdown(
    sel,
    prevCfgProv,
    "暂无可用引擎（请先在「账号与 AI 设置」配置 API 或登录账号）"
  );

  // 同步更新签到页已渲染的手势识图引擎下拉框
  document.querySelectorAll("select[data-gesture-ai-select]").forEach((gSel) => {
    const prevVal = gSel.value || selected || prevCfgProv;
    populateProviderDropdown(gSel, prevVal, "暂无可用 AI 引擎（请先去设置配置）");
  });

  if (syncConfig && state.bootstrapped && selected && selected !== state.config.ai_provider) {
    state.config.ai_provider = selected;
    saveConfigQuiet(false).catch(() => {});
  }
  syncActiveAiSelectCard();
  updateEngineDetail();
  return available;
}

function syncAgyModels(order, groups, selectFullId, selectEffort) {
  state.agyOrder = order || [];
  state.agyGroups = groups || {};
  const { baseId: selBase, effort: embEffort } = splitAgyModelId(selectFullId);
  const prefEffort = (embEffort || selectEffort || "").toLowerCase();

  const opts = [];
  for (const bid of state.agyOrder) {
    opts.push({ value: bid, label: state.agyGroups[bid]?.label || bid });
  }
  if (selBase && !state.agyGroups[selBase]) {
    opts.push({ value: selBase, label: selBase });
  }
  // Never show an empty "默认" option: fall back to the first available Gemini model
  let targetBase = selBase;
  if (!targetBase || !opts.some((o) => o.value === targetBase)) {
    const firstGemini = opts.find(
      (o) =>
        (o.value.toLowerCase().includes("gemini") || o.label.toLowerCase().includes("gemini")) &&
        !o.value.toLowerCase().includes("orchestrator") &&
        !o.label.toLowerCase().includes("orchestrator")
    );
    targetBase = firstGemini ? firstGemini.value : (opts[0] ? opts[0].value : "");
  }
  populateSelect($("cfgAgyModel"), opts, targetBase);
  syncAgyEfforts(prefEffort);
}

function syncAgyEfforts(prefEffort = "") {
  const baseId = $("cfgAgyModel")?.value || "";
  const effSel = $("cfgAgyEffort");
  const labels = state.presets.agy_effort_labels || {};

  if (!baseId || !state.agyGroups[baseId]) {
    if (effSel) {
      populateSelect(effSel, [], "");
      effSel.disabled = true;
    }
    $("rowAgyEffort")?.classList.add("hidden");
    return;
  }
  const effortsMap = state.agyGroups[baseId].efforts || {};
  const named = Object.keys(effortsMap).filter((k) => k);
  if (named.length === 0) {
    if (effSel) {
      populateSelect(effSel, [], "");
      effSel.disabled = true;
    }
    $("rowAgyEffort")?.classList.add("hidden");
    return;
  }
  $("rowAgyEffort")?.classList.remove("hidden");
  if (effSel) {
    effSel.disabled = false;
    const opts = named.map((ef) => ({ value: ef, label: labels[ef] || ef }));
    let target = prefEffort;
    if (!named.includes(target)) {
      target = named.includes("high") ? "high" : (named.includes("medium") ? "medium" : named[0]);
    }
    populateSelect(effSel, opts, target);
  }
}

function resolveSelectedAgy() {
  const baseId = $("cfgAgyModel").value;
  const effort = ($("cfgAgyEffort").value || "").toLowerCase();
  if (!baseId) return { model: "", effort };
  const grp = state.agyGroups[baseId];
  if (grp && grp.efforts) {
    if (effort in grp.efforts) return { model: grp.efforts[effort], effort };
    if ("" in grp.efforts) return { model: grp.efforts[""], effort: "" };
    const firstKey = Object.keys(grp.efforts)[0];
    return { model: grp.efforts[firstKey] || baseId, effort: firstKey || "" };
  }
  return { model: baseId, effort };
}

function formatCodexModelLabel(modelId, rawLabel) {
  const raw = String(rawLabel || "").trim();
  if (!raw) return String(modelId || "").trim();
  return raw.replace(/^(GPT-\d+(?:\.\d+)?)-([A-Za-z][A-Za-z0-9._ -]*)$/, "$1 $2");
}

function getCodexCleanModels(models) {
  return (Array.isArray(models) ? models : []).filter((m) => m && String(m.id || "").trim());
}

function resolveCodexModelDisplayLabel(modelId) {
  const mid = String(modelId || "").trim();
  if (!mid) return "";
  const list = getCodexCleanModels(state.cliModels.codex?.length ? state.cliModels.codex : state.presets.codex_models);
  const found = list.find((m) => String(m.id || "").trim() === mid);
  return formatCodexModelLabel(mid, found?.label || mid);
}

function syncCodexEfforts(models, prefEffort, { persistIfAutoPicked = false } = {}) {
  const modelSel = $("cfgCodexModel");
  const effortSel = $("cfgCodexEffort");
  const effRow = effortSel?.closest ? effortSel.closest(".form-row") : null;
  const cleanModels = getCodexCleanModels(models);
  const mid = String(modelSel?.value || "").trim();
  const found = cleanModels.find((p) => String(p.id || "").trim() === mid) || cleanModels[0] || null;
  const allowed = [];
  for (const e of (found && Array.isArray(found.efforts) ? found.efforts : [])) {
    const ef = String(e || "").trim().toLowerCase();
    if (ef && !allowed.includes(ef)) allowed.push(ef);
  }
  if (!allowed.length) {
    effRow?.classList.add("hidden");
    if (effortSel) {
      populateSelect(effortSel, [], "");
      effortSel.value = "";
      effortSel.disabled = true;
    }
    return "";
  }
  effRow?.classList.remove("hidden");
  let target = String(prefEffort || "").trim().toLowerCase();
  const cliDefaultEff = String(state.codexDefaults?.effort || "").trim().toLowerCase();
  const modelDefaultEff = String(found?.default_effort || "").trim().toLowerCase();
  if (!target || !allowed.includes(target)) {
    if (cliDefaultEff && allowed.includes(cliDefaultEff)) {
      target = cliDefaultEff;
    } else if (modelDefaultEff && allowed.includes(modelDefaultEff)) {
      target = modelDefaultEff;
    } else if (allowed.includes("medium")) {
      target = "medium";
    } else if (allowed.includes("high")) {
      target = "high";
    } else {
      target = allowed[0];
    }
  }
  if (effortSel) {
    effortSel.disabled = false;
    const labels = state.presets.agy_effort_labels || {};
    const opts = allowed.map((ef) => ({
      value: ef,
      label: labels[ef] || ef,
    }));
    populateSelect(effortSel, opts, target);
  }
  if (persistIfAutoPicked && state.bootstrapped && !state.config.codex_effort && target) {
    state.config.codex_effort = target;
    saveConfigQuiet(false).catch(() => {});
  }
  return target;
}

function syncCodexModels(models, selectedModel, selectedEffort, { persistIfAutoPicked = false } = {}) {
  const modelSel = $("cfgCodexModel");
  const cleanModels = getCodexCleanModels(models);
  const opts = cleanModels.map((p) => ({
    value: String(p.id).trim(),
    label: formatCodexModelLabel(p.id, p.label),
  }));
  const prevModel = String(selectedModel || "").trim();
  const cliDefaultModel = String(state.codexDefaults?.model || "").trim();
  let targetModel = "";
  if (prevModel && cleanModels.some((p) => String(p.id).trim() === prevModel)) {
    targetModel = prevModel;
  } else if (cliDefaultModel && cleanModels.some((p) => String(p.id).trim() === cliDefaultModel)) {
    targetModel = cliDefaultModel;
  } else if (cleanModels.length) {
    targetModel = String(cleanModels[0].id).trim();
  }
  if (modelSel) {
    populateSelect(modelSel, opts, targetModel);
  }
  const targetEffort = syncCodexEfforts(cleanModels, selectedEffort, { persistIfAutoPicked: false });
  if (persistIfAutoPicked && state.bootstrapped) {
    const needSaveModel = !String(state.config.codex_model || "").trim() && !!targetModel;
    const needSaveEffort = !String(state.config.codex_effort || "").trim() && !!targetEffort;
    if (needSaveModel || needSaveEffort) {
      if (needSaveModel) state.config.codex_model = targetModel;
      if (needSaveEffort) state.config.codex_effort = targetEffort;
      saveConfigQuiet(false).catch(() => {});
    }
  }
  return { model: targetModel, effort: targetEffort };
}

function syncPresetCli(modelSel, effortSel, presets, selectedModel, selectedEffort, defaultLabel) {
  const opts = presets.map((p) => ({ value: p.id, label: p.label }));
  if (selectedModel && !presets.some((p) => p.id === selectedModel)) {
    opts.push({ value: selectedModel, label: selectedModel });
  }
  populateSelect(modelSel, opts, selectedModel || "");
  syncPresetCliEffort(modelSel, effortSel, presets, selectedEffort, defaultLabel);
}

function syncPresetCliEffort(modelSel, effortSel, presets, prefEffort, defaultLabel) {
  const mid = modelSel?.value || "";
  const found = (presets || []).find((p) => p.id === mid) || (presets || [])[0];
  const allowed = ((found && found.efforts) || []).filter((e) => e !== null && e !== undefined);
  const realNonEmpty = allowed.filter((e) => String(e).trim());
  const effRow = effortSel?.closest ? effortSel.closest(".form-row") : null;
  if (realNonEmpty.length === 0) {
    effRow?.classList.add("hidden");
    if (effortSel) {
      populateSelect(effortSel, [], "");
      effortSel.value = "";
      effortSel.disabled = true;
    }
    return;
  }
  effRow?.classList.remove("hidden");
  if (effortSel) {
    effortSel.disabled = false;
    const labels = state.presets.agy_effort_labels || {};
    const opts = allowed.map((ef) => ({
      value: ef,
      label: ef === "" ? defaultLabel : (labels[ef] || ef),
    }));
    const target = allowed.includes(prefEffort) ? prefEffort : allowed[0];
    populateSelect(effortSel, opts, target);
  }
}

function updateAiCardHeaders() {
  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    const el = $(spec.summaryEl);
    if (el) {
      el.textContent = state.config[spec.modelField] || spec.defaultModel;
    }
  }
  if ($("summaryAgy")) {
    $("summaryAgy").textContent = state.config.agy_model || (state.agyOrder[0] || "Gemini");
  }
  if ($("summaryClaude")) {
    $("summaryClaude").textContent = state.config.claude_model || "默认模型";
  }
  if ($("summaryCodex")) {
    $("summaryCodex").textContent = resolveCodexModelDisplayLabel(state.config.codex_model) || "未获取";
  }
}

function updateEngineDetail() {
  const avail = getAvailableProviders();
  const selVal = $("selectProvider")?.value || "";
  const p = selVal && avail.includes(selVal)
    ? selVal
    : (avail.includes(state.config.ai_provider) ? state.config.ai_provider : (avail[0] || ""));
  const lbl = $("engineDetailLabel");
  if (!p) {
    lbl.textContent = "请前往「账号与 AI 设置」填写 API Key 或登录 CLI 账号";
    updateAiCardHeaders();
    return;
  }
  const apiTarget = PROVIDER_NAME_TO_API_TARGET[p];
  if (apiTarget) {
    const spec = API_PROVIDER_SPECS[apiTarget];
    const m = state.config[spec.modelField] || spec.defaultModel;
    const prof = getClientApiModelThinkingProfile(apiTarget, m);
    let efText = "不支持调节";
    if (prof.supported) {
      if (!prof.configurable) {
        efText = prof.fixed_label || "固定开启思考";
      } else {
        const rawEff = String(state.config[spec.effortField] || "").trim().toLowerCase();
        const efforts = Array.isArray(prof.efforts) ? prof.efforts : [];
        const matched = efforts.find((o) => o.value === rawEff)
          || efforts.find((o) => o.value === prof.default)
          || efforts[0];
        efText = matched ? (matched.label || formatEffortDisplay(matched.value)) : formatEffortDisplay(rawEff || prof.default);
      }
    }
    lbl.textContent = `模型: ${m} | 思考深度: ${efText}`;
  } else if (p === "Antigravity (Gemini)") {
    const mid = state.config.agy_model || (state.agyOrder[0] || "未获取");
    lbl.textContent = `模型: ${mid} | 思考深度: ${formatEffortDisplay(state.config.agy_effort) || "未获取"}`;
  } else if (p === "Claude Code (Claude)") {
    lbl.textContent = `模型: ${state.config.claude_model || "未获取"} | 思考深度: ${formatEffortDisplay(state.config.claude_effort) || "未获取"}`;
  } else if (p === "Codex (ChatGPT)") {
    const codexLbl = resolveCodexModelDisplayLabel(state.config.codex_model) || "未获取";
    lbl.textContent = `模型: ${codexLbl} | 思考深度: ${formatEffortDisplay(state.config.codex_effort) || "未获取"}`;
  } else {
    lbl.textContent = "使用默认配置";
  }
  updateAiCardHeaders();
}

function capTarget(target) {
  return target ? target[0].toUpperCase() + target.slice(1) : "";
}

function syncCustomPathRows() {
  for (const t of ["agy", "claude", "codex"]) {
    const cap = capTarget(t);
    const src = $(`cfg${cap}Source`)?.value || "auto";
    $(`row${cap}CustomPath`)?.classList.toggle("hidden", src !== "custom");
  }
}

/* ==================== 学习通多账号管理 ==================== */

function setAccountNotice(text, level = "") {
  const el = $("accountSwitchNotice");
  if (!el) return;
  if (!text) {
    el.classList.add("hidden");
    el.textContent = "";
    el.className = "status-text hidden";
    return;
  }
  el.textContent = text;
  el.className = `status-text ${level}`.trim();
  el.classList.remove("hidden");
}

function cancelAccountAuthErrorTimers() {
  if (state.authErrorRevealTimer) {
    clearTimeout(state.authErrorRevealTimer);
    state.authErrorRevealTimer = null;
  }
  if (state.authErrorFocusTimer) {
    clearTimeout(state.authErrorFocusTimer);
    state.authErrorFocusTimer = null;
  }
}

function showAccountAddAuthError(text = "密码/账号错误") {
  const el = $("accountAddAuthError");
  if (!el) return;
  el.textContent = text || "密码/账号错误";
  el.classList.remove("hidden");
}

function clearAccountAddAuthError() {
  const el = $("accountAddAuthError");
  if (!el) return;
  el.textContent = "";
  el.classList.add("hidden");
}

function collapseAccountAddCard() {
  const card = $("accountAddCard");
  if (!card) return;
  card.classList.add("collapsed");
  const toggleBtn = card.querySelector("[data-ai-toggle]");
  if (toggleBtn) {
    toggleBtn.setAttribute("aria-expanded", "false");
    const body = $(toggleBtn.getAttribute("aria-controls") || "");
    if (body) body.inert = true;
  }
}

function expandAccountAddCard({
  username,
  password,
  remark,
  focusField = "user",
  autoFocus = true,
  scrollIntoView = true,
} = {}) {
  const card = $("accountAddCard");
  if (!card) return;
  if (card.classList.contains("collapsed")) {
    card.classList.remove("collapsed");
    const toggleBtn = card.querySelector("[data-ai-toggle]");
    if (toggleBtn) {
      toggleBtn.setAttribute("aria-expanded", "true");
      const body = $(toggleBtn.getAttribute("aria-controls") || "");
      if (body) body.inert = false;
    }
  }
  if (username !== undefined && $("cfgAccUser")) $("cfgAccUser").value = username;
  if (password !== undefined && $("cfgAccPass")) $("cfgAccPass").value = password;
  if (remark !== undefined && $("cfgAccRemark")) $("cfgAccRemark").value = remark;
  if (scrollIntoView) {
    card.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }
  if (autoFocus) {
    setTimeout(() => {
      try {
        const targetEl = focusField === "pass" ? $("cfgAccPass") : $("cfgAccUser");
        if (targetEl) {
          targetEl.focus();
          if (focusField === "pass" && typeof targetEl.setSelectionRange === "function") {
            const len = String(targetEl.value || "").length;
            targetEl.setSelectionRange(len, len);
          }
          if (typeof ensureFocusedInputAboveKeyboard === "function") {
            ensureFocusedInputAboveKeyboard(targetEl);
          }
        }
      } catch (_) {}
    }, 180);
  }
}

async function probeAccountStatusQuiet() {
  if (state.accountSwitching) return;
  const now = Date.now();
  if (now - (state.lastAccountProbeAt || 0) < 1500) return;
  state.lastAccountProbeAt = now;
  try {
    const res = await api("/api/accounts/probe", "POST", {});
    if (res && res.ok) {
      state.activeAccount = res.active_username || "";
      state.accountLoggedIn = Boolean(res.logged_in || res.active_username);
      state.activeAccountUid = res.uid || "";
      state.activeAccountName = res.display_name || "";
      if (state.activeAccount) {
        state.config.last_login_username = state.activeAccount;
      }
      renderSavedAccounts();
    }
  } catch (_) {}
}

function startAccountAuthErrorRevealSequence() {
  const err = state.pendingAccountAuthError;
  if (!err) return;
  if (Date.now() - (err.at || 0) > 15000) {
    state.pendingAccountAuthError = null;
    return;
  }
  cancelAccountAuthErrorTimers();
  state.pendingAccountAuthError = null;

  closeAiSettingsSubView(false);
  // 先保持卡片收起并回到设置页最顶部展示 0.5 秒，避免抢在页面切换前弹出键盘
  collapseAccountAddCard();
  if (err.username !== undefined && $("cfgAccUser")) $("cfgAccUser").value = err.username;
  if (err.password !== undefined && $("cfgAccPass")) $("cfgAccPass").value = err.password;
  if (err.remark !== undefined && $("cfgAccRemark")) $("cfgAccRemark").value = err.remark;
  showAccountAddAuthError("密码/账号错误");
  setAccountNotice(err.message || "密码/账号错误", "warn");

  const scrollSettingsToTop = () => {
    try {
      const tc = document.querySelector("#tab-settings .tab-content") || document.querySelector(".tab-content");
      if (tc) tc.scrollTop = 0;
      window.scrollTo(0, 0);
    } catch (_) {}
  };
  scrollSettingsToTop();

  // 0.5 秒后平滑展开「添加新账号」并滚至密码框，待展开动画接近完成后再聚焦弹键盘
  state.authErrorRevealTimer = setTimeout(() => {
    state.authErrorRevealTimer = null;
    expandAccountAddCard({
      username: err.username,
      password: err.password,
      remark: err.remark,
      focusField: "pass",
      autoFocus: false,
      scrollIntoView: true,
    });
    showAccountAddAuthError("密码/账号错误");
    state.authErrorFocusTimer = setTimeout(() => {
      state.authErrorFocusTimer = null;
      const passEl = $("cfgAccPass");
      if (passEl && !$("accountAddCard")?.classList.contains("collapsed")) {
        try {
          passEl.focus();
          if (typeof passEl.setSelectionRange === "function") {
            const len = String(passEl.value || "").length;
            passEl.setSelectionRange(len, len);
          }
          if (typeof ensureFocusedInputAboveKeyboard === "function") {
            ensureFocusedInputAboveKeyboard(passEl);
          }
        } catch (_) {}
      }
    }, 260);
  }, 500);
}

window.__neoOnSettingsTabShown = () => {
  const err = state.pendingAccountAuthError;
  if (err && Date.now() - (err.at || 0) < 15000) {
    startAccountAuthErrorRevealSequence();
    return;
  }
  state.pendingAccountAuthError = null;
  probeAccountStatusQuiet();
};

function renderSavedAccounts() {
  const badge = $("activeAccountBadge");
  if (badge) {
    if (state.accountSwitching) {
      badge.textContent = "切换账号中...";
      badge.className = "acc-status-pill";
    } else if (state.activeAccount) {
      badge.textContent = `已登录: ${state.activeAccount}`;
      badge.className = "acc-status-pill logged-in";
    } else if (state.accountLoggedIn) {
      badge.textContent = state.activeAccountName
        ? `已登录: ${state.activeAccountName}`
        : (state.activeAccountUid ? `已登录 (UID:${state.activeAccountUid})` : "已登录");
      badge.className = "acc-status-pill logged-in";
    } else {
      badge.textContent = "未登录";
      badge.className = "acc-status-pill";
    }
  }

  const listEl = $("accountList");
  if (!listEl) return;
  const accounts = state.config.saved_accounts || [];
  const lastUser = state.config.last_login_username || "";
  const addSummaryText = $("summaryAccountAddText");
  const addText = accounts.length ? `已保存 ${accounts.length} 个` : "点击展开填写";
  if (addSummaryText) {
    addSummaryText.textContent = addText;
  } else {
    const addSummary = $("summaryAccountAdd");
    if (addSummary) addSummary.textContent = `+ ${addText}`;
  }
  listEl.innerHTML = "";

  if (!accounts.length) {
    const empty = document.createElement("div");
    empty.className = "account-empty";
    empty.textContent = "暂无账号";
    empty.setAttribute("role", "button");
    empty.tabIndex = 0;
    empty.title = "点击展开添加新账号";
    const openAddAccountCard = () => expandAccountAddCard();
    empty.addEventListener("click", openAddAccountCard);
    empty.addEventListener("keydown", (ev) => {
      if (ev.key === "Enter" || ev.key === " ") {
        ev.preventDefault();
        openAddAccountCard();
      }
    });
    listEl.appendChild(empty);
    return;
  }

  for (const acc of accounts) {
    const u = (acc.username || "").trim();
    if (!u) continue;
    const isActive = !!state.activeAccount && state.activeAccount === u;
    const isLast = !isActive && !!lastUser && lastUser === u;

    const item = document.createElement("div");
    item.className = `account-item${isActive ? " active" : ""}`;
    item.title = isActive ? "当前已登录该账号" : `点击自动退出当前账号并登录 ${u}`;

    const info = document.createElement("div");
    info.className = "account-info";

    const nameRow = document.createElement("div");
    nameRow.className = "account-name-row";

    const userSpan = document.createElement("span");
    userSpan.className = "account-user";
    userSpan.textContent = u;
    nameRow.appendChild(userSpan);

    if (isLast) {
      const tag = document.createElement("span");
      tag.className = "account-tag last";
      tag.textContent = "上次登录";
      nameRow.appendChild(tag);
    }
    info.appendChild(nameRow);

    if (acc.remark) {
      const rem = document.createElement("div");
      rem.className = "account-remark";
      rem.textContent = acc.remark;
      info.appendChild(rem);
    }

    const actions = document.createElement("div");
    actions.className = "account-actions";

    const btnSwitch = document.createElement("button");
    btnSwitch.type = "button";
    btnSwitch.className = `btn btn-xs ${isActive ? "" : "btn-primary"}`;
    btnSwitch.textContent = isActive ? "当前登录" : "切换登录";
    btnSwitch.disabled = state.accountSwitching;
    btnSwitch.onclick = (ev) => {
      ev.stopPropagation();
      handleSwitchAccount(u);
    };

    const btnDel = document.createElement("button");
    btnDel.type = "button";
    btnDel.className = "btn btn-xs";
    btnDel.title = "删除该账号记录";
    btnDel.textContent = "删除";
    btnDel.disabled = state.accountSwitching;
    btnDel.onclick = async (ev) => {
      ev.stopPropagation();
      try {
        const res = await api("/api/accounts/delete", "POST", { username: u });
        state.config = res.config;
        renderSavedAccounts();
        showToast(`已删除账号 ${u}`);
      } catch (e) {
        showToast(e.message);
      }
    };

    actions.appendChild(btnSwitch);
    actions.appendChild(btnDel);

    item.appendChild(info);
    item.appendChild(actions);
    item.onclick = () => {
      if (!state.accountSwitching) handleSwitchAccount(u);
    };
    listEl.appendChild(item);
  }
}

async function handleSwitchAccount(username) {
  try {
    const res = await api("/api/accounts/switch", "POST", { username });
    if (res.already_logged_in) {
      setAccountNotice(res.message, "warn");
      showToast(res.message);
      return;
    }
    state.accountSwitching = true;
    setAccountNotice(res.message || `正在切换至账号 ${username}...`, "");
    renderSavedAccounts();
    showToast(res.message || `正在切换至账号 ${username}`);
  } catch (e) {
    setAccountNotice(e.message, "warn");
    showToast(e.message);
  }
}

function handleAccountStateEvent(d) {
  if (!d) return;
  const prevAcc = state.activeAccount || "";
  state.activeAccount = d.active_username || "";
  state.accountLoggedIn = Boolean(d.logged_in || d.active_username);
  state.activeAccountUid = d.uid || "";
  state.activeAccountName = d.display_name || "";
  if (state.activeAccount && state.activeAccount !== prevAcc) {
    state.signSignedIds = {};
  }
  state.accountSwitching = !!d.switching;
  if (state.activeAccount) {
    state.config.last_login_username = state.activeAccount;
  }
  if (d.logged_in && !d.switching) {
    state.pendingNewAccountLogin = null;
    state.pendingAccountAuthError = null;
    cancelAccountAuthErrorTimers();
    clearAccountAddAuthError();
  }
  if (d.auth_error) {
    const pendingNew = state.pendingNewAccountLogin;
    const u = String(d.failed_username || pendingNew?.username || "").trim();
    const p = d.failed_password !== undefined && d.failed_password !== ""
      ? String(d.failed_password)
      : String(pendingNew?.password || "");
    const r = d.failed_remark !== undefined && d.failed_remark !== ""
      ? String(d.failed_remark)
      : String(pendingNew?.remark || "");
    const msg = d.error || "密码/账号错误";
    if (pendingNew && u && pendingNew.username === u) {
      state.pendingNewAccountLogin = null;
      api("/api/accounts/delete", "POST", { username: u })
        .then((res) => {
          if (res?.config) {
            state.config = res.config;
            renderSavedAccounts();
          }
        })
        .catch(() => {});
    }
    state.pendingAccountAuthError = { username: u, password: p, remark: r, message: msg, at: Date.now() };
    setAccountNotice(msg, "warn");
    showToast(msg);
    const isAndroidHost = Boolean(
      window.AndroidAppUpdateBridge || window.AndroidDebugLogBridge || window.AndroidSubViewBridge
    );
    if (isAndroidHost && window.__neoAndroidPanelInteractive !== true) {
      // Android 当前不在设置页时，等待原生切换完成并触发 window.__neoOnSettingsTabShown() 后再执行分步动画，防止键盘提前弹出
      renderSavedAccounts();
      return;
    }
    const settingsBtn = document.querySelector('.tab-btn[data-tab="settings"]');
    if (settingsBtn && !settingsBtn.classList.contains("active")) {
      settingsBtn.click();
    } else {
      startAccountAuthErrorRevealSequence();
    }
  } else if (d.error) {
    setAccountNotice(d.error, "warn");
    showToast(d.error);
  } else if (d.notice) {
    setAccountNotice(d.notice, d.logged_in && !d.switching ? "ok" : "");
    if (!d.switching) showToast(d.notice);
  }
  renderSavedAccounts();
}

/* ==================== 配置采集与应用 ==================== */

function collectConfigFromForm() {
  const agy = resolveSelectedAgy();
  const selProv = ($("selectProvider")?.value || "").trim();
  const agyRowVisible = !$("rowAgyModel")?.classList.contains("hidden") && state.agyOrder.length > 0;
  const claudeRowVisible = !$("rowClaudeModel")?.classList.contains("hidden") && (state.cliModels.claude || []).length > 0;
  const codexRowVisible = !$("rowCodexModel")?.classList.contains("hidden") && (state.cliModels.codex || []).length > 0;
  const next = {
    ...state.config,
    ai_provider: selProv || state.config.ai_provider || "DeepSeek API",
    auto_login: true,
    agy_source: $("cfgAgySource").value || "auto",
    agy_path: $("cfgAgyPath").value.trim() || "agy",
    agy_model: agyRowVisible ? agy.model : (state.config.agy_model || ""),
    agy_effort: agyRowVisible ? ($("rowAgyEffort")?.classList.contains("hidden") ? "" : agy.effort) : (state.config.agy_effort || ""),
    claude_source: $("cfgClaudeSource").value || "auto",
    claude_path: $("cfgClaudePath").value.trim() || "claude",
    claude_model: claudeRowVisible ? $("cfgClaudeModel").value : (state.config.claude_model || ""),
    claude_effort: claudeRowVisible ? ($("rowClaudeEffort")?.classList.contains("hidden") ? "" : $("cfgClaudeEffort").value) : (state.config.claude_effort || ""),
    codex_source: $("cfgCodexSource").value || "auto",
    codex_path: $("cfgCodexPath").value.trim() || "codex",
    codex_model: codexRowVisible ? $("cfgCodexModel").value : (state.config.codex_model || ""),
    codex_effort: codexRowVisible ? ($("rowCodexEffort")?.classList.contains("hidden") ? "" : $("cfgCodexEffort").value) : (state.config.codex_effort || ""),
  };
  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    if (spec.baseUrlField && spec.baseUrlEl) {
      next[spec.baseUrlField] = ($(spec.baseUrlEl)?.value || "").trim();
    }
    if (spec.regionField && spec.regionEl) {
      next[spec.regionField] = ($(spec.regionEl)?.value || spec.defaultRegion || "cn").trim().toLowerCase();
    }
    next[spec.keyField] = ($(spec.keyEl)?.value || "").trim();
    next[spec.modelField] = ($(spec.modelEl)?.value || "").trim() || spec.defaultModel;
    const effHidden = spec.effortRowEl ? $(spec.effortRowEl)?.classList.contains("hidden") : false;
    next[spec.effortField] = effHidden ? "" : ($(spec.effortEl)?.value || "");
    if (spec.visionField && spec.visionEl) {
      next[spec.visionField] = Boolean($(spec.visionEl)?.checked);
    }
  }
  // These settings have independent save endpoints; stale AI forms must not
  // overwrite a wallpaper or material selected while a request was in flight.
  for (const key of Object.keys(next)) {
    if (
      key === "ui_material" ||
      key.startsWith("wallpaper_") ||
      key.startsWith("browser_zoom_") ||
      key.startsWith("browser_viewport_")
    ) {
      delete next[key];
    }
  }
  return next;
}

function applyConfigToUi(cfg) {
  state.config = cfg;
  applyAppearanceConfig(cfg);

  const apiEffOpts = state.presets.api_efforts || state.presets.deepseek_efforts || [];
  const defaultEff = apiEffOpts.some((o) => o.value === "medium")
    ? "medium"
    : (apiEffOpts[0]?.value || "none");

  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    if (spec.baseUrlField && spec.baseUrlEl && $(spec.baseUrlEl)) {
      $(spec.baseUrlEl).value = cfg[spec.baseUrlField] || "";
    }
    if (spec.regionField && spec.regionEl && $(spec.regionEl)) {
      $(spec.regionEl).value = cfg[spec.regionField] || spec.defaultRegion || "cn";
    }
    if ($(spec.keyEl)) $(spec.keyEl).value = cfg[spec.keyField] || "";
    if (spec.visionField && spec.visionEl && $(spec.visionEl)) {
      $(spec.visionEl).checked = cfg[spec.visionField] !== false;
    }
    const liveModels = state.apiModels[t] || [];
    const presetModels = state.presets[spec.presetKey] || [];
    const selectedModel = cfg[spec.modelField] || spec.defaultModel;
    populateApiModelSelect(
      t,
      liveModels.length ? liveModels : presetModels,
      selectedModel
    );
    syncApiEffortUi(t, selectedModel, cfg[spec.effortField] || "");
  }

  $("cfgAgySource").value = cfg.agy_source || "auto";
  $("cfgAgyPath").value = cfg.agy_path || "agy";
  const agyOrder = state.agyOrder.length ? state.agyOrder : (state.presets.agy_order || []);
  const agyGroups = Object.keys(state.agyGroups || {}).length ? state.agyGroups : (state.presets.agy_groups || {});
  state.cliModels.agy = { order: agyOrder, groups: agyGroups };
  syncAgyModels(agyOrder, agyGroups, cfg.agy_model || "", cfg.agy_effort || "");
  syncCliModelVisibility("agy");

  $("cfgClaudeSource").value = cfg.claude_source || "auto";
  $("cfgClaudePath").value = cfg.claude_path || "claude";
  const claudeList = Array.isArray(state.cliModels.claude) && state.cliModels.claude.length
    ? state.cliModels.claude
    : (state.presets.claude_models || []);
  state.cliModels.claude = claudeList;
  syncPresetCli(
    $("cfgClaudeModel"),
    $("cfgClaudeEffort"),
    claudeList,
    cfg.claude_model || "",
    cfg.claude_effort || "",
    "默认（跟随 claude 设置）"
  );
  syncCliModelVisibility("claude");

  $("cfgCodexSource").value = cfg.codex_source || "auto";
  $("cfgCodexPath").value = cfg.codex_path || "codex";
  const codexList = getCodexCleanModels(
    Array.isArray(state.cliModels.codex) && state.cliModels.codex.length
      ? state.cliModels.codex
      : (state.presets.codex_models || [])
  );
  state.cliModels.codex = codexList;
  syncCodexModels(codexList, cfg.codex_model || "", cfg.codex_effort || "", { persistIfAutoPicked: true });
  syncCliModelVisibility("codex");

  syncCustomPathRows();
  renderSavedAccounts();
  refreshAvailableProviderSelects({ syncConfig: false });
}

function syncUninstallButtons() {
  $("btnUninstallAgy").disabled = !state.portableClis.agy;
  $("btnUninstallClaude").disabled = !state.portableClis.claude;
  $("btnUninstallCodex").disabled = !state.portableClis.codex;
}

function setCliCheckButtonsBusy(target, busy, labelText = null) {
  const btns = Array.from(document.querySelectorAll(`[data-cli-check="${target}"]`));
  for (const b of btns) {
    if (!b) continue;
    b.disabled = busy;
    b.classList.toggle("btn-checking", busy);
    b.textContent = busy ? (labelText || "检测中...") : "检测状态";
  }
}

function updateCliStatusLabel(target, ok, message) {
  if (state.cliAuthHints && target) {
    state.cliAuthHints[target] = { logged_in: !!ok, message: message || "" };
  }
  const elMap = { agy: "statusAgy", claude: "statusClaude", codex: "statusCodex" };
  const el = $(elMap[target]);
  if (el) {
    el.className = `status-text ${ok ? "ok" : "warn"}`;
    el.textContent = message;
  }
  if (typeof onboardingState !== "undefined") {
    onboardingState.cliStatus[target] = { ok: !!ok, message: message || "" };
    const obEl = $(`obCliStatus_${target}`);
    if (obEl) {
      obEl.className = `status-text ${ok ? "ok" : "warn"}`;
      obEl.textContent = message || (ok ? "已登录授权" : "未登录授权");
    }
  }
  syncCliModelVisibility(target);
  refreshAvailableProviderSelects({ syncConfig: true });
}

function showAuthAlreadyLoggedView(target) {
  state.authTarget = target;
  state.authLastUrl = "";
  $("authTitle").textContent = `${target} 账号登录授权`;
  if ($("btnAuthClose")) $("btnAuthClose").textContent = "关闭";
  $("authAlreadyLoggedBox")?.classList.remove("hidden");
  $("authFlowBox")?.classList.add("hidden");
  const summaryEl = $("authLoggedSummary");
  if (summaryEl) {
    summaryEl.textContent = "当前已登录";
  }
  openAuthModal();
}

async function startCliAuth(target, forceReauth = false) {
  const hint = state.cliAuthHints?.[target];
  if (!forceReauth && hint && hint.logged_in) {
    showAuthAlreadyLoggedView(target, hint.message);
    return;
  }

  state.authTarget = target;
  state.authLastUrl = "";
  if (forceReauth && state.cliAuthHints && state.cliAuthHints[target]) {
    state.cliAuthHints[target] = { logged_in: false, message: "" };
  }
  $("authTitle").textContent = forceReauth ? `${target} 切换账号授权` : `${target} 账号登录授权`;
  if ($("btnAuthClose")) $("btnAuthClose").textContent = "取消";
  $("authAlreadyLoggedBox")?.classList.add("hidden");
  $("authFlowBox")?.classList.remove("hidden");
  $("authSpinner").classList.remove("hidden");
  $("authStageText").textContent = forceReauth
    ? "正在退出旧账号并跳转浏览器重新授权..."
    : "正在启动登录流程，即将跳转浏览器...";
  $("authFallbackRow").classList.add("hidden");
  $("authLogBox").textContent = "";
  openAuthModal();
  try {
    const cap = capTarget(target);
    const pathKey = `${target}_path`;
    const sourceKey = `${target}_source`;
    const pathVal = $(`cfg${cap}Path`)?.value.trim() || target;
    const sourceVal = $(`cfg${cap}Source`)?.value || "auto";
    const res = await api("/api/cli/auth/start", "POST", {
      target,
      [pathKey]: pathVal,
      [sourceKey]: sourceVal,
      force_reauth: !!forceReauth,
    });
    if (!forceReauth && res.already_logged_in) {
      if (state.cliAuthHints && target) {
        state.cliAuthHints[target] = { logged_in: true, message: res.message || "当前已登录账号" };
      }
      showAuthAlreadyLoggedView(target, res.message);
      return;
    }
    if (!forceReauth && res.message && res.message.includes("已完成账号授权")) {
      closeAuthModal();
      updateCliStatusLabel(target, true, res.message);
      refreshCliModels(target, { silent: true }).catch(() => {});
      showToast(res.message);
    }
  } catch (e) {
    $("authSpinner").classList.add("hidden");
    $("authStageText").textContent = e.message;
  }
}

async function checkCliStatus(target) {
  if (state.checkingCli[target]) {
    return null;
  }
  state.checkingCli[target] = true;
  setCliCheckButtonsBusy(target, true, "检测中...");

  const elMap = { agy: "statusAgy", claude: "statusClaude", codex: "statusCodex" };
  const el = $(elMap[target]);
  if (el) {
    el.className = "status-text";
    el.textContent = "正在检测状态...";
  }

  const ac = new AbortController();
  const timeoutId = setTimeout(() => ac.abort(), CLI_CHECK_TIMEOUT_MS);

  const cap = capTarget(target);
  const pathKey = `${target}_path`;
  const sourceKey = `${target}_source`;
  const pathVal = $(`cfg${cap}Path`)?.value.trim() || target;
  const sourceVal = $(`cfg${cap}Source`)?.value || "auto";

  try {
    const res = await api(
      "/api/cli/status",
      "POST",
      { target, [pathKey]: pathVal, [sourceKey]: sourceVal },
      ac.signal
    );
    const st = res.status;
    state.portableClis[target] = !!st.portable;
    syncUninstallButtons();
    updateCliStatusLabel(target, !!st.ok, st.message);
    if (st.ok && !state.cliModelsLoaded[target]) {
      refreshCliModels(target, { silent: true }).catch(() => {});
    }
    return st;
  } catch (e) {
    if (e.name === "AbortError") {
      updateCliStatusLabel(target, false, "检测超时，请重新检测");
      showToast(`${target} 检测超时，请重新检测`);
    } else {
      updateCliStatusLabel(target, false, `检测失败: ${e.message}`);
    }
    return null;
  } finally {
    clearTimeout(timeoutId);
    state.checkingCli[target] = false;
    setCliCheckButtonsBusy(target, false);
  }
}

function pickPreferredApiModel(target, models, currentModel = "", preferFlash = true) {
  const spec = API_PROVIDER_SPECS[target] || API_PROVIDER_SPECS.deepseek;
  const clean = (models || []).map((m) => String(m || "").trim()).filter(Boolean);
  const cur = String(currentModel || "").trim();
  if (!clean.length) return cur || spec.defaultModel;
  if (preferFlash) {
    if (target === "deepseek") {
      const exact = clean.find((m) => m.toLowerCase() === "deepseek-flash");
      if (exact) return exact;
    }
    const anyFlash = clean.find((m) => m.toLowerCase().includes("flash"));
    if (anyFlash) return anyFlash;
  }
  if (cur && clean.includes(cur)) return cur;
  if (clean.includes(spec.defaultModel)) return spec.defaultModel;
  const fallbackFlash = clean.find((m) => m.toLowerCase().includes("flash"));
  if (fallbackFlash) return fallbackFlash;
  return clean[0];
}

function updateApiStatusLabel(target, ok, message) {
  const spec = API_PROVIDER_SPECS[target];
  if (!spec) return;
  const el = $(spec.statusEl);
  if (!el) return;
  if (ok === null) {
    el.className = "status-text";
  } else {
    el.className = `status-text ${ok ? "ok" : "warn"}`;
  }
  el.textContent = message;
}

async function checkApiProviderStatus(target, { preferFlash = false, silent = false } = {}) {
  const spec = API_PROVIDER_SPECS[target];
  if (!spec) return null;
  const key = ($(spec.keyEl)?.value || "").trim();
  const baseUrl = spec.baseUrlEl ? ($(spec.baseUrlEl)?.value || "").trim() : "";
  const regionVal = spec.regionEl
    ? ($(spec.regionEl)?.value || state.config?.[spec.regionField] || spec.defaultRegion || "cn").trim().toLowerCase()
    : "";
  if (target === "custom" && !baseUrl) {
    state.lastCheckedApiKey[target] = "";
    updateApiStatusLabel(target, false, "请先填写自定义 API 地址（Base URL，例如 https://api.openai.com/v1）");
    refreshAvailableProviderSelects({ syncConfig: false });
    return null;
  }
  if (!key) {
    state.lastCheckedApiKey[target] = "";
    updateApiStatusLabel(target, false, "未填写 API Key（输入后将自动检测连接并拉取可用模型）");
    refreshAvailableProviderSelects({ syncConfig: false });
    return null;
  }
  if (state.checkingApi[target]) return null;
  state.checkingApi[target] = true;
  syncActiveAiSelectCard();

  const btnCheck = $(spec.checkBtn);
  const btnRefresh = $(spec.refreshBtn);
  if (btnCheck) {
    btnCheck.disabled = true;
    btnCheck.classList.add("btn-checking");
    btnCheck.textContent = "检测连接中...";
  }
  if (btnRefresh) {
    btnRefresh.disabled = true;
    btnRefresh.textContent = "刷新中...";
  }
  updateApiStatusLabel(target, null, `正在检测 ${spec.displayName} 连接并拉取可用模型...`);

  const ac = new AbortController();
  const timeoutId = setTimeout(() => ac.abort(), CLI_CHECK_TIMEOUT_MS);

  try {
    const statusPayload = {
      target,
      api_key: key,
      base_url: baseUrl || undefined,
      region: regionVal || undefined,
      model: ($(spec.modelEl)?.value || "").trim() || state.config[spec.modelField] || "",
      // 始终要求后端强制刷新：检测 / 刷新按钮都应拉取最新模型列表与思考深度
      force_refresh: true,
    };
    if (spec.regionField && regionVal) {
      statusPayload[spec.regionField] = regionVal;
    }
    const res = await api(
      "/api/provider/status",
      "POST",
      statusPayload,
      ac.signal
    );
    const st = res.status || {};
    if (st.ok && Array.isArray(st.models) && st.models.length) {
      state.lastCheckedApiKey[target] = key;
      const liveModels = st.models;
      state.apiModels[target] = liveModels;
      if (st.model_profiles && typeof st.model_profiles === "object") {
        state.apiModelProfiles[target] = {
          ...(state.apiModelProfiles[target] || {}),
          ...st.model_profiles,
        };
      }
      const curVal = $(spec.modelEl)?.value || state.config[spec.modelField] || "";
      const nextModel = pickPreferredApiModel(
        target,
        liveModels,
        curVal,
        preferFlash && spec.preferFlashOnCheck
      );
      populateApiModelSelect(target, liveModels, nextModel);
      syncApiEffortUi(target, nextModel, $(spec.effortEl)?.value || state.config[spec.effortField] || "");

      const switchedToFlash = preferFlash && spec.preferFlashOnCheck && nextModel.toLowerCase().includes("flash");
      const msg = switchedToFlash
        ? `连接正常 · 已拉取 ${liveModels.length} 个模型（已优先选用 ${nextModel}）`
        : (st.message || `连接正常 · 已拉取 ${liveModels.length} 个可用模型`);
      updateApiStatusLabel(target, true, msg);

      if (nextModel !== state.config[spec.modelField] || key !== state.config[spec.keyField]) {
        await saveConfigQuiet(false);
      } else {
        refreshAvailableProviderSelects({ syncConfig: true });
      }
      // 拉取到新模型后：强制刷新当前模型的思考深度 profile，并同步主界面「当前活跃模型」卡片与下拉框
      probeApiModelThinkingProfile(target, nextModel, { forceRefresh: true }).catch(() => {});
      syncActiveAiSelectCard();
      enhanceFluentSelects();
      updateEngineDetail();
      if (!silent) showToast(msg);
      return st;
    }

    const errMsg = st.message || `${spec.displayName} 连接失败`;
    updateApiStatusLabel(target, false, errMsg);
    if (!silent) showToast(errMsg);
    return st;
  } catch (e) {
    const msg = e.name === "AbortError"
      ? `${spec.displayName} 检测超时，请检查网络或代理`
      : `检测失败: ${e.message}`;
    updateApiStatusLabel(target, false, msg);
    if (!silent) showToast(msg);
    return null;
  } finally {
    clearTimeout(timeoutId);
    state.checkingApi[target] = false;
    syncActiveAiSelectCard();
    if (btnCheck) {
      btnCheck.disabled = false;
      btnCheck.classList.remove("btn-checking");
      btnCheck.textContent = "检测连接并拉取模型";
    }
    if (btnRefresh) {
      btnRefresh.disabled = false;
      btnRefresh.textContent = "刷新";
    }
  }
}

function scheduleApiAutoCheck(target, delayMs = 700) {
  const spec = API_PROVIDER_SPECS[target];
  if (!spec) return;
  clearTimeout(state.apiAutoCheckTimer[target]);
  const key = ($(spec.keyEl)?.value || "").trim();
  if (!key) {
    state.lastCheckedApiKey[target] = "";
    updateApiStatusLabel(target, false, "未填写 API Key（输入后将自动检测连接并拉取可用模型）");
    refreshAvailableProviderSelects({ syncConfig: false });
    return;
  }
  if (key.length < 10 || key === state.lastCheckedApiKey[target]) return;
  state.apiAutoCheckTimer[target] = setTimeout(() => {
    const latest = ($(spec.keyEl)?.value || "").trim();
    if (latest.length >= 10 && latest !== state.lastCheckedApiKey[target]) {
      checkApiProviderStatus(target, { preferFlash: spec.preferFlashOnCheck, silent: false });
    }
  }, delayMs);
}

/* ==================== 卡片内联 CLI 下载进度（缩回卡片依然显示） ==================== */

function renderCliDownloadState(d) {
  if (!d || !d.target) return;
  const target = d.target;
  const cap = capTarget(target);
  const strip = $(`dlStrip${cap}`);
  const msgEl = $(`dlMsg${cap}`);
  const barEl = $(`dlBar${cap}`);
  const btnCancel = $(`btnDlCancel${cap}`);
  const btnDismiss = $(`btnDlDismiss${cap}`);
  const btnInstall = $(`btnInstall${cap}`);
  if (!strip) return;

  strip.classList.remove("hidden", "done-ok", "done-err");
  msgEl.textContent = d.message || "正在下载...";
  if (typeof d.percent === "number" && d.percent >= 0) {
    barEl.style.width = `${Math.min(100, d.percent)}%`;
  }

  if (d.done) {
    state.installingCli[target] = false;
    strip.classList.add(d.ok ? "done-ok" : "done-err");
    btnCancel?.classList.add("hidden");
    btnDismiss?.classList.remove("hidden");
    if (btnInstall) {
      btnInstall.disabled = false;
      btnInstall.textContent = "按需下载";
    }
    checkCliStatus(target);
  } else {
    state.installingCli[target] = true;
    btnCancel?.classList.remove("hidden");
    btnDismiss?.classList.add("hidden");
    if (btnInstall) {
      btnInstall.disabled = true;
      btnInstall.textContent = "下载中...";
    }
  }
}

let autoSaveTimer = null;
let autoSaveHintTimer = null;

function flashAutoSaved(text = "✓ 已自动保存") {
  const el = $("autoSaveHint");
  if (!el) return;
  el.textContent = text;
  el.classList.add("saved");
  clearTimeout(autoSaveHintTimer);
  autoSaveHintTimer = setTimeout(() => {
    el.textContent = "所有设置修改后自动保存";
    el.classList.remove("saved");
  }, 1800);
}

async function saveConfigQuiet(logSave = false) {
  const cfg = collectConfigFromForm();
  const res = await api("/api/config", "POST", { ...cfg, _log_save: logSave });
  state.config = { ...res.config, ...appearanceConfigFields(state.config) };
  refreshAvailableProviderSelects({ syncConfig: false });
  flashAutoSaved();
}

function scheduleAutoSave(delayMs = 450) {
  clearTimeout(autoSaveTimer);
  autoSaveTimer = setTimeout(() => {
    saveConfigQuiet(false).catch(() => {});
  }, delayMs);
}

function connectSse() {
  const es = new EventSource("/api/events");
  es.onmessage = (e) => {
    try {
      const evt = JSON.parse(e.data);
      if (evt.type === "log") {
        appendLogLine(evt.ts, evt.data.message, evt.data.level || "info");
      } else if (evt.type === "logs_cleared") {
        $("logBox").innerHTML = "";
      } else if (evt.type === "url") {
        $("inputNavUrl").value = evt.data.url || "";
      } else if (evt.type === "theme") {
        applyTheme(evt.data);
      } else if (evt.type === "viewport") {
        renderBrowserViewportState(evt.data);
      } else if (evt.type === "window_drag") {
        setWindowDragging(!!evt.data?.active);
      } else if (evt.type === "page_mode") {
        applyPageMode(evt.data);
      } else if (evt.type === "solve_state") {
        setSolveUi(evt.data);
      } else if (evt.type === "account_state") {
        handleAccountStateEvent(evt.data);
      } else if (evt.type === "cli_install") {
        renderCliDownloadState(evt.data);
      } else if (evt.type === "app_update_download") {
        handleDesktopUpdateDownloadEvent(evt.data);
      } else if (evt.type === "agy_daemon") {
        state.agyDaemon = evt.data || { status: "idle", message: "" };
        syncActiveAiSelectCard();
      } else if (evt.type === "cli_auth") {
        handleAuthEvent(evt.data);
      } else if (evt.type === "map_point_picked") {
        handleMapPointPicked(evt.data);
      } else if (evt.type === "sign_history_updated") {
        state.signHistory = Array.isArray(evt.data) ? evt.data : [];
        renderSignHistory();
      } else if (evt.type === "config_updated" && evt.data && typeof evt.data === "object") {
        state.config = evt.data;
        applyAppearanceConfig(state.config);
        syncAgyModels(
          state.agyOrder.length ? state.agyOrder : state.presets.agy_order,
          Object.keys(state.agyGroups || {}).length ? state.agyGroups : state.presets.agy_groups,
          state.config.agy_model || "",
          state.config.agy_effort || ""
        );
        syncCliModelVisibility("agy");
        refreshAvailableProviderSelects({ syncConfig: false });
      }
    } catch (_) {}
  };
  es.onerror = () => {
    setTimeout(() => {
      if (es.readyState === EventSource.CLOSED) connectSse();
    }, 2000);
  };
}

function handleAuthEvent(d) {
  if (d.target !== state.authTarget) return;
  const logBox = $("authLogBox");

  if (d.kind === "stage") {
    $("authStageText").textContent = d.text || "正在准备账号授权...";
  } else if (d.kind === "url" && d.url) {
    state.authLastUrl = d.url;
    $("authStageText").textContent = d.text || "已自动打开浏览器，请在页面中输入账号完成登录，系统会自动检测授权...";
    $("authFallbackRow").classList.remove("hidden");
    logBox.textContent += `[登录地址] ${d.url}\n`;
  } else if (d.kind === "output") {
    logBox.textContent += `${d.text}\n`;
  } else if (d.kind === "authorized") {
    closeAuthModal();
    state.authTarget = "";
    const st = d.status || {};
    state.portableClis[d.target] = !!st.portable;
    syncUninstallButtons();
    updateCliStatusLabel(d.target, true, st.message || "已登录授权");
    refreshCliModels(d.target, { silent: true }).catch(() => {});
    showToast(`${d.target} 账号授权成功！`);
  } else if (d.kind === "finished") {
    $("authSpinner").classList.add("hidden");
    $("authStageText").textContent = d.text || "登录流程已结束";
    if (d.status) {
      updateCliStatusLabel(d.target, !!d.status.ok, d.status.message);
    }
  }
  logBox.scrollTop = logBox.scrollHeight;
}

function bindEvents() {
  if (window.matchMedia) {
    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const onMq = (e) => applyTheme(e.matches ? "dark" : "light");
    if (mq.addEventListener) mq.addEventListener("change", onMq);
    else if (mq.addListener) mq.addListener(onMq);
  }

  // Tabs (Win11 SelectorBar sliding indicator + EntranceNavigationTransitionInfo)
  document.querySelectorAll(".tab-btn").forEach((btn, idx) => {
    btn.addEventListener("click", () => {
      if (btn.classList.contains("active")) return;
      document.querySelectorAll(".tab-btn").forEach((b) => b.classList.remove("active"));
      document.querySelectorAll(".tab-panel").forEach((p) => p.classList.remove("active"));
      btn.classList.add("active");
      const tabBar = $("tabBar");
      if (tabBar) {
        tabBar.dataset.activeIdx = btn.dataset.tabIdx ?? String(idx);
      }
      const target = btn.dataset.tab;
      // 切换大标签页时自动收起所有折叠卡片，并退出子页面
      document.querySelectorAll(".ai-card").forEach((c) => c.classList.add("collapsed"));
      closeSignHistoryDetail();
      closeAiSettingsSubView(false);
      const panel = $(`tab-${target}`);
      if (panel) {
        void panel.offsetWidth;
        panel.classList.add("active");
      }
      if (target === "settings") {
        window.__neoOnSettingsTabShown?.();
        if (!state.cliCheckedOnce) {
          state.cliCheckedOnce = true;
          for (const t of API_PROVIDER_TARGETS) {
            const spec = API_PROVIDER_SPECS[t];
            if (($(spec.keyEl)?.value || "").trim()) {
              checkApiProviderStatus(t, { preferFlash: false, silent: true });
            }
          }
        }
      }
    });
  });

  // Settings collapsible sub-page cards (accordion)
  const AI_ENGINE_CARD_KEYS = new Set(["account-add", "android-theme", "exam-plugin", "ai-select", "deepseek", "agy", "codex", "qwen", "zhipu", "doubao", "kimi", "minimax", "claude", "custom"]);

  $("btnOpenAiSettings")?.addEventListener("click", () => openAiSettingsSubView());
  $("btnAiSettingsBack")?.addEventListener("click", () => closeAiSettingsSubView());

  // AI 引擎选择卡片（与控制台及子页面各引擎卡片实时同步）
  $("cfgActiveProviderSelect")?.addEventListener("change", async () => {
    const val = $("cfgActiveProviderSelect").value;
    if (!val) return;
    const consSel = $("selectProvider");
    if (consSel) consSel.value = val;
    state.config.ai_provider = val;
    const apiTarget = PROVIDER_NAME_TO_API_TARGET[val];
    const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[val];
    if (apiTarget) {
      const spec = API_PROVIDER_SPECS[apiTarget];
      const curModel = String($(spec.modelEl)?.value || state.config[spec.modelField] || spec.defaultModel || "").trim();
      if (curModel && !state.apiModelProfiles?.[apiTarget]?.[curModel]?.probed) {
        probeApiModelThinkingProfile(apiTarget, curModel).catch(() => {});
      }
    } else if (cliTarget && state.cliAuthHints?.[cliTarget]?.logged_in && !state.cliModelsLoaded[cliTarget]) {
      refreshCliModels(cliTarget, { silent: true }).catch(() => {});
    }
    syncActiveAiSelectCard();
    await saveConfigQuiet(false);
    showToast(`已切换引擎: ${val}`);
  });
  $("cfgActiveModel")?.addEventListener("change", async () => {
    const prov = $("cfgActiveProviderSelect")?.value || state.config.ai_provider || "";
    const apiTarget = PROVIDER_NAME_TO_API_TARGET[prov];
    const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[prov];
    const val = $("cfgActiveModel").value;
    if (apiTarget) {
      const spec = API_PROVIDER_SPECS[apiTarget];
      if ($(spec.modelEl)) $(spec.modelEl).value = val;
      syncApiEffortUi(apiTarget, val, $(spec.effortEl)?.value || state.config[spec.effortField] || "");
      syncActiveAiSelectCard();
      await saveConfigQuiet(false);
      probeApiModelThinkingProfile(apiTarget, val).catch(() => {});
    } else if (cliTarget) {
      const cap = capTarget(cliTarget);
      const srcModel = $(`cfg${cap}Model`);
      if (srcModel) {
        srcModel.value = val;
        if (cliTarget === "agy") syncAgyEfforts($("cfgAgyEffort")?.value || "");
        else if (cliTarget === "codex") syncCodexEfforts(state.cliModels.codex || state.presets.codex_models || [], $("cfgCodexEffort")?.value || "");
        else syncPresetCliEffort(srcModel, $(`cfg${cap}Effort`), state.cliModels[cliTarget] || [], $(`cfg${cap}Effort`)?.value || "", `默认（跟随 ${cliTarget} 设置）`);
      }
      syncCliModelVisibility(cliTarget);
      syncActiveAiSelectCard();
      await saveConfigQuiet(false);
    }
  });
  $("cfgActiveModelInput")?.addEventListener("change", async () => {
    const prov = $("cfgActiveProviderSelect")?.value || state.config.ai_provider || "";
    if (PROVIDER_NAME_TO_API_TARGET[prov] === "custom") {
      const val = $("cfgActiveModelInput").value.trim();
      if ($("cfgCustomModel")) $("cfgCustomModel").value = val;
      syncApiEffortUi("custom", val, $("cfgCustomEffort")?.value || "");
      syncActiveAiSelectCard();
      await saveConfigQuiet(false);
      if (val) probeApiModelThinkingProfile("custom", val).catch(() => {});
    }
  });
  $("cfgActiveEffort")?.addEventListener("change", async () => {
    const prov = $("cfgActiveProviderSelect")?.value || state.config.ai_provider || "";
    const val = $("cfgActiveEffort").value;
    const apiTarget = PROVIDER_NAME_TO_API_TARGET[prov];
    const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[prov];
    if (apiTarget) {
      const spec = API_PROVIDER_SPECS[apiTarget];
      if ($(spec.effortEl)) $(spec.effortEl).value = val;
      await saveConfigQuiet(false);
    } else if (cliTarget) {
      const cap = capTarget(cliTarget);
      if ($(`cfg${cap}Effort`)) $(`cfg${cap}Effort`).value = val;
      await saveConfigQuiet(false);
    }
  });
  $("btnRefreshActiveModel")?.addEventListener("click", async () => {
    const btn = $("btnRefreshActiveModel");
    const prov = $("cfgActiveProviderSelect")?.value || state.config.ai_provider || "";
    const apiTarget = PROVIDER_NAME_TO_API_TARGET[prov];
    const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[prov];
    if (btn) {
      btn.disabled = true;
      btn.textContent = "刷新中...";
    }
    try {
      if (apiTarget) {
        const spec = API_PROVIDER_SPECS[apiTarget];
        await checkApiProviderStatus(apiTarget, { preferFlash: spec.preferFlashOnCheck, silent: false });
      } else if (cliTarget) {
        await refreshCliModels(cliTarget, { silent: false });
      }
    } finally {
      if (btn) {
        btn.disabled = false;
        btn.textContent = "刷新";
      }
    }
  });
  document.querySelectorAll("[data-ai-toggle]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const card = btn.closest(".ai-card");
      if (!card) return;
      const willOpen = card.classList.contains("collapsed");
      const cardKey = card.dataset.aiCard || btn.dataset.aiToggle || "";
      if (!willOpen && cardKey === "account-add") {
        state.pendingAccountAuthError = null;
        cancelAccountAuthErrorTimers();
        clearAccountAddAuthError();
      }
      if (willOpen && AI_ENGINE_CARD_KEYS.has(cardKey)) {
        document.querySelectorAll(".ai-card[data-ai-card]").forEach((other) => {
          if (other.classList.contains("collapsed")) return;
          if (other !== card && AI_ENGINE_CARD_KEYS.has(other.dataset.aiCard || "")) {
            other.classList.add("collapsed");
            const otherBtn = other.querySelector("[data-ai-toggle]");
            if (otherBtn) {
              otherBtn.setAttribute("aria-expanded", "false");
              const otherBody = $(otherBtn.getAttribute("aria-controls") || "");
              if (otherBody) otherBody.inert = true;
            }
          }
        });
      }
      card.classList.toggle("collapsed", !willOpen);
      const body = $(btn.getAttribute("aria-controls") || "");
      if (body) {
        btn.setAttribute("aria-expanded", String(willOpen));
        body.inert = !willOpen;
      }
    });
  });

  // Desktop-only Chaoxing WebView adaptive zoom & sidebar controls (Windows & macOS only; hidden on Android)
  initBrowserViewportControls();

  // Android-exclusive UI style switcher (Material Design / Miuix / OLED)
  (function initAndroidThemeStyleCard() {
    const STYLE_LABELS = {
      material: "Material Design",
      miuix: "Miuix",
      oled: "OLED",
    };
    const applyAndroidStyleUi = (styleKey) => {
      const k = STYLE_LABELS[styleKey] ? styleKey : "material";
      document.querySelectorAll("[data-android-style]").forEach((b) => {
        const active = b.dataset.androidStyle === k;
        b.setAttribute("aria-pressed", String(active));
        b.classList.toggle("is-active", active);
      });
      const sumEl = $("summaryAndroidTheme");
      if (sumEl) sumEl.textContent = STYLE_LABELS[k];
    };
    try {
      if (window.AndroidThemeBridge && typeof window.AndroidThemeBridge.getStyle === "function") {
        applyAndroidStyleUi(String(window.AndroidThemeBridge.getStyle() || "material"));
      }
    } catch (_) {}
    document.querySelectorAll("[data-android-style]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextStyle = btn.dataset.androidStyle || "material";
        applyAndroidStyleUi(nextStyle);
        try {
          if (window.AndroidThemeBridge && typeof window.AndroidThemeBridge.setStyle === "function") {
            window.AndroidThemeBridge.setStyle(nextStyle);
          }
        } catch (_) {}
      });
    });
  })();

  // Android-exclusive standalone Exam Plugin card (under "考试设置")
  (function initAndroidExamPluginCard() {
    const refreshUi = (raw) => {
      let data = raw;
      if (typeof raw === "string") {
        try {
          data = JSON.parse(raw);
        } catch (_) {
          data = null;
        }
      }
      if (!data || typeof data !== "object") return;
      const installed = Boolean(data.installed);
      const checkingUpdate = Boolean(data.checkingUpdate);
      const updateAvailable = Boolean(data.updateAvailable);
      const ver = String(data.versionName || "").trim();
      const summary = $("summaryExamPlugin");
      if (summary) {
        summary.textContent = installed ? (ver ? `已安装 v${ver}` : "已安装") : "未安装";
      }
      const hint = $("examPluginHint");
      if (hint) {
        hint.textContent = installed
          ? "考试插件已就绪，可通过「插件配置」开启悬浮窗与无障碍服务，或点击「检查更新」检测新版 XxtAssistant-Plugin-exam.apk。"
          : "为保持主应用纯净并避免误报，考试插件作为独立安装包分发；点击「安装插件」将在系统浏览器打开 XxtAssistant-Plugin-exam.apk 下载页。";
      }
      const updateBtn = $("btnUpdateExamPlugin");
      if (updateBtn) {
        if (checkingUpdate) {
          updateBtn.disabled = true;
          updateBtn.textContent = "检查中...";
          updateBtn.classList.remove("btn-primary");
          updateBtn.dataset.updateMode = "checking";
        } else if (updateAvailable) {
          updateBtn.disabled = false;
          updateBtn.textContent = "立即更新";
          updateBtn.classList.add("btn-primary");
          updateBtn.dataset.updateMode = "update";
        } else {
          updateBtn.disabled = false;
          updateBtn.textContent = "检查更新";
          updateBtn.classList.remove("btn-primary");
          updateBtn.dataset.updateMode = "check";
        }
      }
      $("examPluginActionsNotInstalled")?.classList.toggle("hidden", installed);
      $("examPluginActionsInstalled")?.classList.toggle("hidden", !installed);
    };

    window.__neoAndroidRefreshExamPlugin = refreshUi;

    try {
      if (window.AndroidExamPluginBridge && typeof window.AndroidExamPluginBridge.getStatusJson === "function") {
        refreshUi(String(window.AndroidExamPluginBridge.getStatusJson() || "{}"));
      }
    } catch (_) {}

    $("btnInstallExamPlugin")?.addEventListener("click", () => {
      try {
        window.AndroidExamPluginBridge?.installPlugin?.();
      } catch (_) {}
    });
    $("btnUninstallExamPlugin")?.addEventListener("click", () => {
      try {
        window.AndroidExamPluginBridge?.uninstallPlugin?.();
      } catch (_) {}
    });
    $("btnUpdateExamPlugin")?.addEventListener("click", () => {
      const btn = $("btnUpdateExamPlugin");
      if (!btn || btn.disabled) return;
      try {
        if (btn.dataset.updateMode === "update") {
          window.AndroidExamPluginBridge?.installPlugin?.();
        } else {
          window.AndroidExamPluginBridge?.checkPluginUpdate?.();
        }
      } catch (_) {}
    });
    $("btnConfigExamPlugin")?.addEventListener("click", () => {
      try {
        window.AndroidExamPluginBridge?.openPluginConfig?.();
      } catch (_) {}
    });
  })();

  // Custom OpenAI-compatible API extra inputs auto-save
  ["cfgCustomBaseUrl", "cfgCustomModel"].forEach((id) => {
    const el = $(id);
    if (!el) return;
    el.addEventListener("change", () => {
      if (id === "cfgCustomModel") {
        const val = el.value.trim();
        syncApiEffortUi("custom", val, $("cfgCustomEffort")?.value || "");
        if (val) probeApiModelThinkingProfile("custom", val).catch(() => {});
      }
      refreshAvailableProviderSelects({ syncConfig: false });
      saveConfigQuiet(false);
    });
  });
  const chkCustomVision = $("cfgCustomVision");
  if (chkCustomVision) {
    chkCustomVision.addEventListener("change", () => saveConfigQuiet(false));
  }

  // Password visibility reveal toggle (Windows-style eye button)
  document.querySelectorAll("[data-pwd-toggle]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const targetId = btn.dataset.pwdToggle;
      const input = targetId ? $(targetId) : null;
      if (!input) return;
      const reveal = input.type === "password";
      input.type = reveal ? "text" : "password";
      btn.setAttribute("aria-pressed", reveal ? "true" : "false");
      btn.title = reveal ? "隐藏密码" : "显示密码";
      btn.setAttribute("aria-label", reveal ? "隐藏密码" : "显示密码");
      btn.querySelector(".pwd-eye-show")?.classList.toggle("hidden", reveal);
      btn.querySelector(".pwd-eye-hide")?.classList.toggle("hidden", !reveal);
    });
  });

  // Browser nav
  $("btnNavBack").onclick = () => api("/api/browser/back", "POST", {});
  $("btnNavReload").onclick = () => api("/api/browser/reload", "POST", {});
  $("btnNavHome").onclick = () => api("/api/browser/home", "POST", {});
  const doNavigate = () => {
    const u = $("inputNavUrl").value.trim();
    if (u) api("/api/browser/navigate", "POST", { url: u }).catch((e) => showToast(e.message));
  };
  $("btnNavGo").onclick = doNavigate;
  $("inputNavUrl").addEventListener("keydown", (e) => {
    if (e.key === "Enter") doNavigate();
  });

  // Provider quick switch
  $("selectProvider").onchange = async () => {
    const val = $("selectProvider").value;
    if (!val) return;
    const cliTarget = PROVIDER_NAME_TO_CLI_TARGET[val];
    if (cliTarget && state.cliAuthHints?.[cliTarget]?.logged_in && !state.cliModelsLoaded[cliTarget]) {
      refreshCliModels(cliTarget, { silent: true }).catch(() => {});
    }
    await saveConfigQuiet(false);
    showToast(`已切换引擎: ${val}`);
  };

  // Multi-account add / save & auto-login on save
  $("btnAddAccount").onclick = async () => {
    const username = $("cfgAccUser").value.trim();
    const password = $("cfgAccPass").value.trim();
    const remark = $("cfgAccRemark").value.trim();
    if (!username || !password) {
      showToast("请先输入账号和密码");
      return;
    }
    const existedBefore = (state.config.saved_accounts || []).some((a) => (a.username || "").trim() === username);
    state.pendingNewAccountLogin = existedBefore ? null : { username, password, remark };
    state.pendingAccountAuthError = null;
    cancelAccountAuthErrorTimers();
    clearAccountAddAuthError();
    try {
      const res = await api("/api/accounts/save", "POST", { username, password, remark });
      state.config = res.config;
      $("cfgAccUser").value = "";
      $("cfgAccPass").value = "";
      if ($("cfgAccPass")) $("cfgAccPass").type = "password";
      const eyeBtn = document.querySelector('[data-pwd-toggle="cfgAccPass"]');
      if (eyeBtn) {
        eyeBtn.setAttribute("aria-pressed", "false");
        eyeBtn.title = "显示密码";
        eyeBtn.querySelector(".pwd-eye-show")?.classList.remove("hidden");
        eyeBtn.querySelector(".pwd-eye-hide")?.classList.add("hidden");
      }
      $("cfgAccRemark").value = "";
      const addCard = $("accountAddCard");
      if (addCard) {
        addCard.classList.add("collapsed");
        const toggleBtn = addCard.querySelector("[data-ai-toggle]");
        if (toggleBtn) {
          toggleBtn.setAttribute("aria-expanded", "false");
          const body = $(toggleBtn.getAttribute("aria-controls") || "");
          if (body) body.inert = true;
        }
      }
      renderSavedAccounts();
      showToast(`已保存账号 ${username}，正在自动登录...`);
      await handleSwitchAccount(username);
    } catch (e) {
      showToast(e.message);
    }
  };

  // OpenAI-compatible HTTP API model/effort selects
  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    if (spec.regionEl && $(spec.regionEl)) {
      $(spec.regionEl).onchange = () => {
        state.lastCheckedApiKey[t] = "";
        saveConfigQuiet(false).catch(() => {});
        if (($(spec.keyEl)?.value || "").trim()) {
          checkApiProviderStatus(t, { preferFlash: spec.preferFlashOnCheck, silent: false });
        }
      };
    }
    if ($(spec.modelEl)) {
      $(spec.modelEl).onchange = () => {
        const val = $(spec.modelEl).value;
        syncApiEffortUi(t, val, $(spec.effortEl)?.value || state.config[spec.effortField] || "");
        syncActiveAiSelectCard();
        saveConfigQuiet(false);
        if (val) probeApiModelThinkingProfile(t, val).catch(() => {});
      };
    }
    if ($(spec.effortEl)) $(spec.effortEl).onchange = () => saveConfigQuiet(false);
  }

  // Mode detection & Chapter full-auto & Solve pipeline
  $("btnDetectMode").onclick = async () => {
    try {
      const res = await api("/api/mode/detect", "POST", {});
      if (res.page_mode) {
        applyPageMode(res.page_mode);
        showToast(`当前模式: ${res.page_mode.label}`);
      }
    } catch (e) {
      showToast(e.message);
    }
  };
  $("btnChapterAuto").onclick = async () => {
    try {
      const autoSubmit = $("chkChapterAutoSubmit").checked;
      await api("/api/chapter/start", "POST", { auto_submit_quiz: autoSubmit });
      if (state.browserMuted) {
        showToast("软件内置静音已开启（网页端仍识别为有声播放）");
      }
    } catch (e) {
      showToast(e.message);
    }
  };
  $("btnChapterMute")?.addEventListener("click", async () => {
    const btn = $("btnChapterMute");
    const want = !state.browserMuted;
    if (btn) btn.disabled = true;
    try {
      const res = await api("/api/browser/mute", "POST", { muted: want });
      state.browserMuted = !!res.muted;
      updateChapterMuteButton();
      showToast(state.browserMuted ? "已开启软件静音" : "已关闭软件静音");
    } catch (e) {
      showToast(e.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  });
  // 恢复上次设置的定时交卷分钟数
  try {
    const savedMin = localStorage.getItem("exam_timed_submit_minutes");
    if (savedMin && $("inputExamSubmitMinutes")) {
      $("inputExamSubmitMinutes").value = savedMin;
    }
  } catch (_) {}

  $("chkExamAutoSubmit")?.addEventListener("change", () => {
    if ($("chkExamAutoSubmit").checked && $("chkExamTimedSubmit")) {
      $("chkExamTimedSubmit").checked = false;
    }
    updateSolveButtonText();
  });
  $("chkExamTimedSubmit")?.addEventListener("change", () => {
    if ($("chkExamTimedSubmit").checked && $("chkExamAutoSubmit")) {
      $("chkExamAutoSubmit").checked = false;
    }
    updateSolveButtonText();
  });
  $("inputExamSubmitMinutes")?.addEventListener("input", () => {
    try {
      const v = ($("inputExamSubmitMinutes").value || "").trim();
      if (v) localStorage.setItem("exam_timed_submit_minutes", v);
    } catch (_) {}
    updateSolveButtonText();
  });
  $("btnExamTimedSubmitOnly")?.addEventListener("click", async () => {
    const mins = getExamTimedSubmitMinutes();
    if (mins === null) {
      showToast("请输入有效的定时交卷分钟数（需大于 0）");
      $("inputExamSubmitMinutes")?.focus();
      return;
    }
    try {
      const res = await api("/api/exam/timed-submit", "POST", { delay_minutes: mins });
      if (res.message) showToast(res.message);
    } catch (e) {
      showToast(e.message);
    }
  });
  $("btnSolve").onclick = async () => {
    try {
      const mode = (state.pageMode && state.pageMode.mode) || "other";
      const timedSub = mode === "exam" && !!$("chkExamTimedSubmit")?.checked;
      let delayMins = null;
      if (timedSub) {
        delayMins = getExamTimedSubmitMinutes();
        if (delayMins === null) {
          showToast("请输入有效的定时交卷分钟数（需大于 0）");
          $("inputExamSubmitMinutes")?.focus();
          return;
        }
      }
      const autoSub = mode === "homework" && !!$("chkExamAutoSubmit")?.checked;
      await api("/api/solve/start", "POST", {
        auto_submit: autoSub,
        auto_submit_delay_minutes: delayMins,
      });
      if (state.browserMuted && mode !== "homework" && mode !== "exam") {
        showToast("软件内置静音已开启（网页端仍识别为有声播放）");
      }
    } catch (e) {
      showToast(e.message);
    }
  };
  $("btnPauseSolve")?.addEventListener("click", () => api("/api/solve/toggle_pause", "POST", {}));
  $("btnStopSolve").onclick = () => api("/api/solve/stop", "POST", {});
  $("btnExportLog")?.addEventListener("click", async () => {
    const btn = $("btnExportLog");
    if (!btn || btn.disabled) return;
    if (window.AndroidDebugLogBridge && typeof window.AndroidDebugLogBridge.exportLogs === "function") {
      window.AndroidDebugLogBridge.exportLogs();
      return;
    }
    const origText = btn.textContent;
    btn.disabled = true;
    btn.textContent = "导出中...";
    try {
      const res = await api("/api/logs/export", "POST", {});
      if (res.mode === "native") {
        if (res.saved) {
          showToast(`调试日志已导出至: ${res.path || res.filename}`);
        } else if (res.cancelled) {
          showToast("已取消导出调试日志");
        }
      } else {
        const filename = res.filename || `XxtAssistant_debug_${Date.now()}.log`;
        const blob = new Blob([res.content || ""], { type: "text/plain;charset=utf-8" });
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
        showToast(`已导出调试日志: ${filename}`);
      }
    } catch (e) {
      showToast(`导出调试日志失败: ${e.message}`);
    } finally {
      btn.disabled = false;
      btn.textContent = origText;
    }
  });
  $("btnClearLog").onclick = () => api("/api/logs/clear", "POST", {});

  // CLI source selectors (auto / system / portable / custom)
  for (const t of ["agy", "claude", "codex"]) {
    const cap = capTarget(t);
    $(`cfg${cap}Source`).onchange = async () => {
      syncCustomPathRows();
      await saveConfigQuiet(false);
      checkCliStatus(t);
    };
  }

  // CLI Model selectors sync
  $("cfgAgyModel").onchange = () => {
    syncAgyEfforts($("cfgAgyEffort").value);
    syncCliModelVisibility("agy");
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };
  $("cfgAgyEffort").onchange = () => {
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };
  $("cfgClaudeModel").onchange = () => {
    syncPresetCliEffort(
      $("cfgClaudeModel"),
      $("cfgClaudeEffort"),
      state.cliModels.claude || state.presets.claude_models || [],
      $("cfgClaudeEffort").value,
      "默认（跟随 claude 设置）"
    );
    syncCliModelVisibility("claude");
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };
  $("cfgClaudeEffort").onchange = () => {
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };
  $("cfgCodexModel").onchange = () => {
    syncCodexEfforts(
      state.cliModels.codex || state.presets.codex_models || [],
      $("cfgCodexEffort").value
    );
    syncCliModelVisibility("codex");
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };
  $("cfgCodexEffort").onchange = () => {
    syncActiveAiSelectCard();
    saveConfigQuiet(false);
  };

  // Refresh & auto-check all HTTP API providers (DeepSeek prioritizes flash)
  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    $(spec.refreshBtn)?.addEventListener("click", () =>
      checkApiProviderStatus(t, { preferFlash: spec.preferFlashOnCheck, silent: false })
    );
    $(spec.checkBtn)?.addEventListener("click", () =>
      checkApiProviderStatus(t, { preferFlash: spec.preferFlashOnCheck, silent: false })
    );
  }

  $("btnRefreshAgy").onclick = () => refreshCliModels("agy", { silent: false });
  $("btnRefreshCodex").onclick = () => refreshCliModels("codex", { silent: false });
  $("btnRefreshClaude")?.addEventListener("click", () => refreshCliModels("claude", { silent: false }));

  // CLI check buttons (with 10s lock). 检测通过后同步刷新该 CLI 的可用模型列表并更新下拉框。
  document.querySelectorAll("[data-cli-check]").forEach((btn) => {
    btn.onclick = async () => {
      const target = btn.dataset.cliCheck;
      const st = await checkCliStatus(target);
      // checkCliStatus 内部已对「尚未加载过模型」的情况触发过一次刷新，这里只补齐已加载过的情况，避免并发重复拉取
      if (st && st.ok && state.cliModelsLoaded[target]) {
        refreshCliModels(target, { silent: true }).catch(() => {});
      }
    };
  });

  // CLI inline download inside each AI's own card (no popup modal!)
  document.querySelectorAll("[data-cli-install]").forEach((btn) => {
    btn.onclick = async () => {
      const target = btn.dataset.cliInstall;
      if (state.installingCli[target]) return;
      renderCliDownloadState({
        target,
        stage: "starting",
        percent: 0,
        message: "正在连接官方源...",
        done: false,
        ok: false,
      });
      try {
        await api("/api/cli/install", "POST", { target });
      } catch (e) {
        renderCliDownloadState({
          target,
          stage: "error",
          percent: 0,
          message: e.message,
          done: true,
          ok: false,
        });
      }
    };
  });

  document.querySelectorAll("[data-cli-cancel]").forEach((btn) => {
    btn.onclick = () => {
      const target = btn.dataset.cliCancel;
      if (target) api("/api/cli/install/cancel", "POST", { target }).catch(() => {});
    };
  });

  document.querySelectorAll("[data-cli-dismiss]").forEach((btn) => {
    btn.onclick = () => {
      const target = btn.dataset.cliDismiss;
      const cap = capTarget(target);
      $(`dlStrip${cap}`)?.classList.add("hidden");
    };
  });

  // Non-modal two-click inline uninstall confirmation
  document.querySelectorAll("[data-cli-uninstall]").forEach((btn) => {
    btn.onclick = async () => {
      const target = btn.dataset.cliUninstall;
      const now = Date.now();
      if (!state.uninstallArmed[target] || now > state.uninstallArmed[target]) {
        state.uninstallArmed[target] = now + 4500;
        btn.textContent = "确认卸载?";
        setTimeout(() => {
          if (Date.now() >= state.uninstallArmed[target] && btn.textContent === "确认卸载?") {
            btn.textContent = "卸载内置";
          }
        }, 4600);
        return;
      }
      state.uninstallArmed[target] = 0;
      btn.textContent = "卸载中...";
      btn.disabled = true;
      try {
        const res = await api("/api/cli/uninstall", "POST", { target });
        showToast(res.message);
        checkCliStatus(target);
      } catch (e) {
        showToast(e.message);
      } finally {
        btn.textContent = "卸载内置";
        syncUninstallButtons();
      }
    };
  });

  // Streamlined 1-click CLI account authorization
  document.querySelectorAll("[data-cli-auth]").forEach((btn) => {
    btn.onclick = () => startCliAuth(btn.dataset.cliAuth);
  });

  $("btnAuthSwitchAccount")?.addEventListener("click", () => {
    const target = state.authTarget;
    if (target) startCliAuth(target, true);
  });

  $("btnAuthReopenEmbedded").onclick = () => {
    if (state.authLastUrl) api("/api/browser/open-auth-url", "POST", { url: state.authLastUrl });
  };
  $("btnAuthOpenExt").onclick = () => {
    if (state.authLastUrl) api("/api/browser/open-external", "POST", { url: state.authLastUrl });
  };
  $("btnAuthClose").onclick = () => {
    const inFlow = !$("authFlowBox")?.classList.contains("hidden");
    state.authTarget = "";
    if (inFlow) api("/api/cli/auth/stop", "POST", {});
    closeAuthModal();
  };

  // 输入框自动保存（各 API Key 与各 CLI 自定义路径：防抖 + 失焦立即保存；输入/粘贴 API Key 后自动检测连接并刷新前端可用引擎列表）
  for (const t of API_PROVIDER_TARGETS) {
    const spec = API_PROVIDER_SPECS[t];
    const inp = $(spec.keyEl);
    if (!inp) continue;
    inp.addEventListener("input", () => {
      refreshAvailableProviderSelects({ syncConfig: false });
      scheduleAutoSave(450);
      scheduleApiAutoCheck(t, 700);
    });
    inp.addEventListener("paste", () => {
      setTimeout(() => refreshAvailableProviderSelects({ syncConfig: false }), 20);
      scheduleApiAutoCheck(t, 180);
    });
    inp.addEventListener("change", () => {
      clearTimeout(autoSaveTimer);
      refreshAvailableProviderSelects({ syncConfig: false });
      saveConfigQuiet(false).catch(() => {});
      scheduleApiAutoCheck(t, 120);
    });
  }
  for (const inputId of ["cfgAgyPath", "cfgClaudePath", "cfgCodexPath"]) {
    const inp = $(inputId);
    if (!inp) continue;
    inp.addEventListener("input", () => scheduleAutoSave(450));
    inp.addEventListener("change", () => {
      clearTimeout(autoSaveTimer);
      saveConfigQuiet(false).catch(() => {});
    });
  }

  // 账号表单按回车直接添加保存
  for (const accId of ["cfgAccUser", "cfgAccPass", "cfgAccRemark"]) {
    $(accId)?.addEventListener("keydown", (e) => {
      if (e.key === "Enter") $("btnAddAccount")?.click();
    });
  }
}

/* ==================== Windows 11 原生风格 ComboBox 弹出下拉菜单 ==================== */
let activeFluentFlyout = null;

function isReducedMotion() {
  return (
    document.documentElement.dataset.motion === "reduced" ||
    (window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches)
  );
}

function closeFluentFlyout(immediate = false) {
  if (!activeFluentFlyout) return;
  const { el, trigger, cleanup } = activeFluentFlyout;
  activeFluentFlyout = null;
  trigger.classList.remove("open");
  trigger.setAttribute("aria-expanded", "false");
  cleanup();

  if (immediate || isReducedMotion()) {
    el.remove();
    return;
  }
  el.classList.add("closing");
  setTimeout(() => el.remove(), 130);
}

function openFluentFlyout(sel, trigger, syncLabel) {
  if (activeFluentFlyout && activeFluentFlyout.sel === sel) {
    closeFluentFlyout(false);
    return;
  }
  closeFluentFlyout(true);

  const options = Array.from(sel.options || []);
  if (!options.length) return;

  const flyout = document.createElement("div");
  flyout.className = "fluent-flyout";
  flyout.setAttribute("role", "listbox");

  let focusIdx = Math.max(0, options.findIndex((o) => o.value === sel.value));
  const optBtns = [];

  options.forEach((opt, idx) => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "fluent-option";
    btn.setAttribute("role", "option");
    btn.textContent = opt.textContent || opt.label || opt.value;
    if (opt.disabled) btn.disabled = true;
    if (opt.value === sel.value) {
      btn.classList.add("selected");
      btn.setAttribute("aria-selected", "true");
    }
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      if (opt.disabled) return;
      const changed = sel.value !== opt.value;
      sel.value = opt.value;
      syncLabel();
      closeFluentFlyout(false);
      trigger.focus();
      if (changed) {
        sel.dispatchEvent(new Event("input", { bubbles: true }));
        sel.dispatchEvent(new Event("change", { bubbles: true }));
      }
    });
    btn.addEventListener("mouseenter", () => {
      optBtns.forEach((b) => b.classList.remove("focused"));
      btn.classList.add("focused");
      focusIdx = idx;
    });
    flyout.appendChild(btn);
    optBtns.push(btn);
  });

  document.body.appendChild(flyout);

  // 智能定位：严格按视口可用空间限制宽高，避免窄屏或极矮视口越界
  const margin = 8;
  const rect = trigger.getBoundingClientRect();
  const flyHeight = Math.min(260, flyout.scrollHeight + 2);
  const spaceBelow = Math.max(0, window.innerHeight - rect.bottom - margin - 4);
  const spaceAbove = Math.max(0, rect.top - margin - 4);
  const flipUp = spaceBelow < flyHeight && spaceAbove > spaceBelow;

  const maxViewportWidth = Math.max(120, window.innerWidth - margin * 2);
  const width = Math.min(maxViewportWidth, Math.max(rect.width, Math.min(160, maxViewportWidth)));
  const left = Math.max(margin, Math.min(rect.left, window.innerWidth - width - margin));
  flyout.style.width = `${width}px`;
  flyout.style.left = `${left}px`;

  if (flipUp) {
    flyout.classList.add("flip-up");
    const bottomOffset = Math.max(margin, window.innerHeight - rect.top + 4);
    const maxAvail = Math.max(36, window.innerHeight - bottomOffset - margin);
    flyout.style.bottom = `${bottomOffset}px`;
    flyout.style.maxHeight = `${Math.min(260, maxAvail)}px`;
  } else {
    const topOffset = Math.max(margin, rect.bottom + 4);
    const maxAvail = Math.max(36, window.innerHeight - topOffset - margin);
    flyout.style.top = `${topOffset}px`;
    flyout.style.maxHeight = `${Math.min(260, maxAvail)}px`;
  }

  trigger.classList.add("open");
  trigger.setAttribute("aria-expanded", "true");

  const selectedBtn = optBtns[focusIdx];
  if (selectedBtn) {
    selectedBtn.scrollIntoView({ block: "nearest" });
  }

  const setFocusIdx = (next) => {
    if (!optBtns.length) return;
    focusIdx = (next + optBtns.length) % optBtns.length;
    optBtns.forEach((b, i) => b.classList.toggle("focused", i === focusIdx));
    optBtns[focusIdx].scrollIntoView({ block: "nearest" });
  };

  const onDocMouseDown = (e) => {
    if (!flyout.contains(e.target) && !trigger.contains(e.target)) {
      closeFluentFlyout(false);
    }
  };
  const onKeyDown = (e) => {
    if (e.key === "Escape") {
      e.preventDefault();
      closeFluentFlyout(false);
      trigger.focus();
    } else if (e.key === "ArrowDown") {
      e.preventDefault();
      setFocusIdx(focusIdx + 1);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setFocusIdx(focusIdx - 1);
    } else if (e.key === "Home") {
      e.preventDefault();
      setFocusIdx(0);
    } else if (e.key === "End") {
      e.preventDefault();
      setFocusIdx(optBtns.length - 1);
    } else if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      if (optBtns[focusIdx]) optBtns[focusIdx].click();
    }
  };
  const onScrollOrResize = (e) => {
    if (e && e.target && flyout.contains(e.target)) return;
    closeFluentFlyout(true);
  };

  document.addEventListener("mousedown", onDocMouseDown, true);
  document.addEventListener("touchstart", onDocMouseDown, { capture: true, passive: true });
  document.addEventListener("keydown", onKeyDown, true);
  window.addEventListener("resize", onScrollOrResize);
  document.addEventListener("scroll", onScrollOrResize, true);

  activeFluentFlyout = {
    sel,
    el: flyout,
    trigger,
    cleanup: () => {
      document.removeEventListener("mousedown", onDocMouseDown, true);
      document.removeEventListener("touchstart", onDocMouseDown, true);
      document.removeEventListener("keydown", onKeyDown, true);
      window.removeEventListener("resize", onScrollOrResize);
      document.removeEventListener("scroll", onScrollOrResize, true);
    },
  };
}

function enhanceFluentSelects() {
  const valDesc = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value");
  const idxDesc = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "selectedIndex");

  document.querySelectorAll("select.input").forEach((sel) => {
    if (sel.dataset.fluentEnhanced === "1") return;
    sel.dataset.fluentEnhanced = "1";

    const wrap = document.createElement("div");
    wrap.className = "fluent-select-wrap";
    if (sel.classList.contains("flex-1")) wrap.classList.add("flex-1");

    const trigger = document.createElement("button");
    trigger.type = "button";
    trigger.className = "fluent-select-trigger";
    trigger.setAttribute("aria-haspopup", "listbox");
    trigger.setAttribute("aria-expanded", "false");
    trigger.dataset.forSelect = sel.id || "";

    const labelSpan = document.createElement("span");
    labelSpan.className = "fluent-select-label";

    const chevron = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    chevron.setAttribute("viewBox", "0 0 12 12");
    chevron.setAttribute("class", "fluent-select-chevron");
    chevron.setAttribute("aria-hidden", "true");
    chevron.innerHTML = '<path d="M2.25 4.5L6 8.25L9.75 4.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round"/>';

    trigger.appendChild(labelSpan);
    trigger.appendChild(chevron);

    sel.parentNode.insertBefore(wrap, sel);
    sel.classList.add("fluent-select-native");
    sel.tabIndex = -1;
    wrap.appendChild(sel);
    wrap.appendChild(trigger);

    const syncLabel = () => {
      const opt = sel.options && sel.selectedIndex >= 0 ? sel.options[sel.selectedIndex] : null;
      labelSpan.textContent = opt ? (opt.textContent || opt.label || opt.value) : "";
      trigger.disabled = !!sel.disabled;
    };

    if (valDesc && valDesc.get && valDesc.set) {
      Object.defineProperty(sel, "value", {
        configurable: true,
        get() {
          return valDesc.get.call(this);
        },
        set(v) {
          valDesc.set.call(this, v);
          syncLabel();
        },
      });
    }
    if (idxDesc && idxDesc.get && idxDesc.set) {
      Object.defineProperty(sel, "selectedIndex", {
        configurable: true,
        get() {
          return idxDesc.get.call(this);
        },
        set(v) {
          idxDesc.set.call(this, v);
          syncLabel();
        },
      });
    }

    const obs = new MutationObserver(() => syncLabel());
    obs.observe(sel, { childList: true, subtree: true, characterData: true, attributes: true });
    sel.addEventListener("change", syncLabel);

    trigger.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopPropagation();
      openFluentFlyout(sel, trigger, syncLabel);
    });

    trigger.addEventListener("keydown", (e) => {
      if (e.key === "ArrowDown" || e.key === "ArrowUp" || e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        openFluentFlyout(sel, trigger, syncLabel);
      }
    });

    syncLabel();
  });
}

/* ==================== 签到模式（学习通多模式签到 + 免登录地图选点 + AI 手势 + 共享屏幕高频扫码） ==================== */
let screenQrStream = null;
let screenQrTimer = null;
let screenQrPreviewRaf = null;
let screenQrPendingAct = null;
let screenQrPendingCb = null;
let screenQrBusy = false;

function showSignAlert(title, message) {
  const modal = $("modalSignAlert");
  if (!modal) {
    showToast(message);
    return;
  }
  $("signAlertTitle").textContent = title || "⚠ 签到提示";
  $("signAlertText").textContent = message || "";
  modal.classList.remove("modal-closing", "hidden");
}

function closeSignAlert() {
  const modal = $("modalSignAlert");
  if (!modal || modal.classList.contains("hidden")) return;
  if (isReducedMotion()) {
    modal.classList.add("hidden");
    return;
  }
  modal.classList.add("modal-closing");
  setTimeout(() => {
    modal.classList.add("hidden");
    modal.classList.remove("modal-closing");
  }, 170);
}

function readFileAsDataUrl(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result || ""));
    reader.onerror = () => reject(new Error("读取图片文件失败"));
    reader.readAsDataURL(file);
  });
}

function pickLocalImageFile() {
  return new Promise((resolve) => {
    const inp = document.createElement("input");
    inp.type = "file";
    inp.accept = "image/*";
    inp.onchange = () => resolve(inp.files && inp.files[0] ? inp.files[0] : null);
    inp.click();
  });
}

function extractEncFromQrText(raw) {
  const txt = String(raw || "").trim();
  if (!txt) return "";
  const m = txt.match(/[?&]enc=([A-Za-z0-9_%-]+)/);
  if (m) return decodeURIComponent(m[1]).trim();
  const m2 = txt.match(/enc[=:]\s*([A-Za-z0-9_-]{8,})/i);
  if (m2) return m2[1].trim();
  return "";
}

let cachedBarcodeDetector = null;
function getBarcodeDetector() {
  if (cachedBarcodeDetector !== null) return cachedBarcodeDetector;
  if (typeof window.BarcodeDetector === "function") {
    try {
      cachedBarcodeDetector = new window.BarcodeDetector({ formats: ["qr_code"] });
      return cachedBarcodeDetector;
    } catch (_) {}
  }
  cachedBarcodeDetector = false;
  return false;
}

async function decodeQrFromCanvas(canvas, fastMode = false) {
  // 1. Prefer Chromium hardware-accelerated BarcodeDetector (~3ms/frame)
  const det = getBarcodeDetector();
  if (det) {
    try {
      const res = await det.detect(canvas);
      if (res && res[0] && res[0].rawValue) return res[0].rawValue;
    } catch (_) {}
  }
  // 2. Local offline jsQR fallback (dontInvert is ~2x faster on normal black-on-white QR)
  if (typeof window.jsQR === "function") {
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
    const code = window.jsQR(imgData.data, imgData.width, imgData.height, {
      inversionAttempts: fastMode ? "dontInvert" : "attemptBoth",
    });
    if (code && code.data) return code.data;
  }
  return "";
}

async function decodeQrFromImageFile(file) {
  const dataUrl = await readFileAsDataUrl(file);
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = async () => {
      try {
        const maxSide = 1400;
        const scale = Math.min(1, maxSide / Math.max(img.width || 1, img.height || 1));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(img.width * scale));
        canvas.height = Math.max(1, Math.round(img.height * scale));
        canvas.getContext("2d", { willReadFrequently: true }).drawImage(img, 0, 0, canvas.width, canvas.height);
        const text = await decodeQrFromCanvas(canvas);
        resolve(text);
      } catch (e) {
        reject(e);
      }
    };
    img.onerror = () => reject(new Error("图片加载失败"));
    img.src = dataUrl;
  });
}

function stopScreenQrModal() {
  if (screenQrPreviewRaf) {
    cancelAnimationFrame(screenQrPreviewRaf);
    screenQrPreviewRaf = null;
  }
  if (screenQrTimer) {
    clearTimeout(screenQrTimer);
    clearInterval(screenQrTimer);
    screenQrTimer = null;
  }
  if (screenQrStream) {
    try {
      screenQrStream.getTracks().forEach((t) => t.stop());
    } catch (_) {}
    screenQrStream = null;
  }
  const v = $("screenQrVideo");
  if (v) v.srcObject = null;
  const previewCanvas = $("screenQrPreviewCanvas");
  if (previewCanvas) {
    previewCanvas.classList.add("hidden");
    const pctx = previewCanvas.getContext("2d");
    if (pctx) pctx.clearRect(0, 0, previewCanvas.width, previewCanvas.height);
  }
  const wrap = $("screenQrPreviewWrap");
  if (wrap) wrap.classList.remove("camera-mode");
  screenQrPendingAct = null;
  screenQrPendingCb = null;
  screenQrBusy = false;
  const modal = $("modalScreenQr");
  if (modal) modal.classList.add("hidden");
}

async function startLiveQrScanModal(stream, act, onDone, getLocPayload, opts = {}) {
  screenQrStream = stream;
  screenQrPendingAct = act;
  screenQrPendingCb = onDone;

  const titleEl = $("screenQrModalTitle");
  if (titleEl) {
    titleEl.textContent = opts.title || "共享屏幕识别签到二维码";
  }
  const wrapEl = $("screenQrPreviewWrap");
  if (wrapEl) {
    wrapEl.classList.toggle("camera-mode", !!opts.cameraMode);
  }
  const previewCanvas = $("screenQrPreviewCanvas");
  if (previewCanvas) {
    previewCanvas.classList.toggle("hidden", !opts.cameraMode);
  }
  const hintEl = $("screenQrHint");
  if (hintEl && opts.hintHtml) {
    hintEl.innerHTML = opts.hintHtml;
  }

  // IMPORTANT: Reveal the modal BEFORE attaching srcObject & calling video.play()!
  // On Android WebView (Chromium 157 / Adreno), calling play() while display:none can stall or render black.
  $("screenQrStatus").textContent = opts.initialStatus || "正在实时扫描共享画面中的学习通签到二维码...";
  $("modalScreenQr").classList.remove("modal-closing", "hidden");

  const v = $("screenQrVideo");
  v.muted = true;
  v.playsInline = true;
  v.setAttribute("playsinline", "");
  v.setAttribute("muted", "");
  v.srcObject = stream;
  v.onloadedmetadata = () => {
    v.play().catch(() => {});
  };
  v.play().catch(() => {});

  // In Android camera mode, mirror live <video> frames onto an overlaid 2D <canvas> via rAF.
  // This bypasses Qualcomm/Adreno WebView YUV hardware-overlay black-screen bugs inside backdrop-filter modals.
  if (opts.cameraMode && previewCanvas) {
    const pctx = previewCanvas.getContext("2d");
    const drawPreview = () => {
      if (!screenQrStream) return;
      if (v.readyState >= 2 && v.videoWidth > 0 && v.videoHeight > 0 && pctx) {
        if (previewCanvas.width !== v.videoWidth || previewCanvas.height !== v.videoHeight) {
          previewCanvas.width = v.videoWidth;
          previewCanvas.height = v.videoHeight;
        }
        try {
          pctx.drawImage(v, 0, 0, previewCanvas.width, previewCanvas.height);
        } catch (_) {}
      }
      screenQrPreviewRaf = requestAnimationFrame(drawPreview);
    };
    screenQrPreviewRaf = requestAnimationFrame(drawPreview);
  }

  const videoTrack = stream.getVideoTracks()[0];
  if (videoTrack) {
    videoTrack.onended = () => stopScreenQrModal();
  }

  const canvas = document.createElement("canvas");
  const ctx = canvas.getContext("2d", { willReadFrequently: true });
  const encAttempts = new Map();
  const MAX_SAME_ENC_SENDS = 2;
  let frameCount = 0;
  let preSignedOnce = false;

  const scanLoop = async () => {
    if (!screenQrStream) return;
    if (screenQrBusy || !v.videoWidth || !v.videoHeight) {
      screenQrTimer = setTimeout(scanLoop, 65);
      return;
    }
    screenQrBusy = true;
    try {
      frameCount += 1;
      const maxSide = 960;
      const scale = Math.min(1, maxSide / Math.max(v.videoWidth, v.videoHeight));
      const w = Math.max(1, Math.round(v.videoWidth * scale));
      const h = Math.max(1, Math.round(v.videoHeight * scale));
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
      ctx.drawImage(v, 0, 0, w, h);
      // 高频扫描：每 5 帧做一次反色检测，其余帧走极速模式
      const fastMode = frameCount % 5 !== 0;
      const qrText = await decodeQrFromCanvas(canvas, fastMode);
      if (qrText && screenQrStream) {
        const enc = extractEncFromQrText(qrText);
        if (enc) {
          const sentCount = encAttempts.get(enc) || 0;
          if (sentCount < MAX_SAME_ENC_SENDS) {
            const nextCount = sentCount + 1;
            encAttempts.set(enc, nextCount);
            const targetAct = screenQrPendingAct;
            const cb = screenQrPendingCb;
            if (!targetAct) return;
            const extraLoc = typeof getLocPayload === "function" ? (getLocPayload() || {}) : {};
            $("screenQrStatus").textContent = `已捕获二维码（同码第 ${nextCount}/${MAX_SAME_ENC_SENDS} 次提交），等待学习通确认...`;
            const res = await submitSignRequest(
              targetAct,
              { mode: "qrcode", enc, skip_pre_sign: preSignedOnce, ...(extraLoc || {}) },
              cb
            );
            preSignedOnce = true;
            if (res && res.ok) {
              stopScreenQrModal();
              return;
            }
            if (screenQrStream) {
              const reason = (res && (res.message || res.error)) || "二维码可能已过期";
              if (nextCount >= MAX_SAME_ENC_SENDS) {
                $("screenQrStatus").textContent = `当前码已发送 ${MAX_SAME_ENC_SENDS} 次均未成功（${reason}），正在高频等待刷新出新二维码...`;
              } else {
                $("screenQrStatus").textContent = `第 1 次未成功（${reason}），正在自动重试...`;
              }
            }
          }
        }
      }
    } catch (_) {
    } finally {
      screenQrBusy = false;
      if (screenQrStream) {
        screenQrTimer = setTimeout(scanLoop, 65);
      }
    }
  };

  screenQrTimer = setTimeout(scanLoop, 65);
}

async function openScreenShareQrSign(act, onDone, getLocPayload = null) {
  if (!navigator.mediaDevices || !navigator.mediaDevices.getDisplayMedia) {
    showSignAlert("不支持共享屏幕", "当前环境不支持屏幕共享，请截图后使用「上传照片」完成二维码签到。");
    return;
  }
  if (typeof getLocPayload === "function") {
    const preCheck = getLocPayload();
    if (preCheck === false) return;
  }
  stopScreenQrModal();
  window.__neoAndroidScreenShareActive = false;
  try {
    const stream = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false });
    await startLiveQrScanModal(stream, act, onDone, getLocPayload, {
      title: "共享屏幕识别签到二维码",
      cameraMode: false,
      initialStatus: "正在实时扫描共享画面中的学习通签到二维码...",
      hintHtml: "提示：可与同班同学打视频电话并选择视频通话窗口共享，二维码出现后将自动提取 <code>enc</code> 并立即提交签到。",
    });
  } catch (e) {
    stopScreenQrModal();
    if (e && e.name !== "NotAllowedError" && e.name !== "AbortError") {
      showToast(`共享屏幕失败: ${e.message}`);
    }
  }
}

async function openCameraQrSign(act, onDone, getLocPayload = null) {
  if (typeof getLocPayload === "function") {
    const preCheck = getLocPayload();
    if (preCheck === false) return;
  }
  stopScreenQrModal();
  window.__neoAndroidScreenShareActive = false;

  // Prefer native Android Camera2 TextureView overlay (avoids Chromium WebView getUserMedia YUV stalls on Xiaomi/Adreno)
  if (window.AndroidCameraQr && typeof window.AndroidCameraQr.startCameraQr === "function") {
    const canvas = document.createElement("canvas");
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    const img = new Image();
    const encAttempts = new Map();
    const MAX_SAME_ENC_SENDS = 2;
    let active = true;
    let busy = false;
    let frameCount = 0;
    let preSignedOnce = false;

    const cleanupNativeCamera = (stopNative = false) => {
      active = false;
      busy = false;
      window.__neoAndroidCameraOnFrame = null;
      window.__neoAndroidCameraOnError = null;
      window.__neoAndroidCameraOnClosed = null;
      if (stopNative) {
        try { window.AndroidCameraQr.stopCameraQr(); } catch (_) {}
      }
    };

    window.__neoAndroidCameraOnClosed = () => {
      cleanupNativeCamera(false);
    };

    window.__neoAndroidCameraOnError = (name, msg) => {
      cleanupNativeCamera(false);
      if (name === "NotAllowedError") {
        showToast(msg || "未授予相机权限，请在系统设置中允许使用相机");
      } else {
        showToast(msg || "调用后置摄像头失败");
      }
    };

    window.__neoAndroidCameraOnFrame = (b64Jpeg) => {
      if (!active || busy || !b64Jpeg) return;
      busy = true;
      img.onload = async () => {
        try {
          if (!active || !img.naturalWidth || !img.naturalHeight) return;
          frameCount += 1;
          const maxSide = 960;
          const scale = Math.min(1, maxSide / Math.max(img.naturalWidth, img.naturalHeight));
          const w = Math.max(1, Math.round(img.naturalWidth * scale));
          const h = Math.max(1, Math.round(img.naturalHeight * scale));
          if (canvas.width !== w || canvas.height !== h) {
            canvas.width = w;
            canvas.height = h;
          }
          ctx.drawImage(img, 0, 0, w, h);
          const fastMode = frameCount % 5 !== 0;
          const qrText = await decodeQrFromCanvas(canvas, fastMode);
          if (qrText && active) {
            const enc = extractEncFromQrText(qrText);
            if (enc) {
              const sentCount = encAttempts.get(enc) || 0;
              if (sentCount < MAX_SAME_ENC_SENDS) {
                const nextCount = sentCount + 1;
                encAttempts.set(enc, nextCount);
                const extraLoc = typeof getLocPayload === "function" ? (getLocPayload() || {}) : {};
                try {
                  window.AndroidCameraQr.updateStatus(
                    `已捕获二维码（第 ${nextCount}/${MAX_SAME_ENC_SENDS} 次提交），等待学习通确认...`
                  );
                } catch (_) {}
                const res = await submitSignRequest(
                  act,
                  { mode: "qrcode", enc, skip_pre_sign: preSignedOnce, ...(extraLoc || {}) },
                  onDone
                );
                preSignedOnce = true;
                if (res && res.ok) {
                  cleanupNativeCamera(true);
                  return;
                }
                if (active) {
                  const reason = (res && (res.message || res.error)) || "二维码可能已过期";
                  try {
                    window.AndroidCameraQr.updateStatus(
                      nextCount >= MAX_SAME_ENC_SENDS
                        ? `未成功（${reason}），正在等待新二维码...`
                        : `第 1 次未成功（${reason}），正在自动重试...`
                    );
                  } catch (_) {}
                }
              }
            }
          }
        } catch (_) {
        } finally {
          busy = false;
        }
      };
      img.onerror = () => {
        busy = false;
      };
      img.src = "data:image/jpeg;base64," + b64Jpeg;
    };

    try {
      window.AndroidCameraQr.startCameraQr();
    } catch (err) {
      cleanupNativeCamera(false);
      showToast(`调用相机失败: ${err.message}`);
    }
    return;
  }

  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    showSignAlert("不支持调用相机", "当前环境不支持直接调用相机，请使用「上传照片」完成二维码签到。");
    return;
  }
  try {
    let stream = null;
    const constraintsList = [
      { video: { facingMode: { exact: "environment" }, width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false },
      { video: { facingMode: { ideal: "environment" }, width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false },
      { video: true, audio: false },
    ];
    let lastErr = null;
    for (const c of constraintsList) {
      try {
        stream = await navigator.mediaDevices.getUserMedia(c);
        break;
      } catch (err) {
        lastErr = err;
        // Stop immediately on explicit user permission denial
        if (err && (err.name === "NotAllowedError" || err.name === "PermissionDeniedError")) {
          throw err;
        }
      }
    }
    if (!stream) {
      throw lastErr || new Error("无法打开后置摄像头");
    }
    await startLiveQrScanModal(stream, act, onDone, getLocPayload, {
      title: "调用相机识别签到二维码",
      cameraMode: true,
      initialStatus: "正在使用后置摄像头实时扫描签到二维码...",
      hintHtml: "提示：已自动调用后置摄像头，请对准学习通签到二维码，识别后将自动提取 <code>enc</code> 并立即提交签到。",
    });
  } catch (e) {
    stopScreenQrModal();
    if (e && (e.name === "NotAllowedError" || e.name === "PermissionDeniedError")) {
      showToast("未授予相机权限，请在系统设置中允许使用相机");
    } else if (e && e.name !== "AbortError") {
      showToast(`调用相机失败: ${e.message}`);
    }
  }
}

function getSavedSignLocations() {
  return Array.isArray(state.config.sign_locations) ? state.config.sign_locations : [];
}

function resetLocationForm() {
  if ($("cfgLocEditId")) $("cfgLocEditId").value = "";
  if ($("cfgLocRemark")) $("cfgLocRemark").value = "";
  if ($("cfgLocName")) $("cfgLocName").value = "";
  if ($("cfgLocCoords")) $("cfgLocCoords").value = "";
  if ($("btnSaveSignLocation")) $("btnSaveSignLocation").textContent = "+ 保存位置";
  $("btnCancelEditLocation")?.classList.add("hidden");
}

function jumpToAddSignLocation() {
  const card = $("signCardLocation");
  if (card) {
    card.classList.remove("collapsed");
    setTimeout(() => {
      card.scrollIntoView({ behavior: "smooth", block: "center" });
      $("cfgLocRemark")?.focus();
    }, 120);
  }
}

function handleMapPointPicked(d) {
  if (!d || !d.coords) return;
  if (typeof onboardingState !== "undefined" && onboardingState.active && onboardingState.stage === 3) {
    if ($("obLocCoords")) $("obLocCoords").value = d.coords;
    showToast(`已导入地图坐标: ${d.coords}`);
    return;
  }
  const card = $("signCardLocation");
  if (card) card.classList.remove("collapsed");
  if ($("cfgLocCoords")) $("cfgLocCoords").value = d.coords;
  showToast(`已导入地图坐标: ${d.coords}`);
}

function renderSignLocations() {
  const listEl = $("signLocationList");
  const summaryEl = $("summarySignLocation");
  const locs = getSavedSignLocations();
  if (summaryEl) {
    summaryEl.textContent = locs.length ? `${locs.length} 个预设位置` : "暂未添加位置";
  }
  if (!listEl) return;
  listEl.innerHTML = "";
  if (!locs.length) {
    const empty = document.createElement("div");
    empty.className = "account-empty";
    empty.textContent = "暂无预设位置，请在下方填写信息或点击「地图选点」添加。";
    listEl.appendChild(empty);
  } else {
    for (const loc of locs) {
      const row = document.createElement("div");
      row.className = "account-item";

      const info = document.createElement("div");
      info.className = "account-info";
      const nameRow = document.createElement("div");
      nameRow.className = "account-name-row";
      const title = document.createElement("span");
      title.className = "account-user";
      title.textContent = loc.remark || loc.name || "未命名位置";
      nameRow.appendChild(title);
      info.appendChild(nameRow);

      const sub = document.createElement("div");
      sub.className = "account-remark";
      sub.textContent = `老师可见：${loc.name || "-"}  |  坐标：${loc.coords || "-"}`;
      info.appendChild(sub);

      const actions = document.createElement("div");
      actions.className = "account-actions";

      const btnEdit = document.createElement("button");
      btnEdit.className = "btn btn-xs";
      btnEdit.textContent = "编辑";
      btnEdit.onclick = (e) => {
        e.stopPropagation();
        $("cfgLocEditId").value = loc.id;
        $("cfgLocRemark").value = loc.remark || "";
        $("cfgLocName").value = loc.name || "";
        $("cfgLocCoords").value = loc.coords || "";
        $("btnSaveSignLocation").textContent = "保存修改";
        $("btnCancelEditLocation")?.classList.remove("hidden");
        $("cfgLocRemark")?.focus();
      };

      const btnDel = document.createElement("button");
      btnDel.className = "btn btn-xs";
      btnDel.textContent = "删除";
      btnDel.onclick = async (e) => {
        e.stopPropagation();
        try {
          const res = await api("/api/sign/locations/delete", "POST", { id: loc.id });
          state.config = res.config;
          renderSignLocations();
          showToast("已删除预设位置");
        } catch (err) {
          showToast(err.message);
        }
      };

      actions.appendChild(btnEdit);
      actions.appendChild(btnDel);
      row.appendChild(info);
      row.appendChild(actions);
      listEl.appendChild(row);
    }
  }

  // 同步刷新正在展示的位置签到下拉框
  document.querySelectorAll("select[data-sign-loc-select]").forEach((sel) => {
    const prev = sel.value;
    populateLocationSelect(sel, prev);
  });
}

function populateLocationSelect(sel, preferredId = "", teacherLoc = undefined) {
  if (teacherLoc !== undefined) {
    sel._teacherLoc = teacherLoc;
  }
  const tLoc = sel._teacherLoc;
  const hasTeacherCoord = !!(tLoc && tLoc.lat && tLoc.lon);
  const locs = getSavedSignLocations();
  sel.innerHTML = "";

  if (hasTeacherCoord) {
    const optT = document.createElement("option");
    optT.value = "__teacher__";
    const tName = tLoc.text ? ` · ${tLoc.text}` : "";
    optT.textContent = `🎯 老师指定位置${tName}`;
    sel.appendChild(optT);
  }

  if (!locs.length && !hasTeacherCoord) {
    const opt = document.createElement("option");
    opt.value = "";
    opt.textContent = "暂无预设位置（请点击下方「添加地址」）";
    sel.appendChild(opt);
    sel.value = "";
    return;
  }
  for (const loc of locs) {
    const opt = document.createElement("option");
    opt.value = loc.id;
    opt.textContent = loc.remark ? `${loc.remark} · ${loc.name}` : loc.name;
    sel.appendChild(opt);
  }
  const validValues = Array.from(sel.options).map((o) => o.value);
  if (preferredId && validValues.includes(preferredId)) {
    sel.value = preferredId;
  } else {
    sel.value = validValues[0] || "";
  }
}

function resolveSelectedLocation(sel) {
  if (!sel || !sel.value) return null;
  if (sel.value === "__teacher__" && sel._teacherLoc && sel._teacherLoc.lat && sel._teacherLoc.lon) {
    const tName = sel._teacherLoc.text || "指定位置";
    return {
      coords: `${sel._teacherLoc.lat},${sel._teacherLoc.lon}`,
      address: tName,
      locationRemark: sel._teacherLoc.text ? `老师指定位置 · ${sel._teacherLoc.text}` : "老师指定位置",
    };
  }
  const chosen = getSavedSignLocations().find((x) => x.id === sel.value);
  return chosen
    ? {
        coords: chosen.coords,
        address: chosen.name,
        locationRemark: chosen.remark || chosen.name,
      }
    : null;
}

function attachOptionalLocationPicker(containerEl, act) {
  if (!act || !act.requireLocation) {
    return () => ({});
  }
  const box = document.createElement("div");
  box.className = "sign-loc-addon";

  const tLoc = act.teacherLocation || {};
  const title = document.createElement("div");
  title.className = "sign-loc-addon-title";
  const parts = [];
  if (tLoc.text) parts.push(tLoc.text);
  if (tLoc.range > 0) parts.push(`半径 ${tLoc.range} 米`);
  title.textContent = parts.length
    ? `📍 已检测到附带位置限制（${parts.join("，")}），请选择签到位置：`
    : "📍 已检测到本次签到同时要求位置校验，请选择签到位置：";
  box.appendChild(title);

  const sel = document.createElement("select");
  sel.className = "input";
  sel.dataset.signLocSelect = `${act.activeId}_addon`;
  populateLocationSelect(sel, "", tLoc);
  box.appendChild(sel);

  const btnAdd = document.createElement("button");
  btnAdd.type = "button";
  btnAdd.className = "btn btn-xs btn-secondary";
  btnAdd.textContent = "+ 添加地址";
  btnAdd.onclick = () => jumpToAddSignLocation();
  box.appendChild(btnAdd);

  containerEl.appendChild(box);

  return () => {
    const resolved = resolveSelectedLocation(sel);
    if (!resolved) {
      showToast("本次签到同时需要位置，请先选择或点击「+ 添加地址」预设位置");
      jumpToAddSignLocation();
      return false;
    }
    return {
      coords: resolved.coords,
      address: resolved.address,
      locationRemark: resolved.locationRemark || resolved.address,
    };
  };
}

function closeSignHistoryDetail() {
  state.signHistoryDetailCourse = "";
  $("signHistoryDetailView")?.classList.add("hidden");
  $("signMainView")?.classList.remove("hidden");
}

window.__neoCloseSignHistoryDetail = closeSignHistoryDetail;

function openSignHistoryCourse(courseName) {
  state.signHistoryDetailCourse = courseName || "";
  renderSignHistoryDetail();
  $("signMainView")?.classList.add("hidden");
  $("signHistoryDetailView")?.classList.remove("hidden");
  const scroller = document.querySelector(".tab-content");
  if (scroller) scroller.scrollTop = 0;
}

function renderSignHistoryDetail() {
  const course = state.signHistoryDetailCourse;
  if (!course) return;
  const records = (state.signHistory || []).filter((r) => (r.courseName || "未知科目") === course);
  if ($("signHistoryDetailTitle")) $("signHistoryDetailTitle").textContent = course;
  if ($("signHistoryDetailSub")) $("signHistoryDetailSub").textContent = `共 ${records.length} 次签到成功`;
  const listEl = $("signHistoryRecordList");
  if (!listEl) return;
  listEl.innerHTML = "";

  if (!records.length) {
    const empty = document.createElement("div");
    empty.className = "account-empty";
    empty.textContent = "该科目暂无签到记录";
    listEl.appendChild(empty);
    return;
  }

  for (const rec of records) {
    const card = document.createElement("div");
    card.className = "sign-history-record";

    const top = document.createElement("div");
    top.className = "sign-history-record-top";

    const typePill = document.createElement("span");
    typePill.className = "sign-history-record-type";
    typePill.textContent = rec.signTypeLabel || "签到";

    const timeEl = document.createElement("span");
    timeEl.className = "sign-history-record-time";
    timeEl.textContent = rec.signTime || "";

    top.appendChild(typePill);
    top.appendChild(timeEl);
    card.appendChild(top);

    const locText = (rec.locationRemark || rec.locationName || "").trim();
    if (rec.hasLocation || locText) {
      const locEl = document.createElement("div");
      locEl.className = "sign-history-record-loc";
      locEl.textContent = `📍 使用位置：${locText || "已附带位置"}`;
      card.appendChild(locEl);
    }

    listEl.appendChild(card);
  }
}

function renderSignHistory() {
  const records = Array.isArray(state.signHistory) ? state.signHistory : [];
  const badge = $("signHistoryCountBadge");
  const listEl = $("signHistoryCourseList");
  if (badge) {
    badge.textContent = records.length ? `共 ${records.length} 条` : "暂无记录";
    badge.className = records.length ? "acc-status-pill logged-in" : "acc-status-pill";
  }
  if (!listEl) return;
  listEl.innerHTML = "";

  if (!records.length) {
    const empty = document.createElement("div");
    empty.className = "account-empty";
    empty.textContent = "暂无签到历史记录";
    listEl.appendChild(empty);
    if (state.signHistoryDetailCourse) renderSignHistoryDetail();
    return;
  }

  // 按科目分组并按最近一次签到时间降序（最近签到的科目天然置顶）
  const groupMap = new Map();
  for (const rec of records) {
    const name = (rec.courseName || "未知科目").trim() || "未知科目";
    let g = groupMap.get(name);
    if (!g) {
      g = { courseName: name, count: 0, latestTs: Number(rec.ts) || 0, latestTime: rec.signTime || "", latestType: rec.signTypeLabel || "" };
      groupMap.set(name, g);
    }
    g.count += 1;
    const rts = Number(rec.ts) || 0;
    if (rts > g.latestTs) {
      g.latestTs = rts;
      g.latestTime = rec.signTime || "";
      g.latestType = rec.signTypeLabel || "";
    }
  }
  const groups = Array.from(groupMap.values()).sort((a, b) => b.latestTs - a.latestTs);

  groups.forEach((g, idx) => {
    const isLatest = idx === 0;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = `sign-history-course${isLatest ? " is-latest" : ""}`;
    btn.onclick = () => openSignHistoryCourse(g.courseName);

    const left = document.createElement("div");
    left.className = "sign-history-course-left";

    const titleRow = document.createElement("div");
    titleRow.className = "sign-history-course-title-row";

    const nameEl = document.createElement("span");
    nameEl.className = "sign-history-course-name";
    nameEl.textContent = g.courseName;
    titleRow.appendChild(nameEl);

    if (isLatest) {
      const tag = document.createElement("span");
      tag.className = "sign-history-latest-tag";
      tag.textContent = "上次签到";
      titleRow.appendChild(tag);
    }
    left.appendChild(titleRow);

    const metaEl = document.createElement("div");
    metaEl.className = "sign-history-course-meta";
    metaEl.textContent = `${g.latestTime ? g.latestTime : ""} · ${g.latestType || "签到"}`;
    left.appendChild(metaEl);

    const right = document.createElement("div");
    right.className = "sign-history-course-right";
    const cntSpan = document.createElement("span");
    cntSpan.textContent = `${g.count} 次`;
    const arrow = document.createElement("span");
    arrow.className = "sign-history-arrow";
    arrow.textContent = "›";
    right.appendChild(cntSpan);
    right.appendChild(arrow);

    btn.appendChild(left);
    btn.appendChild(right);
    listEl.appendChild(btn);
  });

  if (state.signHistoryDetailCourse) {
    renderSignHistoryDetail();
  }
}

async function submitSignRequest(act, payload, onResult) {
  try {
    const resp = await fetch("/api/sign/submit", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        activeId: act.activeId,
        courseId: act.courseId,
        classId: act.classId,
        courseName: act.courseName || "",
        className: act.className || "",
        ...payload,
      }),
    });
    const res = await resp.json();
    if (res.ok) {
      state.signSignedIds[act.activeId] = true;
      if (Array.isArray(res.sign_history)) {
        state.signHistory = res.sign_history;
        renderSignHistory();
      }
      showToast(res.message || "签到成功！");
    } else if (res.message || res.error) {
      showToast(res.message || res.error);
    }
    if (onResult) onResult(res);
    return res;
  } catch (e) {
    const errRes = { ok: false, message: e.message };
    showToast(e.message);
    if (onResult) onResult(errRes);
    return errRes;
  }
}

/* 3x3 交互式九宫格手势绘制组件 */
const GESTURE_DOT_CENTERS = [
  [42, 42], [102, 42], [162, 42],
  [42, 102], [102, 102], [162, 102],
  [42, 162], [102, 162], [162, 162],
];

const GESTURE_MIDPOINTS = {
  "1-3": 2, "3-1": 2, "4-6": 5, "6-4": 5, "7-9": 8, "9-7": 8,
  "1-7": 4, "7-1": 4, "2-8": 5, "8-2": 5, "3-9": 6, "9-3": 6,
  "1-9": 5, "9-1": 5, "3-7": 5, "7-3": 5,
};

function createGesturePad(onSeqChange) {
  const box = document.createElement("div");
  box.className = "gesture-pad-box";

  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("class", "gesture-pad-svg");
  svg.setAttribute("viewBox", "0 0 204 204");

  const polyline = document.createElementNS("http://www.w3.org/2000/svg", "polyline");
  polyline.setAttribute("fill", "none");
  polyline.setAttribute("stroke", "var(--primary)");
  polyline.setAttribute("stroke-width", "4");
  polyline.setAttribute("stroke-linecap", "round");
  polyline.setAttribute("stroke-linejoin", "round");

  const tailLine = document.createElementNS("http://www.w3.org/2000/svg", "line");
  tailLine.setAttribute("stroke", "var(--primary)");
  tailLine.setAttribute("stroke-width", "3");
  tailLine.setAttribute("stroke-linecap", "round");
  tailLine.setAttribute("stroke-opacity", "0.55");
  tailLine.style.display = "none";

  svg.appendChild(polyline);
  svg.appendChild(tailLine);
  box.appendChild(svg);

  const dotEls = [];
  for (let i = 0; i < 9; i++) {
    const dot = document.createElement("div");
    dot.className = "gesture-dot";
    dot.textContent = String(i + 1);
    dot.style.left = `${GESTURE_DOT_CENTERS[i][0]}px`;
    dot.style.top = `${GESTURE_DOT_CENTERS[i][1]}px`;
    box.appendChild(dot);
    dotEls.push(dot);
  }

  let seq = [];
  let dragging = false;

  const redraw = (cursorX = null, cursorY = null) => {
    dotEls.forEach((d, idx) => d.classList.toggle("active", seq.includes(idx + 1)));
    const pts = seq.map((n) => `${GESTURE_DOT_CENTERS[n - 1][0]},${GESTURE_DOT_CENTERS[n - 1][1]}`).join(" ");
    polyline.setAttribute("points", pts);
    if (dragging && seq.length > 0 && cursorX !== null && cursorY !== null) {
      const last = GESTURE_DOT_CENTERS[seq[seq.length - 1] - 1];
      tailLine.setAttribute("x1", String(last[0]));
      tailLine.setAttribute("y1", String(last[1]));
      tailLine.setAttribute("x2", String(cursorX));
      tailLine.setAttribute("y2", String(cursorY));
      tailLine.style.display = "";
    } else {
      tailLine.style.display = "none";
    }
    if (onSeqChange) onSeqChange(seq.join(""));
  };

  const addDot = (n) => {
    if (seq.includes(n)) return;
    if (seq.length > 0) {
      const prev = seq[seq.length - 1];
      const mid = GESTURE_MIDPOINTS[`${prev}-${n}`];
      if (mid && !seq.includes(mid)) seq.push(mid);
    }
    seq.push(n);
  };

  const hitTest = (clientX, clientY) => {
    const rect = box.getBoundingClientRect();
    const x = ((clientX - rect.left) / rect.width) * 204;
    const y = ((clientY - rect.top) / rect.height) * 204;
    for (let i = 0; i < 9; i++) {
      const dx = x - GESTURE_DOT_CENTERS[i][0];
      const dy = y - GESTURE_DOT_CENTERS[i][1];
      if (Math.hypot(dx, dy) <= 22) {
        addDot(i + 1);
      }
    }
    redraw(x, y);
  };

  box.addEventListener("pointerdown", (e) => {
    e.preventDefault();
    box.setPointerCapture?.(e.pointerId);
    seq = [];
    dragging = true;
    hitTest(e.clientX, e.clientY);
  });
  box.addEventListener("pointermove", (e) => {
    if (!dragging) return;
    e.preventDefault();
    hitTest(e.clientX, e.clientY);
  });
  const finishDrag = () => {
    if (!dragging) return;
    dragging = false;
    redraw();
  };
  box.addEventListener("pointerup", finishDrag);
  box.addEventListener("pointercancel", finishDrag);

  return {
    el: box,
    getSequence: () => seq.join(""),
    setSequence: (str) => {
      seq = [];
      for (const ch of String(str || "")) {
        const n = Number(ch);
        if (n >= 1 && n <= 9 && !seq.includes(n)) seq.push(n);
      }
      dragging = false;
      redraw();
    },
    clear: () => {
      seq = [];
      dragging = false;
      redraw();
    },
  };
}

function renderSignActivities(activities) {
  state.signActivities = activities || [];
  const listEl = $("signActiveList");
  if (!listEl) return;
  listEl.innerHTML = "";

  if (!state.signActivities.length) {
    listEl.classList.add("hidden");
    return;
  }
  listEl.classList.remove("hidden");

  for (const act of state.signActivities) {
    const curAcc = (state.activeAccount || "").trim();
    const signedInHistory = (state.signHistory || []).some(
      (h) =>
        h &&
        h.activeId &&
        String(h.activeId) === String(act.activeId) &&
        (!h.username || !curAcc || h.username === curAcc)
    );
    const isSigned = !!(act.signed || state.signSignedIds[act.activeId] || signedInHistory);
    if (isSigned) {
      state.signSignedIds[act.activeId] = true;
    }

    const item = document.createElement("div");
    item.className = "sign-activity-item";

    const head = document.createElement("div");
    head.className = "sign-activity-head";

    const left = document.createElement("div");
    left.className = "flex-1";
    const courseEl = document.createElement("div");
    courseEl.className = "sign-activity-course";
    courseEl.textContent = act.courseName || "未知课程";
    const subEl = document.createElement("div");
    subEl.className = "sign-activity-sub";
    subEl.textContent = `${act.className ? act.className + " · " : ""}${act.name || act.signTypeLabel}`;
    left.appendChild(courseEl);
    left.appendChild(subEl);

    const pillGroup = document.createElement("div");
    pillGroup.className = "sign-pill-group";

    const pill = document.createElement("span");
    pill.className = "sign-type-pill";
    pill.textContent = act.signTypeLabel;

    const statusPill = document.createElement("span");
    statusPill.className = `sign-status-pill ${isSigned ? "signed" : "unsigned"}`;
    statusPill.textContent = isSigned ? "已签到" : "未签到";

    pillGroup.appendChild(pill);
    pillGroup.appendChild(statusPill);
    head.appendChild(left);
    head.appendChild(pillGroup);
    item.appendChild(head);

    if (isSigned) {
      listEl.appendChild(item);
      continue;
    }

    const bodyWrap = document.createElement("div");
    bodyWrap.className = "sign-activity-body";

    const resultEl = document.createElement("div");
    resultEl.className = "sign-item-result hidden";

    const showItemResult = (ok, msg) => {
      if (ok) {
        statusPill.className = "sign-status-pill signed";
        statusPill.textContent = "已签到";
        bodyWrap.classList.add("hidden");
        resultEl.classList.add("hidden");
      } else {
        resultEl.textContent = msg || "签到失败";
        resultEl.className = "sign-item-result err";
      }
    };

    // 1. 普通签到：单个按钮直接签到
    if (act.signType === "general") {
      const btn = document.createElement("button");
      btn.className = "btn btn-primary";
      btn.textContent = "✓ 点击立即签到";
      btn.onclick = async () => {
        btn.disabled = true;
        btn.textContent = "正在签到...";
        const res = await submitSignRequest(act, { mode: "general" }, (r) => showItemResult(r.ok, r.message || r.error));
        btn.disabled = false;
        btn.textContent = res.ok ? "✓ 已完成签到" : "✓ 点击立即签到";
      };
      bodyWrap.appendChild(btn);
    }

    // 2. 拍照 / 扫脸签到：明确提示学习通客户端校验，需使用手机 App 完成，并在安卓端提供一键跳转学习通按钮
    else if (act.signType === "photo") {
      const isFace = Boolean(act.isFace) || /人脸|扫脸|刷脸/.test(act.name || act.signTypeLabel || "");
      const notice = document.createElement("div");
      notice.className = "sign-photo-notice";
      notice.innerHTML = isFace
        ? "<strong>需使用手机学习通 App 完成扫脸签到</strong><br>" +
          "超星学习通已对扫脸 / 拍照签到启用客户端活体与加密校验，无法代签，请直接打开手机端「学习通 App」完成本次签到。"
        : "<strong>需使用手机学习通 App 完成拍照 / 扫脸签到</strong><br>" +
          "超星学习通已对拍照 / 扫脸签到启用更高强度的客户端加密签名校验，无法绕过或由桌面端替代提交，请直接打开手机端「学习通 App」现场完成本次签到。";
      bodyWrap.appendChild(notice);

      if (window.AndroidChaoxingApp && typeof window.AndroidChaoxingApp.openChaoxingApp === "function") {
        const btnOpenCx = document.createElement("button");
        btnOpenCx.className = "btn btn-primary";
        btnOpenCx.style.width = "100%";
        btnOpenCx.style.marginTop = "8px";
        btnOpenCx.textContent = "跳转到学习通";
        btnOpenCx.onclick = () => {
          try {
            const ok = window.AndroidChaoxingApp.openChaoxingApp();
            if (!ok) {
              showToast("未检测到已安装的「学习通」App");
            }
          } catch (err) {
            showToast(`打开学习通失败: ${err.message}`);
          }
        };
        bodyWrap.appendChild(btnOpenCx);
      }
    }

    // 3. 位置签到：Win11 ComboBox 选择预设位置 + 下方「添加地址」跳转
    else if (act.signType === "location") {
      const sel = document.createElement("select");
      sel.className = "input";
      sel.dataset.signLocSelect = act.activeId;
      populateLocationSelect(sel, "", act.teacherLocation || null);
      bodyWrap.appendChild(sel);

      const btnSignLoc = document.createElement("button");
      btnSignLoc.className = "btn btn-primary";
      btnSignLoc.textContent = "✓ 使用选中位置签到";
      btnSignLoc.onclick = async () => {
        const resolved = resolveSelectedLocation(sel);
        if (!resolved) {
          showToast("请先点击下方「添加地址」预设一个位置");
          jumpToAddSignLocation();
          return;
        }
        btnSignLoc.disabled = true;
        btnSignLoc.textContent = "正在提交位置签到...";
        await submitSignRequest(
          act,
          {
            mode: "location",
            coords: resolved.coords,
            address: resolved.address,
            locationRemark: resolved.locationRemark || resolved.address,
          },
          (r) => showItemResult(r.ok, r.message || r.error)
        );
        btnSignLoc.disabled = false;
        btnSignLoc.textContent = "✓ 使用选中位置签到";
      };
      bodyWrap.appendChild(btnSignLoc);

      const btnAddLoc = document.createElement("button");
      btnAddLoc.className = "btn btn-sm btn-secondary";
      btnAddLoc.textContent = "+ 添加地址";
      btnAddLoc.onclick = () => jumpToAddSignLocation();
      bodyWrap.appendChild(btnAddLoc);
    }

    // 4. 手势签到：九宫格自己拉 + 选择 AI 上传照片识别（含附带位置选项）
    else if (act.signType === "gesture") {
      const getLocPayload = attachOptionalLocationPicker(bodyWrap, act);

      const seqRow = document.createElement("div");
      seqRow.className = "gesture-seq-row";
      const seqLabel = document.createElement("span");
      seqLabel.innerHTML = '当前手势：<span class="gesture-seq-val">未绘制</span>';
      const seqValEl = seqLabel.querySelector(".gesture-seq-val");

      const btnReset = document.createElement("button");
      btnReset.className = "btn btn-xs";
      btnReset.textContent = "重绘";

      const pad = createGesturePad((seq) => {
        seqValEl.textContent = seq || "未绘制";
      });
      btnReset.onclick = () => pad.clear();

      seqRow.appendChild(seqLabel);
      seqRow.appendChild(btnReset);
      bodyWrap.appendChild(seqRow);
      bodyWrap.appendChild(pad.el);

      const btnSubmitManual = document.createElement("button");
      btnSubmitManual.className = "btn btn-primary";
      btnSubmitManual.textContent = "✓ 提交九宫格手势签到";
      btnSubmitManual.onclick = async () => {
        const seq = pad.getSequence();
        if (seq.length < 3) {
          showToast("请先在上方九宫格中拖动绘制手势（至少连接 3 个点）");
          return;
        }
        const locExtra = getLocPayload();
        if (locExtra === false) return;
        btnSubmitManual.disabled = true;
        btnSubmitManual.textContent = "校验并签到中...";
        await submitSignRequest(act, { mode: "gesture", signCode: seq, ...locExtra }, (r) => {
          showItemResult(r.ok, r.message || r.error);
          if (!r.ok && r.code_invalid) {
            showSignAlert("手势签到校验失败", `手势不正确（${r.message || "校验未通过"}），请核对老师展示的手势后重新绘制，避免多次输错被锁死。`);
          }
        });
        btnSubmitManual.disabled = false;
        btnSubmitManual.textContent = "✓ 提交九宫格手势签到";
      };
      bodyWrap.appendChild(btnSubmitManual);

      // 选项 2：选择 AI 上传照片自动识别并填入
      const aiDiv = document.createElement("div");
      aiDiv.className = "gesture-divider";
      aiDiv.textContent = "或选择 AI 上传手势照片自动识别填入：";
      bodyWrap.appendChild(aiDiv);

      const aiRow = document.createElement("div");
      aiRow.className = "inline-row";

      const aiSel = document.createElement("select");
      aiSel.className = "input flex-1";
      aiSel.dataset.gestureAiSelect = String(act.activeId || "1");
      populateProviderDropdown(
        aiSel,
        state.config.ai_provider || "",
        "暂无可用 AI 引擎（请先去设置配置）"
      );

      // AI 识图实时呼吸闪光 + 秒表状态栏（同主控制台做题样式，防止误以为卡住）
      const aiStopwatch = document.createElement("div");
      aiStopwatch.className = "stopwatch-box hidden";
      aiStopwatch.innerHTML =
        '<div class="stopwatch-left">' +
        '  <span class="pulse-dot"></span>' +
        '  <span class="stopwatch-stage">正在调用 AI 识别手势图案...</span>' +
        "</div>" +
        '<div class="stopwatch-clock">00:00.0</div>';
      const aiStageEl = aiStopwatch.querySelector(".stopwatch-stage");
      const aiClockEl = aiStopwatch.querySelector(".stopwatch-clock");
      let aiSwTimer = null;

      const startAiPulse = (stageText) => {
        const t0 = Date.now();
        aiStageEl.textContent = stageText;
        aiClockEl.textContent = "00:00.0";
        aiStopwatch.classList.remove("hidden");
        pad.el.classList.add("ai-scanning");
        clearInterval(aiSwTimer);
        aiSwTimer = setInterval(() => {
          aiClockEl.textContent = formatStopwatch(Date.now() - t0);
        }, 100);
      };

      const stopAiPulse = () => {
        clearInterval(aiSwTimer);
        aiSwTimer = null;
        aiStopwatch.classList.add("hidden");
        pad.el.classList.remove("ai-scanning");
      };

      const btnAiGesture = document.createElement("button");
      btnAiGesture.className = "btn btn-sm";
      btnAiGesture.textContent = "AI 上传照片识图";
      btnAiGesture.onclick = async () => {
        if (!aiSel.value) {
          showToast("暂无可用 AI 引擎，请先在「账号与 AI 设置」填写 API Key 或登录 CLI 账号");
          return;
        }
        const locExtra = getLocPayload();
        if (locExtra === false) return;
        const file = await pickLocalImageFile();
        if (!file) return;
        btnAiGesture.disabled = true;
        btnAiGesture.textContent = "AI 识别中...";
        startAiPulse(`正在调用 ${aiSel.value} 识别手势图案...`);
        try {
          const dataUrl = await readFileAsDataUrl(file);
          const rec = await api("/api/sign/gesture-ai", "POST", {
            image_b64: dataUrl,
            provider: aiSel.value,
          });
          const seq = rec.gesture || "";
          pad.setSequence(seq);
          aiStageEl.textContent = `已识别手势 ${seq}，正在校验并提交签到...`;
          const signRes = await submitSignRequest(act, { mode: "gesture", signCode: seq, ...locExtra }, (r) => {
            showItemResult(r.ok, r.message || r.error);
          });
          if (!signRes.ok) {
            pad.clear();
            showSignAlert(
              "⚠ 手势签到识别错误",
              `手势签到识别错误（AI 识别结果：${seq || "空"}，接口提示：${signRes.message || "手势不正确"}）。\n\n继续错误尝试可能会导致锁死不允许签到，请直接在上方九宫格中自行手动拉取！`
            );
          }
        } catch (err) {
          pad.clear();
          showItemResult(false, err.message);
          showSignAlert(
            "⚠ 手势签到识别错误",
            `手势签到识别错误（${err.message}）。\n\n可能会导致锁死不允许签到，请直接在上方九宫格中自行手动拉取！`
          );
        } finally {
          stopAiPulse();
          btnAiGesture.disabled = false;
          btnAiGesture.textContent = "AI 上传照片识图";
        }
      };

      aiRow.appendChild(aiSel);
      aiRow.appendChild(btnAiGesture);
      bodyWrap.appendChild(aiRow);
      bodyWrap.appendChild(aiStopwatch);
    }

    // 5. 签到码签到：单个居中大数字框（支持 4-8 位纯数字，含附带位置选项）
    else if (act.signType === "code") {
      const getLocPayload = attachOptionalLocationPicker(bodyWrap, act);

      const wrap = document.createElement("div");
      wrap.className = "sign-code-wrap";

      const codeInput = document.createElement("input");
      codeInput.type = "text";
      codeInput.inputMode = "numeric";
      codeInput.autocomplete = "off";
      codeInput.maxLength = 8;
      codeInput.className = "sign-code-single";
      codeInput.placeholder = "输入 4-8 位数字签到码";
      codeInput.setAttribute("aria-label", "4至8位数字签到码");

      codeInput.addEventListener("beforeinput", (e) => {
        if (e.data && /\D/.test(e.data)) e.preventDefault();
      });
      codeInput.addEventListener("input", () => {
        const cleaned = codeInput.value.replace(/\D/g, "").slice(0, 8);
        if (codeInput.value !== cleaned) codeInput.value = cleaned;
      });
      codeInput.addEventListener("paste", (e) => {
        e.preventDefault();
        const pasted = (e.clipboardData?.getData("text") || "").replace(/\D/g, "").slice(0, 8);
        codeInput.value = pasted;
      });
      codeInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") btnSubmitCode.click();
      });

      wrap.appendChild(codeInput);
      bodyWrap.appendChild(wrap);

      const btnSubmitCode = document.createElement("button");
      btnSubmitCode.className = "btn btn-primary";
      btnSubmitCode.textContent = "✓ 提交签到码";
      btnSubmitCode.onclick = async () => {
        const code = codeInput.value.trim();
        if (!/^\d{4,8}$/.test(code)) {
          showToast("请输入 4~8 位纯数字签到码");
          codeInput.focus();
          return;
        }
        const locExtra = getLocPayload();
        if (locExtra === false) return;
        btnSubmitCode.disabled = true;
        btnSubmitCode.textContent = "校验并签到中...";
        await submitSignRequest(act, { mode: "code", signCode: code, ...locExtra }, (r) => showItemResult(r.ok, r.message || r.error));
        btnSubmitCode.disabled = false;
        btnSubmitCode.textContent = "✓ 提交签到码";
      };
      bodyWrap.appendChild(btnSubmitCode);
    }

    // 6. 二维码签到：上传照片 + 共享屏幕 + 安卓端调用后置相机（含附带位置选项）
    else if (act.signType === "qrcode") {
      const getLocPayload = attachOptionalLocationPicker(bodyWrap, act);

      const btnRow = document.createElement("div");
      btnRow.className = "btn-grid";

      const btnQrPhoto = document.createElement("button");
      btnQrPhoto.className = "btn btn-sm btn-primary";
      btnQrPhoto.textContent = "上传照片";
      btnQrPhoto.onclick = async () => {
        const locExtra = getLocPayload();
        if (locExtra === false) return;
        const file = await pickLocalImageFile();
        if (!file) return;
        btnQrPhoto.disabled = true;
        btnQrPhoto.textContent = "识别中...";
        try {
          const qrText = await decodeQrFromImageFile(file);
          const enc = extractEncFromQrText(qrText);
          if (!enc) {
            showItemResult(false, qrText ? `已扫到二维码但不是学习通签到码: ${qrText.slice(0, 60)}` : "未能从照片中识别出二维码，请确保二维码清晰完整。");
            return;
          }
          await submitSignRequest(act, { mode: "qrcode", enc, ...locExtra }, (r) => showItemResult(r.ok, r.message || r.error));
        } catch (err) {
          showItemResult(false, err.message);
        } finally {
          btnQrPhoto.disabled = false;
          btnQrPhoto.textContent = "上传照片";
        }
      };

      const btnQrScreen = document.createElement("button");
      btnQrScreen.className = "btn btn-sm";
      btnQrScreen.textContent = "共享屏幕";
      btnQrScreen.onclick = () =>
        openScreenShareQrSign(act, (r) => showItemResult(r.ok, r.message || r.error), getLocPayload);

      btnRow.appendChild(btnQrPhoto);
      btnRow.appendChild(btnQrScreen);

      // 仅在安卓版显示「调用相机」，自动打开后置摄像头实时识别二维码
      const isAndroidApp = Boolean(window.AndroidScreenShare || window.AndroidDebugLogBridge);
      if (isAndroidApp) {
        const btnQrCamera = document.createElement("button");
        btnQrCamera.className = "btn btn-sm btn-primary";
        btnQrCamera.style.gridColumn = "1 / -1";
        btnQrCamera.textContent = "调用相机";
        btnQrCamera.onclick = () =>
          openCameraQrSign(act, (r) => showItemResult(r.ok, r.message || r.error), getLocPayload);
        btnRow.appendChild(btnQrCamera);
      }

      bodyWrap.appendChild(btnRow);

      const qrHint = document.createElement("div");
      qrHint.className = "hint";
      qrHint.textContent = "💡 提示：共享屏幕可配合「和同班同学打视频电话」，共享视频画面后系统将自动实时识别动态二维码并立即签到。";
      bodyWrap.appendChild(qrHint);
    }

    if (
      act.signType !== "photo" &&
      act.isFace &&
      window.AndroidChaoxingApp &&
      typeof window.AndroidChaoxingApp.openChaoxingApp === "function"
    ) {
      const btnOpenCxExtra = document.createElement("button");
      btnOpenCxExtra.className = "btn btn-primary";
      btnOpenCxExtra.style.width = "100%";
      btnOpenCxExtra.style.marginTop = "8px";
      btnOpenCxExtra.textContent = "跳转到学习通";
      btnOpenCxExtra.onclick = () => {
        try {
          const ok = window.AndroidChaoxingApp.openChaoxingApp();
          if (!ok) {
            showToast("未检测到已安装的「学习通」App");
          }
        } catch (err) {
          showToast(`打开学习通失败: ${err.message}`);
        }
      };
      bodyWrap.appendChild(btnOpenCxExtra);
    }

    item.appendChild(bodyWrap);
    item.appendChild(resultEl);
    listEl.appendChild(item);
  }

  // 自动将动态生成的下拉框升级为 Windows 11 原生 ComboBox
  enhanceFluentSelects();
}

function bindSignEvents() {
  $("btnDetectSigns")?.addEventListener("click", async () => {
    const btn = $("btnDetectSigns");
    const badge = $("signScanBadge");
    const statusEl = $("signDetectStatus");
    btn.disabled = true;
    btn.textContent = "正在扫描全部课程签到...";
    if (badge) {
      badge.className = "acc-status-pill";
      badge.textContent = "检测中...";
    }
    try {
      const res = await api("/api/sign/detect", "POST", {});
      const cnt = res.courses_count || 0;
      const acts = res.activities || [];
      renderSignActivities(acts);
      if (!acts.length) {
        if (badge) {
          badge.className = "acc-status-pill";
          badge.textContent = "无签到";
        }
        statusEl.className = "status-text";
        statusEl.textContent = `未检测到正在进行的签到活动（已检测 ${cnt} 门课程）。`;
        showToast("当前所有科目均没有正在进行的签到");
      } else {
        if (badge) {
          badge.className = "acc-status-pill logged-in";
          badge.textContent = `${acts.length} 个签到`;
        }
        statusEl.className = "status-text ok";
        statusEl.textContent = `已扫描 ${cnt} 门课程，检测到 ${acts.length} 个进行中的签到活动：`;
        showToast(`检测到 ${acts.length} 个签到活动！`);
      }
    } catch (e) {
      if (badge) {
        badge.className = "acc-status-pill";
        badge.textContent = "检测失败";
      }
      statusEl.className = "status-text warn";
      statusEl.textContent = e.message;
      showToast(e.message);
    } finally {
      btn.disabled = false;
      btn.textContent = "🔍 一键检测所有科目是否存在签到";
    }
  });

  // 位置签到设置：打开内置免登录中文地图选点、保存位置、取消编辑
  $("btnOpenBaiduMap")?.addEventListener("click", async () => {
    try {
      await api("/api/sign/map-picker", "POST", {});
      showToast("已打开内置免登录地图选点窗口，搜索或点击位置后确认即可导入");
    } catch (e) {
      showToast(e.message);
    }
  });

  $("btnSaveSignLocation")?.addEventListener("click", async () => {
    const id = $("cfgLocEditId").value.trim();
    const remark = $("cfgLocRemark").value.trim();
    const name = $("cfgLocName").value.trim();
    const coords = $("cfgLocCoords").value.trim();
    if (!name) {
      showToast("请填写老师可见的「位置名称」");
      $("cfgLocName")?.focus();
      return;
    }
    if (!coords) {
      showToast("请填写坐标或点击「地图选点」自动导入");
      $("cfgLocCoords")?.focus();
      return;
    }
    try {
      const res = await api("/api/sign/locations/save", "POST", { id, remark, name, coords });
      state.config = res.config;
      resetLocationForm();
      renderSignLocations();
      showToast(id ? "位置信息已更新" : "已添加预设位置");
    } catch (e) {
      showToast(e.message);
    }
  });

  $("btnCancelEditLocation")?.addEventListener("click", () => resetLocationForm());

  // 签到历史详情页返回按钮
  $("btnSignHistoryBack")?.addEventListener("click", closeSignHistoryDetail);

  // 共享屏幕扫码弹窗关闭
  $("btnScreenQrClose")?.addEventListener("click", stopScreenQrModal);

  // 警告弹窗关闭
  $("btnSignAlertClose")?.addEventListener("click", closeSignAlert);
  $("btnSignAlertOk")?.addEventListener("click", closeSignAlert);

  // 签到支持类型「了解更多」弹窗
  const openSignSupportModal = () => {
    const m = $("modalSignSupport");
    if (!m) return;
    m.classList.remove("modal-closing", "hidden");
  };
  const closeSignSupportModal = () => {
    const m = $("modalSignSupport");
    if (!m || m.classList.contains("hidden")) return;
    if (isMotionReduced()) {
      m.classList.remove("modal-closing");
      m.classList.add("hidden");
      return;
    }
    m.classList.add("modal-closing");
    setTimeout(() => {
      m.classList.add("hidden");
      m.classList.remove("modal-closing");
    }, 175);
  };
  $("btnSignSupportMore")?.addEventListener("click", openSignSupportModal);
  $("btnSignSupportClose")?.addEventListener("click", closeSignSupportModal);
  $("btnSignSupportOk")?.addEventListener("click", closeSignSupportModal);
  $("modalSignSupport")?.addEventListener("click", (ev) => {
    if (ev.target === $("modalSignSupport")) closeSignSupportModal();
  });
}

let _lastNotifiedModalOpen = false;
function syncWebModalState() {
  const anyOpen = Array.from(document.querySelectorAll(".modal")).some(
    (m) => !m.classList.contains("hidden") && !m.classList.contains("modal-closing")
  );
  document.body.classList.toggle("modal-open", anyOpen);
  if (anyOpen !== _lastNotifiedModalOpen) {
    _lastNotifiedModalOpen = anyOpen;
    api("/api/ui/modal-state", "POST", { open: anyOpen }).catch(() => {});
  }
}

function initModalStateObserver() {
  if (typeof MutationObserver === "undefined") return;
  const obs = new MutationObserver(() => syncWebModalState());
  document.querySelectorAll(".modal").forEach((m) => {
    obs.observe(m, { attributes: true, attributeFilter: ["class"] });
  });
  syncWebModalState();
}

/* ==================== 初次启动使用教程（Windows 11 Fluent OOBE 引导） ==================== */

const onboardingState = {
  active: false,
  stage: 0,
  selectedProvider: "",
  introTimer: null,
  outroTimer: null,
  exitTimer: null,
  configHeightTimer: null,
  cliStatus: {},
  mountedCard: null,
};

function isMotionReduced() {
  return (
    document.documentElement.dataset.motion === "reduced" ||
    (window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches)
  );
}

function getOnboardingAiCatalog() {
  const catalog = Array.isArray(state.presets.ai_provider_catalog)
    ? state.presets.ai_provider_catalog
    : [];
  if (catalog.length) return catalog;
  return (state.presets.ai_providers || []).map((name, idx) => ({
    name,
    id: `provider_${idx}`,
    badge: "AI 接口",
    tagline: "可在「账号与 AI 设置」中完成详细参数配置",
    auth_type: "generic",
    model_count: 0,
  }));
}

function clearOnboardingTimers() {
  clearTimeout(onboardingState.introTimer);
  clearTimeout(onboardingState.outroTimer);
  clearTimeout(onboardingState.exitTimer);
  clearTimeout(onboardingState.configHeightTimer);
  onboardingState.introTimer = null;
  onboardingState.outroTimer = null;
  onboardingState.exitTimer = null;
  onboardingState.configHeightTimer = null;
}

function restoreMountedAiCard() {
  const m = onboardingState.mountedCard;
  if (!m) return;
  try {
    if (m.stripEl && m.cardEl && m.collapseEl) {
      m.cardEl.insertBefore(m.stripEl, m.collapseEl);
    }
    if (m.bodyEl && m.collapseEl) {
      m.collapseEl.appendChild(m.bodyEl);
    }
  } catch (_) {}
  onboardingState.mountedCard = null;
}

function renderOnboardingSavedAccounts() {
  const wrap = $("obSavedAccWrap");
  const list = $("obSavedAccList");
  if (!wrap || !list) return;
  const accounts = Array.isArray(state.config.saved_accounts) ? state.config.saved_accounts : [];
  list.innerHTML = "";
  if (!accounts.length) {
    wrap.classList.add("hidden");
    return;
  }
  wrap.classList.remove("hidden");
  for (const acc of accounts) {
    const chip = document.createElement("span");
    chip.className = "ob-chip";
    chip.textContent = acc.remark ? `${acc.username} (${acc.remark})` : acc.username;
    list.appendChild(chip);
  }
}

function buildOnboardingProviderConfigInner(entry) {
  const inner = document.createElement("div");
  inner.className = "ob-provider-config-inner";

  // 优先直接挂载主界面中对应的完整实时 AI 配置面板（100% 功能一致：API Key/模型/刷新/思考深度/调用来源/自定义路径/按需下载进度条/登录授权/检测状态/卸载内置）
  const liveCard = entry && entry.id
    ? document.querySelector(`.ai-card[data-ai-card="${entry.id}"]`)
    : null;
  if (liveCard) {
    const collapseEl = liveCard.querySelector(".ai-card-collapse");
    const bodyEl = collapseEl ? collapseEl.querySelector(".ai-card-body") : null;
    const stripEl = liveCard.querySelector(".cli-dl-strip");
    if (bodyEl && collapseEl) {
      if (stripEl) inner.appendChild(stripEl);
      inner.appendChild(bodyEl);
      onboardingState.mountedCard = { cardEl: liveCard, bodyEl, stripEl, collapseEl };
      return inner;
    }
  }

  // 兜底：若未来仅在 AI_PROVIDERS 中新增接口而尚未建专属卡片，依然自动展示说明与选中反馈
  const info = document.createElement("div");
  info.className = "status-text ok";
  info.textContent = `已选择「${entry.name}」作为默认推理引擎，保存后可在「账号与 AI 设置」中微调详细参数。`;
  inner.appendChild(info);
  return inner;
}

function renderOnboardingProviderConfig(entry, animate = true) {
  const box = $("obProviderConfigBox");
  if (!box) return;
  clearTimeout(onboardingState.configHeightTimer);
  closeFluentFlyout(true);

  const wasHidden = box.classList.contains("hidden");
  const reduced = isMotionReduced();
  const prevHeight = !wasHidden ? box.getBoundingClientRect().height : 0;

  // 先将上一次挂载的真实 AI 面板归还至设置页卡片原位，避免 innerHTML 清空破坏 DOM
  restoreMountedAiCard();

  if (!entry) {
    box.classList.add("hidden");
    box.innerHTML = "";
    box.style.height = "";
    box.style.overflow = "";
    return;
  }

  box.classList.remove("hidden");
  box.style.transition = "none";
  box.style.height = "auto";
  box.innerHTML = "";
  const inner = buildOnboardingProviderConfigInner(entry);
  if (animate && !reduced) {
    inner.classList.add("ob-config-swap");
  }
  box.appendChild(inner);
  enhanceFluentSelects();

  // 自动检测当前选中的模型连接状态
  if (entry.id && API_PROVIDER_SPECS[entry.id]) {
    const spec = API_PROVIDER_SPECS[entry.id];
    const curKey = ($(spec.keyEl)?.value || "").trim();
    if (curKey && curKey !== state.lastCheckedApiKey[entry.id] && !state.checkingApi[entry.id]) {
      checkApiProviderStatus(entry.id, { preferFlash: false, silent: true });
    }
  } else if (entry.auth_type === "cli_auth" && entry.cli_target) {
    if (!onboardingState.cliStatus[entry.cli_target] && !state.checkingCli[entry.cli_target]) {
      checkCliStatus(entry.cli_target);
    }
  }

  if (!animate || reduced || wasHidden || prevHeight <= 0) {
    box.style.height = "";
    box.style.overflow = "";
    box.style.transition = "";
    return;
  }

  // 平滑高度变形（oldH -> newH），避免不同模型配置区切换时生硬跳动
  const nextHeight = box.getBoundingClientRect().height;
  if (Math.abs(nextHeight - prevHeight) < 1) {
    box.style.height = "";
    box.style.overflow = "";
    box.style.transition = "";
    return;
  }

  box.style.overflow = "hidden";
  box.style.height = `${prevHeight}px`;
  void box.offsetHeight;
  box.style.transition = "height 280ms var(--ease-decelerate)";
  box.style.height = `${nextHeight}px`;

  onboardingState.configHeightTimer = setTimeout(() => {
    box.style.height = "";
    box.style.overflow = "";
    box.style.transition = "";
  }, 300);
}

function selectOnboardingProvider(providerName) {
  if (!providerName || onboardingState.selectedProvider === providerName) return;
  onboardingState.selectedProvider = providerName;
  const catalog = getOnboardingAiCatalog();
  const listEl = $("obProviderList");
  if (listEl) {
    // 原地切换选中态，不重建卡片 DOM，确保边框/高亮/单选点弹簧动画丝滑衔接
    listEl.querySelectorAll(".ob-provider-card").forEach((card) => {
      card.classList.toggle("selected", card.dataset.providerName === providerName);
    });
  }
  const entry = catalog.find((c) => c.name === providerName) || null;
  renderOnboardingProviderConfig(entry, true);
}

function renderOnboardingProviders() {
  const listEl = $("obProviderList");
  if (!listEl) return;
  const catalog = getOnboardingAiCatalog();
  if (
    !onboardingState.selectedProvider ||
    !catalog.some((c) => c.name === onboardingState.selectedProvider)
  ) {
    onboardingState.selectedProvider =
      (catalog.find((c) => c.name === state.config.ai_provider) || catalog[0] || {}).name || "";
  }

  listEl.innerHTML = "";
  let selectedEntry = null;

  catalog.forEach((entry, idx) => {
    const isSel = entry.name === onboardingState.selectedProvider;
    if (isSel) selectedEntry = entry;

    const card = document.createElement("button");
    card.type = "button";
    card.dataset.providerName = entry.name;
    card.className = `ob-provider-card ob-provider-enter${isSel ? " selected" : ""}`;
    card.style.setProperty("--ob-card-delay", `${Math.min(idx * 55, 280)}ms`);

    const radio = document.createElement("span");
    radio.className = "ob-provider-radio";
    card.appendChild(radio);

    const main = document.createElement("div");
    main.className = "ob-provider-main";

    const top = document.createElement("div");
    top.className = "ob-provider-top";

    const nameEl = document.createElement("span");
    nameEl.className = "ob-provider-name";
    nameEl.textContent = entry.name;
    top.appendChild(nameEl);

    if (entry.badge) {
      const badgeEl = document.createElement("span");
      badgeEl.className = "ob-provider-badge";
      badgeEl.textContent = entry.badge;
      top.appendChild(badgeEl);
    }

    if (entry.model_count > 0) {
      const cntEl = document.createElement("span");
      cntEl.className = "ob-provider-count";
      cntEl.textContent = `${entry.model_count} 个预设模型`;
      top.appendChild(cntEl);
    }

    main.appendChild(top);

    if (entry.tagline) {
      const tagEl = document.createElement("div");
      tagEl.className = "ob-provider-tagline";
      tagEl.textContent = entry.tagline;
      main.appendChild(tagEl);
    }

    card.appendChild(main);
    card.onclick = () => selectOnboardingProvider(entry.name);
    listEl.appendChild(card);
  });

  renderOnboardingProviderConfig(selectedEntry, false);
}

function renderOnboardingLocations() {
  const listEl = $("obLocList");
  const countEl = $("obLocCount");
  const locs = getSavedSignLocations();
  if (countEl) countEl.textContent = String(locs.length);
  if (!listEl) return;
  listEl.innerHTML = "";
  if (!locs.length) {
    const empty = document.createElement("div");
    empty.className = "account-empty";
    empty.textContent = "暂未添加常用地点，可用上方表单或「地图选点」添加，也可直接跳过。";
    listEl.appendChild(empty);
    return;
  }
  for (const loc of locs) {
    const row = document.createElement("div");
    row.className = "ob-loc-item";

    const info = document.createElement("div");
    info.className = "ob-loc-info";
    const title = document.createElement("div");
    title.className = "ob-loc-title";
    title.textContent = loc.remark || loc.name || "未命名地点";
    const sub = document.createElement("div");
    sub.className = "ob-loc-sub";
    sub.textContent = `${loc.name || "-"} · ${loc.coords || "-"}`;
    info.appendChild(title);
    info.appendChild(sub);

    const btnDel = document.createElement("button");
    btnDel.type = "button";
    btnDel.className = "btn btn-xs";
    btnDel.textContent = "删除";
    btnDel.onclick = async () => {
      try {
        const res = await api("/api/sign/locations/delete", "POST", { id: loc.id });
        state.config = res.config;
        renderSignLocations();
        renderOnboardingLocations();
        showToast("已删除该常用地点");
      } catch (e) {
        showToast(e.message);
      }
    };

    row.appendChild(info);
    row.appendChild(btnDel);
    listEl.appendChild(row);
  }
}

function renderOnboardingOutroSummary() {
  const wrap = $("obOutroSummary");
  if (!wrap) return;
  const accCount = Array.isArray(state.config.saved_accounts) ? state.config.saved_accounts.length : 0;
  const locCount = getSavedSignLocations().length;
  const provider = state.config.ai_provider || "DeepSeek API";

  const rows = [
    {
      key: "学习通账号",
      val: accCount > 0 ? `已记录 ${accCount} 个账号` : "稍后可在设置中添加",
      done: accCount > 0,
      delay: "1000ms",
    },
    {
      key: "当前 AI 模型引擎",
      val: provider,
      done: true,
      delay: "1180ms",
    },
    {
      key: "常用签到地点",
      val: locCount > 0 ? `已收藏 ${locCount} 个地点` : "稍后可在签到模式中添加",
      done: locCount > 0,
      delay: "1360ms",
    },
  ];

  wrap.innerHTML = "";
  for (const r of rows) {
    const chip = document.createElement("div");
    chip.className = "ob-summary-chip";
    chip.style.setProperty("--ob-delay", r.delay);
    const k = document.createElement("span");
    k.className = "ob-summary-key";
    k.textContent = r.key;
    const v = document.createElement("span");
    v.className = `ob-summary-val${r.done ? " done" : ""}`;
    v.textContent = r.val;
    chip.appendChild(k);
    chip.appendChild(v);
    wrap.appendChild(chip);
  }
}

function showOnboardingStage(stage, direction = "forward") {
  clearOnboardingTimers();
  closeFluentFlyout(true);
  if (stage !== 2) {
    restoreMountedAiCard();
  }
  onboardingState.stage = stage;

  const stages = document.querySelectorAll(".ob-stage");
  stages.forEach((sec) => {
    sec.classList.remove("active", "ob-dir-back");
  });

  const targetSec = document.querySelector(`.ob-stage[data-ob-stage="${stage}"]`);
  const viewport = $("obStageViewport");
  if (viewport) viewport.scrollTop = 0;

  if (targetSec) {
    void targetSec.offsetWidth;
    if (direction === "back") targetSec.classList.add("ob-dir-back");
    targetSec.classList.add("active");
  }

  const topBar = $("obTopBar");
  const footer = $("obFooter");
  const stepPill = $("obStepPill");
  const progressFill = $("obProgressFill");
  const btnBack = $("btnObBack");
  const btnNext = $("btnObNext");

  const isAnimStage = stage === 0 || stage === 4;
  topBar?.classList.toggle("hidden", isAnimStage);
  footer?.classList.toggle("hidden", isAnimStage);

  if (stage === 0) {
    // 阶段 0：开场功能亮点展示动画（不可跳过，动画完成后解锁进入配置）
    const prog = $("obIntroProgress");
    const btnStart = $("btnObStartSetup");
    if (prog) {
      prog.classList.remove("running", "done");
      void prog.offsetWidth;
      prog.classList.add("running");
    }
    if (btnStart) {
      btnStart.disabled = true;
      btnStart.classList.add("ob-cta-locked");
    }
    const waitMs = isMotionReduced() ? 120 : 2150;
    onboardingState.introTimer = setTimeout(() => {
      prog?.classList.add("done");
      if (btnStart) {
        btnStart.disabled = false;
        btnStart.classList.remove("ob-cta-locked");
      }
    }, waitMs);
  } else if (stage === 1) {
    if (stepPill) stepPill.textContent = "步骤 1 / 3 · 记录账号";
    if (progressFill) progressFill.style.width = "33%";
    btnBack?.classList.add("hidden");
    if (btnNext) btnNext.textContent = "保存并继续 →";
    renderOnboardingSavedAccounts();
  } else if (stage === 2) {
    if (stepPill) stepPill.textContent = "步骤 2 / 3 · AI 模型";
    if (progressFill) progressFill.style.width = "66%";
    btnBack?.classList.remove("hidden");
    if (btnNext) btnNext.textContent = "保存并继续 →";
    renderOnboardingProviders();
  } else if (stage === 3) {
    if (stepPill) stepPill.textContent = "步骤 3 / 3 · 常用地点";
    if (progressFill) progressFill.style.width = "100%";
    btnBack?.classList.remove("hidden");
    if (btnNext) btnNext.textContent = "完成配置 →";
    renderOnboardingLocations();
  } else if (stage === 4) {
    // 阶段 4：结束欢迎动画（不可跳过，展示完毕后解锁开始体验）
    renderOnboardingOutroSummary();
    const btnFinish = $("btnObFinish");
    if (btnFinish) {
      btnFinish.disabled = true;
      btnFinish.classList.add("ob-cta-locked");
    }
    const waitMs = isMotionReduced() ? 120 : 2050;
    onboardingState.outroTimer = setTimeout(() => {
      if (btnFinish) {
        btnFinish.disabled = false;
        btnFinish.classList.remove("ob-cta-locked");
      }
    }, waitMs);
  }
}

function openOnboarding() {
  const overlay = $("onboardingOverlay");
  if (!overlay) return;
  clearOnboardingTimers();
  restoreMountedAiCard();
  onboardingState.active = true;
  onboardingState.selectedProvider = state.config.ai_provider || "";
  api("/api/ui/onboarding-mode", "POST", { active: true }).catch(() => {});
  overlay.classList.remove("hidden", "ob-exiting");
  document.body.classList.add("ob-active");
  showOnboardingStage(0, "forward");
}

async function finishOnboarding() {
  const overlay = $("onboardingOverlay");
  const btnFinish = $("btnObFinish");
  if (btnFinish) btnFinish.disabled = true;
  restoreMountedAiCard();
  let latestCfg = state.config;
  try {
    const nextCfg = { ...state.config, onboarding_completed: true, _log_save: false };
    const res = await api("/api/config", "POST", nextCfg);
    if (res && res.config) {
      latestCfg = res.config;
      applyConfigToUi(res.config);
      renderSignLocations();
    }
  } catch (e) {
    state.config.onboarding_completed = true;
  }

  // 配置完成后：若已填写学习通账号且尚未登录，立即自动登录；并切换主面板到「控制台」
  const savedAccs = Array.isArray(latestCfg?.saved_accounts) ? latestCfg.saved_accounts : [];
  const preferredUser = (latestCfg?.last_login_username || "").trim();
  const autoTarget =
    savedAccs.find((a) => a && a.username === preferredUser && a.password) ||
    savedAccs.find((a) => a && a.username && a.password);
  const triggerPostOnboardingLogin = () => {
    const consoleTabBtn = document.querySelector('.tab-btn[data-tab="console"]');
    if (consoleTabBtn && !consoleTabBtn.classList.contains("active")) {
      consoleTabBtn.click();
    }
    if (autoTarget && !state.activeAccount && !state.accountSwitching) {
      handleSwitchAccount(autoTarget.username);
    }
  };

  onboardingState.active = false;
  if (!overlay) {
    document.body.classList.remove("ob-active");
    api("/api/ui/onboarding-mode", "POST", { active: false }).catch(() => {});
    triggerPostOnboardingLogin();
    return;
  }
  if (isMotionReduced()) {
    overlay.classList.add("hidden");
    overlay.classList.remove("ob-exiting");
    document.body.classList.remove("ob-active");
    api("/api/ui/onboarding-mode", "POST", { active: false }).catch(() => {});
    triggerPostOnboardingLogin();
    return;
  }
  overlay.classList.add("ob-exiting");
  onboardingState.exitTimer = setTimeout(() => {
    overlay.classList.add("hidden");
    overlay.classList.remove("ob-exiting");
    api("/api/ui/onboarding-mode", "POST", { active: false }).catch(() => {});
    document.body.classList.remove("ob-active");
    triggerPostOnboardingLogin();
  }, 320);
}

async function handleOnboardingNext() {
  const stage = onboardingState.stage;
  const btnNext = $("btnObNext");

  if (stage === 1) {
    const u = ($("obAccUser")?.value || "").trim();
    const p = ($("obAccPass")?.value || "").trim();
    const r = ($("obAccRemark")?.value || "").trim();
    const hasSaved = Array.isArray(state.config.saved_accounts) && state.config.saved_accounts.length > 0;

    if ((u && !p) || (!u && p)) {
      showToast("请同时填写账号和密码，或点击「跳过此步」");
      return;
    }
    if (!u && !p && !hasSaved) {
      showToast("请输入账号和密码，或点击「跳过此步」稍后在设置中添加");
      $("obAccUser")?.focus();
      return;
    }

    if (btnNext) btnNext.disabled = true;
    // 行内「保存并继续」与底部按钮共用同一流程，一并锁定防止并发双击重复提交
    const btnInlineSave = $("btnObSaveAccInline");
    if (btnInlineSave) btnInlineSave.disabled = true;
    try {
      if (u && p) {
        const res = await api("/api/accounts/save", "POST", { username: u, password: p, remark: r });
        state.config = res.config;
        if ($("obAccUser")) $("obAccUser").value = "";
        if ($("obAccPass")) $("obAccPass").value = "";
        if ($("obAccRemark")) $("obAccRemark").value = "";
      }
      applyConfigToUi(state.config);
      showOnboardingStage(2, "forward");
    } catch (e) {
      showToast(e.message);
    } finally {
      if (btnNext) btnNext.disabled = false;
      if (btnInlineSave) btnInlineSave.disabled = false;
    }
    return;
  }

  if (stage === 2) {
    if (btnNext) btnNext.disabled = true;
    try {
      if (onboardingState.selectedProvider && $("selectProvider")) {
        $("selectProvider").value = onboardingState.selectedProvider;
      }
      const nextCfg = { ...collectConfigFromForm(), _log_save: false };
      if (onboardingState.selectedProvider) {
        nextCfg.ai_provider = onboardingState.selectedProvider;
      }
      const res = await api("/api/config", "POST", nextCfg);
      applyConfigToUi(res.config);
      showOnboardingStage(3, "forward");
    } catch (e) {
      showToast(e.message);
    } finally {
      if (btnNext) btnNext.disabled = false;
    }
    return;
  }

  if (stage === 3) {
    const remark = ($("obLocRemark")?.value || "").trim();
    const name = ($("obLocName")?.value || "").trim();
    const coords = ($("obLocCoords")?.value || "").trim();
    if (btnNext) btnNext.disabled = true;
    try {
      // 如果用户在输入框里填好了地点但忘记点「+ 添加」，自动帮其保存
      if (name && coords) {
        const res = await api("/api/sign/locations/save", "POST", { id: "", remark, name, coords });
        state.config = res.config;
        if ($("obLocRemark")) $("obLocRemark").value = "";
        if ($("obLocName")) $("obLocName").value = "";
        if ($("obLocCoords")) $("obLocCoords").value = "";
        renderSignLocations();
        renderOnboardingLocations();
      }
      showOnboardingStage(4, "forward");
    } catch (e) {
      showToast(e.message);
    } finally {
      if (btnNext) btnNext.disabled = false;
    }
  }
}

function openObSkipAccModal() {
  const m = $("modalObSkipAcc");
  if (!m) {
    showOnboardingStage(2, "forward");
    return;
  }
  m.classList.remove("modal-closing", "hidden");
}

function closeObSkipAccModal() {
  const m = $("modalObSkipAcc");
  if (!m || m.classList.contains("hidden")) return;
  if (isMotionReduced()) {
    m.classList.remove("modal-closing");
    m.classList.add("hidden");
    return;
  }
  m.classList.add("modal-closing");
  setTimeout(() => {
    m.classList.add("hidden");
    m.classList.remove("modal-closing");
  }, 175);
}

function handleOnboardingSkip() {
  // 跳过链：账号(1) -> 弹出扫码登录可能导致签到异常的提醒 -> AI模型(2) -> 常用地点(3) -> 结束动画(4)；动画段(0/4)不可跳过
  if (onboardingState.stage === 1) {
    openObSkipAccModal();
  } else if (onboardingState.stage === 2) {
    showOnboardingStage(3, "forward");
  } else if (onboardingState.stage === 3) {
    showOnboardingStage(4, "forward");
  }
}

function bindOnboardingEvents() {
  $("btnObStartSetup")?.addEventListener("click", () => {
    if (onboardingState.stage === 0) showOnboardingStage(1, "forward");
  });
  $("btnObBack")?.addEventListener("click", () => {
    if (onboardingState.stage > 1 && onboardingState.stage < 4) {
      showOnboardingStage(onboardingState.stage - 1, "back");
    }
  });
  $("btnObSkip")?.addEventListener("click", handleOnboardingSkip);
  $("btnObSkipAccCancel")?.addEventListener("click", closeObSkipAccModal);
  $("btnObSkipAccBack")?.addEventListener("click", () => {
    closeObSkipAccModal();
    setTimeout(() => $("obAccUser")?.focus(), 180);
  });
  $("btnObSkipAccConfirm")?.addEventListener("click", () => {
    closeObSkipAccModal();
    showOnboardingStage(2, "forward");
  });
  $("btnObNext")?.addEventListener("click", handleOnboardingNext);
  // 步骤 1 备注行右侧「保存并继续」：直接复用底部按钮的保存账号并进入下一步逻辑
  $("btnObSaveAccInline")?.addEventListener("click", handleOnboardingNext);
  $("btnObFinish")?.addEventListener("click", finishOnboarding);

  $("btnObOpenMap")?.addEventListener("click", async () => {
    try {
      await api("/api/sign/map-picker", "POST", {});
      showToast("已打开内置免登录地图选点窗口，选定后将自动填入坐标");
    } catch (e) {
      showToast(e.message);
    }
  });

  $("btnObAddLoc")?.addEventListener("click", async () => {
    const remark = ($("obLocRemark")?.value || "").trim();
    const name = ($("obLocName")?.value || "").trim();
    const coords = ($("obLocCoords")?.value || "").trim();
    if (!name) {
      showToast("请填写老师可见的「位置名称」");
      $("obLocName")?.focus();
      return;
    }
    if (!coords) {
      showToast("请填写坐标或点击「地图选点」自动导入");
      $("obLocCoords")?.focus();
      return;
    }
    try {
      const res = await api("/api/sign/locations/save", "POST", { id: "", remark, name, coords });
      state.config = res.config;
      if ($("obLocRemark")) $("obLocRemark").value = "";
      if ($("obLocName")) $("obLocName").value = "";
      if ($("obLocCoords")) $("obLocCoords").value = "";
      renderSignLocations();
      renderOnboardingLocations();
      showToast("已添加到常用签到地点");
    } catch (e) {
      showToast(e.message);
    }
  });

  $("btnReplayOnboarding")?.addEventListener("click", () => openOnboarding());

  const SHARE_APP_URL = "https://xxt.reistone.top/";

  async function copyTextToClipboard(text) {
    const val = String(text || "");
    if (!val) return false;
    try {
      if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
        await navigator.clipboard.writeText(val);
        return true;
      }
    } catch (_) {}
    try {
      const ta = document.createElement("textarea");
      ta.value = val;
      ta.setAttribute("readonly", "");
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand("copy");
      document.body.removeChild(ta);
      return !!ok;
    } catch (_) {
      return false;
    }
  }

  async function openExternalOfficialUrl(url) {
    const targetUrl = String(url || "").trim();
    if (!targetUrl) return;
    try {
      if (window.AndroidShareBridge && typeof window.AndroidShareBridge.openExternalUrl === "function") {
        window.AndroidShareBridge.openExternalUrl(targetUrl);
        return;
      }
    } catch (_) {}

    const copied = await copyTextToClipboard(targetUrl);
    if (!state.solving) {
      try {
        await api("/api/browser/navigate", "POST", { url: targetUrl });
      } catch (_) {}
    }
    closeAboutModal();
    if (copied) {
      showToast("链接已复制，可粘贴到外部浏览器访问");
    } else {
      showToast(`复制失败，请手动访问：${targetUrl}`);
    }
  }

  function formatVersionLabel(ver) {
    const s = String(ver || "").trim();
    if (!s) return "";
    if (s === "已安装") return s;
    return /^[vV]/.test(s) ? s : `v${s}`;
  }

  function renderAboutPlugins(plugins) {
    const section = $("aboutPluginsSection");
    const list = $("aboutPluginsList");
    if (!section || !list) return;
    const valid = (Array.isArray(plugins) ? plugins : []).filter((item) => item && item.name);
    if (valid.length === 0) {
      section.classList.add("hidden");
      list.innerHTML = "";
      return;
    }
    list.innerHTML = "";
    for (const item of valid) {
      const row = document.createElement("div");
      row.className = "about-plugin-row";
      const nameEl = document.createElement("span");
      nameEl.className = "about-plugin-name";
      nameEl.textContent = String(item.name);
      const verEl = document.createElement("span");
      verEl.className = "about-plugin-ver";
      verEl.textContent = formatVersionLabel(item.version) || "已安装";
      row.appendChild(nameEl);
      row.appendChild(verEl);
      list.appendChild(row);
    }
    section.classList.remove("hidden");
  }

  function collectAndroidInstalledPlugins() {
    const plugins = [];
    try {
      if (window.AndroidExamPluginBridge && typeof window.AndroidExamPluginBridge.getStatusJson === "function") {
        const st = JSON.parse(window.AndroidExamPluginBridge.getStatusJson() || "{}");
        if (st && st.installed) {
          plugins.push({
            name: "考试插件",
            version: st.versionName || "已安装",
          });
        }
      }
    } catch (_) {}
    try {
      if (window.AndroidCliPluginBridge && typeof window.AndroidCliPluginBridge.getPluginStatusesJson === "function") {
        const raw = JSON.parse(window.AndroidCliPluginBridge.getPluginStatusesJson() || "{}");
        const cliNames = { agy: "Antigravity (agy)", claude: "Claude Code", codex: "Codex CLI" };
        if (Array.isArray(raw)) {
          for (const item of raw) {
            if (item && item.installed) {
              plugins.push({
                name: item.displayName || cliNames[item.target] || item.target || "CLI 插件",
                version: item.installedVersion || item.version || "已安装",
              });
            }
          }
        } else if (raw && typeof raw === "object") {
          for (const [k, item] of Object.entries(raw)) {
            if (item && item.installed) {
              plugins.push({
                name: item.displayName || cliNames[k] || k,
                version: item.installedVersion || item.version || "已安装",
              });
            }
          }
        }
      }
    } catch (_) {}
    return plugins;
  }

  async function openAboutModal() {
    const modal = $("modalAboutApp");
    const verEl = $("aboutAppVersion");
    if (!modal) return;

    const isAndroid = !!(window.AndroidShareBridge || window.AndroidAppUpdateBridge || window.AndroidDebugLogBridge);
    let appVer = state.appVersion || "";
    if (isAndroid) {
      try {
        if (window.AndroidShareBridge && typeof window.AndroidShareBridge.getAppVersion === "function") {
          const v = String(window.AndroidShareBridge.getAppVersion() || "").trim();
          if (v) appVer = v;
        }
      } catch (_) {}
    }
    if (verEl) {
      verEl.textContent = appVer ? `当前版本：${formatVersionLabel(appVer)}` : "当前版本：未知";
    }

    if (isAndroid) {
      renderAboutPlugins(collectAndroidInstalledPlugins());
    } else {
      renderAboutPlugins([]);
    }

    modal.classList.remove("hidden");
    syncWebModalState();

    if (!isAndroid) {
      try {
        const res = await api("/api/app/about");
        if (res && res.app_version && verEl) {
          state.appVersion = String(res.app_version).trim();
          verEl.textContent = `当前版本：${formatVersionLabel(state.appVersion)}`;
        }
        renderAboutPlugins(res?.plugins || []);
      } catch (_) {
        renderAboutPlugins([]);
      }
    }
  }

  function closeAboutModal() {
    const modal = $("modalAboutApp");
    if (!modal) return;
    modal.classList.add("hidden");
    syncWebModalState();
  }

  window.__neoOpenAboutModal = openAboutModal;

  $("btnAboutApp")?.addEventListener("click", () => {
    openAboutModal();
  });
  $("btnAboutAppClose")?.addEventListener("click", () => {
    closeAboutModal();
  });
  $("modalAboutApp")?.addEventListener("click", (e) => {
    if (e.target === $("modalAboutApp")) closeAboutModal();
  });
  document.querySelectorAll("#modalAboutApp [data-external-url]").forEach((el) => {
    el.addEventListener("click", () => {
      openExternalOfficialUrl(el.getAttribute("data-external-url") || "");
    });
  });

  $("btnShareApp")?.addEventListener("click", async () => {
    const copied = await copyTextToClipboard(SHARE_APP_URL);
    if (copied) {
      showToast(`已复制分享链接：${SHARE_APP_URL}`);
    } else {
      showToast(`复制失败，请手动分享：${SHARE_APP_URL}`);
    }
  });
}

function getLocalDateKey() {
  const now = new Date();
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, "0");
  const d = String(now.getDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

const WIN_UPDATE_STORAGE = {
  lastAutoDate: "xxt_win_update_last_auto_date",
  ignoredVer: "xxt_win_update_ignored_ver",
  tempIgnoredDate: "xxt_win_update_temp_ignored_date",
};

let desktopUpdateModalBound = false;
let desktopPendingUpdateVersion = "";

function closeDesktopUpdateModal() {
  const modal = $("modalDesktopUpdate");
  if (modal) modal.classList.add("hidden");
}

function openDesktopUpdateModal(info) {
  const modal = $("modalDesktopUpdate");
  const list = $("desktopUpdateList");
  if (!modal || !list || !info) return;

  const curVer = String(info.current_version || "").trim() || "?";
  const latestVer = String(info.latest_version || "").trim() || "?";
  const downloadUrl = String(info.download_url || "").trim();
  const summary = String(info.latest_summary || "").trim();
  desktopPendingUpdateVersion = latestVer;

  const summaryBox = $("desktopUpdateSummary");
  if (summaryBox) {
    summaryBox.textContent = "";
    if (summary) {
      const summaryTitle = document.createElement("div");
      summaryTitle.className = "update-summary-title";
      summaryTitle.textContent = `v${latestVer} 更新简介`;
      const summaryText = document.createElement("div");
      summaryText.className = "update-summary-text";
      summaryText.textContent = summary;
      summaryBox.appendChild(summaryTitle);
      summaryBox.appendChild(summaryText);
      summaryBox.classList.remove("hidden");
    } else {
      summaryBox.classList.add("hidden");
    }
  }

  list.innerHTML = "";
  const row = document.createElement("div");
  row.className = "update-item-row";

  const meta = document.createElement("div");
  meta.className = "update-item-meta";
  const isMac =
    info.platform === "macos" ||
    (!info.platform && /Mac/i.test(navigator.platform || navigator.userAgent || ""));
  const nameEl = document.createElement("div");
  nameEl.className = "update-item-name";
  nameEl.textContent =
    String(info.app_name || "").trim() ||
    (isMac ? "XXT助手 macOS 主程序" : "XXT助手 Windows 主程序");
  const verEl = document.createElement("div");
  verEl.className = "update-item-ver";
  verEl.textContent = `当前 v${curVer} → 最新 v${latestVer}`;
  meta.appendChild(nameEl);
  meta.appendChild(verEl);

  const actBtn = document.createElement("button");
  actBtn.type = "button";
  actBtn.className = "btn btn-sm btn-primary";
  actBtn.textContent = "立即更新";
  actBtn.addEventListener("click", async () => {
    actBtn.disabled = true;
    try {
      const appName =
        String(info.app_name || "").trim() ||
        (isMac ? "XXT助手 macOS 主程序" : "XXT助手 Windows 主程序");
      const res = await api("/api/app/update-downloads/start", "POST", {
        id: "main",
        url: downloadUrl,
        version: latestVer,
        filename: String(info.filename || "").trim(),
        display_name: appName,
      });
      closeDesktopUpdateModal();
      if (res && res.ok) {
        if (res.record && res.record.usedFallbackDir && res.record.fallbackReason) {
          showToast(res.record.fallbackReason);
        } else {
          showToast(`开始下载 ${appName}，可在设置页底部查看进度`);
        }
      } else {
        showToast((res && res.message) || "启动下载失败，请稍后重试");
      }
    } catch (_) {
      showToast("启动下载失败，请稍后重试");
    } finally {
      actBtn.disabled = false;
    }
  });

  row.appendChild(meta);
  row.appendChild(actBtn);
  list.appendChild(row);

  if (!desktopUpdateModalBound) {
    desktopUpdateModalBound = true;
    $("btnDesktopUpdateClose")?.addEventListener("click", () => closeDesktopUpdateModal());
    $("btnDesktopUpdateIgnoreVersion")?.addEventListener("click", () => {
      try {
        if (desktopPendingUpdateVersion) {
          localStorage.setItem(WIN_UPDATE_STORAGE.ignoredVer, desktopPendingUpdateVersion);
        }
      } catch (_) {}
      closeDesktopUpdateModal();
    });
    $("btnDesktopUpdateIgnoreToday")?.addEventListener("click", () => {
      try {
        localStorage.setItem(WIN_UPDATE_STORAGE.tempIgnoredDate, getLocalDateKey());
      } catch (_) {}
      closeDesktopUpdateModal();
    });
  }

  modal.classList.remove("hidden");
}

let desktopUpdateReadyModalBound = false;
let desktopUpdateReadyRecordId = "";
let desktopDlDeleteModalBound = false;
let desktopDlDeleteRecordId = "";

function isDesktopUpdateUiActive() {
  return !window.AndroidAppUpdateBridge && !window.AndroidDebugLogBridge && !window.AndroidSubViewBridge;
}

function isMacDesktopEnv() {
  return (
    document.documentElement.dataset.platform === "macos" ||
    /Mac/i.test(navigator.platform || navigator.userAgent || "")
  );
}

function formatDesktopDlSpeed(bytesPerSec) {
  let n = Number(bytesPerSec || 0);
  if (!Number.isFinite(n) || n < 0) n = 0;
  if (n >= 1048576) {
    return `${(n / 1048576).toFixed(2).replace(/\.?0+$/, "")} MB/s`;
  }
  if (n >= 1024) {
    return `${Math.round(n / 1024)} KB/s`;
  }
  return `${Math.round(n)} B/s`;
}

function closeDesktopUpdateReadyModal() {
  const modal = $("modalDesktopUpdateReady");
  if (modal) modal.classList.add("hidden");
}

function openDesktopUpdateReadyModal(record) {
  if (!isDesktopUpdateUiActive() || !record) return;
  const modal = $("modalDesktopUpdateReady");
  const descEl = $("desktopUpdateReadyDesc");
  const warnEl = $("desktopUpdateReadyTaskWarn");
  if (!modal || !descEl) return;

  desktopUpdateReadyRecordId = String(record.id || "main");
  const rawVer = String(record.version || "").trim().replace(/^v/i, "");
  const verLabel = rawVer ? ` v${rawVer}` : "";
  const isMac = isMacDesktopEnv();

  descEl.textContent = isMac
    ? `XXT助手${verLabel} 安装包已下载完成。点击「立即更新」将打开安装包并关闭当前软件，随后将其拖入「应用程序」替换即可。`
    : `XXT助手${verLabel} 已下载完成。点击「立即更新」将启动安装程序并自动关闭当前软件。`;

  if (warnEl) {
    warnEl.classList.toggle("hidden", !state.solving);
  }

  if (!desktopUpdateReadyModalBound) {
    desktopUpdateReadyModalBound = true;
    const dismiss = () => closeDesktopUpdateReadyModal();
    $("btnDesktopUpdateReadyClose")?.addEventListener("click", dismiss);
    $("btnDesktopUpdateReadyLater")?.addEventListener("click", dismiss);
    $("btnDesktopUpdateReadyInstall")?.addEventListener("click", async () => {
      const btn = $("btnDesktopUpdateReadyInstall");
      if (btn) btn.disabled = true;
      try {
        const res = await api("/api/app/update-downloads/install", "POST", {
          id: desktopUpdateReadyRecordId || "main",
          exit_app: true,
        });
        if (res && res.ok) {
          closeDesktopUpdateReadyModal();
          showToast("正在启动安装程序并关闭当前软件...");
        } else {
          showToast((res && res.message) || "启动安装程序失败");
        }
      } catch (_) {
        showToast("启动安装程序失败，请稍后重试");
      } finally {
        if (btn) btn.disabled = false;
      }
    });
  }

  modal.classList.remove("hidden");
}

function closeDesktopDlDeleteConfirm() {
  const modal = $("modalDesktopDlDeleteConfirm");
  if (modal) modal.classList.add("hidden");
}

function openDesktopDlDeleteConfirm(recId, label, active) {
  const modal = $("modalDesktopDlDeleteConfirm");
  const descEl = $("desktopDlDeleteDesc");
  if (!modal || !descEl) return;
  desktopDlDeleteRecordId = recId;
  descEl.textContent = active
    ? `确定取消并删除「${label}」的临时下载文件吗？`
    : `确定删除「${label}」的下载记录和安装包文件吗？`;

  if (!desktopDlDeleteModalBound) {
    desktopDlDeleteModalBound = true;
    const dismiss = () => closeDesktopDlDeleteConfirm();
    $("btnDesktopDlDeleteClose")?.addEventListener("click", dismiss);
    $("btnDesktopDlDeleteCancel")?.addEventListener("click", dismiss);
    $("btnDesktopDlDeleteConfirm")?.addEventListener("click", async () => {
      const idToDelete = desktopDlDeleteRecordId;
      closeDesktopDlDeleteConfirm();
      try {
        await api("/api/app/update-downloads/delete", "POST", { id: idToDelete });
      } catch (_) {
        showToast("删除下载记录失败");
      }
    });
  }

  modal.classList.remove("hidden");
}

function handleDesktopUpdateDownloadEvent(data) {
  if (!isDesktopUpdateUiActive() || !data) return;
  if (Array.isArray(data.records)) {
    renderDesktopUpdateDownloads(data.records);
  }
  if (data.just_completed) {
    openDesktopUpdateReadyModal(data.just_completed);
  }
}

function renderDesktopUpdateDownloads(records) {
  if (!isDesktopUpdateUiActive()) return;
  const anchorFooter =
    document.querySelector("#tab-settings .settings-footer-row-secondary") ||
    document.querySelector("#tab-settings .settings-footer-row");
  if (!anchorFooter || !anchorFooter.parentNode) return;

  let box = $("desktopUpdateDownloadsBox");
  if (!box) {
    box = document.createElement("div");
    box.id = "desktopUpdateDownloadsBox";
  }
  if (anchorFooter.nextSibling !== box) {
    anchorFooter.parentNode.insertBefore(box, anchorFooter.nextSibling);
  }

  const list = Array.isArray(records) ? records.filter((r) => r && typeof r === "object") : [];
  box.textContent = "";
  if (!list.length) {
    box.classList.add("hidden");
    return;
  }
  box.classList.remove("hidden");

  let hasDownloading = false;
  let totalSpeed = 0;
  for (const rec of list) {
    if (String(rec.status || "").toUpperCase() === "DOWNLOADING") {
      hasDownloading = true;
      const sp = Number(rec.speedBytesPerSec || 0);
      if (Number.isFinite(sp) && sp > 0) totalSpeed += sp;
    }
  }

  const titleBar = document.createElement("div");
  titleBar.className = "desktop-update-dl-titlebar";
  const titleEl = document.createElement("div");
  titleEl.className = "desktop-update-dl-title";
  titleEl.textContent = "下载历史";
  const speedEl = document.createElement("div");
  speedEl.className = "desktop-update-dl-speed";
  speedEl.textContent = hasDownloading ? formatDesktopDlSpeed(totalSpeed) : "";
  titleBar.appendChild(titleEl);
  titleBar.appendChild(speedEl);
  box.appendChild(titleBar);

  for (const rec of list) {
    const id = String(rec.id || "main");
    const name = String(rec.displayName || "XXT助手 更新");
    let ver = String(rec.version || "").trim();
    if (ver && !/^v/i.test(ver)) ver = `v${ver}`;
    const status = String(rec.status || "").toUpperCase();
    let pct = Number(rec.progress || 0);
    if (!Number.isFinite(pct)) pct = 0;
    pct = Math.max(0, Math.min(100, Math.round(pct)));

    const item = document.createElement("div");
    item.className = "desktop-update-dl-item";

    const head = document.createElement("div");
    head.className = "desktop-update-dl-head";

    const nameWrap = document.createElement("div");
    nameWrap.className = "desktop-update-dl-name-wrap";
    const nameEl = document.createElement("span");
    nameEl.className = "desktop-update-dl-name";
    nameEl.textContent = name;
    nameWrap.appendChild(nameEl);
    if (ver) {
      const verEl = document.createElement("span");
      verEl.className = "desktop-update-dl-version";
      verEl.textContent = ver;
      nameWrap.appendChild(verEl);
    }
    head.appendChild(nameWrap);

    const pctEl = document.createElement("span");
    pctEl.className = "desktop-update-dl-pct";
    if (status === "COMPLETED") {
      pctEl.textContent = "已完成 100%";
    } else if (status === "FAILED") {
      pctEl.textContent = "失败";
    } else if (status === "PAUSED") {
      pctEl.textContent = `已暂停 ${pct}%`;
    } else {
      const threads = Number(rec.threads || 0);
      pctEl.textContent = threads > 1 ? `${pct}% · ${threads}线程` : `${pct}%`;
    }
    head.appendChild(pctEl);
    item.appendChild(head);

    const track = document.createElement("div");
    track.className = "desktop-update-dl-track";
    const bar = document.createElement("div");
    bar.className =
      "desktop-update-dl-bar" +
      (status === "FAILED" ? " is-failed" : "") +
      (status === "PAUSED" ? " is-paused" : "");
    bar.style.width = `${status === "COMPLETED" ? 100 : pct}%`;
    track.appendChild(bar);
    item.appendChild(track);

    if (status === "COMPLETED" && rec.filePath) {
      const metaEl = document.createElement("div");
      metaEl.className = "desktop-update-dl-meta";
      metaEl.textContent = `已保存至：${rec.filePath}`;
      item.appendChild(metaEl);
    } else if (status === "FAILED" && rec.error) {
      const errEl = document.createElement("div");
      errEl.className = "desktop-update-dl-error";
      errEl.textContent = String(rec.error);
      item.appendChild(errEl);
    }

    const actions = document.createElement("div");
    actions.className = "desktop-update-dl-actions";

    const primaryBtn = document.createElement("button");
    primaryBtn.type = "button";
    primaryBtn.className = "btn btn-xs";
    if (status === "DOWNLOADING") {
      primaryBtn.textContent = "暂停";
      primaryBtn.addEventListener("click", () => {
        api("/api/app/update-downloads/pause", "POST", { id }).catch(() => {});
      });
    } else if (status === "PAUSED") {
      primaryBtn.className = "btn btn-xs btn-primary";
      primaryBtn.textContent = "继续";
      primaryBtn.addEventListener("click", () => {
        api("/api/app/update-downloads/resume", "POST", { id }).catch(() => {});
      });
    } else if (status === "COMPLETED") {
      primaryBtn.className = "btn btn-xs btn-primary";
      primaryBtn.textContent = "立即更新";
      primaryBtn.addEventListener("click", () => openDesktopUpdateReadyModal(rec));
    } else {
      primaryBtn.textContent = "重试";
      primaryBtn.addEventListener("click", () => {
        api("/api/app/update-downloads/retry", "POST", { id }).catch(() => {});
      });
    }
    actions.appendChild(primaryBtn);

    if (status === "COMPLETED") {
      const revealBtn = document.createElement("button");
      revealBtn.type = "button";
      revealBtn.className = "btn btn-xs";
      revealBtn.textContent = "打开文件夹";
      revealBtn.addEventListener("click", async () => {
        try {
          const res = await api("/api/app/update-downloads/reveal", "POST", { id });
          if (res && !res.ok) showToast(res.message || "打开文件夹失败");
        } catch (_) {
          showToast("打开文件夹失败");
        }
      });
      actions.appendChild(revealBtn);
    } else if (status === "FAILED" && rec.url) {
      const browserBtn = document.createElement("button");
      browserBtn.type = "button";
      browserBtn.className = "btn btn-xs";
      browserBtn.textContent = "浏览器下载";
      browserBtn.addEventListener("click", async () => {
        try {
          await api("/api/app/open-update-download", "POST", { url: rec.url });
          showToast("已在系统浏览器中打开下载链接");
        } catch (_) {
          showToast("打开浏览器失败");
        }
      });
      actions.appendChild(browserBtn);
    }

    const delBtn = document.createElement("button");
    delBtn.type = "button";
    delBtn.className = "btn btn-xs";
    delBtn.textContent = "删除";
    delBtn.addEventListener("click", () => {
      const fullLabel = `${name}${ver ? ` ${ver}` : ""}`;
      const active = status === "DOWNLOADING" || status === "PAUSED";
      openDesktopDlDeleteConfirm(id, fullLabel, active);
    });
    actions.appendChild(delBtn);

    item.appendChild(actions);
    box.appendChild(item);
  }
}

function initDesktopUpdateButton(supported) {
  if (!supported || window.AndroidAppUpdateBridge || window.AndroidDebugLogBridge) {
    return;
  }
  const footerRow = document.querySelector("#tab-settings .settings-footer-row");
  if (!footerRow || $("btnCheckDesktopUpdate")) return;

  const btn = document.createElement("button");
  btn.type = "button";
  btn.id = "btnCheckDesktopUpdate";
  btn.className = "btn btn-xs";
  btn.textContent = "检查更新";
  const replayBtn = $("btnReplayOnboarding");
  if (replayBtn && replayBtn.parentNode === footerRow) {
    footerRow.insertBefore(btn, replayBtn);
  } else {
    footerRow.appendChild(btn);
  }

  let checking = false;
  const renderBtn = () => {
    btn.disabled = checking;
    btn.classList.remove("btn-primary");
    btn.textContent = checking ? "检查中..." : "检查更新";
  };
  renderBtn();

  btn.addEventListener("click", async () => {
    if (checking) return;
    checking = true;
    renderBtn();
    try {
      const res = await api("/api/app/check-update", "POST", {});
      if (res && res.ok && res.update_available) {
        openDesktopUpdateModal(res);
      } else if (res && res.ok) {
        showToast("当前已是最新版本");
      } else {
        showToast("检查更新失败，请稍后重试");
      }
    } catch (_) {
      showToast("检查更新失败，请稍后重试");
    } finally {
      checking = false;
      renderBtn();
    }
  });

  // Daily first-launch silent update check for Desktop (Windows / macOS)
  setTimeout(async () => {
    const today = getLocalDateKey();
    let lastAuto = "";
    let tempIgnored = "";
    let ignoredVer = "";
    try {
      lastAuto = localStorage.getItem(WIN_UPDATE_STORAGE.lastAutoDate) || "";
      tempIgnored = localStorage.getItem(WIN_UPDATE_STORAGE.tempIgnoredDate) || "";
      ignoredVer = localStorage.getItem(WIN_UPDATE_STORAGE.ignoredVer) || "";
    } catch (_) {}
    if (lastAuto === today) return;
    if (tempIgnored === today) {
      try { localStorage.setItem(WIN_UPDATE_STORAGE.lastAutoDate, today); } catch (_) {}
      return;
    }
    try {
      const res = await api("/api/app/check-update", "POST", {});
      if (res && res.ok) {
        try { localStorage.setItem(WIN_UPDATE_STORAGE.lastAutoDate, today); } catch (_) {}
        const latestVer = String(res.latest_version || "").trim();
        if (res.update_available && (!latestVer || latestVer !== ignoredVer)) {
          openDesktopUpdateModal(res);
        }
      }
    } catch (_) {}
  }, 1500);
}

const androidImeState = {
  androidImeDp: 0,
  focusedEl: null,
  paddedContainer: null,
  origPaddingBottom: "",
  clearTimer: null,
};

function isAndroidKeyboardEnv() {
  return Boolean(
    window.AndroidAppUpdateBridge ||
    window.AndroidDebugLogBridge ||
    window.AndroidSubViewBridge ||
    /Android/i.test(navigator.userAgent || "")
  );
}

function isEditableInput(el) {
  if (!el || el.nodeType !== 1) return false;
  if (el.isContentEditable) return true;
  const tag = (el.tagName || "").toUpperCase();
  if (tag === "TEXTAREA") return true;
  if (tag === "INPUT") {
    const t = String(el.type || "text").toLowerCase();
    return !["checkbox", "radio", "button", "submit", "reset", "file", "hidden", "range", "color"].includes(t);
  }
  return false;
}

function findScrollContainerForInput(el) {
  let node = el?.parentElement || null;
  while (node && node !== document.body && node !== document.documentElement) {
    try {
      const st = window.getComputedStyle(node);
      const oy = st ? st.overflowY : "";
      if ((oy === "auto" || oy === "scroll") && node.scrollHeight >= node.clientHeight) {
        return node;
      }
    } catch (_) {}
    node = node.parentElement;
  }
  return (
    el?.closest?.(".tab-content") ||
    document.querySelector(".tab-content") ||
    document.scrollingElement ||
    document.documentElement
  );
}

function restoreAndroidImePadding() {
  const c = androidImeState.paddedContainer;
  if (c) {
    c.style.paddingBottom = androidImeState.origPaddingBottom || "";
    androidImeState.paddedContainer = null;
    androidImeState.origPaddingBottom = "";
  }
}

function ensureFocusedInputAboveKeyboard(el) {
  if (!isAndroidKeyboardEnv() || !el || !isEditableInput(el)) return;
  if (window.__neoAndroidPanelInteractive === false) return;
  const container = findScrollContainerForInput(el);
  if (!container) return;

  const extraPad = Math.max(180, Math.round((androidImeState.androidImeDp || 0) * 0.65));
  if (androidImeState.paddedContainer !== container) {
    restoreAndroidImePadding();
    androidImeState.paddedContainer = container;
    androidImeState.origPaddingBottom = container.style.paddingBottom || "";
  }
  const curPad = parseFloat(container.style.paddingBottom || "0") || 0;
  if (curPad < extraPad) {
    container.style.paddingBottom = `${extraPad}px`;
  }

  try {
    const vv = window.visualViewport;
    const visibleTop = (vv ? vv.offsetTop : 0) + 12;
    const visibleBottom = Math.min(window.innerHeight, vv ? (vv.offsetTop + vv.height) : window.innerHeight) - 24;
    const targetBlock = el.closest?.(".form-row") || el;
    const rect = targetBlock.getBoundingClientRect();
    if (rect.bottom > visibleBottom) {
      const delta = rect.bottom - visibleBottom + 16;
      const maxUp = Math.max(0, rect.top - visibleTop);
      const scrollByPx = Math.min(delta, maxUp > 0 ? maxUp : delta);
      if (typeof container.scrollBy === "function") {
        container.scrollBy({ top: scrollByPx, behavior: "smooth" });
      } else {
        container.scrollTop += scrollByPx;
      }
    } else if (rect.top < visibleTop) {
      const delta = rect.top - visibleTop - 12;
      if (typeof container.scrollBy === "function") {
        container.scrollBy({ top: delta, behavior: "smooth" });
      } else {
        container.scrollTop += delta;
      }
    }
  } catch (_) {}
}

function initAndroidKeyboardAvoidance() {
  if (!isAndroidKeyboardEnv()) return;

  window.__neoOnAndroidImeChanged = (imeDp) => {
    const nextDp = Math.max(0, Number(imeDp) || 0);
    androidImeState.androidImeDp = nextDp;
    if (nextDp > 0 && androidImeState.focusedEl && isEditableInput(androidImeState.focusedEl)) {
      if (androidImeState.clearTimer) {
        clearTimeout(androidImeState.clearTimer);
        androidImeState.clearTimer = null;
      }
      setTimeout(() => ensureFocusedInputAboveKeyboard(androidImeState.focusedEl), 40);
      setTimeout(() => ensureFocusedInputAboveKeyboard(androidImeState.focusedEl), 200);
    } else if (nextDp === 0) {
      if (androidImeState.clearTimer) clearTimeout(androidImeState.clearTimer);
      androidImeState.clearTimer = setTimeout(() => {
        androidImeState.clearTimer = null;
        if (androidImeState.androidImeDp === 0 && !isEditableInput(document.activeElement)) {
          restoreAndroidImePadding();
        }
      }, 120);
    }
  };

  document.addEventListener("focusin", (e) => {
    if (!isEditableInput(e.target)) return;
    if (androidImeState.clearTimer) {
      clearTimeout(androidImeState.clearTimer);
      androidImeState.clearTimer = null;
    }
    androidImeState.focusedEl = e.target;
    setTimeout(() => {
      if (androidImeState.focusedEl === e.target) ensureFocusedInputAboveKeyboard(e.target);
    }, 80);
    setTimeout(() => {
      if (androidImeState.focusedEl === e.target) ensureFocusedInputAboveKeyboard(e.target);
    }, 320);
  });

  document.addEventListener("focusout", () => {
    if (androidImeState.clearTimer) clearTimeout(androidImeState.clearTimer);
    androidImeState.clearTimer = setTimeout(() => {
      androidImeState.clearTimer = null;
      if (isEditableInput(document.activeElement)) {
        androidImeState.focusedEl = document.activeElement;
        return;
      }
      androidImeState.focusedEl = null;
      if (androidImeState.androidImeDp === 0) {
        restoreAndroidImePadding();
      }
    }, 220);
  });

  if (window.visualViewport && typeof window.visualViewport.addEventListener === "function") {
    window.visualViewport.addEventListener("resize", () => {
      if (androidImeState.focusedEl && isEditableInput(androidImeState.focusedEl)) {
        ensureFocusedInputAboveKeyboard(androidImeState.focusedEl);
      }
    });
  }
}

async function init() {
  applyTheme();
  syncActionButtonsVisibility();
  enhanceFluentSelects();
  initAndroidKeyboardAvoidance();
  bindEvents();
  bindSignEvents();
  bindOnboardingEvents();
  bindWallpaperEvents();
  bindAppearanceEvents();
  initModalStateObserver();
  try {
    const data = await api("/api/bootstrap");
    if (data.theme_info || data.theme) applyTheme(data.theme_info || data.theme);
    state.presets = data.presets || {};
    const serverCachedProfiles = data.api_model_profiles || {};
    const presetProfiles = state.presets.api_model_profiles || {};
    state.apiModelProfiles = {
      deepseek: { ...(presetProfiles.deepseek || {}), ...(serverCachedProfiles.deepseek || {}) },
      qwen: { ...(presetProfiles.qwen || {}), ...(serverCachedProfiles.qwen || {}) },
      zhipu: { ...(presetProfiles.zhipu || {}), ...(serverCachedProfiles.zhipu || {}) },
      doubao: { ...(presetProfiles.doubao || {}), ...(serverCachedProfiles.doubao || {}) },
      kimi: { ...(presetProfiles.kimi || {}), ...(serverCachedProfiles.kimi || {}) },
      minimax: { ...(presetProfiles.minimax || {}), ...(serverCachedProfiles.minimax || {}) },
      custom: { ...(presetProfiles.custom || {}), ...(serverCachedProfiles.custom || {}) },
    };
    state.codexDefaults = (state.presets.codex_defaults && typeof state.presets.codex_defaults === "object")
      ? {
          model: String(state.presets.codex_defaults.model || "").trim(),
          effort: String(state.presets.codex_defaults.effort || "").trim().toLowerCase(),
        }
      : { model: "", effort: "" };
    state.cliModels = {
      agy: { order: state.presets.agy_order || [], groups: state.presets.agy_groups || {} },
      claude: Array.isArray(state.presets.claude_models) ? state.presets.claude_models : [],
      codex: getCodexCleanModels(state.presets.codex_models),
    };
    state.agyDaemon = data.agy_daemon || { status: "idle", message: "" };
    state.portableClis = data.portable_clis || {};
    state.cliAuthHints = {
      agy: { logged_in: false, message: "" },
      claude: { logged_in: false, message: "" },
      codex: { logged_in: false, message: "" },
      ...(data.cli_auth_hints || {}),
    };
    for (const t of ["agy", "claude", "codex"]) {
      const h = state.cliAuthHints[t];
      if (h && h.logged_in && h.message) {
        updateCliStatusLabel(t, true, h.message);
      }
    }
    state.activeAccount = data.active_account || "";
    state.accountLoggedIn = Boolean(data.account_logged_in || data.active_account);
    state.activeAccountUid = data.active_account_uid || "";
    state.activeAccountName = data.active_account_name || "";
    state.browserMuted = typeof data.browser_muted === "boolean"
      ? data.browser_muted
      : !!data.config.browser_muted;
    updateChapterMuteButton();

    const badgeMap = {
      windows_webview2: "Windows Edge WebView2",
      macos_wkwebview: "macOS WKWebView",
      android_webview: "Android WebView",
      ios_wkwebview: "iOS WKWebView",
      web_only: "纯网页模式",
    };
    if (data.platform === "macos_wkwebview") {
      document.documentElement.dataset.platform = "macos";
    }
    initDesktopUpdateButton(Boolean(data.desktop_update_supported));
    if (data.desktop_update_supported && Array.isArray(data.desktop_update_downloads)) {
      renderDesktopUpdateDownloads(data.desktop_update_downloads);
    }
    $("platformBadge").textContent = badgeMap[data.platform] || data.platform || "已连接";
    $("inputNavUrl").value = data.current_url || "";

    const apiEffOpts = state.presets.api_efforts || state.presets.deepseek_efforts || [];
    for (const t of API_PROVIDER_TARGETS) {
      const spec = API_PROVIDER_SPECS[t];
      populateApiModelSelect(t, state.presets[spec.presetKey] || [], data.config[spec.modelField] || spec.defaultModel);
      if ($(spec.effortEl)) {
        populateSelect($(spec.effortEl), apiEffOpts, data.config[spec.effortField] || "medium");
      }
    }
    const cliSources = state.presets.cli_sources || [];
    populateSelect($("cfgAgySource"), cliSources, data.config.agy_source || "auto");
    populateSelect($("cfgClaudeSource"), cliSources, data.config.claude_source || "auto");
    populateSelect($("cfgCodexSource"), cliSources, data.config.codex_source || "auto");

    applyConfigToUi(data.config);
    state.platform = String(data.platform || "").trim();
    state.appVersion = String(data.app_version || "").trim();
    state.bootstrapped = true;
    // 若已加载 Codex 模型列表且尚未保存过 Codex 模型/思考深度，持久化首次自动选中的默认值
    if ((state.cliModels.codex || []).length > 0) {
      const autoCodexModel = String($("cfgCodexModel")?.value || "").trim();
      const autoCodexEffort = String($("cfgCodexEffort")?.value || "").trim();
      const needSaveCodexModel = !String(state.config.codex_model || "").trim() && !!autoCodexModel;
      const needSaveCodexEffort = !String(state.config.codex_effort || "").trim() && !!autoCodexEffort;
      if (needSaveCodexModel || needSaveCodexEffort) {
        if (needSaveCodexModel) state.config.codex_model = autoCodexModel;
        if (needSaveCodexEffort) state.config.codex_effort = autoCodexEffort;
        saveConfigQuiet(false).catch(() => {});
      }
    }
    for (const t of ["agy", "claude", "codex"]) {
      const h = state.cliAuthHints[t];
      const hasCached = t === "agy"
        ? state.agyOrder.length > 0
        : (state.cliModels[t] || []).length > 0;
      if (h && h.logged_in && !hasCached) {
        refreshCliModels(t, { silent: true }).catch(() => {});
      }
    }
    refreshAvailableProviderSelects({ syncConfig: true });
    const activeApiTarget = PROVIDER_NAME_TO_API_TARGET[state.config.ai_provider || ""];
    if (activeApiTarget) {
      const activeSpec = API_PROVIDER_SPECS[activeApiTarget];
      const activeModel = String($(activeSpec.modelEl)?.value || state.config[activeSpec.modelField] || activeSpec.defaultModel || "").trim();
      const activeKey = String($(activeSpec.keyEl)?.value || state.config[activeSpec.keyField] || "").trim();
      if (activeKey && activeModel && !state.apiModelProfiles?.[activeApiTarget]?.[activeModel]?.probed) {
        probeApiModelThinkingProfile(activeApiTarget, activeModel).catch(() => {});
      }
    }
    renderSignLocations();
    state.signHistory = Array.isArray(data.sign_history) ? data.sign_history : [];
    renderSignHistory();
    syncUninstallButtons();
    if (data.page_mode) applyPageMode(data.page_mode);
    setSolveUi(data.task_state || data.solving);
    initWallpaper(data);
    applyBrowserViewportBootstrap(data);

    // 恢复正在进行中的内联 CLI 下载进度条
    const installs = data.cli_installs || {};
    for (const t of Object.keys(installs)) {
      if (installs[t] && installs[t].running) {
        renderCliDownloadState(installs[t]);
      }
    }

    for (const item of data.logs || []) {
      appendLogLine(item.ts, item.data.message, item.data.level || "info");
    }
    connectSse();

    // 首次启动自动进入使用教程（完成后写入 config.json，后续不再自动弹出）
    if (!data.config.onboarding_completed) {
      openOnboarding();
    }
  } catch (e) {
    $("platformBadge").textContent = "连接失败";
    appendLogLine("--:--:--", `初始化失败: ${e.message}`, "error");
  }
}

const VP_PRESET_META = {
  standard: { label: "标准", target: 1420 },
  compact: { label: "紧凑", target: 1520 },
};

let vpZoomRangeTimer = null;
let vpZoomDragging = false;

function isDesktopViewportPlatform(platformName, viewportState) {
  if (viewportState && typeof viewportState.supported === "boolean") {
    return viewportState.supported;
  }
  return platformName === "windows_webview2" || platformName === "macos_wkwebview";
}

function renderBrowserViewportState(vp) {
  if (!vp || typeof vp !== "object") return;
  state.viewportState = vp;
  const card = $("browserViewportCard");
  const headerBtn = $("btnHeaderSidebarToggle");
  const badge = $("platformBadge");

  if (!vp.supported) {
    if (card) card.style.display = "none";
    if (headerBtn) headerBtn.classList.add("hidden");
    if (badge) badge.classList.remove("hidden");
    return;
  }
  if (card) card.style.display = "";
  if (badge) badge.classList.add("hidden");
  if (headerBtn) {
    headerBtn.classList.remove("hidden");
    const txt = $("btnHeaderSidebarText");
    if (txt) txt.textContent = vp.sidebar_collapsed ? "展开助手" : "收起助手";
    headerBtn.title = vp.sidebar_collapsed ? "展开右侧助手栏" : "收起右侧助手栏";
  }

  const isAuto = vp.mode !== "manual";
  const rawPreset = String(vp.preset || "standard");
  const preset = (rawPreset === "compact" || rawPreset === "spacious") ? "compact" : "standard";
  const zoomPct = Math.max(50, Math.min(150, Number(vp.zoom_percent) || 100));

  const summary = $("summaryBrowserViewport");
  if (summary) {
    summary.textContent = isAuto ? `自动 · ${zoomPct}%` : `手动 · ${zoomPct}%`;
  }

  const presetWrap = $("vpPresetSwitch");
  if (presetWrap) {
    presetWrap.classList.toggle("is-disabled", !isAuto);
  }
  document.querySelectorAll("button[data-vp-preset]").forEach((btn) => {
    const active = isAuto && btn.dataset.vpPreset === preset;
    btn.disabled = !isAuto;
    btn.setAttribute("aria-pressed", String(active));
    btn.classList.toggle("is-active", active);
  });

  const autoBtn = $("btnVpAutoToggle");
  if (autoBtn) {
    autoBtn.setAttribute("aria-pressed", String(isAuto));
    autoBtn.classList.toggle("is-active", isAuto);
  }

  const rng = $("rngVpZoom");
  if (rng && !vpZoomDragging) {
    rng.value = String(zoomPct);
  }
  const pctText = $("vpZoomPctText");
  if (pctText && !vpZoomDragging) {
    pctText.textContent = `${zoomPct}%`;
  }
}

function applyBrowserViewportBootstrap(data) {
  const card = $("browserViewportCard");
  const headerBtn = $("btnHeaderSidebarToggle");
  const badge = $("platformBadge");
  const supported = isDesktopViewportPlatform(data?.platform, data?.viewport_state);
  if (!supported) {
    if (card) card.style.display = "none";
    if (headerBtn) headerBtn.classList.add("hidden");
    if (badge) badge.classList.remove("hidden");
    return;
  }
  if (card) card.style.display = "";
  if (badge) badge.classList.add("hidden");
  if (headerBtn) headerBtn.classList.remove("hidden");
  if (data?.viewport_state) {
    renderBrowserViewportState(data.viewport_state);
  }
}

async function postBrowserViewport(payload, { silent = false } = {}) {
  try {
    const res = await api("/api/browser/viewport", "POST", payload);
    if (res?.config) {
      state.config = {
        ...state.config,
        browser_zoom_mode: res.config.browser_zoom_mode,
        browser_zoom_percent: res.config.browser_zoom_percent,
        browser_viewport_preset: res.config.browser_viewport_preset,
      };
    }
    if (res?.viewport) {
      renderBrowserViewportState(res.viewport);
    }
    if (!silent) flashAutoSaved();
    return res;
  } catch (error) {
    showToast("网页缩放设置失败：" + error.message);
    return null;
  }
}

function initBrowserViewportControls() {
  $("btnHeaderSidebarToggle")?.addEventListener("click", () => {
    const collapsed = !Boolean(state.viewportState?.sidebar_collapsed);
    postBrowserViewport({ sidebar_collapsed: collapsed }, { silent: true });
  });

  document.querySelectorAll("button[data-vp-preset]").forEach((btn) => {
    btn.addEventListener("click", () => {
      if (btn.disabled) return;
      const preset = btn.dataset.vpPreset === "compact" ? "compact" : "standard";
      postBrowserViewport({ mode: "auto", preset });
    });
  });

  $("btnVpAutoToggle")?.addEventListener("click", () => {
    const currentlyAuto = state.viewportState?.mode !== "manual";
    if (currentlyAuto) {
      const curPct = Math.max(50, Math.min(150, Number(state.viewportState?.zoom_percent) || 100));
      postBrowserViewport({ mode: "manual", zoom_percent: curPct });
    } else {
      postBrowserViewport({ mode: "auto" });
    }
  });

  $("btnVpZoomOut")?.addEventListener("click", () => {
    postBrowserViewport({ step: -5 });
  });

  $("btnVpZoomIn")?.addEventListener("click", () => {
    postBrowserViewport({ step: 5 });
  });

  const rng = $("rngVpZoom");
  if (rng) {
    const startDrag = () => { vpZoomDragging = true; };
    const endDrag = () => { vpZoomDragging = false; };
    rng.addEventListener("pointerdown", startDrag);
    rng.addEventListener("mousedown", startDrag);
    rng.addEventListener("touchstart", startDrag, { passive: true });
    window.addEventListener("pointerup", endDrag);
    window.addEventListener("mouseup", endDrag);
    window.addEventListener("touchend", endDrag);
    rng.addEventListener("blur", endDrag);
    rng.addEventListener("input", () => {
      const pct = Math.max(50, Math.min(150, Number(rng.value) || 100));
      const pctText = $("vpZoomPctText");
      if (pctText) pctText.textContent = `${pct}%`;
      const summary = $("summaryBrowserViewport");
      if (summary) summary.textContent = `手动 · ${pct}%`;
      const presetWrap = $("vpPresetSwitch");
      if (presetWrap) presetWrap.classList.add("is-disabled");
      document.querySelectorAll("button[data-vp-preset]").forEach((btn) => {
        btn.disabled = true;
        btn.setAttribute("aria-pressed", "false");
        btn.classList.remove("is-active");
      });
      const autoBtn = $("btnVpAutoToggle");
      if (autoBtn) {
        autoBtn.setAttribute("aria-pressed", "false");
        autoBtn.classList.remove("is-active");
      }
      if (vpZoomRangeTimer) clearTimeout(vpZoomRangeTimer);
      vpZoomRangeTimer = setTimeout(() => {
        vpZoomRangeTimer = null;
        postBrowserViewport({ mode: "manual", zoom_percent: pct }, { silent: true });
      }, 50);
    });
    rng.addEventListener("change", () => {
      vpZoomDragging = false;
      if (vpZoomRangeTimer) {
        clearTimeout(vpZoomRangeTimer);
        vpZoomRangeTimer = null;
      }
      const pct = Math.max(50, Math.min(150, Number(rng.value) || 100));
      postBrowserViewport({ mode: "manual", zoom_percent: pct });
    });
  }
}

init();
