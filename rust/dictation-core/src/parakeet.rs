//! The speech model: Parakeet TDT 0.6B v3 in its "Ultra" training, the one Deckle runs, in the
//! same ONNX files, run by ONNX Runtime. Three graphs follow each other:
//!
//! 1. `nemo128.onnx` turns 16 kHz sound into 128 mel bands, one column per 10 ms;
//! 2. the encoder turns those into one 1024-wide frame per 80 ms;
//! 3. the decoder-joint, called once per step, says which token comes next and how many
//!    encoder frames to jump (a token-and-duration transducer, TDT).
//!
//! The encoder is the heavy one. It runs on the phone's AI chip when one answers (Qualcomm's
//! HTP, through ONNX Runtime's QNN provider, in FP16) and agrees with the processor on a known
//! sound, and on the processor otherwise. The choice is made once, in [`Model::load`], and
//! nowhere else. The chip takes one length of sound: a longer utterance goes to the processor.
//!
//! The AI chip gets its encoder in one of two ways. When the model folder holds an encoder
//! compiled ahead for the phone's chip ([`COMPILED_AHEAD`]), the chip loads that one and nothing
//! is compiled on the phone. Otherwise the phone compiles the model's own encoder, rewritten for
//! the chips (see `chip_graph`).

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::Instant;

use ort::environment::Environment;
use ort::ep;
use ort::session::Session;
use ort::session::builder::GraphOptimizationLevel;
use ort::value::Tensor;

use crate::chip_graph;
use crate::resample::MODEL_RATE;
use crate::voice::{Listening, Voice};

/// Where the files come from: Olicorne's ONNX export of parakeet-ultra, at the commit Deckle
/// pins, so that both run the very same model.
const MODEL_URL: &str =
    "https://huggingface.co/Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx/resolve/db1fd7a2d89672e8e52383505f0149076faab6f7";

/// The files the model needs, by their path in the repository and in the model folder, with
/// their exact size: a file of another size is not the model's.
pub const MODEL_FILES: [(&str, u64); 6] = [
    ("vocab.txt", 93_939),
    ("nemo128.onnx", 139_764),
    ("fp16/encoder-model.fp16.onnx", 1_218_170_745),
    ("fp32/decoder_joint-model.onnx", 9_296),
    ("fp32/decoder_joint-model.onnx.data", 72_514_072),
    ("silero_vad.onnx", 2_327_524),
];

/// Silero's voice detector comes from its own repository, at the version Deckle runs.
const VOICE_URL: &str = "https://raw.githubusercontent.com/snakers4/silero-vad/v6.2/src/silero_vad/data/silero_vad.onnx";

/// Where the file at `path` in the model folder is downloaded from.
pub fn url_of(path: &str) -> String {
    if path == "silero_vad.onnx" { VOICE_URL.to_string() } else { format!("{MODEL_URL}/{path}") }
}

/// Whether every file of the model is in `dir` at its size.
pub fn is_complete(dir: &Path) -> bool {
    MODEL_FILES.iter().all(|(path, size)| fs::metadata(dir.join(path)).is_ok_and(|m| m.len() == *size))
}

/// Mel columns per second.
const MEL_PER_SECOND: usize = 100;
/// On a chip the encoder takes one input length, in mel columns: 10 s, padded to a multiple of
/// the encoder's 8 columns per frame. On a OnePlus 12, 10 s compiled in 135 s; 30 s made
/// Qualcomm's compiler fail, or end the app, two times out of three.
const CHIP_MEL_COLUMNS: usize = 10 * MEL_PER_SECOND + 8;
/// The least mean cosine, frame by frame, between the chip's encoder frames and the processor's
/// on the known sound, for the chip to be used. A chip that computes wrong is far below (0 to
/// 0.17 on a OnePlus 12 before the normalizations were scaled).
const CHIP_AGREEMENT: f64 = 0.9;
/// The most tokens the decoder emits on one encoder frame before it moves on, as onnx-asr does:
/// without it, a step that never jumps would loop forever.
const MAX_TOKENS_PER_FRAME: usize = 10;

/// Which engine runs the encoder.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    /// Qualcomm's AI chip (HTP), in FP16.
    Npu,
    /// Qualcomm's graphics chip, tried when the AI chip refuses.
    Gpu,
    /// The processor.
    Processor,
}

/// The encoder as the chips get it (see `chip_graph`), kept only while the model loads.
const CHIP_ENCODER: &str = "encoder-chip.onnx";
/// The encoder compiled ahead for the AI chip of a Snapdragon 8 Gen 3 (SM8650), in the model
/// folder when someone put it there: a one-node graph that names the compiled file beside it,
/// `encoder.bin`. Both are made on a computer, from the model's `.nemo` file, exported with
/// `AHEAD_MEL_COLUMNS` columns and the sound's length as an input, then compiled by Qualcomm's
/// own tools. On a OnePlus 12 it agrees with the processor where the encoder compiled on the
/// phone does not.
pub const COMPILED_AHEAD: &str = "sm8650/encoder.onnx";
/// The input length of the encoder compiled ahead, in mel columns: the longest span, 30 s,
/// padded like `CHIP_MEL_COLUMNS`. A computer compiles that length, which the phone does not.
const AHEAD_MEL_COLUMNS: usize = 30 * MEL_PER_SECOND + 8;

/// How an encoder takes the mel columns of a sound.
#[derive(Clone, Copy)]
enum Feed {
    /// As many columns as the sound has, with their count.
    Whole,
    /// A set number of columns, the sound's padded with zeros to it, with the sound's own count:
    /// the encoder ignores the padding.
    Padded(usize),
    /// The same, for the encoder compiled ahead: it keeps the names its export gave it, takes
    /// the count as a decimal number, and does not say how many of its frames are the sound's,
    /// which are counted here.
    Ahead(usize),
}
/// The processor's encoder frames of the known sound, kept to check a chip at each load.
const REFERENCE: &str = "encoder-reference.f32";

/// ONNX Runtime, loaded once per process from `library`.
pub(crate) fn environment(library: &Path) -> Result<&'static Environment, String> {
    static ENVIRONMENT: OnceLock<Environment> = OnceLock::new();
    if let Some(env) = ENVIRONMENT.get() {
        return Ok(env);
    }
    let env = ort::init_from(library)
        .map_err(|e| format!("ONNX Runtime not loaded from {}: {e}", library.display()))?
        .with_name("dictation")
        .build()
        .map_err(|e| e.to_string())?;
    Ok(ENVIRONMENT.get_or_init(|| env))
}

/// The three graphs, the vocabulary and the voice detector, loaded.
pub struct Model {
    voice: Voice,
    preprocessor: Session,
    encoder: Session,
    /// The processor's encoder when `encoder` is on a chip, loaded at the first utterance longer
    /// than the chip takes.
    processor_encoder: Option<Session>,
    /// How `encoder` takes its columns when it is on a chip.
    chip_feed: Feed,
    env: &'static Environment,
    encoder_file: PathBuf,
    threads: usize,
    decoder: Session,
    vocabulary: Vocabulary,
    engine: Engine,
    npu_refusal: Option<String>,
    /// Seconds of speech per second of work, over everything transcribed so far.
    speech_seconds: f64,
    work_seconds: f64,
}

impl Model {
    /// Loads the model in `dir` with ONNX Runtime's `library`. With `npu`, the encoder is first
    /// put on the AI chip, whose compiled form is kept in `cache` so that the next load is
    /// quick, then on the graphics chip; a chip is used only when its output agrees with the
    /// processor's on a known sound. When both refuse, the encoder runs on the processor and
    /// the refusals are kept.
    pub fn load(library: &Path, dir: &Path, npu: bool, cache: &Path, threads: usize) -> Result<Model, String> {
        let env = environment(library)?;
        let encoder_file = dir.join("fp16/encoder-model.fp16.onnx");
        let mut preprocessor = on_processor(env, &dir.join("nemo128.onnx"), threads)?;
        let chip_encoder = cache.join(CHIP_ENCODER);
        let ahead = Some(dir.join(COMPILED_AHEAD)).filter(|graph| graph.exists());
        let feed_on = |engine| match (engine, &ahead) {
            (Engine::Npu, Some(_)) => Feed::Ahead(AHEAD_MEL_COLUMNS),
            _ => Feed::Padded(CHIP_MEL_COLUMNS),
        };
        let mut on_chip = |engine| -> Result<Session, String> {
            let reference = reference(env, &encoder_file, threads, &mut preprocessor, cache)?;
            let ahead = ahead.as_deref().filter(|_| engine == Engine::Npu);
            encoder_on_chip(env, &encoder_file, &chip_encoder, cache, engine, ahead, |session| {
                let agreement = agreement(&reference, &encode(&mut preprocessor, session, &known_sound(), feed_on(engine))?);
                if agreement < CHIP_AGREEMENT {
                    return Err(format!("its output differs from the processor's (cosine {agreement:.2})"));
                }
                Ok(())
            })
        };
        let chosen = match npu.then(|| on_chip(Engine::Npu)) {
            Some(Ok(session)) => Ok((session, Engine::Npu, None)),
            Some(Err(npu)) => match on_chip(Engine::Gpu) {
                Ok(session) => Ok((session, Engine::Gpu, Some(npu))),
                Err(gpu) => on_processor(env, &encoder_file, threads)
                    .map(|session| (session, Engine::Processor, Some(format!("{npu}; graphics chip: {gpu}")))),
            },
            None => on_processor(env, &encoder_file, threads).map(|session| (session, Engine::Processor, None)),
        };
        // The rewritten encoder weighs as much as the model: it is not kept once a chip has it.
        let _ = fs::remove_file(&chip_encoder);
        let _ = fs::remove_file(chip_encoder.with_extension("part"));
        let (encoder, engine, npu_refusal) = chosen?;
        Ok(Model {
            voice: Voice::load(library, &dir.join("silero_vad.onnx"))?,
            preprocessor,
            encoder,
            processor_encoder: None,
            chip_feed: feed_on(engine),
            env,
            encoder_file,
            threads,
            decoder: on_processor(env, &dir.join("fp32/decoder_joint-model.onnx"), threads)?,
            vocabulary: Vocabulary::read(&dir.join("vocab.txt"))?,
            engine,
            npu_refusal,
            speech_seconds: 0.0,
            work_seconds: 0.0,
        })
    }

    /// Takes the next 16 kHz samples of the sound `listening` follows; says whether a voice
    /// speaks in them (see `voice`).
    pub fn hears(&mut self, listening: &mut Listening, samples: &[f32]) -> Result<bool, String> {
        self.voice.hears(listening, samples)
    }

    /// The engine the encoder runs on.
    pub fn engine(&self) -> Engine {
        self.engine
    }

    /// Why the AI chip was not used, when it was asked for and refused.
    pub fn npu_refusal(&self) -> Option<&str> {
        self.npu_refusal.as_deref()
    }

    /// How many seconds of speech one second of work transcribes, so far; 0 before the first.
    pub fn speed(&self) -> f64 {
        if self.work_seconds > 0.0 { self.speech_seconds / self.work_seconds } else { 0.0 }
    }

    /// The text of 16 kHz sound of at most the longest span.
    pub fn transcribe(&mut self, samples: &[f32]) -> Result<String, String> {
        if samples.is_empty() {
            return Ok(String::new());
        }
        let started = Instant::now();
        let frames = self.encode(samples).map_err(|e| format!("encoder: {e}"))?;
        let tokens = self.decode(&frames).map_err(|e| format!("decoder: {e}"))?;
        self.speech_seconds += samples.len() as f64 / f64::from(MODEL_RATE);
        self.work_seconds += started.elapsed().as_secs_f64();
        Ok(self.vocabulary.text(&tokens))
    }

    /// The encoder frames of the sound, each 1024 values: on the chip when the sound fits the
    /// length it takes, on the processor otherwise.
    fn encode(&mut self, samples: &[f32]) -> Result<Vec<Vec<f32>>, String> {
        let on_chip = match self.chip_feed {
            Feed::Padded(width) | Feed::Ahead(width) => self.engine != Engine::Processor && mel_columns(samples.len()) <= width,
            Feed::Whole => false,
        };
        if self.engine == Engine::Processor || on_chip {
            let feed = if on_chip { self.chip_feed } else { Feed::Whole };
            return encode(&mut self.preprocessor, &mut self.encoder, samples, feed);
        }
        if self.processor_encoder.is_none() {
            self.processor_encoder = Some(on_processor(self.env, &self.encoder_file, self.threads)?);
        }
        let encoder = self.processor_encoder.as_mut().expect("just loaded");
        encode(&mut self.preprocessor, encoder, samples, Feed::Whole)
    }

    /// Greedy decoding of the token-and-duration transducer over the encoder frames.
    fn decode(&mut self, frames: &[Vec<f32>]) -> ort::Result<Vec<usize>> {
        let blank = self.vocabulary.blank;
        let mut state = (vec![0f32; 2 * 640], vec![0f32; 2 * 640]);
        let mut last = blank;
        let mut tokens = Vec::new();
        let (mut t, mut on_this_frame) = (0usize, 0usize);
        while t < frames.len() {
            let out = self.decoder.run(ort::inputs![
                "encoder_outputs" => Tensor::from_array(([1usize, frames[t].len(), 1], frames[t].clone()))?,
                "targets" => Tensor::from_array(([1usize, 1], vec![last as i32]))?,
                "target_length" => Tensor::from_array(([1usize], vec![1i32]))?,
                "input_states_1" => Tensor::from_array(([2usize, 1, 640], state.0.clone()))?,
                "input_states_2" => Tensor::from_array(([2usize, 1, 640], state.1.clone()))?,
            ])?;
            let logits = out["outputs"].try_extract_tensor::<f32>()?.1;
            // The token scores come first, one per entry of the vocabulary, then the durations.
            let token = arg_max(&logits[..self.vocabulary.len()]);
            let jump = arg_max(&logits[self.vocabulary.len()..]);
            if token != blank {
                // The prediction network moves on only when a token is emitted.
                state = (
                    out["output_states_1"].try_extract_tensor::<f32>()?.1.to_vec(),
                    out["output_states_2"].try_extract_tensor::<f32>()?.1.to_vec(),
                );
                last = token;
                tokens.push(token);
                on_this_frame += 1;
            }
            if jump > 0 {
                t += jump;
                on_this_frame = 0;
            } else if token == blank || on_this_frame == MAX_TOKENS_PER_FRAME {
                t += 1;
                on_this_frame = 0;
            }
        }
        Ok(tokens)
    }
}

/// A graph of `path` on the processor.
fn on_processor(env: &Environment, path: &Path, threads: usize) -> Result<Session, String> {
    let failed = |e: &dyn std::fmt::Display| format!("{}: {e}", path.display());
    Session::builder(env)
        .map_err(|e| failed(&e))?
        .with_optimization_level(GraphOptimizationLevel::All)
        .map_err(|e| failed(&e))?
        .with_intra_threads(threads)
        .map_err(|e| failed(&e))?
        .commit_from_file(path)
        .map_err(|e| failed(&e))
}

/// How many mel columns the preprocessor makes of `samples` 16 kHz samples: one per 10 ms, and
/// one more.
fn mel_columns(samples: usize) -> usize {
    samples * MEL_PER_SECOND / MODEL_RATE as usize + 1
}

/// How many frames the encoder makes of `columns` mel columns: it halves them three times, each
/// time rounding up.
fn frames_of(columns: usize) -> usize {
    (0..3).fold(columns, |count, _| count.saturating_sub(1) / 2 + 1)
}

/// The encoder frames of 16 kHz sound, each 1024 values, through `preprocessor` and `encoder`,
/// which takes its columns as `feed` says.
fn encode(preprocessor: &mut Session, encoder: &mut Session, samples: &[f32], feed: Feed) -> Result<Vec<Vec<f32>>, String> {
    (|| -> ort::Result<Vec<Vec<f32>>> {
        let mel = preprocessor.run(ort::inputs![
            "waveforms" => Tensor::from_array(([1usize, samples.len()], samples.to_vec()))?,
            "waveforms_lens" => Tensor::from_array(([1usize], vec![samples.len() as i64]))?,
        ])?;
        let (shape, features) = mel["features"].try_extract_tensor::<f32>()?;
        let (bands, columns) = (shape[1] as usize, shape[2] as usize);
        let valid = mel["features_lens"].try_extract_tensor::<i64>()?.1[0];
        let width = match feed {
            Feed::Whole => columns,
            Feed::Padded(width) | Feed::Ahead(width) => width.max(columns),
        };
        let mut padded = vec![0f32; bands * width];
        for band in 0..bands {
            padded[band * width..band * width + columns].copy_from_slice(&features[band * columns..(band + 1) * columns]);
        }
        drop(mel);

        let input = Tensor::from_array(([1usize, bands, width], padded))?;
        let (encoded, output) = match feed {
            Feed::Ahead(_) => {
                let length = Tensor::from_array(([1usize], vec![valid as f32]))?;
                (encoder.run(ort::inputs!["x" => input, "length" => length])?, "encoder_out")
            }
            _ => {
                let length = Tensor::from_array(([1usize], vec![valid]))?;
                (encoder.run(ort::inputs!["audio_signal" => input, "length" => length])?, "outputs")
            }
        };
        let (shape, outputs) = encoded[output].try_extract_tensor::<f32>()?;
        let (size, steps) = (shape[1] as usize, shape[2] as usize);
        let usable = match feed {
            Feed::Ahead(_) => frames_of(valid as usize),
            _ => encoded["encoded_lengths"].try_extract_tensor::<i64>()?.1[0] as usize,
        }
        .min(steps);
        // [1, size, steps]: one time step is a strided column, copied into its own frame.
        Ok((0..usable).map(|t| (0..size).map(|d| outputs[d * steps + t]).collect()).collect())
    })()
    .map_err(|e| e.to_string())
}

/// A known sound to check a chip with: 9 s of a voiced tone whose pitch and loudness move, over a
/// faint noise, the same at every run.
fn known_sound() -> Vec<f32> {
    let rate = MODEL_RATE as f32;
    let (mut phase, mut seed) = (0f32, 1u32);
    (0..9 * MODEL_RATE as usize)
        .map(|i| {
            let t = i as f32 / rate;
            phase += std::f32::consts::TAU * (150.0 + 60.0 * (1.3 * t).sin()) / rate;
            let voice: f32 = (1..=8).map(|h| (phase * h as f32).sin() / h as f32).sum();
            let loudness = (2.1 * t).sin().abs();
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let noise = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
            0.1 * loudness * voice + 0.01 * noise
        })
        .collect()
}

/// The processor's encoder frames of the known sound, from `cache` when they were kept there,
/// otherwise computed with a processor encoder loaded for it, and kept.
fn reference(env: &Environment, model: &Path, threads: usize, preprocessor: &mut Session, cache: &Path) -> Result<Vec<Vec<f32>>, String> {
    const FRAME: usize = 1024;
    let kept = cache.join(REFERENCE);
    if let Ok(bytes) = fs::read(&kept) {
        let values: Vec<f32> = bytes.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect();
        if !values.is_empty() && values.len() % FRAME == 0 {
            return Ok(values.chunks(FRAME).map(<[f32]>::to_vec).collect());
        }
    }
    let frames = encode(preprocessor, &mut on_processor(env, model, threads)?, &known_sound(), Feed::Whole)?;
    fs::create_dir_all(cache).map_err(|e| e.to_string())?;
    let bytes: Vec<u8> = frames.iter().flatten().flat_map(|v| v.to_le_bytes()).collect();
    let part = kept.with_extension("part");
    fs::write(&part, bytes).and_then(|()| fs::rename(&part, &kept)).map_err(|e| e.to_string())?;
    Ok(frames)
}

/// The mean cosine, frame by frame, between two runs of the encoder; 0 when their frame counts
/// differ.
fn agreement(a: &[Vec<f32>], b: &[Vec<f32>]) -> f64 {
    if a.len() != b.len() || a.is_empty() {
        return 0.0;
    }
    let cosine = |x: &[f32], y: &[f32]| {
        let dot: f64 = x.iter().zip(y).map(|(p, q)| f64::from(*p) * f64::from(*q)).sum();
        let norm = |v: &[f32]| v.iter().map(|p| f64::from(*p).powi(2)).sum::<f64>().sqrt();
        dot / (norm(x) * norm(y)).max(f64::MIN_POSITIVE)
    };
    a.iter().zip(b).map(|(x, y)| cosine(x, y)).sum::<f64>() / a.len() as f64
}

/// The encoder rewritten for the chips (see `chip_graph`) at `to`, made from `model` unless a
/// whole one is already there.
fn chip_encoder(model: &Path, to: &Path) -> Result<(), String> {
    if to.exists() {
        return Ok(());
    }
    let part = to.with_extension("part");
    chip_graph::scale_layer_norms(model, &part).and_then(|_| fs::rename(&part, to)).map_err(|e| {
        let _ = fs::remove_file(&part);
        format!("encoder not rewritten for the chip: {e}")
    })
}

/// The encoder on a chip. On the AI chip, the one compiled ahead at `ahead` when there is one.
/// Otherwise from its compiled form in `cache` when there is one, or compiled from `model`
/// rewritten for the chips at `chip_model`, at the chip's length, and its compiled form written
/// to `cache`. The session is given only once `check` passes on it.
fn encoder_on_chip(
    env: &Environment,
    model: &Path,
    chip_model: &Path,
    cache: &Path,
    engine: Engine,
    ahead: Option<&Path>,
    check: impl FnOnce(&mut Session) -> Result<(), String>,
) -> Result<Session, String> {
    let gpu = engine == Engine::Gpu;
    // Named for the rewritten encoder: a form compiled from the encoder as it was is not loaded.
    let compiled = cache.join("encoder-qnn-scaled.onnx");
    let open = |from: &Path, compile: bool| -> Result<Session, String> {
        let qnn = ep::QNN::default()
            .with_backend_path(if gpu { "libQnnGpu.so" } else { "libQnnHtp.so" })
            .with_htp_fp16_precision(true)
            .with_performance_mode(ep::qnn::PerformanceMode::HighPerformance)
            .build()
            .error_on_failure();
        let text = |e: &dyn std::fmt::Display| e.to_string();
        let mut builder = Session::builder(env).map_err(|e| text(&e))?.with_execution_providers([qnn]).map_err(|e| text(&e))?;
        if ahead.is_some() {
            // Compiled ahead: its one length is in the file, and nothing is compiled here.
            return builder.commit_from_file(from).map_err(|e| text(&e));
        }
        builder = builder
            // The processor is not forbidden: the chips leave it one node of the 1428, a cast of
            // the sound's length to a whole number (seen on a OnePlus 12).
            .with_dimension_override("audio_signal_dynamic_axes_1", 1)
            .map_err(|e| text(&e))?
            .with_dimension_override("audio_signal_dynamic_axes_2", CHIP_MEL_COLUMNS as i64)
            .map_err(|e| text(&e))?
            .with_dimension_override("length_dynamic_axes_1", 1)
            .map_err(|e| text(&e))?;
        if compile {
            builder = builder
                .with_config_entry("ep.context_enable", "1")
                .map_err(|e| text(&e))?
                .with_config_entry("ep.context_file_path", compiled.to_string_lossy())
                .map_err(|e| text(&e))?
                .with_config_entry("ep.context_embed_mode", "0")
                .map_err(|e| text(&e))?;
        }
        builder.commit_from_file(from).map_err(|e| text(&e))
    };
    // Qualcomm's compiler can end the whole app instead of refusing (seen on a OnePlus 12, after
    // four minutes in its graph preparation). A mark is left before each try and removed once the
    // chip has passed its check: a mark found here means the last try never came back, or the
    // chip failed its check, and the chip is not tried again, so that the app transcribes on the
    // processor instead of dying, or computing wrong, at every load.
    // The encoder compiled ahead has its own mark: the chip's refusal of the one compiled here
    // says nothing about it.
    let trying = cache.join(match (gpu, ahead) {
        (true, _) => "trying-the-graphics-chip",
        (false, Some(_)) => "trying-the-compiled-encoder",
        (false, None) => TRYING_MARK,
    });
    if let Ok(why) = fs::read_to_string(&trying) {
        return Err(if why.is_empty() { "its compiler or its first run ended the app at the last try".into() } else { why });
    }
    fs::create_dir_all(cache).map_err(|e| e.to_string())?;
    fs::write(&trying, b"").map_err(|e| e.to_string())?;
    let session = (|| {
        if let Some(graph) = ahead {
            return open(graph, false);
        }
        // Only the AI chip keeps a compiled form.
        if gpu {
            chip_encoder(model, chip_model)?;
            return open(chip_model, false);
        }
        if compiled.exists() {
            match open(&compiled, false) {
                Ok(session) => return Ok(session),
                // A compiled form that no longer loads (a new runtime, a cut write) is made again.
                Err(_) => remove_compiled(cache),
            }
        }
        // Forms compiled from the encoder as it was are not kept beside the new one.
        remove_compiled(cache);
        chip_encoder(model, chip_model)?;
        open(chip_model, true).inspect_err(|_| remove_compiled(cache))
    })();
    let Ok(mut session) = session else {
        // A compile or a load that fails is tried again at the next load.
        let _ = fs::remove_file(&trying);
        return session;
    };
    match check(&mut session) {
        Ok(()) => {
            let _ = fs::remove_file(&trying);
            Ok(session)
        }
        Err(why) => {
            // A chip that computes wrong does so at every load: its reason stays in the mark, and
            // its compiled form goes.
            let _ = fs::write(&trying, &why);
            remove_compiled(cache);
            Err(why)
        }
    }
}

const TRYING_MARK: &str = "trying-the-chip";

fn remove_compiled(cache: &Path) {
    if let Ok(entries) = fs::read_dir(cache) {
        for entry in entries.flatten() {
            if entry.file_name().to_string_lossy().starts_with("encoder-qnn") {
                let _ = fs::remove_file(entry.path());
            }
        }
    }
}

fn arg_max(values: &[f32]) -> usize {
    let mut best = 0;
    for (i, v) in values.iter().enumerate() {
        if *v > values[best] {
            best = i;
        }
    }
    best
}

/// The model's tokens: a SentencePiece table, one "piece id" pair per line. A piece that starts
/// with "▁" opens a word; "<blk>" is the transducer's "nothing"; the other pieces between angle
/// brackets are control tokens that carry no speech.
pub struct Vocabulary {
    pieces: Vec<String>,
    blank: usize,
}

impl Vocabulary {
    fn read(path: &PathBuf) -> Result<Vocabulary, String> {
        let text = fs::read_to_string(path).map_err(|e| format!("{}: {e}", path.display()))?;
        Vocabulary::parse(&text)
    }

    pub fn parse(text: &str) -> Result<Vocabulary, String> {
        let mut pieces = Vec::new();
        for line in text.lines().filter(|l| !l.trim().is_empty()) {
            let (piece, id) = line.rsplit_once(' ').ok_or_else(|| format!("vocabulary line without id: {line}"))?;
            let id: usize = id.trim().parse().map_err(|_| format!("vocabulary line without id: {line}"))?;
            if pieces.len() <= id {
                pieces.resize(id + 1, String::new());
            }
            pieces[id] = piece.to_string();
        }
        let blank = pieces.iter().position(|p| p == "<blk>").ok_or("vocabulary without <blk>")?;
        Ok(Vocabulary { pieces, blank })
    }

    pub fn len(&self) -> usize {
        self.pieces.len()
    }

    /// The text of the tokens: word starts become spaces, control tokens vanish, and runs of
    /// spaces become one.
    pub fn text(&self, tokens: &[usize]) -> String {
        let joined: String = tokens
            .iter()
            .filter_map(|&t| self.pieces.get(t))
            .filter(|p| !(p.starts_with('<') && p.ends_with('>')))
            .map(|p| p.replace('▁', " "))
            .collect();
        joined.split_whitespace().collect::<Vec<_>>().join(" ")
    }
}
