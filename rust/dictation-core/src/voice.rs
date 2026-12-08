//! Says whether a voice speaks in the sound: Silero's voice detector, the file Deckle runs, run
//! by ONNX Runtime on the processor. The segmenter asks it about each frame, so an utterance
//! ends when the voice stops, whatever noise goes on around it: rain, a road, a street.
//!
//! Silero listens to 16 kHz sound 32 ms at a time and remembers what came before: each window
//! is given with the end of the one before it and the state the model gave back.

use std::path::Path;

use ort::session::Session;
use ort::value::Tensor;

use crate::parakeet::environment;
use crate::resample::MODEL_RATE;

/// Samples per window, and samples of the window before given again in front of it.
const WINDOW: usize = 512;
const CONTEXT: usize = 64;
/// From this probability a window holds a voice: Silero's own default, and Deckle's. A word
/// under it is not lost for that: the segmenter keeps some sound around every voiced frame and
/// waits before it ends an utterance.
pub const THRESHOLD: f32 = 0.5;

/// The detector, loaded.
pub struct Voice {
    session: Session,
}

/// What the detector remembers of one stretch of sound, from its start.
pub struct Listening {
    state: Vec<f32>,
    context: Vec<f32>,
    /// Samples given and not yet in a whole window.
    pending: Vec<f32>,
}

impl Default for Listening {
    fn default() -> Self {
        Listening { state: vec![0.0; 2 * 128], context: vec![0.0; CONTEXT], pending: Vec::new() }
    }
}

impl Voice {
    /// Loads the detector in `file` with ONNX Runtime's `library`.
    pub fn load(library: &Path, file: &Path) -> Result<Voice, String> {
        let failed = |e: &dyn std::fmt::Display| format!("{}: {e}", file.display());
        let session = Session::builder(environment(library)?)
            .map_err(|e| failed(&e))?
            // The graph is small: more threads would cost more than they bring.
            .with_intra_threads(1)
            .map_err(|e| failed(&e))?
            .commit_from_file(file)
            .map_err(|e| failed(&e))?;
        Ok(Voice { session })
    }

    /// Takes the next 16 kHz samples of the sound `listening` follows; says whether a window
    /// they complete holds a voice.
    pub fn hears(&mut self, listening: &mut Listening, samples: &[f32]) -> Result<bool, String> {
        listening.pending.extend_from_slice(samples);
        let mut heard = false;
        while listening.pending.len() >= WINDOW {
            heard |= self.window(listening).map_err(|e| format!("voice detector: {e}"))? >= THRESHOLD;
        }
        Ok(heard)
    }

    /// The probability of a voice in the next window.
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
