// Main window frontend.
//
// Every privileged action goes through `invoke`; this file only renders state and
// forwards intent, so the token and the proxy never reach the webview's network
// stack.
//
// A GUI build has no console, so uncaught errors are drawn on screen. An earlier
// version died silently on a missing element and looked like a no-op.

const { invoke } = window.__TAURI__.core;

const $ = (id) => document.getElementById(id);

window.onerror = (message, _source, line) => {
  reportJsError(message + "（第 " + line + " 行）");
  return false;
};
window.addEventListener("unhandledrejection", (event) => {
  const reason = event.reason;
  reportJsError("异步错误：" + (reason && reason.message ? reason.message : reason));
});

/* Shows a failure in the window and records it in the backend log.
 *
 * The Rust log cannot see JS exceptions and the webview has no console, so a
 * script error was invisible from the outside until the user sent a screenshot.
 */
function reportJsError(text) {
  const box = document.getElementById("js-error");
  if (box) {
    box.classList.remove("hidden");
    box.textContent = text;
  }
  try {
    window.__TAURI__.core.invoke("log_frontend_error", {
      window: "main",
      message: String(text),
    });
  } catch (_) {
    // Logging must never throw on top of the original failure.
  }
}

/* Applies the saved theme and accent to the document root. */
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

const LANGUAGE_NAMES = {
  en: "英语",
  fr: "法语",
  de: "德语",
  es: "西班牙语",
};

const state = {
  settings: null,
  lists: [],
  words: [],
  filter: "",
};

function toast(message) {
  const el = $("toast");
  el.textContent = message;
  el.classList.remove("hidden");
  clearTimeout(toast._timer);
  toast._timer = setTimeout(() => el.classList.add("hidden"), 4500);
}

/* Rewrites transport failures into a hint the user can act on: the raw message
   names TLS internals that mean nothing without context. */
function friendlyError(message) {
  const text = String(message || "");
  if (/certificate|UnknownIssuer|tls|PKIX|handshake/i.test(text)) {
    return "无法验证服务器证书。这通常是网络需要代理：请填写代理地址后重试，或确认代理已启动。";
  }
  if (/Connection Failed|dns|resolve|timed out|timeout/i.test(text)) {
    return "无法连接服务器。请检查网络或代理设置。";
  }
  return text;
}

function showPane(name) {
  for (const id of ["sign-in", "words", "settings"]) {
    $(id).classList.toggle("hidden", id !== name);
  }
}

function showSignInError(message) {
  const el = $("signin-error");
  if (!message) {
    el.classList.add("hidden");
    return;
  }
  el.textContent = message;
  el.classList.remove("hidden");
}

/* ---- rendering ---- */

function renderLists() {
  const box = $("lists");
  box.innerHTML = "";

  if (!state.lists.length) {
    const empty = document.createElement("div");
    empty.className = "list-item";
    empty.textContent = "（无词本）";
    box.append(empty);
    return;
  }

  for (const list of state.lists) {
    const item = document.createElement("div");
    const active = list.id === state.settings.category_id;
    item.className = "list-item" + (active ? " active" : "");
    item.textContent = list.name;
    item.title = list.name;
    item.onclick = async () => {
      if (state.settings.category_id === list.id) return;
      state.settings.category_id = list.id;
      state.settings.category_name = list.name;
      $("category-name").textContent = list.name;
      await persist();
      renderLists();
      await refreshWords();
    };
    box.append(item);
  }
}

function renderWords() {
  const list = $("word-list");
  const empty = $("empty");
  list.innerHTML = "";

  const needle = state.filter.trim().toLowerCase();
  const rows = state.words.filter(
    (w) =>
      !needle ||
      w.word.toLowerCase().includes(needle) ||
      (w.exp || "").toLowerCase().includes(needle)
  );

  $("status").textContent = rows.length ? rows.length + " 个" : "";
  empty.classList.toggle("hidden", rows.length > 0);
  // The empty notice must distinguish "nothing saved" from "filter matched
  // nothing", otherwise a typo in the filter looks like data loss.
  if (!rows.length) {
    empty.textContent = state.words.length
      ? "没有匹配「" + state.filter.trim() + "」的单词"
      : "这个词本还没有单词";
  }

  for (const entry of rows) {
    const li = document.createElement("li");

    const word = document.createElement("span");
    word.className = "word";
    word.textContent = entry.word;

    const phonetic = document.createElement("span");
    phonetic.className = "phonetic";
    phonetic.textContent = entry.phon || "";

    const trans = document.createElement("span");
    trans.className = "trans";
    // `exp` carries literal "<br>" markers and newlines between senses. Both are
    // display separators, so they become a middle dot instead of raw text.
    trans.textContent = (entry.exp || "")
      .replace(/<br\s*\/?>/gi, " · ")
      .replace(/\n+/g, " · ")
      .replace(/(\s*·\s*)+/g, " · ")
      .trim();

    const remove = document.createElement("button");
    remove.className = "remove";
    remove.textContent = "移除";
    remove.onclick = () => removeWord(entry.word);

    li.append(word, phonetic, trans, remove);
    list.append(li);
  }
}

/* ---- actions ---- */

async function persist() {
  try {
    await invoke("save_settings", { settings: state.settings });
  } catch (e) {
    toast("保存失败：" + friendlyError(e.message || e));
  }
}

async function connect() {
  const auth = $("auth").value.trim();
  if (!auth) {
    showSignInError("请先填写授权码");
    return;
  }
  showSignInError("");

  // Save the proxy before connecting: the request below needs it, and a failed
  // attempt must leave the value in place for the retry.
  state.settings.proxy_url = $("proxy").value.trim();
  await persist();

  const button = $("btn-connect");
  button.disabled = true;
  button.textContent = "连接中…";
  try {
    const lists = await invoke("connect", {
      authorization: auth,
      language: state.settings.language,
    });
    state.lists = lists;
    state.settings.authorization = auth;

    if (lists.length) {
      const current =
        lists.find((l) => l.id === state.settings.category_id) || lists[0];
      state.settings.category_id = current.id;
      state.settings.category_name = current.name;
    }
    await persist();

    $("category-name").textContent = state.settings.category_name || "—";
    renderLists();
    showPane("words");
    await refreshWords();
  } catch (e) {
    showSignInError(friendlyError(e.message || e));
  } finally {
    button.disabled = false;
    button.textContent = "登录";
  }
}

async function refreshWords() {
  if (!state.settings.authorization) return;
  try {
    const fetched = await invoke("list_words", {
      authorization: state.settings.authorization,
      language: state.settings.language,
      categoryId: state.settings.category_id,
    });
    // The OpenAPI leaves `trans` empty for words it did not create, so ask the
    // backend to fill those rows from the offline table.
    state.words = await invoke("enrich_words", { words: fetched });
    renderWords();
  } catch (e) {
    toast(friendlyError(e.message || e));
  }
}

async function removeWord(word) {
  try {
    await invoke("delete_word", {
      authorization: state.settings.authorization,
      language: state.settings.language,
      categoryId: state.settings.category_id,
      word,
    });
    state.words = state.words.filter((w) => w.word !== word);
    renderWords();
    toast("已移除：" + word);
  } catch (e) {
    toast(friendlyError(e.message || e));
  }
}

/* ---- init ---- */

async function init() {
  state.settings = await invoke("load_settings");

  $("auto-capture").checked = state.settings.auto_capture;
  $("show-translation").checked = state.settings.show_translation;
  $("proxy").value = state.settings.proxy_url || "";
  $("proxy-settings").value = state.settings.proxy_url || "";
  $("provider").value = state.settings.provider || "local";
  $("auto-translate").checked = state.settings.auto_translate;
  $("category-name").textContent = state.settings.category_name || "—";
  $("language-label").textContent =
    LANGUAGE_NAMES[state.settings.language] || state.settings.language;

  // Appearance
  applyAppearance(state.settings);
  $("theme").value = state.settings.theme || "system";
  $("accent").value = state.settings.accent || "mono";

  // Hotkey
  $("hotkey-enabled").checked = state.settings.hotkey_enabled;
  $("hotkey-ctrl").checked = state.settings.hotkey_ctrl;
  $("hotkey-shift").checked = state.settings.hotkey_shift;
  $("hotkey-alt").checked = state.settings.hotkey_alt;
  $("hotkey-key").value = state.settings.hotkey_key || "D";

  // Startup
  $("show-on-startup").checked = state.settings.show_window_on_startup;
  invoke("startup_status")
    .then((s) => {
      $("launch-at-startup").checked = s === "enabled";
    })
    .catch(() => {});

  // Proxy bypass
  $("proxy-bypass").value = state.settings.proxy_bypass || "";

  $("btn-connect").onclick = connect;
  $("auth").onkeydown = (e) => {
    if (e.key === "Enter") connect();
  };
  $("btn-refresh").onclick = refreshWords;
  $("btn-settings").onclick = () => showPane("settings");
  $("btn-back").onclick = () =>
    showPane(state.settings.authorization ? "words" : "sign-in");

  $("open-auth").onclick = () => {
    invoke("plugin:opener|open_url", {
      url: "https://my.eudic.net/OpenAPI/Authorization",
    }).catch(() => toast("无法打开浏览器，请手动访问 my.eudic.net/OpenAPI/Authorization"));
  };

  $("filter").oninput = (e) => {
    state.filter = e.target.value;
    renderWords();
  };
  $("auto-capture").onchange = async (e) => {
    state.settings.auto_capture = e.target.checked;
    await persist();
  };
  $("show-translation").onchange = async (e) => {
    state.settings.show_translation = e.target.checked;
    await persist();
  };
  $("proxy-settings").onchange = async (e) => {
    state.settings.proxy_url = e.target.value.trim();
    $("proxy").value = state.settings.proxy_url;
    await persist();
    toast("代理已保存");
  };
  $("proxy-bypass").onchange = async (e) => {
    state.settings.proxy_bypass = e.target.value.trim();
    await persist();
  };

  // Appearance: applied immediately, no separate save button.
  $("theme").onchange = async (e) => {
    state.settings.theme = e.target.value;
    applyAppearance(state.settings);
    await persist();
  };
  $("accent").onchange = async (e) => {
    state.settings.accent = e.target.value;
    applyAppearance(state.settings);
    await persist();
  };

  // Hotkey fields are collected on demand so a half-typed combination is never
  // registered.
  for (const id of ["hotkey-ctrl", "hotkey-shift", "hotkey-alt"]) {
    $(id).onchange = async () => {
      state.settings.hotkey_ctrl = $("hotkey-ctrl").checked;
      state.settings.hotkey_shift = $("hotkey-shift").checked;
      state.settings.hotkey_alt = $("hotkey-alt").checked;
      await persist();
    };
  }
  $("hotkey-key").onchange = async (e) => {
    state.settings.hotkey_key = (e.target.value || "D").toUpperCase().slice(0, 4);
    e.target.value = state.settings.hotkey_key;
    await persist();
  };
  $("hotkey-enabled").onchange = async (e) => {
    state.settings.hotkey_enabled = e.target.checked;
    await persist();
  };
  $("btn-apply-hotkey").onclick = async () => {
    try {
      const message = await invoke("apply_hotkey");
      $("hotkey-status").textContent = message;
    } catch (e) {
      $("hotkey-status").textContent = friendlyError(e.message || e);
    }
  };

  // Startup writes to the registry, so the result is reported rather than
  // assumed; a failure leaves the switch reflecting the real state.
  $("launch-at-startup").onchange = async (e) => {
    state.settings.launch_at_startup = e.target.checked;
    await persist();
    try {
      await invoke("set_startup", { enabled: e.target.checked });
      toast(e.target.checked ? "已加入开机启动" : "已移出开机启动");
    } catch (err) {
      toast("设置失败：" + (err.message || err));
      e.target.checked = !e.target.checked;
      state.settings.launch_at_startup = e.target.checked;
      await persist();
    }
  };
  $("show-on-startup").onchange = async (e) => {
    state.settings.show_window_on_startup = e.target.checked;
    await persist();
  };
  $("provider").onchange = async (e) => {
    state.settings.provider = e.target.value;
    await persist();
  };
  $("auto-translate").onchange = async (e) => {
    state.settings.auto_translate = e.target.checked;
    await persist();
  };

  // Keyboard access: the sidebar buttons are reachable without a mouse, and
  // Ctrl+R refreshes the way users expect in a list view.
  document.addEventListener("keydown", (e) => {
    if (e.ctrlKey && e.key.toLowerCase() === "r") {
      e.preventDefault();
      refreshWords();
    } else if (e.key === "Escape" && !$("settings").classList.contains("hidden")) {
      showPane(state.settings.authorization ? "words" : "sign-in");
    }
  });

  if (state.settings.authorization) {
    // Fill the token before the resume attempt: it is what the user needs to see
    // when the attempt fails, and it makes a retry a single click.
    $("auth").value = state.settings.authorization;
    try {
      state.lists = await invoke("connect", {
        authorization: state.settings.authorization,
        language: state.settings.language,
      });
      if (state.lists.length) {
        const current =
          state.lists.find((l) => l.id === state.settings.category_id) ||
          state.lists[0];
        state.settings.category_id = current.id;
        state.settings.category_name = current.name;
        $("category-name").textContent = current.name;
      }
      renderLists();
      showPane("words");
      await refreshWords();
    } catch (e) {
      showPane("sign-in");
      showSignInError(friendlyError(e.message || e));
    }
  } else {
    showPane("sign-in");
  }
}

init().catch((e) => {
  reportJsError("初始化失败：" + friendlyError(e && e.message ? e.message : e));
});