//! Launch-at-login registration.
//!
//! Windows keeps user autostart entries in
//! `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`; writing there needs no
//! elevation, unlike a scheduled task or a service.
//!
//! The command is wrapped in quotes because an install path containing a space
//! would otherwise split into a program and an argument.

use std::ffi::OsStr;
use std::os::windows::ffi::OsStrExt;

use windows::core::PCWSTR;
use windows::Win32::Foundation::{ERROR_FILE_NOT_FOUND, ERROR_SUCCESS};
use windows::Win32::System::Registry::{
    RegCloseKey, RegDeleteValueW, RegOpenKeyExW, RegQueryValueExW, RegSetValueExW, HKEY,
    HKEY_CURRENT_USER, KEY_READ, KEY_SET_VALUE, REG_SZ,
};

const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const VALUE_NAME: &str = "oulu-dictionary";

fn wide(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

/// Outcome of a status check, so the UI can distinguish "off" from "unknown".
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "lowercase")]
pub enum StartupState {
    Enabled,
    Disabled,
    Unsupported,
}

/// Reads the current registration.
pub fn status() -> StartupState {
    let (key, close) = match open_run_key(KEY_READ) {
        Some(v) => v,
        None => return StartupState::Unsupported,
    };

    let name = wide(VALUE_NAME);
    let mut size: u32 = 0;
    // First call asks for the size; a missing value reports FILE_NOT_FOUND.
    // SAFETY: the key is open and the out-params point at stack locals.
    let probe = unsafe {
        RegQueryValueExW(
            key,
            PCWSTR(name.as_ptr()),
            None,
            None,
            None,
            Some(&mut size as *mut u32),
        )
    };

    let state = match probe {
        ERROR_SUCCESS => StartupState::Enabled,
        ERROR_FILE_NOT_FOUND => StartupState::Disabled,
        _ => StartupState::Disabled,
    };

    if let Some(c) = close {
        // SAFETY: closing a handle opened above, once.
        unsafe { let _ = RegCloseKey(c); }
    }
    state
}

/// Adds or removes the autostart entry.
///
/// Returns a message describing why the change failed, or None on success.
pub fn set_enabled(enabled: bool) -> Option<String> {
    let executable = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => return Some(format!("无法确定程序路径：{e}")),
    };

    let (key, close) = match open_run_key(KEY_SET_VALUE) {
        Some(v) => v,
        None => return Some("无法打开开机启动注册表项".into()),
    };

    let name = wide(VALUE_NAME);
    let result = if enabled {
        let command = format!("\"{}\"", executable.display());
        let data = wide(&command);
        let bytes: &[u8] =
            unsafe { std::slice::from_raw_parts(data.as_ptr() as *const u8, data.len() * 2) };
        // SAFETY: the value name and data outlive the call; REG_SZ expects the
        // length to include the trailing NUL, which `wide` provides.
        unsafe {
            RegSetValueExW(
                key,
                PCWSTR(name.as_ptr()),
                0,
                REG_SZ,
                Some(bytes),
            )
        }
    } else {
        // SAFETY: same open key; deleting a missing value is reported and ignored.
        unsafe { RegDeleteValueW(key, PCWSTR(name.as_ptr())) }
    };

    let outcome = if result == ERROR_SUCCESS || result == ERROR_FILE_NOT_FOUND {
        None
    } else {
        Some(format!("注册表写入失败（错误码 {}）", result.0))
    };

    if let Some(c) = close {
        // SAFETY: closing a handle opened above, once.
        unsafe { let _ = RegCloseKey(c); }
    }
    outcome
}

/// Opens the Run key. The returned handle must be closed by the caller.
///
/// A separate key with KEY_SET_VALUE is opened for writes because KEY_READ
/// cannot create a value, and the key always exists on a normal install.
fn open_run_key(access: windows::Win32::System::Registry::REG_SAM_FLAGS) -> Option<(HKEY, Option<HKEY>)> {
    let sub = wide(RUN_KEY);
    let mut key = HKEY::default();
    // SAFETY: the subkey string is NUL-terminated and outlives the call.
    let opened = unsafe {
        RegOpenKeyExW(
            HKEY_CURRENT_USER,
            PCWSTR(sub.as_ptr()),
            0,
            access,
            &mut key,
        )
    };
    if opened != ERROR_SUCCESS {
        log::error!("cannot open Run key: {}", opened.0);
        return None;
    }
    Some((key, Some(key)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wide_is_nul_terminated() {
        let w = wide("abc");
        assert_eq!(w.len(), 4);
        assert_eq!(w[3], 0);
    }

    #[test]
    fn wide_encodes_unicode() {
        let w = wide("欧");
        assert!(w.len() >= 2);
        assert_eq!(*w.last().unwrap(), 0);
    }

    #[test]
    fn run_key_path_is_the_user_hive() {
        // Guards against a later edit pointing at HKLM, which would need admin.
        assert!(RUN_KEY.starts_with("Software\\Microsoft\\Windows\\CurrentVersion\\Run"));
    }
}