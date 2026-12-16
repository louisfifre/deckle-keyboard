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

const MODEL_URL: &str =
    "https://huggingface.co/Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx/resolve/db1fd7a2d89672e8e52383505f0149076faab6f7";

pub const MODEL_FILES: [(&str, u64); 6] = [
    ("vocab.txt", 93_939),
    ("nemo128.onnx", 139_764),
    ("fp16/encoder-model.fp16.onnx", 1_218_170_745),
    ("fp32/decoder_joint-model.onnx", 9_296),
    ("fp32/decoder_joint-model.onnx.data", 72_514_072),
    ("silero_vad.onnx", 2_327_524),
];

const VOICE_URL: &str = "https://raw.githubusercontent.com/snakers4/silero-vad/v6.2/src/silero_vad/data/silero_vad.onnx";

pub fn url_of(path: &str) -> String {
    if path == "silero_vad.onnx" { VOICE_URL.to_string() } else { format!("{MODEL_URL}/{path}") }
}

pub fn is_complete(dir: &Path) -> bool {
    MODEL_FILES.iter().all(|(path, size)| fs::metadata(dir.join(path)).is_ok_and(|m| m.len() == *size))
}

const MEL_PER_SECOND: usize = 100;
// 10 s: on a OnePlus 12, 30 s made Qualcomm's compiler fail, or end the app, two times out of three.
const CHIP_MEL_COLUMNS: usize = 10 * MEL_PER_SECOND + 8;
const CHIP_AGREEMENT: f64 = 0.9;
const MAX_TOKENS_PER_FRAME: usize = 10;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    Npu,
    Gpu,
    Processor,
}

const CHIP_ENCODER: &str = "encoder-chip.onnx";
pub const COMPILED_AHEAD: &str = "sm8650/encoder.onnx";
const AHEAD_MEL_COLUMNS: usize = 30 * MEL_PER_SECOND + 8;

#[derive(Clone, Copy)]
enum Feed {
    Whole,
    Padded(usize),
    Ahead(usize),
}
const REFERENCE: &str = "encoder-reference.f32";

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

pub struct Model {
    voice: Voice,
    preprocessor: Session,
    encoder: Session,
    processor_encoder: Option<Session>,
    chip_feed: Feed,
    env: &'static Environment,
    encoder_file: PathBuf,
    threads: usize,
    decoder: Session,
    vocabulary: Vocabulary,
    engine: Engine,
    npu_refusal: Option<String>,
    speech_seconds: f64,
    work_seconds: f64,
}

impl Model {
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

    pub fn hears(&mut self, listening: &mut Listening, samples: &[f32]) -> Result<bool, String> {
        self.voice.hears(listening, samples)
    }

    pub fn engine(&self) -> Engine {
        self.engine
    }

    pub fn npu_refusal(&self) -> Option<&str> {
        self.npu_refusal.as_deref()
    }

    pub fn speed(&self) -> f64 {
        if self.work_seconds > 0.0 { self.speech_seconds / self.work_seconds } else { 0.0 }
    }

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
            let token = arg_max(&logits[..self.vocabulary.len()]);
            let jump = arg_max(&logits[self.vocabulary.len()..]);
            if token != blank {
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

fn mel_columns(samples: usize) -> usize {
    samples * MEL_PER_SECOND / MODEL_RATE as usize + 1
}

fn frames_of(columns: usize) -> usize {
    (0..3).fold(columns, |count, _| count.saturating_sub(1) / 2 + 1)
}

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
        Ok((0..usable).map(|t| (0..size).map(|d| outputs[d * steps + t]).collect()).collect())
    })()
    .map_err(|e| e.to_string())
}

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
            return builder.commit_from_file(from).map_err(|e| text(&e));
        }
        builder = builder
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
    // Qualcomm's compiler can end the whole app instead of refusing: a mark is left before each try and removed once the chip passes its check, and a mark found means the chip is not tried again.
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
        if gpu {
            chip_encoder(model, chip_model)?;
            return open(chip_model, false);
        }
        if compiled.exists() {
            match open(&compiled, false) {
                Ok(session) => return Ok(session),
                Err(_) => remove_compiled(cache),
            }
        }
        remove_compiled(cache);
        chip_encoder(model, chip_model)?;
        open(chip_model, true).inspect_err(|_| remove_compiled(cache))
    })();
    let Ok(mut session) = session else {
        let _ = fs::remove_file(&trying);
        return session;
    };
    match check(&mut session) {
        Ok(()) => {
            let _ = fs::remove_file(&trying);
            Ok(session)
        }
        Err(why) => {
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

/// The model's tokens: a SentencePiece table, one "piece id" pair per line; "▁" opens a word, "<blk>" is the transducer's nothing, other <...> pieces are control tokens.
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
