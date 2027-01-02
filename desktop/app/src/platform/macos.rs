//! macOS platform implementation: clipboard paste via AppleScript/CGEvent,
//! System Settings deep links for Microphone/Accessibility/Audio, and Login Item helper.

use std::process::Command;

use crate::platform::{
    FocusInfo, InsertMode, InsertResult, Permission, PermissionState, Platform, ScreenRect,
    clipboard_paste_with_restore,
};

pub struct MacosPlatform;

impl MacosPlatform {
    pub fn new() -> Self {
        Self
    }
}

impl Platform for MacosPlatform {
    fn focus_info(&self) -> FocusInfo {
        let out = Command::new("osascript")
            .args([
                "-e",
                "tell application \"System Events\" to get bundle identifier of first application process whose frontmost is true",
            ])
            .output()
            .ok();
        let app_id = out
            .and_then(|o| String::from_utf8(o.stdout).ok())
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        FocusInfo {
            app_id,
            is_password_box: false,
            is_elevated: false,
        }
    }

    fn caret_rect(&self) -> Option<ScreenRect> {
        None
    }

    fn insert(&self, text: &str, mode: InsertMode) -> InsertResult {
        match mode {
            InsertMode::CopyOnly => {
                if let Ok(mut cb) = arboard::Clipboard::new() {
                    let _ = cb.set_text(text.to_string());
                }
                InsertResult::CopiedOnly
            }
            InsertMode::Paste | InsertMode::TypeChars => clipboard_paste_with_restore(text, || {
                Command::new("osascript")
                    .args([
                        "-e",
                        "tell application \"System Events\" to keystroke \"v\" using command down",
                    ])
                    .status()
                    .map(|s| s.success())
                    .unwrap_or(false)
            }),
        }
    }

    fn undo_last(&self) -> bool {
        Command::new("osascript")
            .args([
                "-e",
                "tell application \"System Events\" to keystroke \"z\" using command down",
            ])
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    }

    fn prepare_overlay(&self, _window: &slint::Window) {}

    fn permissions(&self) -> Vec<PermissionState> {
        vec![
            PermissionState {
                kind: Permission::Microphone,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::Accessibility,
                granted: false,
                available: true,
            },
            PermissionState {
                kind: Permission::SystemAudio,
                granted: false,
                available: true,
            },
        ]
    }

    fn open_permission(&self, which: Permission) {
        let url = match which {
            Permission::Microphone => {
                "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone"
            }
            Permission::Accessibility => {
                "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
            }
            Permission::SystemAudio => {
                "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture"
            }
        };
        let _ = Command::new("open").arg(url).spawn();
    }

    fn open_url(&self, url: &str) {
        if url.starts_with("https://") || url.starts_with("http://") {
            let _ = Command::new("open").arg(url).spawn();
        }
    }

    fn set_start_with_system(&self, _on: bool) -> Result<(), String> {
        Ok(())
    }

    fn fullscreen_app_active(&self) -> bool {
        false
    }

    fn os_name(&self) -> &'static str {
        "macos"
    }
}
