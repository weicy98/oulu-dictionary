//! Application entry point.
//!
//! Wiring:
//!   - main window: word lists, settings, sign-in
//!   - popup window: shown beside the cursor after a selection
//!   - tray icon: keeps the app alive when both windows are hidden
//!   - global mouse listener: decides when a selection can exist
//!
//! The mouse listener runs on its own thread (`rdev::listen` blocks) and UI
//! Automation runs on a worker (it is COM). Neither may run on the webview
//! thread.

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod dictionary;
mod eudic;
mod hook;
mod hotkey;
mod settings;
mod startup;
mod translate;
mod uia;

use std::path::PathBuf;
use std::sync::mpsc::channel;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::Mutex;

use serde::Serialize;
use tauri::{
    menu::{Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, State,
};

use dictionary::Dictionary;
use eudic::EudicClient;
use hotkey::HotkeyService;
use settings::{Settings, SettingsStore};
use translate::{Provider, Translation, Translator};

pub struct AppState {
    settings: Mutex<Settings>,
    store: SettingsStore,
    dictionary: Mutex<Option<Dictionary>>,
    hotkey: Mutex<HotkeyService>,
    /// Set when the user closes the popup, cleared when a new capture starts.
    /// A capture already in flight checks this before showing its result.
    dismissed: AtomicBool,
    /// Height the frontend last reported for the current card, plus one.
    /// Zero means no render has reported yet.
    popup_height: AtomicU32,
}

#[derive(Debug, Serialize)]
pub struct CommandError {
    pub message: String,
}

impl<E: std::fmt::Display> From<E> for CommandError {
    fn from(e: E) -> Self {
        Self { message: e.to_string() }
    }
}

fn app_data_dir() -> PathBuf {
    let base = std::env::var("APPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|_| std::env::temp_dir());

    let current = base.join("oulu-dictionary");
    let previous = base.join("oulu-client");

    // Carry the old settings over once, so renaming the product does not force a
    // re-login. The old folder is left alone as a fallback.
    if !current.join("settings.json").exists() && previous.join("settings.json").is_file() {
        if std::fs::create_dir_all(&current).is_ok() {
            let _ = std::fs::copy(previous.join("settings.json"), current.join("settings.json"));
        }
    }
    current
}

/// Candidate locations for a bundled data file, in priority order.
fn data_file(name: &str) -> PathBuf {
    let base = install_dir();
    let beside = base.join(name);
    if beside.is_file() {
        return beside;
    }
    let resource = base.join("resources").join(name);
    if resource.is_file() {
        return resource;
    }
    beside
}

fn install_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.to_path_buf()))
        .unwrap_or_else(|| PathBuf::from("."))
}

// ---- settings ----

#[tauri::command]
fn load_settings(state: State<AppState>) -> Settings {
    state.settings.lock().unwrap().clone()
}

#[tauri::command]
fn save_settings(state: State<AppState>, settings: Settings) -> Result<(), CommandError> {
    *state.settings.lock().unwrap() = settings.clone();
    state.store.save(&settings)?;
    Ok(())
}

/// Applies the hotkey combination the settings now describe.
///
/// Registration can fail when another application already owns the shortcut, so
/// the outcome is reported instead of assumed.
#[tauri::command]
fn apply_hotkey(state: State<AppState>, app: AppHandle) -> Result<String, CommandError> {
    let accelerator = state.settings.lock().unwrap().accelerator();
    let mut service = state.hotkey.lock().unwrap();

    match accelerator {
        None => Ok("热键已关闭".into()),
        Some(acc) => {
            let label = acc.label();
            match service.start(acc) {
                Some(rx) => {
                    // Forward presses to the capture path on a worker; the
                    // channel receiver is not Send across await points here.
                    let handle = app.clone();
                    std::thread::spawn(move || {
                        for _ in rx {
                            capture_and_show(&handle);
                        }
                    });
                    Ok(format!("热键已启用：{label}"))
                }
                None => Err(CommandError {
                    message: format!("{label} 注册失败，可能已被其他程序占用"),
                }),
            }
        }
    }
}

#[tauri::command]
fn startup_status() -> startup::StartupState {
    startup::status()
}

#[tauri::command]
fn set_startup(enabled: bool) -> Result<(), CommandError> {
    match startup::set_enabled(enabled) {
        Some(message) => Err(CommandError { message }),
        None => Ok(()),
    }
}

// ---- account ----

/// Validates the token by listing word lists.
#[tauri::command]
fn connect(
    state: State<AppState>,
    authorization: String,
    language: String,
) -> Result<Vec<eudic::WordList>, CommandError> {
    let proxy = state.settings.lock().unwrap().proxy().map(|s| s.to_string());
    log::info!("connect: proxy={:?} lang={language}", proxy);
    let client = EudicClient::new(authorization, proxy.as_deref());
    client
        .categories(&language)
        .map_err(|e| CommandError { message: e.message })
}

// ---- word list ----

#[tauri::command]
fn list_words(
    state: State<AppState>,
    authorization: String,
    language: String,
    category_id: String,
) -> Result<Vec<eudic::WordEntry>, CommandError> {
    let proxy = state.settings.lock().unwrap().proxy().map(|s| s.to_string());
    let client = EudicClient::new(authorization, proxy.as_deref());
    client
        .words(&language, &category_id)
        .map_err(|e| CommandError { message: e.message })
}

#[tauri::command]
fn add_word(
    state: State<AppState>,
    authorization: String,
    language: String,
    category_id: String,
    word: String,
) -> Result<(), CommandError> {
    let proxy = state.settings.lock().unwrap().proxy().map(|s| s.to_string());
    let client = EudicClient::new(authorization, proxy.as_deref());
    client
        .add_word(&language, &category_id, &word)
        .map_err(|e| CommandError { message: e.message })
}

#[tauri::command]
fn delete_word(
    state: State<AppState>,
    authorization: String,
    language: String,
    category_id: String,
    word: String,
) -> Result<(), CommandError> {
    let proxy = state.settings.lock().unwrap().proxy().map(|s| s.to_string());
    let client = EudicClient::new(authorization, proxy.as_deref());
    client
        .delete_word(&language, &category_id, &word)
        .map_err(|e| CommandError { message: e.message })
}

// ---- lookup ----

/// Offline lookup first: it is instant and needs no network.
/// Fills in definitions for saved words.
///
/// The Eudic API returns `trans` for words added through its own client but
/// leaves it empty for words pushed through the OpenAPI, so a list can come back
/// with word and phonetic only. Looking each one up locally keeps the list
/// readable without one HTTP request per row.
#[tauri::command]
fn enrich_words(
    state: State<AppState>,
    words: Vec<eudic::WordEntry>,
) -> Vec<eudic::WordEntry> {
    let mut guard = state.dictionary.lock().unwrap();
    if guard.is_none() {
        *guard = Dictionary::open(&data_file("ecdict.bin")).ok();
    }
    let Some(dictionary) = guard.as_ref() else {
        return words;
    };

    words
        .into_iter()
        .map(|mut entry| {
            if entry.needs_definition() {
                if let Some(found) = dictionary.lookup(&entry.word) {
                    entry.exp = found.definitions.join("\n");
                }
            }
            if entry.phon.trim().is_empty() {
                if let Some(found) = dictionary.lookup(&entry.word) {
                    entry.phon = found.phonetic.unwrap_or_default();
                }
            }
            entry
        })
        .collect()
}

/// Online translation, used when the offline table has no entry or the user
/// wants a Chinese gloss.
/// A word plus every provider that has an answer for it.
///
/// The popup offers source chips, so returning the offline result together with
/// the configured online result lets it switch without issuing a request per
/// click. A provider that fails is reported in `errors`, not dropped silently.
#[derive(Serialize)]
pub struct LookupBundle {
    pub term: String,
    pub phonetic: Option<String>,
    pub sources: Vec<Translation>,
    pub errors: Vec<String>,
}



#[tauri::command]
async fn lookup_all(
    app: AppHandle,
    word: String,
) -> Result<LookupBundle, CommandError> {
    log::info!("lookup_all invoked for [{word}]");
    // Everything below is blocking IO; running it off the async worker keeps the
    // webview responsive while a provider is slow.
    let term = word.clone();
    let joined = tauri::async_runtime::spawn_blocking(move || {
        run_lookup_all(&app.state::<AppState>(), &term)
    })
    .await;
    match &joined {
        Ok(Ok(b)) => log::info!("lookup_all ok for [{word}]: {} sources", b.sources.len()),
        Ok(Err(e)) => log::error!("lookup_all failed for [{word}]: {}", e.message),
        Err(e) => log::error!("lookup_all panicked for [{word}]: {e}"),
    }
    joined.map_err(|e| CommandError { message: format!("查询被中断：{e}") })?
}

/// The blocking half of `lookup_all`.
fn run_lookup_all(
    state: &State<AppState>,
    word: &str,
) -> Result<LookupBundle, CommandError> {
    let settings = state.settings.lock().unwrap().clone();
    let mut sources = Vec::new();
    let mut errors = Vec::new();
    let mut phonetic = None;

    let chosen = Provider::from_id(&settings.provider);

    // The offline table is English-Chinese only. Selecting Chinese, or selecting
    // an English word it has never recorded, would otherwise produce an empty
    // card with no explanation, which read as "translation is broken".
    if chosen == Provider::Local {
        match local_entry(state, word) {
            Some(entry) => {
                phonetic = entry.phonetic.clone();
                sources.push(Translation {
                    term: word.to_string(),
                    phonetic: entry.phonetic,
                    definitions: entry.definitions,
                    source: "本地词典".into(),
                });
            }
            None if settings.auto_translate => {
                // Fall back to a machine translation, which is the only thing
                // that can answer Chinese input or an unrecorded word.
                let translator = Translator::new(settings.proxy());
                match translator.lookup(word, Provider::Mymemory) {
                    Ok(result) => {
                        phonetic = result.phonetic.clone();
                        sources.push(result);
                    }
                    Err(message) => errors.push(message),
                }
            }
            None => {
                errors.push("本地词典未收录。可在设置中打开「未收录时自动翻译」。".into());
            }
        }
    } else {
        let translator = Translator::new(settings.proxy());
        match translator.lookup(word, chosen) {
            Ok(result) => {
                phonetic = result.phonetic.clone();
                sources.push(result);
            }
            Err(message) => errors.push(message),
        }
    }

    let bundle = LookupBundle {
        term: word.to_string(),
        phonetic,
        sources,
        errors,
    };
    log::info!(
        "lookup [{word}] sources={} errors={:?} json={}",
        bundle.sources.len(),
        bundle.errors,
        serde_json::to_string(&bundle).unwrap_or_else(|_| "<unserialisable>".into())
    );
    Ok(bundle)
}

/// Looks a word up in the offline table, opening it on first use.
fn local_entry(state: &State<AppState>, word: &str) -> Option<dictionary::Entry> {
    let mut guard = state.dictionary.lock().unwrap();
    if guard.is_none() {
        *guard = Dictionary::open(&data_file("ecdict.bin")).ok();
    }
    guard.as_ref()?.lookup(word)
}

/// Everything `lookup_all` reported, plus access to the other sources when the
/// user switches chips.
/// Resolves one named source for the popup's chip switching.
#[tauri::command]
async fn lookup_source(
    app: AppHandle,
    word: String,
    source: String,
) -> Result<Translation, CommandError> {
    tauri::async_runtime::spawn_blocking(move || {
        run_lookup_source(&app.state::<AppState>(), &word, &source)
    })
    .await
    .map_err(|e| CommandError { message: format!("查询被中断：{e}") })?
}

fn run_lookup_source(
    state: &State<AppState>,
    word: &str,
    source: &str,
) -> Result<Translation, CommandError> {
    if source == "local" {
        return match local_entry(state, word) {
            Some(entry) => Ok(Translation {
                term: word.to_string(),
                phonetic: entry.phonetic,
                definitions: entry.definitions,
                source: "本地词典".into(),
            }),
            None => Err(CommandError { message: "本地词典未收录".into() }),
        };
    }

    let settings = state.settings.lock().unwrap().clone();
    let provider = Provider::from_id(source);
    let translator = Translator::new(settings.proxy());
    translator
        .lookup(word, provider)
        .map_err(|message| CommandError { message })
}

/// Lists the word lists so the popup can offer a target picker.
#[tauri::command]
fn word_lists(
    state: State<AppState>,
    authorization: String,
) -> Result<Vec<eudic::WordList>, CommandError> {
    let settings = state.settings.lock().unwrap().clone();
    let client = EudicClient::new(authorization, settings.proxy());
    client
        .categories(&settings.language)
        .map_err(|e| CommandError { message: e.message })
}

// ---- capture ----

/// Records a frontend error in the application log.
///
/// The webviews have no console a developer can read, and a JS exception is
/// invisible to the Rust log, so a broken script looked like a blank card with no
/// explanation. Every window reports here instead.
#[tauri::command]
fn log_frontend_error(window: String, message: String) {
    log::error!("[{window}] {message}");
}

#[tauri::command]
fn hide_popup(app: AppHandle) {
    if let Some(w) = app.get_webview_window("popup") {
        let _ = w.hide();
    }
}

/// Resizes the popup to the height its content needs.
///
/// The window is created at a fixed size because the card's height is unknown
/// until the definition is rendered, and a fixed height left dead space under
/// short results. The clamp keeps a very long definition scrollable instead of
/// running off the bottom of the screen.
#[tauri::command]
fn resize_popup(app: AppHandle, height: u32) {
    app.state::<AppState>()
        .popup_height
        .store(height.saturating_add(1), Ordering::SeqCst);
    if let Some(popup) = app.get_webview_window("popup") {
        // Only guards against degenerate values. The card reserves room for its
        // own footer, so a generous floor here would instead leave dead space
        // below short definitions.
        let clamped = height.clamp(120, 520);
        if let Ok(size) = popup.inner_size() {
            match popup.set_size(tauri::PhysicalSize::new(size.width, clamped)) {
                Ok(()) => {
                    // Read back: set_size can return Ok while the window keeps its
                    // old size, which is what made every fix look ineffective.
                    let after = popup.inner_size().map(|s| s.height).unwrap_or(0);
                    log::info!("popup resize {} -> {} (requested {})", size.height, after, clamped);
                }
                Err(e) => log::error!("popup resize failed: {e}"),
            }
        }
    }
}

// ---- window helpers ----

fn cursor_position() -> Option<(i32, i32)> {
    use windows::Win32::Foundation::POINT;
    use windows::Win32::UI::WindowsAndMessaging::GetCursorPos;
    let mut pt = POINT::default();
    // SAFETY: GetCursorPos writes only the out-parameter.
    unsafe {
        if GetCursorPos(&mut pt).is_ok() {
            Some((pt.x, pt.y))
        } else {
            None
        }
    }
}

/// Places the popup beside the cursor and shows it.
///
/// The offset keeps the card out from under the pointer, which would hide it and
/// swallow the next click. The position is clamped to the monitor so a selection
/// near the right or bottom edge does not push the card off screen.
/// Height the popup reports after rendering, or None if it has not reported yet.
fn popup_render_height(app: &AppHandle) -> Option<u32> {
    app.state::<AppState>()
        .popup_height
        .load(Ordering::SeqCst)
        .checked_sub(1)
}

fn show_popup_at(app: &AppHandle, term: &str) {
    let Some(popup) = app.get_webview_window("popup") else {
        return;
    };
    let state = app.state::<AppState>();
    let _ = popup.set_always_on_top(true);

    // Clear the stale height so this card's size is not taken from the previous
    // word, then let the frontend render before the window is placed.
    state.popup_height.store(0, Ordering::SeqCst);
    let _ = app.emit_to("popup", "selection", term.to_string());

    // Wait only for the first layout of the new term, not for the lookup: a
    // network query can take seconds, and the card must appear immediately with
    // the word and a "查询中" line. The definition then resizes the window.
    //
    // Without this wait the window appeared holding the previous word at the
    // previous height, which is the flicker that looked like a half-built card.
    for _ in 0..30 {
        if popup_render_height(app).is_some() {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(10));
    }

    // Use the size the frontend just reported, falling back to whatever the window
    // currently has when it did not report in time.
    let height = popup_render_height(app).unwrap_or_else(|| {
        popup
            .inner_size()
            .map(|s| s.height)
            .unwrap_or(200)
    });
    let width = popup.inner_size().map(|s| s.width).unwrap_or(360);

    if let Some((x, y)) = cursor_position() {
        let mut left = x + 14;
        let mut top = y + 20;

        // GetSystemMetrics avoids another dependency; SM_CXSCREEN/SM_CYSCREEN are
        // the primary monitor bounds, which is where the cursor offset puts us.
        let (screen_w, screen_h) = screen_size();
        if left + width as i32 > screen_w - 8 {
            left = (x - width as i32 - 14).max(8);
        }
        if top + height as i32 > screen_h - 8 {
            top = (y - height as i32 - 14).max(8);
        }
        let _ = popup.set_position(tauri::PhysicalPosition::new(left, top));
    }

    let _ = popup.show();
    log::info!("popup shown for [{term}] h={height}");
}


/// Primary monitor size in physical pixels.
fn screen_size() -> (i32, i32) {
    use windows::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};
    // SAFETY: GetSystemMetrics takes a constant index and returns a metric value.
    unsafe { (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)) }
}

/// Reads the current selection and shows the popup for it.
///
/// Shared by the hotkey and the settings "test" button so both behave the same.
fn capture_and_show(app: &AppHandle) {
    let state = app.state::<AppState>();
    // A new capture supersedes any earlier dismissal.
    state.dismissed.store(false, Ordering::SeqCst);

    // The popup is focusable so its buttons work, which means it can hold the
    // focused element. Reading now would inspect the popup instead of the window
    // the user selected text in, so it is hidden first.
    if let Some(popup) = app.get_webview_window("popup") {
        if popup.is_visible().unwrap_or(false) {
            let _ = popup.hide();
            // Give the focus change a moment to reach the OS.
            std::thread::sleep(std::time::Duration::from_millis(90));
        }
    }

    let result = uia::read_selection();
    match result.text {
        Some(raw) => match uia::normalize(&raw) {
            Some(term) => {
                log::info!("captured: [{term}] (hop {:?})", result.hop);
                // The read above can take seconds. If the user clicked elsewhere
                // meanwhile, showing now would put a dismissed card back.
                if state.dismissed.load(Ordering::SeqCst) {
                    log::info!("capture for [{term}] dropped: dismissed while reading");
                } else {
                    show_popup_at(app, &term);
                }
            }
            None => log::info!(
                "selection rejected as not a word: [{}]",
                raw.chars().take(40).collect::<String>()
            ),
        },
        None => log::info!(
            "no capture: {}",
            result.reason.unwrap_or_else(|| "unknown".into())
        ),
    }
}

/// Hides the popup when a click lands outside its bounds.
///
/// Focus-based dismissal cannot be relied on: the popup is created without focus
/// so it never steals the caret from the source window, which also means it never
/// receives a focus-loss event to react to.
fn dismiss_popup_if_outside(app: &AppHandle, x: i32, y: i32) {
    let state = app.state::<AppState>();
    let Some(popup) = app.get_webview_window("popup") else {
        return;
    };
    if !popup.is_visible().unwrap_or(false) {
        return;
    }
    let inside = match (popup.outer_position(), popup.outer_size()) {
        (Ok(pos), Ok(size)) => {
            let right = pos.x + size.width as i32;
            let bottom = pos.y + size.height as i32;
            x >= pos.x && x < right && y >= pos.y && y < bottom
        }
        _ => false,
    };
    if !inside {
        // Record that the user dismissed this card, so a query that finishes
        // later does not put it back on screen.
        state.dismissed.store(true, Ordering::SeqCst);
        let _ = popup.hide();
    }
}

/// Leaves the window, reads whatever is selected in front, and shows the popup.
fn main() {
    // A GUI subsystem build has no attached console, so logging goes to a file
    // next to the exe. Without it a failed request leaves no trace at all.
    let log_path = install_dir().join("oulu-dictionary.log");
    if let Ok(file) = std::fs::OpenOptions::new().create(true).append(true).open(&log_path) {
        env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info"))
            .target(env_logger::Target::Pipe(Box::new(file)))
            .init();
    } else {
        env_logger::init();
    }

    // Report the dictionary once at startup. A missing file otherwise surfaces
    // only as every lookup failing, which looks like a network fault.
    {
        let path = data_file("ecdict.bin");
        match dictionary::Dictionary::open(&path) {
            Ok(_) => log::info!("dictionary loaded: {}", path.display()),
            Err(e) => log::error!("dictionary unavailable at {}: {e}", path.display()),
        }
    }

    let store = SettingsStore::new(app_data_dir().join("settings.json"));
    let loaded = store.load_or_init();

    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .manage(AppState {
            settings: Mutex::new(loaded),
            store,
            dictionary: Mutex::new(None),
            hotkey: Mutex::new(HotkeyService::new()),
            dismissed: AtomicBool::new(false),
            popup_height: AtomicU32::new(0),
        })
        .invoke_handler(tauri::generate_handler![
            load_settings,
            save_settings,
            apply_hotkey,
            startup_status,
            set_startup,
            connect,
            list_words,
            add_word,
            delete_word,
            enrich_words,
            lookup_all,
            lookup_source,
            log_frontend_error,
            word_lists,
            hide_popup,
            resize_popup,
        ])
        .setup(|app| {
            let handle = app.handle().clone();

            let show_item = MenuItem::with_id(app, "show", "显示主窗口", true, None::<&str>)?;
            let capture_item = MenuItem::with_id(app, "capture", "取词（读取上次选中）", true, None::<&str>)?;
            let quit_item = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)?;
            let sep1 = PredefinedMenuItem::separator(app)?;
            let sep2 = PredefinedMenuItem::separator(app)?;
            let menu = Menu::with_items(app, &[&show_item, &capture_item, &sep1, &sep2, &quit_item])?;

            let icon = app
                .default_window_icon()
                .cloned()
                .ok_or_else(|| anyhow::anyhow!("no window icon"))?;

            TrayIconBuilder::new()
                .icon(icon)
                .tooltip("欧路生词本")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(w) = app.get_webview_window("main") {
                            let _ = w.show();
                            let _ = w.set_focus();
                        }
                    }
                    "capture" => {
                        let handle = app.clone();
                        std::thread::spawn(move || capture_and_show(&handle));
                    }
                    "quit" => app.exit(0),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        if let Some(w) = tray.app_handle().get_webview_window("main") {
                            let _ = w.show();
                            let _ = w.set_focus();
                        }
                    }
                })
                .build(app)?;

            let (tx, rx) = channel::<hook::Gesture>();
            std::thread::spawn(move || hook::listen_forever(tx));

            let capture_handle = handle.clone();
            std::thread::spawn(move || {
                for gesture in rx {
                    // An outside press dismisses the popup immediately, before
                    // any capture logic runs: leaving it up would swallow the
                    // click the user aimed at the window underneath.
                    if let hook::Gesture::Press { x, y } = gesture {
                        dismiss_popup_if_outside(&capture_handle, x, y);
                        continue;
                    }

                    let enabled = capture_handle
                        .state::<AppState>()
                        .settings
                        .lock()
                        .map(|s| s.auto_capture)
                        .unwrap_or(false);
                    if !enabled {
                        log::info!("gesture {gesture:?} ignored: auto capture off");
                        continue;
                    }
                    let popup_visible = capture_handle
                        .get_webview_window("popup")
                        .and_then(|w| w.is_visible().ok())
                        .unwrap_or(false);
                    log::info!("gesture {gesture:?} popup_visible={popup_visible}");
                    capture_and_show(&capture_handle);
                }
            });

            // Register the configured hotkey and forward presses to the same
            // capture path the mouse gesture uses.
            let hotkey_handle = handle.clone();
            std::thread::spawn(move || {
                let state = hotkey_handle.state::<AppState>();
                let accelerator = state.settings.lock().unwrap().accelerator();
                let Some(acc) = accelerator else {
                    log::info!("hotkey disabled by settings");
                    return;
                };
                let label = acc.label();
                let started = {
                    let mut service = state.hotkey.lock().unwrap();
                    service.start(acc)
                };
                match started {
                    Some(rx) => {
                        log::info!("hotkey active: {label}");
                        for _ in rx {
                            capture_and_show(&hotkey_handle);
                        }
                    }
                    None => log::error!("hotkey unavailable: {label}"),
                }
            });

            // The window may start hidden so the app lives in the tray.
            let startup_window = handle.clone();
            if !startup_window
                .state::<AppState>()
                .settings
                .lock()
                .map(|s| s.show_window_on_startup)
                .unwrap_or(true)
            {
                if let Some(w) = startup_window.get_webview_window("main") {
                    let _ = w.hide();
                }
            }

            Ok(())
        })
        .on_window_event(|window, event| {
            match event {
                // Closing the main window hides it, so the mouse listener and tray
                // keep running; quitting is explicit through the tray menu.
                tauri::WindowEvent::CloseRequested { api, .. } if window.label() == "main" => {
                    api.prevent_close();
                    let _ = window.hide();
                }
                // The popup is transient: losing focus means the user moved on,
                // and leaving it on screen would block whatever is underneath.
                tauri::WindowEvent::Focused(false) if window.label() == "popup" => {
                    let _ = window.hide();
                }
                _ => {}
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running oulu");
}