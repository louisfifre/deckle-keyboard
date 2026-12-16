//! The Android side of the core: it turns Java values into Rust ones and back, and holds no
//! logic of its own. Every function here is a native method of the Kotlin object
//! `local.apps.dictation.Core`; the work is done by the `dictation-core` crate.
//!
//! An `io::Error` becomes a thrown `java.io.IOException` and the function returns a neutral
//! value. A panic is caught by `with_env` and thrown as a `RuntimeException`: it never unwinds
//! into Java.

use std::io;
use std::path::{Path, PathBuf};

use dictation_core::parakeet::{self, Engine, Model};
use dictation_core::transcription::Transcriber;
use dictation_core::{Moment, Recording, dictations, events};
use jni::errors::{Result, ThrowRuntimeExAndDefault};
use jni::objects::{JByteArray, JObject, JString};
use jni::strings::JNIString;
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong};
use jni::{Env, EnvUnowned, jni_mangle, jni_str};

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

fn optional_path(env: &mut Env, s: &JString) -> Result<Option<PathBuf>> {
    if s.is_null() { Ok(None) } else { path_of(env, s).map(Some) }
}

/// Paths handed to Kotlin as one string, one per line (a path holds no line break).
fn lines(paths: &[PathBuf]) -> String {
    paths.iter().map(|p| p.to_string_lossy().into_owned()).collect::<Vec<_>>().join("\n")
}

fn io_error(message: String) -> io::Error {
    io::Error::other(message)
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
    sample_rate: jint,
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
        let started = Recording::start(&dir, at, sample_rate as u32).map(|r| Box::into_raw(Box::new(r)) as jlong);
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
pub fn heardVoice<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, handle: jlong) -> jboolean {
    env.with_env(|_| {
        let recording = unsafe { &*(handle as *const Recording) };
        Result::Ok(recording.heard_voice())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn level<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, handle: jlong) -> jfloat {
    env.with_env(|_| {
        // SAFETY: as in `append`.
        let recording = unsafe { &*(handle as *const Recording) };
        Result::Ok(recording.level())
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
        let repaired = dictation_core::repair(&dir, recording.as_deref().map(Path::new));
        or_throw(env, repaired)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

// ── The speech model ─────────────────────────────────────────────────────────────────────────

/// The model's files, one per line: "<path in the folder> <size in bytes> <url>".
#[jni_mangle("local.apps.dictation.Core")]
pub fn modelFiles<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>) -> JString<'l> {
    env.with_env(|env| {
        let files: Vec<String> = parakeet::MODEL_FILES.iter().map(|(p, s)| format!("{p} {s} {}", parakeet::url_of(p))).collect();
        JString::from_str(env, files.join("\n"))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn modelComplete<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>) -> jboolean {
    env.with_env(|env| Result::Ok(parakeet::is_complete(&path_of(env, &dir)?))).resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn loadModel<'l>(
    mut env: EnvUnowned<'l>,
    _this: JObject<'l>,
    library: JString<'l>,
    dir: JString<'l>,
    npu: jboolean,
    cache: JString<'l>,
    threads: jint,
) -> jlong {
    env.with_env(|env| {
        let (library, dir, cache) = (path_of(env, &library)?, path_of(env, &dir)?, path_of(env, &cache)?);
        let loaded = Model::load(&library, &dir, npu, &cache, threads.max(1) as usize)
            .map(|m| Box::into_raw(Box::new(m)) as jlong)
            .map_err(io_error);
        or_throw(env, loaded)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// "npu", "gpu" or "processor".
#[jni_mangle("local.apps.dictation.Core")]
pub fn engine<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, model: jlong) -> JString<'l> {
    env.with_env(|env| {
        // SAFETY: a model handle comes from `loadModel` and stays valid until `freeModel`;
        // Kotlin uses it from one thread at a time, and never after `freeModel`.
        let model = unsafe { &*(model as *const Model) };
        JString::from_str(env, match model.engine() { Engine::Npu => "npu", Engine::Gpu => "gpu", Engine::Processor => "processor" })
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Why the AI chip was asked for and refused; empty when it was not.
#[jni_mangle("local.apps.dictation.Core")]
pub fn npuRefusal<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, model: jlong) -> JString<'l> {
    env.with_env(|env| {
        // SAFETY: as in `engine`.
        let model = unsafe { &*(model as *const Model) };
        JString::from_str(env, model.npu_refusal().unwrap_or(""))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Seconds of speech per second of work so far.
#[jni_mangle("local.apps.dictation.Core")]
pub fn speed<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, model: jlong) -> jdouble {
    env.with_env(|_| {
        // SAFETY: as in `engine`.
        let model = unsafe { &*(model as *const Model) };
        Result::Ok(model.speed())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn freeModel<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, model: jlong) {
    env.with_env(|_| {
        // SAFETY: the handle comes from `loadModel`; Kotlin never uses it again.
        drop(unsafe { Box::from_raw(model as *mut Model) });
        Result::Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

// ── The text of a dictation ──────────────────────────────────────────────────────────────────

#[jni_mangle("local.apps.dictation.Core")]
pub fn openTranscriber<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, sound: JString<'l>, cut_ms: jint, paragraph_ms: jint) -> jlong {
    env.with_env(|env| {
        let sound = path_of(env, &sound)?;
        let opened = Transcriber::open(&sound).map(|mut t| {
            t.set_lengths(cut_ms.max(0) as u32, paragraph_ms.max(0) as u32);
            Box::into_raw(Box::new(t)) as jlong
        });
        or_throw(env, opened)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// One step: the text it added (empty when none). `ended` says the sound is complete.
#[jni_mangle("local.apps.dictation.Core")]
pub fn step<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, transcriber: jlong, model: jlong, ended: jboolean) -> JString<'l> {
    env.with_env(|env| {
        // SAFETY: both handles come from `openTranscriber` and `loadModel` and stay valid until
        // freed; Kotlin uses them from its one transcription thread.
        let (transcriber, model) = unsafe { (&mut *(transcriber as *mut Transcriber), &mut *(model as *mut Model)) };
        let stepped = transcriber.step(model, ended).map(|s| s.text).map_err(io_error);
        let text = or_throw(env, stepped)?;
        JString::from_str(env, text)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn isWhole<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, transcriber: jlong) -> jboolean {
    env.with_env(|_| {
        // SAFETY: as in `step`.
        let transcriber = unsafe { &*(transcriber as *const Transcriber) };
        Result::Ok(transcriber.whole())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn holdsVoice<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, transcriber: jlong) -> jboolean {
    env.with_env(|_| {
        // SAFETY: as in `step`.
        let transcriber = unsafe { &*(transcriber as *const Transcriber) };
        Result::Ok(transcriber.holds_voice())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn freeTranscriber<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, transcriber: jlong) {
    env.with_env(|_| {
        // SAFETY: the handle comes from `openTranscriber`; Kotlin never uses it again.
        drop(unsafe { Box::from_raw(transcriber as *mut Transcriber) });
        Result::Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

// ── The dictations kept ──────────────────────────────────────────────────────────────────────

/// The sounds whose text is not whole, oldest first, one per line, all but `recording`.
#[jni_mangle("local.apps.dictation.Core")]
pub fn untranscribed<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>, recording: JString<'l>) -> JString<'l> {
    env.with_env(|env| {
        let (dir, recording) = (path_of(env, &dir)?, optional_path(env, &recording)?);
        JString::from_str(env, lines(&dictations::untranscribed(&dir, recording.as_deref())))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn text<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>) -> JString<'l> {
    env.with_env(|env| {
        let dir = path_of(env, &dir)?;
        JString::from_str(env, dictations::text(&dir))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn giveBack<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>) -> jint {
    env.with_env(|env| Result::Ok(dictations::give_back(&path_of(env, &dir)?) as jint)).resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn clear<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>) {
    env.with_env(|env| {
        dictations::clear(&path_of(env, &dir)?);
        Result::Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

// ── The event log and the updates ────────────────────────────────────────────────────────────

#[jni_mangle("local.apps.dictation.Core")]
pub fn appendEvent<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>, line: JString<'l>) {
    env.with_env(|env| {
        let (dir, line) = (path_of(env, &dir)?, line.try_to_string(env)?);
        let appended = events::append(&dir, &line);
        or_throw(env, appended)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// `header`, a line break, then the whole log of `dir`, sealed to `events::RECIPIENT`.
#[jni_mangle("local.apps.dictation.Core")]
pub fn sealedEvents<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, dir: JString<'l>, header: JString<'l>) -> JByteArray<'l> {
    env.with_env(|env| {
        let (dir, header) = (path_of(env, &dir)?, header.try_to_string(env)?);
        let sealed = events::read(&dir).and_then(|log| {
            let mut plain = format!("{header}\n").into_bytes();
            plain.extend(log);
            events::seal(&plain, events::RECIPIENT)
        });
        let sealed = or_throw(env, sealed)?;
        env.byte_array_from_slice(&sealed)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("local.apps.dictation.Core")]
pub fn newer<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, latest: JString<'l>, current: JString<'l>) -> jboolean {
    env.with_env(|env| Result::Ok(events::newer(&latest.try_to_string(env)?, &current.try_to_string(env)?)))
        .resolve::<ThrowRuntimeExAndDefault>()
}
