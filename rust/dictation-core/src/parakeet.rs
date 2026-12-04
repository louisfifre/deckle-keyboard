//! The speech model: Parakeet TDT 0.6B v3 in its "Ultra" training, the one Deckle runs, in the
//! same ONNX files, run by ONNX Runtime. Three graphs follow each other:
//!
//! 1. `nemo128.onnx` turns 16 kHz sound into 128 mel bands, one column per 10 ms;
//! 2. the encoder turns those into one 1024-wide frame per 80 ms;
//! 3. the decoder-joint, called once per step, says which token comes next and how many
//!    encoder frames to jump (a token-and-duration transducer, TDT).
//!
//! The encoder is the heavy one. It runs on the phone's AI chip when one answers (Qualcomm's
//! HTP, through ONNX Runtime's QNN provider, in FP16), and on the processor otherwise. The
//! choice is made once, in [`Model::load`], and nowhere else.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::Instant;

use ort::environment::Environment;
use ort::ep;
use ort::session::Session;
use ort::session::builder::GraphOptimizationLevel;
use ort::value::Tensor;

use crate::resample::MODEL_RATE;
use crate::segmenter::{FRAME_MS, MAX_SPAN_FRAMES};

/// Where the files come from: Olicorne's ONNX export of parakeet-ultra, at the commit Deckle
/// pins, so that both run the very same model.
pub const MODEL_URL: &str =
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

pub const SILERO_URL: &str = "https://raw.githubusercontent.com/snakers4/silero-vad/v6.2/src/silero_vad/data/silero_vad.onnx";

pub fn url_of(path: &str) -> String {
    if path == "silero_vad.onnx" { SILERO_URL.to_string() } else { format!("{MODEL_URL}/{path}") }
}

/// Whether every file of the model is in `dir` at its size.
pub fn is_complete(dir: &Path) -> bool {
    MODEL_FILES.iter().all(|(path, size)| fs::metadata(dir.join(path)).is_ok_and(|m| m.len() == *size))
}

/// Mel columns per second, and encoder frames per mel column.
const MEL_PER_SECOND: usize = 100;
/// On the AI chip the encoder only takes one input length: the longest span, in mel columns.
const FIXED_MEL_COLUMNS: usize = (MAX_SPAN_FRAMES as usize * FRAME_MS as usize) / 1000 * MEL_PER_SECOND + 8;
/// The most tokens the decoder emits on one encoder frame before it moves on, as onnx-asr does:
/// without it, a step that never jumps would loop forever.
const MAX_TOKENS_PER_FRAME: usize = 10;

const VOICE_WINDOW: usize = 512;
const VOICE_CONTEXT: usize = 64;
const VOICE_THRESHOLD: f32 = 0.2;

/// Which engine runs the encoder.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    /// Qualcomm's AI chip (HTP), in FP16.
    Npu,
    /// The processor.
    Processor,
}

/// ONNX Runtime, loaded once per process from `library`.
fn environment(library: &Path) -> Result<&'static Environment, String> {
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

/// The three graphs and the vocabulary, loaded.
pub struct Model {
    preprocessor: Session,
    encoder: Session,
    decoder: Session,
    voice: Session,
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
    /// quick; when the chip refuses, the encoder runs on the processor and the refusal is kept.
    pub fn load(library: &Path, dir: &Path, npu: bool, cache: &Path, threads: usize) -> Result<Model, String> {
        let env = environment(library)?;
        let on_processor = |path: &Path| -> Result<Session, String> {
            let failed = |e: &dyn std::fmt::Display| format!("{}: {e}", path.display());
            Session::builder(env)
                .map_err(|e| failed(&e))?
                .with_optimization_level(GraphOptimizationLevel::All)
                .map_err(|e| failed(&e))?
                .with_intra_threads(threads)
                .map_err(|e| failed(&e))?
                .commit_from_file(path)
                .map_err(|e| failed(&e))
        };
        let encoder_file = dir.join("fp16/encoder-model.fp16.onnx");
        let (encoder, engine, npu_refusal) = match npu.then(|| encoder_on_npu(env, &encoder_file, cache)) {
            Some(Ok(session)) => (session, Engine::Npu, None),
            Some(Err(refusal)) => (on_processor(&encoder_file)?, Engine::Processor, Some(refusal)),
            None => (on_processor(&encoder_file)?, Engine::Processor, None),
        };
        Ok(Model {
            preprocessor: on_processor(&dir.join("nemo128.onnx"))?,
            encoder,
            decoder: on_processor(&dir.join("fp32/decoder_joint-model.onnx"))?,
            voice: on_processor(&dir.join("silero_vad.onnx"))?,
            vocabulary: Vocabulary::read(&dir.join("vocab.txt"))?,
            engine,
            npu_refusal,
            speech_seconds: 0.0,
            work_seconds: 0.0,
        })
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
        if !self.speaks(samples).map_err(|e| format!("voice detection: {e}"))? {
            self.speech_seconds += samples.len() as f64 / f64::from(MODEL_RATE);
            self.work_seconds += started.elapsed().as_secs_f64();
            return Ok(String::new());
        }
        let frames = self.encode(samples).map_err(|e| format!("encoder: {e}"))?;
        let tokens = self.decode(&frames).map_err(|e| format!("decoder: {e}"))?;
        self.speech_seconds += samples.len() as f64 / f64::from(MODEL_RATE);
        self.work_seconds += started.elapsed().as_secs_f64();
        Ok(self.vocabulary.text(&tokens))
    }

    pub fn speaks(&mut self, samples: &[f32]) -> ort::Result<bool> {
        let mut state = vec![0f32; 2 * 128];
        let mut context = vec![0f32; VOICE_CONTEXT];
        for window in samples.chunks(VOICE_WINDOW) {
            let mut input = context.clone();
            input.extend_from_slice(window);
            input.resize(VOICE_CONTEXT + VOICE_WINDOW, 0.0);
            context = input[input.len() - VOICE_CONTEXT..].to_vec();
            let out = self.voice.run(ort::inputs![
                "input" => Tensor::from_array(([1usize, input.len()], input))?,
                "state" => Tensor::from_array(([2usize, 1, 128], state))?,
                "sr" => Tensor::from_array(((), vec![i64::from(MODEL_RATE)]))?,
            ])?;
            if out["output"].try_extract_tensor::<f32>()?.1[0] >= VOICE_THRESHOLD {
                return Ok(true);
            }
            state = out["stateN"].try_extract_tensor::<f32>()?.1.to_vec();
        }
        Ok(false)
    }

    /// The encoder frames of the sound, each 1024 values.
    fn encode(&mut self, samples: &[f32]) -> ort::Result<Vec<Vec<f32>>> {
        let mel = self.preprocessor.run(ort::inputs![
            "waveforms" => Tensor::from_array(([1usize, samples.len()], samples.to_vec()))?,
            "waveforms_lens" => Tensor::from_array(([1usize], vec![samples.len() as i64]))?,
        ])?;
        let (shape, features) = mel["features"].try_extract_tensor::<f32>()?;
        let (bands, columns) = (shape[1] as usize, shape[2] as usize);
        let valid = mel["features_lens"].try_extract_tensor::<i64>()?.1[0];

        // The AI chip compiled the encoder for one length: the columns are padded with zeros to
        // it, and the true length tells the encoder to ignore them.
        let width = if self.engine == Engine::Npu { FIXED_MEL_COLUMNS.max(columns) } else { columns };
        let mut padded = vec![0f32; bands * width];
        for band in 0..bands {
            padded[band * width..band * width + columns].copy_from_slice(&features[band * columns..(band + 1) * columns]);
        }
        drop(mel);

        let encoded = self.encoder.run(ort::inputs![
            "audio_signal" => Tensor::from_array(([1usize, bands, width], padded))?,
            "length" => Tensor::from_array(([1usize], vec![valid]))?,
        ])?;
        let (shape, outputs) = encoded["outputs"].try_extract_tensor::<f32>()?;
        let (size, steps) = (shape[1] as usize, shape[2] as usize);
        let usable = (encoded["encoded_lengths"].try_extract_tensor::<i64>()?.1[0] as usize).min(steps);
        // [1, size, steps]: one time step is a strided column, copied into its own frame.
        Ok((0..usable).map(|t| (0..size).map(|d| outputs[d * steps + t]).collect()).collect())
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

/// The encoder on the AI chip: from its compiled form in `cache` when there is one, otherwise
/// compiled from `model` at the fixed length, and its compiled form written to `cache`. Every
/// node must run on the chip: a graph split between the chip and the processor is refused, so
/// that the engine named is the one that ran.
fn encoder_on_npu(env: &Environment, model: &Path, cache: &Path) -> Result<Session, String> {
    let compiled = cache.join("encoder-qnn.onnx");
    let open = |from: &Path, compile: bool| -> Result<Session, String> {
        let qnn = ep::QNN::default()
            .with_backend_path("libQnnHtp.so")
            .with_htp_fp16_precision(true)
            .with_performance_mode(ep::qnn::PerformanceMode::HighPerformance)
            .build()
            .error_on_failure();
        let text = |e: &dyn std::fmt::Display| e.to_string();
        let mut builder = Session::builder(env)
            .map_err(|e| text(&e))?
            .with_execution_providers([qnn])
            .map_err(|e| text(&e))?
            .with_disable_cpu_fallback()
            .map_err(|e| text(&e))?
            .with_dimension_override("audio_signal_dynamic_axes_1", 1)
            .map_err(|e| text(&e))?
            .with_dimension_override("audio_signal_dynamic_axes_2", FIXED_MEL_COLUMNS as i64)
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
    if compiled.exists() {
        match open(&compiled, false) {
            Ok(session) => return Ok(session),
            // A compiled form that no longer loads (a new runtime, a cut write) is made again.
            Err(_) => remove_compiled(cache),
        }
    }
    fs::create_dir_all(cache).map_err(|e| e.to_string())?;
    open(model, true).inspect_err(|_| remove_compiled(cache))
}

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
