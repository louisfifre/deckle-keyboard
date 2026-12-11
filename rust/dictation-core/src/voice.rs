//! Silero listens to 16 kHz sound 32 ms at a time: each window is given with the end of the one before it and the state the model gave back.

use std::path::Path;

use ort::session::Session;
use ort::value::Tensor;

use crate::parakeet::environment;
use crate::resample::MODEL_RATE;

const WINDOW: usize = 512;
const CONTEXT: usize = 64;
pub const THRESHOLD: f32 = 0.5;

pub struct Voice {
    session: Session,
}

pub struct Listening {
    state: Vec<f32>,
    context: Vec<f32>,
    pending: Vec<f32>,
}

impl Default for Listening {
    fn default() -> Self {
        Listening { state: vec![0.0; 2 * 128], context: vec![0.0; CONTEXT], pending: Vec::new() }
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
        listening.pending.extend_from_slice(samples);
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
