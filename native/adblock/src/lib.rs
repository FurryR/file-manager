//! JNI bridge for the browser's ad-blocking engine.
//!
//! The engine is process-wide: the app has one browser setting, so every
//! WebView checks against the same compiled rule set. Kotlin owns the filter
//! list files and the serialized engine cache; this crate owns parsing and
//! matching through `adblock-rust`.
//!
//! The engine is built without the crate's `single-thread` feature because
//! `WebViewClient.shouldInterceptRequest` runs on Chromium threads. An
//! `RwLock` guards the current engine, so request checks match concurrently
//! while parsing and deserialization happen before the write lock is taken;
//! old requests keep matching the previous engine during an update.

use adblock::lists::{ParseOptions, RuleTypes};
use adblock::request::Request;
use adblock::{Engine, FilterSet};
use jni::objects::{JBooleanArray, JClass, JObjectArray, JString};
use jni::sys::{jboolean, jbyteArray, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::RwLock;

static ENGINE: RwLock<Option<Engine>> = RwLock::new(None);

const MAX_LIST_BYTES: u64 = 16 * 1024 * 1024;

/// Parse every filter-list file and install the resulting engine.
///
/// Each file is read and parsed as its own list, so a rebuild never builds one
/// concatenated rule string on the Kotlin side. Hosts files are rewritten to
/// Adblock Plus syntax before parsing.
#[no_mangle]
pub extern "system" fn Java_io_furryr_file_adblock_AdBlockNative_nativeBuildEngine<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    files: JObjectArray<'local>,
    host_flags: JBooleanArray<'local>,
) -> jbyteArray {
    let Ok(count) = env.get_array_length(&files) else {
        return std::ptr::null_mut();
    };
    let Ok(flag_count) = env.get_array_length(&host_flags) else {
        return std::ptr::null_mut();
    };
    if count <= 0 || count != flag_count {
        return std::ptr::null_mut();
    }
    let mut flags = vec![JNI_FALSE; count as usize];
    if env.get_boolean_array_region(&host_flags, 0, &mut flags).is_err() {
        return std::ptr::null_mut();
    }

    let mut lists = Vec::with_capacity(count as usize);
    for index in 0..count {
        let Ok(element) = env.get_object_array_element(&files, index) else {
            return std::ptr::null_mut();
        };
        let name = JString::from(element);
        let Ok(path) = env.get_string(&name) else {
            return std::ptr::null_mut();
        };
        let path: String = path.into();
        let within_limit = std::fs::metadata(&path)
            .map(|meta| meta.is_file() && meta.len() <= MAX_LIST_BYTES)
            .unwrap_or(false);
        if !within_limit {
            continue;
        }
        let Ok(bytes) = std::fs::read(&path) else {
            continue;
        };
        let mut text = String::from_utf8_lossy(&bytes).into_owned();
        if flags[index as usize] != JNI_FALSE {
            text = expand_hosts(&text);
        }
        if !text.trim().is_empty() {
            lists.push(text);
        }
    }
    if lists.is_empty() {
        return std::ptr::null_mut();
    }

    // Parsing a multi-megabyte list can panic on a malformed pattern. Never
    // let that cross the JNI boundary.
    let built = std::panic::catch_unwind(move || {
        let mut set = FilterSet::new(false);
        // The WebView blocks network requests only; cosmetic rules would be
        // parsed, stored and never used.
        for list in lists {
            set.add_filter_list(
                list,
                ParseOptions {
                    rule_types: RuleTypes::NetworkOnly,
                    ..ParseOptions::default()
                },
            );
        }
        Engine::new_with_filter_set(set)
    });
    let Ok(engine) = built else {
        return std::ptr::null_mut();
    };

    let serialized = engine.serialize();
    let Ok(mut current) = ENGINE.write() else {
        return std::ptr::null_mut();
    };
    *current = Some(engine);
    drop(current);

    env.byte_array_from_slice(&serialized)
        .map(|array| array.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Rewrite `0.0.0.0 domain` / `127.0.0.1 domain` lines into `||domain^`.
fn expand_hosts(text: &str) -> String {
    let mut output = String::with_capacity(text.len());
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with('!') {
            output.push_str(line);
            output.push('\n');
            continue;
        }
        match hosts_tail(trimmed) {
            Some(tail) => {
                for part in tail.split_whitespace() {
                    if part.starts_with('#') {
                        break;
                    }
                    if !part.is_empty() {
                        output.push_str("||");
                        output.push_str(part);
                        output.push_str("^\n");
                    }
                }
            }
            None => {
                output.push_str(line);
                output.push('\n');
            }
        }
    }
    output
}

fn hosts_tail(line: &str) -> Option<&str> {
    for prefix in ["0.0.0.0", "127.0.0.1", "::1", "::"] {
        if let Some(rest) = line.strip_prefix(prefix) {
            if rest.starts_with(char::is_whitespace) {
                let tail = rest.trim_start();
                if !tail.is_empty() {
                    return Some(tail);
                }
            }
        }
    }
    None
}

/// Install a cache produced by [`nativeBuildEngine`] read from [path].
///
/// Reading in native code avoids copying the serialized cache through a Java
/// byte array. Returns false when the file is missing or corrupt.
#[no_mangle]
pub extern "system" fn Java_io_furryr_file_adblock_AdBlockNative_nativeLoadEngine<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jboolean {
    let Ok(path) = env.get_string(&path) else {
        return JNI_FALSE;
    };
    let path: String = path.into();
    let Ok(bytes) = std::fs::read(&path) else {
        return JNI_FALSE;
    };
    let loaded = std::panic::catch_unwind(|| {
        let mut engine = Engine::default();
        engine.deserialize(&bytes).ok().map(|()| engine)
    });
    drop(bytes);
    let Ok(engine) = loaded else {
        return JNI_FALSE;
    };
    let Some(engine) = engine else {
        return JNI_FALSE;
    };
    let Ok(mut current) = ENGINE.write() else {
        return JNI_FALSE;
    };
    *current = Some(engine);
    JNI_TRUE
}

/// Drop the current engine and release its memory.
#[no_mangle]
pub extern "system" fn Java_io_furryr_file_adblock_AdBlockNative_nativeClear(
    _env: JNIEnv,
    _class: JClass,
) {
    if let Ok(mut current) = ENGINE.write() {
        *current = None;
    }
}

/// True when an engine is installed and ready to match requests.
#[no_mangle]
pub extern "system" fn Java_io_furryr_file_adblock_AdBlockNative_nativeIsLoaded(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    match ENGINE.read() {
        Ok(current) if current.is_some() => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

/// Check one network request; returns 1 when it must be blocked.
///
/// A malformed URL or a missing engine is an allow, never an error: the
/// WebView must always get an answer.
#[no_mangle]
pub extern "system" fn Java_io_furryr_file_adblock_AdBlockNative_nativeCheck<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    source_url: JString<'local>,
    request_type: JString<'local>,
    method: JString<'local>,
) -> jboolean {
    let (Ok(url), Ok(source), Ok(kind), Ok(method)) = (
        env.get_string(&url),
        env.get_string(&source_url),
        env.get_string(&request_type),
        env.get_string(&method),
    ) else {
        return JNI_FALSE;
    };
    let url = String::from(url);
    let source = String::from(source);
    let kind = String::from(kind);
    let method = String::from(method);

    let Ok(current) = ENGINE.read() else {
        return JNI_FALSE;
    };
    let Some(engine) = current.as_ref() else {
        return JNI_FALSE;
    };
    let blocked = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let request = Request::new(&url, &source, &kind, &method).ok()?;
        Some(engine.check_network_request(&request).should_block())
    }));
    match blocked {
        Ok(Some(true)) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}
