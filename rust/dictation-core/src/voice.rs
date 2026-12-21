//! Silero listens to 16 kHz sound 32 ms at a time: each window is given with the end of the one before it and the state the model gave back.

use std::path::Path;

use ort::session::Session;
use ort::value::Tensor;

use crate::parakeet::environment;
use crate::resample::MODEL_RATE;

const WINDOW: usize = 512;
const CONTEXT: usize = 64;
pub const THRESHOLD: f32 = 0.5;

const FULL: f32 = 0.5;
// Silero misses the start of a voice under about -60 dBFS, where Android's raw microphone puts a voice at arm's length; 30 dB bring it back into what Silero hears.
const MOST_GAIN: f32 = 31.6;
const FADE_SECONDS: f32 = 2.0;

pub struct Voice {
    session: Session,
}

pub struct Listening {
    state: Vec<f32>,
    context: Vec<f32>,
    pending: Vec<f32>,
    loudest: f32,
}

impl Default for Listening {
    fn default() -> Self {
        Listening { state: vec![0.0; 2 * 128], context: vec![0.0; CONTEXT], pending: Vec::new(), loudest: 0.0 }
    }
}

impl Voice {
    pub fn load(library: &Path, file: &Path) -> Result<Voice, String> {
        let failed = |e: &dyn std::fmt::Display| format!("{}: {e}", file.display());
        let session = Session::builder(environment(library)?)
            .map_err(|e| failed(&e))?
            .with_intra_threads(1)
            .map_err(|e| failed(&e))?
            .commit_from_file(file)
            .map_err(|e| failed(&e))?;
        Ok(Voice { session })
    }

    pub fn hears(&mut self, listening: &mut Listening, samples: &[f32]) -> Result<bool, String> {
        let peak = samples.iter().fold(0f32, |peak, s| peak.max(s.abs()));
        let fade = 0.5f32.powf(samples.len() as f32 / MODEL_RATE as f32 / FADE_SECONDS);
        listening.loudest = (listening.loudest * fade).max(peak);
        let gain = (FULL / listening.loudest).clamp(1.0, MOST_GAIN);
        listening.pending.extend(samples.iter().map(|s| s * gain));
        let mut heard = false;
        while listening.pending.len() >= WINDOW {
            heard |= self.window(listening).map_err(|e| format!("voice detector: {e}"))? >= THRESHOLD;
        }
        Ok(heard)
    }

    fn window(&mut self, listening: &mut Listening) -> ort::Result<f32> {
        let mut input = std::mem::take(&mut listening.context);
        input.extend(listening.pending.drain(..WINDOW));
        listening.context = input[WINDOW..].to_vec();
        let out = self.session.run(ort::inputs![
            "input" => Tensor::from_array(([1usize, input.len()], input))?,
            "state" => Tensor::from_array(([2usize, 1, 128], std::mem::take(&mut listening.state)))?,
            "sr" => Tensor::from_array(((), vec![i64::from(MODEL_RATE)]))?,
        ])?;
        listening.state = out["stateN"].try_extract_tensor::<f32>()?.1.to_vec();
        Ok(out["output"].try_extract_tensor::<f32>()?.1[0])
    }
}
