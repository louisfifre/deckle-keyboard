//! The Android side of the core: it turns Java values into Rust ones and back, and holds no
//! logic of its own. Every function here is a native method of the Kotlin object
//! `local.apps.dictation.Core`; the work is done by the `takes` crate.
//!
//! An `io::Error` becomes a thrown `java.io.IOException` and the function returns a neutral
//! value. A panic is caught by `with_env` and thrown as a `RuntimeException`: it never unwinds
//! into Java.

use std::io;
use std::path::{Path, PathBuf};

use jni::errors::{Result, ThrowRuntimeExAndDefault};
use jni::objects::{JByteArray, JObject, JString};
use jni::strings::JNIString;
use jni::sys::{jint, jlong};
use jni::{Env, EnvUnowned, jni_mangle, jni_str};
use takes::{Moment, Recording};

/// Hands back the value of an io result, or throws its error as an `IOException` and gives
/// the neutral value.
fn or_throw<T: Default>(env: &mut Env, result: io::Result<T>) -> Result<T> {
    result.or_else(|e| {
        env.throw_new(jni_str!("java/io/IOException"), JNIString::new(e.to_string()))?;
        Ok(T::default())
    })
}

fn path_of(env: &mut Env, s: &JString) -> Result<PathBuf> {
    Ok(PathBuf::from(s.try_to_string(env)?))
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn start<'l>(
    mut env: EnvUnowned<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
    year: jint,
    month: jint,
    day: jint,
    hour: jint,
    minute: jint,
    second: jint,
) -> jlong {
    env.with_env(|env| {
        let dir = path_of(env, &dir)?;
        let at = Moment {
            year: year as u16,
            month: month as u8,
            day: day as u8,
            hour: hour as u8,
            minute: minute as u8,
            second: second as u8,
        };
        let started = Recording::start(&dir, at).map(|r| Box::into_raw(Box::new(r)) as jlong);
        or_throw(env, started)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn path<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, handle: jlong) -> JString<'l> {
    env.with_env(|env| {
        // SAFETY: a handle comes from `start` and stays valid until `finish`; Kotlin uses it
        // from one thread, and never after `finish`.
        let recording = unsafe { &*(handle as *const Recording) };
        JString::from_str(env, recording.path().to_string_lossy())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn append<'l>(
    mut env: EnvUnowned<'l>,
    _this: JObject<'l>,
    handle: jlong,
    sound: JByteArray<'l>,
    length: jint,
) {
    env.with_env(|env| {
        let mut bytes = vec![0i8; length as usize];
        sound.get_region(env, 0, &mut bytes)?;
        let bytes: Vec<u8> = bytes.into_iter().map(|b| b as u8).collect();
        // SAFETY: a handle comes from `start` and stays valid until `finish`; Kotlin uses it
        // from one thread, and never after `finish`.
        let recording = unsafe { &mut *(handle as *mut Recording) };
        let written = recording.append(&bytes);
        or_throw(env, written)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn finish<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, handle: jlong) {
    env.with_env(|env| {
        // SAFETY: a handle comes from `start` and stays valid until `finish`, which takes
        // the box back: Kotlin never uses the handle again.
        let recording = unsafe { Box::from_raw(handle as *mut Recording) };
        let finished = recording.finish();
        or_throw(env, finished)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn repair<'l>(
    mut env: EnvUnowned<'l>,
    _this: JObject<'l>,
    dir: JString<'l>,
    recording: JString<'l>,
) {
    env.with_env(|env| {
        let dir = path_of(env, &dir)?;
        let recording = if recording.is_null() { None } else { Some(path_of(env, &recording)?) };
        let repaired = takes::repair(&dir, recording.as_deref().map(Path::new));
        or_throw(env, repaired)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn list<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>) -> JString<'l> {
    env.with_env(|env| {
        let dir = path_of(env, &dir)?;
        let lines: Vec<String> = takes::list(&dir)
            .iter()
            .map(|t| format!("{}\t{}\t{}", t.path.display(), t.start, t.seconds))
            .collect();
        JString::from_str(env, lines.join("\n"))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
