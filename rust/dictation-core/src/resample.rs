//! Turns the microphone's sound, at whatever rate it gives, into the 16 kHz the speech model
//! takes. The microphone's rate is kept on disk; only the copy handed to the model changes.
//!
//! Each output sample is a weighted sum of the input samples around its position, the weights
//! drawn from a windowed sinc: it keeps everything under 8 kHz and removes what is above, which
//! a 16 kHz signal cannot hold.

use std::f64::consts::PI;

/// The rate the speech model takes.
pub const MODEL_RATE: u32 = 16_000;

/// Zero crossings of the sinc kept on each side of a sample: enough for a steep filter, few
/// enough to cost little (about 100 products per output sample from 48 kHz).
const ZERO_CROSSINGS: f64 = 16.0;

/// The 16-bit samples at `rate`, as samples in [-1, 1] at 16 kHz.
pub fn to_model_rate(samples: &[i16], rate: u32) -> Vec<f32> {
    let input: Vec<f32> = samples.iter().map(|&s| f32::from(s) / 32768.0).collect();
    if rate == MODEL_RATE || input.is_empty() {
        return input;
    }
    let step = f64::from(rate) / f64::from(MODEL_RATE); // input samples per output sample
    // The cutoff, as a fraction of the input's own Nyquist: just under the model's Nyquist when
    // the input is faster, and just under the input's when it is slower.
    let cutoff = 0.95 * (1.0 / step).min(1.0);
    let half_width = (ZERO_CROSSINGS / cutoff).ceil() as i64;
    let length = ((input.len() as f64) / step).ceil() as usize;

    let mut output = Vec::with_capacity(length);
    for n in 0..length {
        let position = n as f64 * step;
        let centre = position.floor() as i64;
        let mut sum = 0.0f64;
        for k in (centre - half_width + 1)..=(centre + half_width) {
            if k < 0 || k as usize >= input.len() {
                continue;
            }
            let x = position - k as f64; // distance in input samples
            let window = 0.5 + 0.5 * (PI * x / half_width as f64).cos(); // Hann, zero at ±half_width
            sum += f64::from(input[k as usize]) * cutoff * sinc(cutoff * x) * window;
        }
        output.push(sum as f32);
    }
    output
}

fn sinc(x: f64) -> f64 {
    if x.abs() < 1e-9 { 1.0 } else { (PI * x).sin() / (PI * x) }
}
