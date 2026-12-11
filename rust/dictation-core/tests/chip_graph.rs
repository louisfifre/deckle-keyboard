//! The encoder as the AI chip gets it (`chip_graph`), checked on the processor: this test runs
//! only when the machine names ONNX Runtime's library in `DICTATION_ORT` and the model's folder
//! in `DICTATION_MODEL` (see `speech.rs`), and is skipped otherwise. The chip itself is not on
//! this machine: what is proven here is that the rewrite leaves the processor's result as it was.
//! It has its own file, hence its own process: ONNX Runtime allows one environment per process,
//! and `chip.rs` loads the model's own.

use std::fs;
use std::path::{Path, PathBuf};

use dictation_core::chip_graph::scale_layer_norms;
use ort::session::Session;
use ort::value::Tensor;

/// The encoder's layer normalizations, all of which the chip gets scaled.
const LAYER_NORMS: usize = 120;

struct Setup {
    ort: PathBuf,
    model: PathBuf,
    dir: PathBuf,
}

fn setup(name: &str) -> Option<Setup> {
    let (Ok(ort), Ok(model)) = (std::env::var("DICTATION_ORT"), std::env::var("DICTATION_MODEL")) else {
        eprintln!("skipped: DICTATION_ORT and DICTATION_MODEL are not both set");
        return None;
    };
    let dir = std::env::temp_dir().join(format!("dictation-chip-test-{}-{name}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    Some(Setup { ort: ort.into(), model: model.into(), dir })
}

impl Drop for Setup {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.dir);
    }
}

/// The encoder's frames, [1, 1024, steps] flattened, for mel columns that vary like speech's.
fn frames(session: &mut Session) -> Vec<f32> {
    let (bands, width, valid) = (128usize, 1008usize, 1001i64);
    let mut seed = 7u32;
    let mel: Vec<f32> = (0..bands * width)
        .map(|i| {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let noise = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
            let (band, column) = ((i / width) as f32, (i % width) as f32);
            if column as i64 >= valid { 0.0 } else { (band * 0.1 + column * 0.03).sin() * 1.5 + noise }
        })
        .collect();
    let out = session
        .run(ort::inputs![
            "audio_signal" => Tensor::from_array(([1usize, bands, width], mel)).unwrap(),
            "length" => Tensor::from_array(([1usize], vec![valid])).unwrap(),
        ])
        .unwrap();
    out["outputs"].try_extract_tensor::<f32>().unwrap().1.to_vec()
}

#[test]
fn the_encoder_rewritten_for_the_chip_gives_the_processor_the_same_frames() {
    let Some(s) = setup("rewrite") else { return };
    let original = s.model.join("fp16/encoder-model.fp16.onnx");
    let rewritten = s.dir.join("encoder-chip.onnx");
    assert_eq!(scale_layer_norms(&original, &rewritten).unwrap(), LAYER_NORMS);

    let env = ort::init_from(&s.ort).unwrap().with_name("chip-test").build().unwrap();
    let open = |path: &Path| Session::builder(&env).unwrap().commit_from_file(path).unwrap();
    let (before, after) = (frames(&mut open(&original)), frames(&mut open(&rewritten)));

    assert_eq!(before.len(), after.len());
    // Dividing by a power of two is exact, but for the inputs too small for FP16 to hold whole
    // once divided (below 2^-14): each frame may move in its last digits, never in its direction.
    let steps = before.len() / 1024;
    let frame = |values: &[f32], t: usize| (0..1024).map(|d| f64::from(values[d * steps + t])).collect::<Vec<_>>();
    let cosine = |x: &[f64], y: &[f64]| {
        let dot: f64 = x.iter().zip(y).map(|(p, q)| p * q).sum();
        dot / (x.iter().map(|p| p * p).sum::<f64>().sqrt() * y.iter().map(|q| q * q).sum::<f64>().sqrt())
    };
    let least = (0..steps).map(|t| cosine(&frame(&before, t), &frame(&after, t))).fold(1.0, f64::min);
    assert!(least >= 0.9999, "a frame moved: cosine {least}");
}
