//! Shared hub calls for the Termux-style clipboard and open utilities.

use std::io;
use std::path::PathBuf;

use hub_client::filehub::{
    hub_request::Op, ClipboardGetRequest, ClipboardSetRequest, HubRequest, OpenRequest,
};

async fn connect() -> io::Result<hub_client::Connection> {
    let (connection, _root) = hub_client::Connection::connect_from_env().await?;
    Ok(connection)
}

pub async fn clipboard_get() -> io::Result<String> {
    let connection = connect().await?;
    let response = connection
        .round_trip(HubRequest {
            id: 1,
            op: Some(Op::ClipboardGet(ClipboardGetRequest {})),
        })
        .await?;
    if !response.ok {
        return Err(io::Error::other(response.error));
    }
    match response.result {
        Some(hub_client::filehub::hub_response::Result::ClipboardGet(value)) => Ok(value.text),
        _ => Err(io::Error::other("hub returned no clipboard text")),
    }
}

pub async fn clipboard_set(text: String) -> io::Result<()> {
    let connection = connect().await?;
    let response = connection
        .round_trip(HubRequest {
            id: 1,
            op: Some(Op::ClipboardSet(ClipboardSetRequest { text })),
        })
        .await?;
    if !response.ok {
        return Err(io::Error::other(response.error));
    }
    Ok(())
}

pub async fn open_target(target: String, directory: bool) -> io::Result<()> {
    let connection = connect().await?;
    let response = connection
        .round_trip(HubRequest {
            id: 1,
            op: Some(Op::OpenTarget(OpenRequest { target, directory })),
        })
        .await?;
    if !response.ok {
        return Err(io::Error::other(response.error));
    }
    Ok(())
}

pub fn is_url(value: &str) -> bool {
    value.starts_with("http://") || value.starts_with("https://")
}

/// Resolve a command-line path against the current directory and report
/// whether it is a directory. `file://` URLs are accepted for convenience.
pub fn resolve_path(raw: &str) -> io::Result<(String, bool)> {
    let value = raw.strip_prefix("file://").unwrap_or(raw);
    let path = PathBuf::from(value);
    let path = if path.is_absolute() {
        path
    } else {
        std::env::current_dir()?.join(path)
    };
    let metadata = std::fs::metadata(&path)?;
    Ok((path.to_string_lossy().into_owned(), metadata.is_dir()))
}

pub fn normalize_url(raw: &str) -> String {
    if raw.contains("://") {
        raw.to_owned()
    } else {
        format!("https://{raw}")
    }
}
