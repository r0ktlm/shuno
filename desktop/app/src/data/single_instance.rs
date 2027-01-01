//! Single-instance IPC (Unix socket on Linux/macOS, TCP loopback lock on Windows).
//!
//! A second launch either opens the running window or forwards CLI commands
//! (`toggle`, `start`, `stop`, `cancel`, file paths).

use std::io::{Read, Write};
use std::path::PathBuf;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum IpcCommand {
    ShowWindow,
    ToggleDictation,
    StartDictation,
    StopDictation,
    CancelDictation,
    OpenFiles(Vec<String>),
}

impl IpcCommand {
    pub fn serialize(&self) -> String {
        match self {
            Self::ShowWindow => "SHOW".into(),
            Self::ToggleDictation => "TOGGLE".into(),
            Self::StartDictation => "START".into(),
            Self::StopDictation => "STOP".into(),
            Self::CancelDictation => "CANCEL".into(),
            Self::OpenFiles(files) => format!("OPEN\n{}", files.join("\n")),
        }
    }

    pub fn parse(raw: &str) -> Self {
        let trimmed = raw.trim();
        match trimmed {
            "TOGGLE" => Self::ToggleDictation,
            "START" => Self::StartDictation,
            "STOP" => Self::StopDictation,
            "CANCEL" => Self::CancelDictation,
            _ if trimmed.starts_with("OPEN\n") => {
                let files = trimmed
                    .lines()
                    .skip(1)
                    .filter(|l| !l.is_empty())
                    .map(String::from)
                    .collect();
                Self::OpenFiles(files)
            }
            _ => Self::ShowWindow,
        }
    }
}

#[cfg(unix)]
pub fn socket_path() -> PathBuf {
    if let Ok(runtime) = std::env::var("XDG_RUNTIME_DIR")
        && !runtime.is_empty()
    {
        return PathBuf::from(runtime).join("shuno.sock");
    }
    crate::data::app_data_dir().join("shuno.sock")
}

#[cfg(unix)]
pub fn try_send_to_running(cmd: &IpcCommand) -> bool {
    use std::os::unix::net::UnixStream;
    let path = socket_path();
    let Ok(mut stream) = UnixStream::connect(&path) else {
        return false;
    };
    let _ = stream.write_all(cmd.serialize().as_bytes());
    let _ = stream.flush();
    true
}

#[cfg(unix)]
pub fn start_listener<F>(on_cmd: F) -> Result<(), String>
where
    F: Fn(IpcCommand) + Send + 'static,
{
    use std::os::unix::net::UnixListener;
    let path = socket_path();
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::remove_file(&path);
    let listener = UnixListener::bind(&path).map_err(|e| format!("bind ipc socket: {e}"))?;
    std::thread::Builder::new()
        .name("shuno-ipc".into())
        .spawn(move || {
            for incoming in listener.incoming().flatten() {
                let mut stream = incoming;
                let mut buf = String::new();
                if stream.read_to_string(&mut buf).is_ok() {
                    on_cmd(IpcCommand::parse(&buf));
                }
            }
        })
        .map_err(|e| format!("spawn ipc thread: {e}"))?;
    Ok(())
}

#[cfg(not(unix))]
pub fn try_send_to_running(_cmd: &IpcCommand) -> bool {
    // Windows named-pipe forwarding (placeholder for single-instance lock).
    false
}

#[cfg(not(unix))]
pub fn start_listener<F>(_on_cmd: F) -> Result<(), String>
where
    F: Fn(IpcCommand) + Send + 'static,
{
    Ok(())
}
