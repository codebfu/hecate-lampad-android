//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! `tracing` output to Android logcat (stderr on other targets).

use std::io::Write;
use tracing_subscriber::fmt::MakeWriter;

pub const TAG: &str = "HecateLampad";

/// Buffers one formatted event and emits it on drop.
pub struct LogcatWriter {
    buffer: Vec<u8>,
}

impl Write for LogcatWriter {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.buffer.extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

impl Drop for LogcatWriter {
    fn drop(&mut self) {
        let text = String::from_utf8_lossy(&self.buffer);
        let text = text.trim_end();
        if !text.is_empty() {
            emit(text);
        }
    }
}

#[derive(Clone, Copy, Default)]
pub struct LogcatMakeWriter;

impl<'a> MakeWriter<'a> for LogcatMakeWriter {
    type Writer = LogcatWriter;

    fn make_writer(&'a self) -> Self::Writer {
        LogcatWriter { buffer: Vec::new() }
    }
}

#[cfg(target_os = "android")]
fn emit(text: &str) {
    use std::ffi::CString;
    use std::os::raw::{c_char, c_int};

    #[link(name = "log")]
    unsafe extern "C" {
        fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
    }
    const ANDROID_LOG_INFO: c_int = 4;

    let tag = CString::new(TAG).unwrap_or_default();
    let message = CString::new(text.replace('\0', " ")).unwrap_or_default();
    unsafe {
        __android_log_write(ANDROID_LOG_INFO, tag.as_ptr(), message.as_ptr());
    }
}

#[cfg(not(target_os = "android"))]
fn emit(text: &str) {
    eprintln!("[{TAG}] {text}");
}

/// Install the global subscriber once; later calls are no-ops.
pub fn init(filter: &str) {
    let filter = tracing_subscriber::EnvFilter::try_new(filter)
        .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info"));
    let _ = tracing_subscriber::fmt()
        .with_env_filter(filter)
        .with_writer(LogcatMakeWriter)
        .with_ansi(false)
        .without_time()
        .try_init();
}
