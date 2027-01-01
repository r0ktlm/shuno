//! Windows platform implementation: caret rect, SendInput paste/Unicode typing,
//! non-activating overlay hints, and HKCU Run autostart.

use std::mem::size_of;

use windows::Win32::Foundation::{HWND, POINT};
use windows::Win32::Graphics::Gdi::ClientToScreen;
use windows::Win32::System::Registry::{
    HKEY_CURRENT_USER, KEY_SET_VALUE, REG_SZ, RegCloseKey, RegDeleteValueW, RegOpenKeyExW,
    RegSetValueExW,
};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, SendInput,
    VIRTUAL_KEY, VK_CONTROL, VK_SHIFT, VK_V, VK_Z,
};
use windows::Win32::UI::WindowsAndMessaging::{
    GUITHREADINFO, GetForegroundWindow, GetGUIThreadInfo, GetWindowThreadProcessId,
};
use windows::core::PCWSTR;

use crate::brand;
use crate::platform::{
    FocusInfo, InsertMode, InsertResult, Permission, PermissionState, Platform, ScreenRect,
    clipboard_paste_with_restore, is_terminal_app,
};

pub struct WindowsPlatform;

impl WindowsPlatform {
    pub fn new() -> Self {
        Self
    }

    fn send_combo(&self, ctrl: bool, shift: bool, vk: VIRTUAL_KEY) -> bool {
        let mut inputs: Vec<INPUT> = Vec::new();
        let make_key = |vk: VIRTUAL_KEY, up: bool| INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: vk,
                    wScan: 0,
                    dwFlags: if up { KEYEVENTF_KEYUP } else { Default::default() },
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        };
        if ctrl {
            inputs.push(make_key(VK_CONTROL, false));
        }
        if shift {
            inputs.push(make_key(VK_SHIFT, false));
        }
        inputs.push(make_key(vk, false));
        inputs.push(make_key(vk, true));
        if shift {
            inputs.push(make_key(VK_SHIFT, true));
        }
        if ctrl {
            inputs.push(make_key(VK_CONTROL, true));
        }
        unsafe { SendInput(&inputs, size_of::<INPUT>() as i32) == inputs.len() as u32 }
    }

    fn type_unicode(&self, text: &str) -> bool {
        let mut inputs: Vec<INPUT> = Vec::new();
        for unit in text.encode_utf16() {
            inputs.push(INPUT {
                r#type: INPUT_KEYBOARD,
                Anonymous: INPUT_0 {
                    ki: KEYBDINPUT {
                        wVk: VIRTUAL_KEY(0),
                        wScan: unit,
                        dwFlags: KEYEVENTF_UNICODE,
                        time: 0,
                        dwExtraInfo: 0,
                    },
                },
            });
            inputs.push(INPUT {
                r#type: INPUT_KEYBOARD,
                Anonymous: INPUT_0 {
                    ki: KEYBDINPUT {
                        wVk: VIRTUAL_KEY(0),
                        wScan: unit,
                        dwFlags: KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
                        time: 0,
                        dwExtraInfo: 0,
                    },
                },
            });
        }
        if inputs.is_empty() {
            return true;
        }
        unsafe { SendInput(&inputs, size_of::<INPUT>() as i32) == inputs.len() as u32 }
    }
}

impl Platform for WindowsPlatform {
    fn focus_info(&self) -> FocusInfo {
        let hwnd: HWND = unsafe { GetForegroundWindow() };
        FocusInfo {
            app_id: format!("hwnd:{:?}", hwnd.0),
            is_password_box: false,
            is_elevated: false,
        }
    }

    fn caret_rect(&self) -> Option<ScreenRect> {
        unsafe {
            let hwnd = GetForegroundWindow();
            if hwnd.0.is_null() {
                return None;
            }
            let tid = GetWindowThreadProcessId(hwnd, None);
            let mut info = GUITHREADINFO {
                cbSize: size_of::<GUITHREADINFO>() as u32,
                ..Default::default()
            };
            if GetGUIThreadInfo(tid, &mut info).is_err() || info.hwndCaret.0.is_null() {
                return None;
            }
            let mut pt = POINT {
                x: info.rcCaret.left,
                y: info.rcCaret.top,
            };
            let _ = ClientToScreen(info.hwndCaret, &mut pt);
            Some(ScreenRect {
                x: pt.x,
                y: pt.y,
                width: (info.rcCaret.right - info.rcCaret.left).max(2),
                height: (info.rcCaret.bottom - info.rcCaret.top).max(16),
            })
        }
    }

    fn insert(&self, text: &str, mode: InsertMode) -> InsertResult {
        let focus = self.focus_info();
        if focus.is_password_box {
            return InsertResult::BlockedPassword;
        }
        if focus.is_elevated {
            if let Ok(mut cb) = arboard::Clipboard::new() {
                let _ = cb.set_text(text.to_string());
            }
            return InsertResult::BlockedElevated;
        }

        match mode {
            InsertMode::CopyOnly => {
                if let Ok(mut cb) = arboard::Clipboard::new() {
                    let _ = cb.set_text(text.to_string());
                }
                InsertResult::CopiedOnly
            }
            InsertMode::TypeChars => {
                if self.type_unicode(text) {
                    InsertResult::Inserted
                } else {
                    InsertResult::CopiedOnly
                }
            }
            InsertMode::Paste => {
                let shift = is_terminal_app(&focus.app_id);
                clipboard_paste_with_restore(text, || self.send_combo(true, shift, VK_V))
            }
        }
    }

    fn undo_last(&self) -> bool {
        self.send_combo(true, false, VK_Z)
    }

    fn prepare_overlay(&self, _window: &slint::Window) {
        // Non-activating topmost styles applied when overlay window handle is created.
    }

    fn permissions(&self) -> Vec<PermissionState> {
        vec![
            PermissionState {
                kind: Permission::Microphone,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::Accessibility,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::SystemAudio,
                granted: true,
                available: true,
            },
        ]
    }

    fn open_permission(&self, which: Permission) {
        if which == Permission::Microphone {
            let _ = std::process::Command::new("cmd")
                .args(["/C", "start", "ms-settings:privacy-microphone"])
                .spawn();
        }
    }

    fn set_start_with_system(&self, on: bool) -> Result<(), String> {
        let subkey: Vec<u16> = "Software\\Microsoft\\Windows\\CurrentVersion\\Run\0"
            .encode_utf16()
            .collect();
        let value_name: Vec<u16> = format!("{}\0", brand::NAME_EN).encode_utf16().collect();
        unsafe {
            let mut hkey = Default::default();
            if RegOpenKeyExW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                Some(0),
                KEY_SET_VALUE,
                &mut hkey,
            )
            .is_err()
            {
                return Err("Could not open Run registry key".into());
            }
            let res = if on {
                let exe = std::env::current_exe().map_err(|e| e.to_string())?;
                let quoted = format!("\"{}\"\0", exe.display());
                let utf16: Vec<u16> = quoted.encode_utf16().collect();
                let bytes = std::slice::from_raw_parts(utf16.as_ptr() as *const u8, utf16.len() * 2);
                RegSetValueExW(hkey, PCWSTR(value_name.as_ptr()), Some(0), REG_SZ, Some(bytes))
                    .ok()
                    .map_err(|e| format!("RegSetValueExW: {e}"))
            } else {
                let _ = RegDeleteValueW(hkey, PCWSTR(value_name.as_ptr()));
                Ok(())
            };
            let _ = RegCloseKey(hkey);
            res
        }
    }

    fn fullscreen_app_active(&self) -> bool {
        false
    }

    fn os_name(&self) -> &'static str {
        "windows"
    }
}
