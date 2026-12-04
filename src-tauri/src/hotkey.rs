//! Global hotkey registration.
//!
//! A hotkey fires even when no window has focus, which is the point: the user is
//! looking at another app and wants the popup for whatever is selected.
//!
//! `global-hotkey` must be driven from a thread that pumps its event loop;
//! registering on the main thread would block the window, so the manager lives
//! on a dedicated thread and reports presses through a channel.

use std::sync::mpsc::{channel, Receiver};
use std::thread;

use global_hotkey::hotkey::{Code, HotKey, Modifiers};
use global_hotkey::{GlobalHotKeyEvent, GlobalHotKeyManager, HotKeyState};

/// A parsed accelerator such as `Ctrl+Alt+D`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Accelerator {
    pub ctrl: bool,
    pub shift: bool,
    pub alt: bool,
    pub key: String,
}

impl Default for Accelerator {
    fn default() -> Self {
        // Ctrl+Alt+D matches the original client's default.
        Self {
            ctrl: true,
            shift: false,
            alt: true,
            key: "D".into(),
        }
    }
}

impl Accelerator {
    /// Human readable form, e.g. `Ctrl+Alt+D`.
    pub fn label(&self) -> String {
        let mut parts = Vec::new();
        if self.ctrl {
            parts.push("Ctrl");
        }
        if self.shift {
            parts.push("Shift");
        }
        if self.alt {
            parts.push("Alt");
        }
        parts.push(self.key.as_str());
        parts.join("+")
    }

    fn modifiers(&self) -> Modifiers {
        let mut m = Modifiers::empty();
        if self.ctrl {
            m |= Modifiers::CONTROL;
        }
        if self.shift {
            m |= Modifiers::SHIFT;
        }
        if self.alt {
            m |= Modifiers::ALT;
        }
        m
    }

    /// Builds the platform hotkey, or None when the key name is unknown.
    fn to_hotkey(&self) -> Option<HotKey> {
        let code = key_code(&self.key)?;
        Some(HotKey::new(Some(self.modifiers()), code))
    }
}

/// Maps a single letter or digit to its physical key code.
///
/// Only the keys a user would pick for a shortcut are covered; anything else is
/// rejected rather than silently registered as something else.
fn key_code(name: &str) -> Option<Code> {
    let upper = name.trim().to_uppercase();
    let code = match upper.as_str() {
        "A" => Code::KeyA,
        "B" => Code::KeyB,
        "C" => Code::KeyC,
        "D" => Code::KeyD,
        "E" => Code::KeyE,
        "F" => Code::KeyF,
        "G" => Code::KeyG,
        "H" => Code::KeyH,
        "I" => Code::KeyI,
        "J" => Code::KeyJ,
        "K" => Code::KeyK,
        "L" => Code::KeyL,
        "M" => Code::KeyM,
        "N" => Code::KeyN,
        "O" => Code::KeyO,
        "P" => Code::KeyP,
        "Q" => Code::KeyQ,
        "R" => Code::KeyR,
        "S" => Code::KeyS,
        "T" => Code::KeyT,
        "U" => Code::KeyU,
        "V" => Code::KeyV,
        "W" => Code::KeyW,
        "X" => Code::KeyX,
        "Y" => Code::KeyY,
        "Z" => Code::KeyZ,
        "0" => Code::Digit0,
        "1" => Code::Digit1,
        "2" => Code::Digit2,
        "3" => Code::Digit3,
        "4" => Code::Digit4,
        "5" => Code::Digit5,
        "6" => Code::Digit6,
        "7" => Code::Digit7,
        "8" => Code::Digit8,
        "9" => Code::Digit9,
        "SPACE" => Code::Space,
        "ENTER" => Code::Enter,
        "F1" => Code::F1,
        "F2" => Code::F2,
        "F3" => Code::F3,
        "F4" => Code::F4,
        "F5" => Code::F5,
        "F6" => Code::F6,
        "F7" => Code::F7,
        "F8" => Code::F8,
        "F9" => Code::F9,
        "F10" => Code::F10,
        "F11" => Code::F11,
        "F12" => Code::F12,
        _ => return None,
    };
    Some(code)
}

/// Owns the registered hotkey and the thread its manager lives on.
///
/// The manager is kept alive inside the thread; the receiver hands presses to the
/// caller. Re-registering replaces the previous combination.
pub struct HotkeyService {
    press_rx: Option<Receiver<()>>,
}

impl HotkeyService {
    pub fn new() -> Self {
        Self { press_rx: None }
    }

    /// Starts listening for `accelerator`, replacing any previous hotkey.
    ///
    /// Returns the press channel; `None` means the combination could not be
    /// registered, usually because another application already owns it.
    pub fn start(&mut self, accelerator: Accelerator) -> Option<Receiver<()>> {
        let (press_tx, press_rx) = channel::<()>();

        let started = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let started_flag = started.clone();

        // The manager and its event loop must share a thread: GlobalHotKeyEvent
        // reads a static, and dropping the manager on another thread leaves the
        // registration behind.
        thread::spawn(move || {
            let manager = match GlobalHotKeyManager::new() {
                Ok(m) => m,
                Err(e) => {
                    log::error!("hotkey manager unavailable: {e}");
                    return;
                }
            };

            let current = match accelerator.to_hotkey() {
                Some(h) => h,
                None => {
                    log::error!("unsupported hotkey key: {}", accelerator.key);
                    return;
                }
            };
            if let Err(e) = manager.register(current) {
                log::error!("hotkey registration failed: {e}");
                return;
            }
            started_flag.store(true, std::sync::atomic::Ordering::SeqCst);
            log::info!("hotkey registered: {}", accelerator.label());

            let event_rx = GlobalHotKeyEvent::receiver();
            loop {

                match event_rx.recv_timeout(std::time::Duration::from_millis(200)) {
                    Ok(event) => {
                        if event.state == HotKeyState::Pressed && event.id == current.id() {
                            let _ = press_tx.send(());
                        }
                    }
                    // A timeout is the normal idle case; anything else means the
                    // global channel is gone and the listener should stop.
                    Err(err) if err.is_timeout() => {}
                    Err(_) => break,
                }
            }
        });

        // Give the thread a moment to report success; without this a taken
        // shortcut would look like it registered and then never fire.
        for _ in 0..25 {
            if started.load(std::sync::atomic::Ordering::SeqCst) {
                self.press_rx = Some(press_rx);
                return self.press_rx.take();
            }
            thread::sleep(std::time::Duration::from_millis(40));
        }

        log::error!("hotkey did not start in time");
        None
    }

}

impl Default for HotkeyService {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_label_is_ctrl_alt_d() {
        assert_eq!(Accelerator::default().label(), "Ctrl+Alt+D");
    }

    #[test]
    fn label_includes_all_modifiers() {
        let a = Accelerator {
            ctrl: true,
            shift: true,
            alt: true,
            key: "K".into(),
        };
        assert_eq!(a.label(), "Ctrl+Shift+Alt+K");
    }

    #[test]
    fn label_omits_disabled_modifiers() {
        let a = Accelerator {
            ctrl: false,
            shift: false,
            alt: true,
            key: "F5".into(),
        };
        assert_eq!(a.label(), "Alt+F5");
    }

    #[test]
    fn known_keys_resolve() {
        for key in ["A", "Z", "0", "9", "F1", "F12", "SPACE"] {
            assert!(key_code(key).is_some(), "{key} should resolve");
        }
    }

    #[test]
    fn key_lookup_is_case_insensitive() {
        assert_eq!(key_code("d"), key_code("D"));
    }

    #[test]
    fn unknown_keys_are_rejected() {
        assert!(key_code("BOGUS").is_none());
        assert!(key_code("").is_none());
    }

    #[test]
    fn modifiers_map_to_platform_flags() {
        let a = Accelerator::default();
        let m = a.modifiers();
        assert!(m.bits() & Modifiers::CONTROL.bits() != 0);
        assert!(m.bits() & Modifiers::ALT.bits() != 0);
        assert!(m.bits() & Modifiers::SHIFT.bits() == 0);
    }
}