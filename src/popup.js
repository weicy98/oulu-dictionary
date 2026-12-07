// Popup webview.
//
// Shows the captured word with every available definition, lets the user switch
// which source is displayed, and saves to a chosen word list.
//
// The source chips come from one `lookup_all` call rather than one request per
// provider: switching chips must be instant, and a provider being slow must not
// hold up the local result that is already on screen.

/* Reports a failure to both the card and the backend log.
 *
 * A GUI webview has no console, and the Rust log cannot see JS exceptions, so
 * without the report a broken script was indistinguishable from a stuck query.
 */
function reportError(text) {
  const title = document.getElementById("term");
  if (title) title.textContent = "出错了";
  const box = document.getElementById("error");
  if (box) {
    box.textContent = text;
    box.classList.remove("hidden");
  }
  try {
    window.__TAURI__.core.invoke("log_frontend_error", {
      window: "popup",
      message: String(text),
    });
  } catch (_) {
    // Logging must never throw on top of the original failure.
  }
}

window.addEventListener("error", (e) => {
  reportError("JS 错误：" + e.message + "（第 " + e.lineno + " 行）");
});
window.addEventListener("unhandledrejection", (e) => {
  const r = e.reason;
  reportError("异步错误：" + (r && r.message ? r.message : r));
});

const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;

const $ = (id) => document.getElementById(id);

let current = "";
let bundle = null;
let lists = [];
let targetId = "";

/* ---- rendering ---- */

function showError(message) {
  const el = $("error");
  if (!message) {
    el.classList.add("hidden");
    el.textContent = "";
    return;
  }
  el.textContent = message;
  el.classList.remove("hidden");
}

/* Turns the API's inline "<br>" separators into readable line breaks. */
function cleanDefinition(text) {
  return String(text || "")
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

function setDefinitions(text, kind) {
  const box = $("defs");
  box.classList.remove("loading", "missing");
  if (kind) box.classList.add(kind);
  box.textContent = text;
}

function applyAppearance(settings) {
  const root = document.documentElement;
  const theme = settings.theme || "system";
  if (theme === "system") {
    root.removeAttribute("data-theme");
  } else {
    root.setAttribute("data-theme", theme);
  }
  root.setAttribute("data-accent", settings.accent || "mono");
}

/* The chip list is built once from a fixed catalogue, with a per-source state.
 *
 * The previous version appended fetched results to an array while leaving the
 * "available" list untouched, so every switch added another copy of the same
 * chip. Keeping one entry per source, and a status on each, makes duplication
 * structurally impossible.
 */
const SOURCE_CATALOGUE = [
  { id: "local", label: "本地词典" },
  { id: "youdao", label: "有道" },
  { id: "dictapi", label: "英文词典" },
  { id: "mymemory", label: "MyMemory" },
];

/* id -> { status: "idle"|"loading"|"done"|"error", result, error } */
let sourceState = {};
let activeSourceId = "";
function resetSources() {
  sourceState = {};
  for (const s of SOURCE_CATALOGUE) {
    sourceState[s.id] = { status: "idle", result: null, error: null };
  }
  activeSourceId = "";
}

function renderSources() {
  const box = $("sources");
  box.innerHTML = "";

  // Every source is always offered. Hiding the alternatives made the "switch
  // engine here" promise false: with the offline engine configured, only that
  // one chip appeared and there was nothing to switch to.
  for (const source of SOURCE_CATALOGUE) {
    const state = sourceState[source.id];

    const chip = document.createElement("button");
    chip.className = "chip";
    if (source.id === activeSourceId) chip.classList.add("active");
    if (state.status === "error") chip.classList.add("failed");
    if (state.status === "loading") chip.classList.add("loading");

    chip.textContent = source.label;
    // A failed source still needs a label; the reason goes on hover so the row
    // does not grow a second line per failure.
    chip.title = state.status === "error" ? state.error : source.label;
    chip.onclick = () => selectSource(source.id);
    box.append(chip);
  }
}

/* Shows a source, fetching it the first time it is selected. */
async function selectSource(id) {
  const state = sourceState[id];
  if (!state) return;

  activeSourceId = id;
  renderSources();

  if (state.status === "done") {
    showSource(id);
    fitWindow();
    return;
  }
  if (state.status === "loading") return;

  state.status = "loading";
  setDefinitions("查询中…", "loading");
  renderSources();
  fitWindow();

  try {
    const result = await invoke("lookup_source", { word: current, source: id });
    state.status = "done";
    state.result = result;
    showSource(id);
  } catch (e) {
    state.status = "error";
    state.error = e.message || String(e);
    setDefinitions("没有查到释义", "missing");
    showError(state.error);
  }
  renderSources();
  fitWindow();
}

/* Renders the definition of an already fetched source. */
function showSource(id) {
  const state = sourceState[id];
  const result = state && state.result;
  if (!result) {
    setDefinitions("没有查到释义", "missing");
      return;
  }
  showError("");
  setDefinitions(cleanDefinition((result.definitions || []).join("\n")), null);
  $("phonetic").textContent = result.phonetic || (bundle && bundle.phonetic) || "";
}

/* Asks the host to resize the window so the card fits its content.
 *
 * Measuring the children directly was wrong: #defs is `flex: 1`, so while the
 * window is short its measured height is whatever little space is left, not the
 * height the definition needs. The window then stayed collapsed and the
 * definition was invisible. Measuring scrollHeight gives the content's real
 * height, which is what the window must grow to.
 */
/* Resizes the host window to exactly the card's height.
 *
 * The card now sizes itself to its content instead of stretching to the window,
 * so its own rect is the number to send. Earlier versions summed children or read
 * scrollHeight, both of which misreported and left blank space or a short card.
 */

/* Tells the host how tall the card should be.
 *
 * Measuring immediately after writing text read a stale height, because the
 * browser had not re-wrapped yet: the same content reported 146px and 215px on
 * different frames. Waiting for one animation frame lets layout finish first, so
 * the number matches what is actually on screen.
 */
let fitPending = false;

function fitWindow() {
  // Coalesce: many call sites can request a resize in the same tick, and each
  // measurement would otherwise queue its own resize and they would fight.
  if (fitPending) return;
  fitPending = true;

  requestAnimationFrame(() => {
    const card = $("popup");
    fitPending = false;
    if (!card) return;

    const height = Math.ceil(card.getBoundingClientRect().height);
    if (height > 0) {
      invoke("resize_popup", { height })
        .catch(() => {})
        .finally(() => document.body.classList.add("is-ready"));
    } else {
      document.body.classList.add("is-ready");
    }
  });
}

/* ---- data ---- */

/// Incremented for every load; a reply carrying an older value is discarded.
let loadGeneration = 0;

async function load(term) {
  const generation = ++loadGeneration;
  const stale = () => generation !== loadGeneration;

  showError("");
  $("phonetic").textContent = "";
  $("sources").innerHTML = "";
  resetSources();
  setDefinitions("查询中…", "loading");
  fitWindow();

  const settings = await invoke("load_settings");
  if (stale()) return;
  applyAppearance(settings);

  if (!settings.show_translation) {
    setDefinitions("", null);
    fitWindow();
    return;
  }

  try {
    bundle = await invoke("lookup_all", { word: term });
    if (stale()) return;
  } catch (e) {
    bundle = null;
    setDefinitions("查询失败", "missing");
    showError(e.message || String(e));
    fitWindow();
    return;
  }

  const configured = settings.provider || "local";
  const state = sourceState[configured];

  if (bundle.sources && bundle.sources.length) {
    if (state) {
      state.status = "done";
      state.result = bundle.sources[0];
    }
    activeSourceId = configured;
    renderSources();
    showSource(configured);
    // Size once, after the content is in place.
    // is what used to interleave with this one.
    fitWindow();
    return;
  }

  // The configured source produced nothing; keep the chips so the user can try
  // another, and only auto-close when every source has been exhausted.
  if (state) {
    state.status = "error";
    state.error = (bundle.errors && bundle.errors[0]) || "没有查到释义";
  }
  activeSourceId = configured;
  renderSources();
  setDefinitions("没有查到释义", "missing");
  if (bundle.errors && bundle.errors.length) showError(bundle.errors.join("；"));
  fitWindow();
}

/* Loads the word lists once per popup show so the target picker is accurate. */
async function loadLists() {
  try {
    const settings = await invoke("load_settings");
    if (!settings.authorization) {
      lists = [];
      targetId = settings.category_id || "";
      updateTargetButton(settings.category_name);
      return;
    }
    lists = await invoke("word_lists", { authorization: settings.authorization });
    targetId =
      lists.find((l) => l.id === settings.category_id)?.id ||
      (lists[0] && lists[0].id) ||
      settings.category_id;
    const name =
      lists.find((l) => l.id === targetId)?.name || settings.category_name;
    updateTargetButton(name);
  } catch (_) {
    // A missing list must not block saving to the configured default.
    lists = [];
    updateTargetButton("");
  }
}

function updateTargetButton(name) {
  $("save-button").textContent = name ? "加入「" + name + "」" : "加入生词本";
  $("save-button").title = name ? "加入「" + name + "」" : "加入生词本";
}

function renderTargetMenu() {
  const menu = $("target-menu");
  menu.innerHTML = "";

  if (!lists.length) {
    const none = document.createElement("div");
    none.className = "none";
    none.textContent = "没有可用的词本";
    menu.append(none);
    return;
  }

  for (const list of lists) {
    const button = document.createElement("button");
    button.textContent = list.name;
    button.className = list.id === targetId ? "current" : "";
    button.onclick = async () => {
      targetId = list.id;
      updateTargetButton(list.name);
      menu.classList.add("hidden");
      // Persist the choice so the mouse-capture path uses it next time too.
      const settings = await invoke("load_settings");
      settings.category_id = list.id;
      settings.category_name = list.name;
      await invoke("save_settings", { settings });
    };
    menu.append(button);
  }
}

/* ---- events ---- */

listen("selection", (event) => {
  current = event.payload || "";
  $("term").textContent = current;
  $("target-menu").classList.add("hidden");
  if (!current) return;

  // Report a height for the new term immediately, before the lookup resolves.
  // The host waits for this number to place the window, and a network query can
  // take seconds, so waiting for the definition would stall the popup.
  $("defs").textContent = "查询中…";
  $("phonetic").textContent = "";
  $("sources").innerHTML = "";
  fitWindow();

  load(current).catch((e) => {
    setDefinitions("查询失败", "missing");
    showError(e.message || e);
  });
  loadLists().catch(() => {});
});

$("cancel").onclick = () => invoke("hide_popup");

$("target-button").onclick = async (e) => {
  e.stopPropagation();
  const menu = $("target-menu");
  if (!menu.classList.contains("hidden")) {
    menu.classList.add("hidden");
    fitWindow();
    return;
  }
  // Refresh before opening: the list may have changed in the main window.
  await loadLists();
  renderTargetMenu();
  menu.classList.remove("hidden");
  fitWindow();
};

$("save-button").onclick = () => saveWord();

// Clicking anywhere else closes the picker.
document.addEventListener("click", (e) => {
  const menu = $("target-menu");
  if (menu.classList.contains("hidden")) return;
  if (!$("target-wrap").contains(e.target)) {
    menu.classList.add("hidden");
    fitWindow();
  }
});

/* Saves to the chosen list. */
async function saveWord() {
  if (!current) return;
  const button = $("save-button");
  const label = button.textContent;
  button.disabled = true;
  button.textContent = "加入中…";
  try {
    const settings = await invoke("load_settings");
    await invoke("add_word", {
      authorization: settings.authorization,
      language: settings.language,
      categoryId: targetId || settings.category_id,
      word: current,
    });
    button.textContent = "已加入";
    setTimeout(() => {
      button.textContent = label;
      invoke("hide_popup");
    }, 700);
  } catch (e) {
    button.textContent = label;
    showError(e.message || String(e));
    fitWindow();
  } finally {
    button.disabled = false;
  }
}

document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") invoke("hide_popup");
});
