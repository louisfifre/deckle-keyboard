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
const FIXED_MEL_COLUMNS: usize = (MAX_SPAN_FRAMES as usize * FRAME_MS as usize) / 1000 * MEL_PER_SECOND + 8;
const MAX_TOKENS_PER_FRAME: usize = 10;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    Npu,
    Gpu,
    Processor,
}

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
        let on_chip = |engine| encoder_on_chip(env, &encoder_file, cache, engine);
        let (encoder, engine, npu_refusal) = match npu.then(|| on_chip(Engine::Npu)) {
            Some(Ok(session)) => (session, Engine::Npu, None),
            Some(Err(npu)) => match on_chip(Engine::Gpu) {
                Ok(session) => (session, Engine::Gpu, Some(npu)),
                Err(gpu) => (on_processor(&encoder_file)?, Engine::Processor, Some(format!("{npu}; graphics chip: {gpu}"))),
            },
            None => (on_processor(&encoder_file)?, Engine::Processor, None),
        };
        Ok(Model {
            voice: Voice::load(library, &dir.join("silero_vad.onnx"))?,
            preprocessor: on_processor(&dir.join("nemo128.onnx"))?,
            encoder,
            decoder: on_processor(&dir.join("fp32/decoder_joint-model.onnx"))?,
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

    fn encode(&mut self, samples: &[f32]) -> ort::Result<Vec<Vec<f32>>> {
        let mel = self.preprocessor.run(ort::inputs![
            "waveforms" => Tensor::from_array(([1usize, samples.len()], samples.to_vec()))?,
            "waveforms_lens" => Tensor::from_array(([1usize], vec![samples.len() as i64]))?,
        ])?;
        let (shape, features) = mel["features"].try_extract_tensor::<f32>()?;
        let (bands, columns) = (shape[1] as usize, shape[2] as usize);
        let valid = mel["features_lens"].try_extract_tensor::<i64>()?.1[0];

        let width = if self.engine != Engine::Processor { FIXED_MEL_COLUMNS.max(columns) } else { columns };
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
        Ok((0..usable).map(|t| (0..size).map(|d| outputs[d * steps + t]).collect()).collect())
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

fn encoder_on_chip(env: &Environment, model: &Path, cache: &Path, engine: Engine) -> Result<Session, String> {
    let gpu = engine == Engine::Gpu;
    let compiled = cache.join("encoder-qnn.onnx");
    let open = |from: &Path, compile: bool| -> Result<Session, String> {
        let qnn = ep::QNN::default()
            .with_backend_path(if gpu { "libQnnGpu.so" } else { "libQnnHtp.so" })
            .with_htp_fp16_precision(true)
            .with_performance_mode(ep::qnn::PerformanceMode::HighPerformance)
            .build()
            .error_on_failure();
        let text = |e: &dyn std::fmt::Display| e.to_string();
        let mut builder = Session::builder(env)
            .map_err(|e| text(&e))?
            .with_execution_providers([qnn])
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
    // Qualcomm's compiler can end the whole app instead of refusing: a mark is left before each try and removed after, and a mark found means the chip is not tried again.
    let trying = cache.join(if gpu { "trying-the-graphics-chip" } else { TRYING_MARK });
    if trying.exists() {
        return Err("its compiler ended the app at the last try".into());
    }
    fs::create_dir_all(cache).map_err(|e| e.to_string())?;
    fs::write(&trying, b"").map_err(|e| e.to_string())?;
    let session = (|| {
        if gpu {
            return open(model, false);
        }
        if compiled.exists() {
            match open(&compiled, false) {
                Ok(session) => return Ok(session),
                Err(_) => remove_compiled(cache),
            }
        }
        open(model, true).inspect_err(|_| remove_compiled(cache))
    })();
    let _ = fs::remove_file(&trying);
    session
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
