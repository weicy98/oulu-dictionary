//! Persisted application settings.
//!
//! Stored as JSON next to the app data folder. Every field has a default so a
//! missing or partially written file still yields a usable configuration rather
//! than failing to start.

use std::fs;
use std::path::PathBuf;

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Full authorization value from my.eudic.net/OpenAPI/Authorization.
    pub authorization: String,
    /// Eudic language code: en / fr / de / es.
    pub language: String,
    /// Target word list id; "0" is Eudic's default list.
    pub category_id: String,
    pub category_name: String,
    /// Capture automatically when a drag or double click ends.
    pub auto_capture: bool,
    /// Show the translation inside the popup.
    pub show_translation: bool,
    /// Launch at login.
    pub launch_at_startup: bool,
    /// Optional HTTP proxy, e.g. http://127.0.0.1:17779.
    pub proxy_url: String,
    /// Hosts that bypass the proxy, comma separated.
    pub proxy_bypass: String,
    /// Which online provider to query when the offline table has no entry.
    pub provider: String,
    /// Query the online provider automatically, or only when asked.
    pub auto_translate: bool,
    /// Register the capture hotkey.
    pub hotkey_enabled: bool,
    pub hotkey_ctrl: bool,
    pub hotkey_shift: bool,
    pub hotkey_alt: bool,
    /// Single letter, digit, function key name, or SPACE/ENTER.
    pub hotkey_key: String,
    /// system / light / dark.
    pub theme: String,
    /// Accent palette id.
    pub accent: String,
    /// Show the main window on launch instead of staying in the tray.
    pub show_window_on_startup: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            authorization: String::new(),
            language: "en".into(),
            category_id: "0".into(),
            category_name: "默认生词本".into(),
            auto_capture: true,
            show_translation: true,
            launch_at_startup: false,
            proxy_url: String::new(),
            proxy_bypass: "127.0.0.1,localhost".into(),
            provider: "local".into(),
            auto_translate: false,
            hotkey_enabled: true,
            hotkey_ctrl: true,
            hotkey_shift: false,
            hotkey_alt: true,
            hotkey_key: "D".into(),
            theme: "system".into(),
            accent: "mono".into(),
            show_window_on_startup: true,
        }
    }
}

impl Settings {

    /// The configured accelerator, if the hotkey is switched on.
    pub fn accelerator(&self) -> Option<crate::hotkey::Accelerator> {
        if !self.hotkey_enabled {
            return None;
        }
        Some(crate::hotkey::Accelerator {
            ctrl: self.hotkey_ctrl,
            shift: self.hotkey_shift,
            alt: self.hotkey_alt,
            key: self.hotkey_key.clone(),
        })
    }


    /// Proxy URL for outbound HTTP, or None when connecting directly.
    pub fn proxy(&self) -> Option<&str> {
        let trimmed = self.proxy_url.trim();
        if trimmed.is_empty() {
            None
        } else {
            Some(trimmed)
        }
    }
}

/// Reads and writes [Settings] at a fixed path.
pub struct SettingsStore {
    path: PathBuf,
}

impl SettingsStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }


    /// Loads settings and writes the merged result back.
    ///
    /// A file written by an older version lacks the newer fields; without this
    /// the defaults exist only in memory and the next save silently drops them.
    pub fn load_or_init(&self) -> Settings {
        let existing = fs::read_to_string(&self.path).ok();
        let settings: Settings = existing
            .as_deref()
            .and_then(|s| serde_json::from_str(s).ok())
            .unwrap_or_default();
        if existing.is_none() || serde_json::to_string(&settings).ok().as_deref() != existing.as_deref() {
            let _ = self.save(&settings);
        }
        settings
    }

    pub fn save(&self, settings: &Settings) -> Result<()> {
        if let Some(dir) = self.path.parent() {
            fs::create_dir_all(dir).with_context(|| format!("无法创建目录 {}", dir.display()))?;
        }
        let json = serde_json::to_string_pretty(settings)?;
        // Write beside the target then rename, so a crash cannot leave a
        // truncated settings file behind.
        let tmp = self.path.with_extension("json.tmp");
        fs::write(&tmp, json)?;
        fs::rename(&tmp, &self.path)?;
        Ok(())
    }

}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir() -> PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!("oulu-test-{}", std::process::id()));
        fs::create_dir_all(&p).unwrap();
        p
    }


    #[test]
    fn round_trips_through_disk() {
        let dir = temp_dir();
        let store = SettingsStore::new(dir.join("settings.json"));
        let mut s = Settings::default();
        s.authorization = "NIS secret".into();
        s.category_name = "我的生词本".into();
        store.save(&s).unwrap();

        let loaded = store.load_or_init();
        assert_eq!(loaded.authorization, "NIS secret");
        assert_eq!(loaded.category_name, "我的生词本");
    }

    #[test]
    fn missing_file_yields_defaults() {
        let dir = temp_dir();
        let store = SettingsStore::new(dir.join("nope.json"));
        let loaded = store.load_or_init();
        assert!(loaded.authorization.is_empty());
        assert_eq!(loaded.language, "en");
    }

    #[test]
    fn corrupt_file_yields_defaults() {
        let dir = temp_dir();
        let path = dir.join("broken.json");
        fs::write(&path, "{not json").unwrap();
        let store = SettingsStore::new(path);
        assert_eq!(store.load_or_init().language, "en");
    }

    #[test]
    fn defaults_are_sane() {
        let s = Settings::default();
        assert_eq!(s.language, "en");
        assert_eq!(s.provider, "local");
        assert!(s.auto_capture);
        assert!(s.show_translation);
        assert_eq!(s.hotkey_key, "D");
        assert_eq!(s.theme, "system");
    }

    #[test]
    fn proxy_ignores_blank_values() {
        let s = Settings { proxy_url: "   ".into(), ..Default::default() };
        assert!(s.proxy().is_none());
        let s = Settings { proxy_url: " http://127.0.0.1:17779 ".into(), ..Default::default() };
        assert_eq!(s.proxy(), Some("http://127.0.0.1:17779"));
    }

}