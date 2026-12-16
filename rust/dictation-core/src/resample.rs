use std::f64::consts::PI;

pub const MODEL_RATE: u32 = 16_000;

const ZERO_CROSSINGS: f64 = 16.0;

pub fn to_model_rate(samples: &[i16], rate: u32) -> Vec<f32> {
    let input: Vec<f32> = samples.iter().map(|&s| f32::from(s) / 32768.0).collect();
    if rate == MODEL_RATE || input.is_empty() {
        return input;
    }
    let step = f64::from(rate) / f64::from(MODEL_RATE);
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
            let x = position - k as f64;
            let window = 0.5 + 0.5 * (PI * x / half_width as f64).cos();
            sum += f64::from(input[k as usize]) * cutoff * sinc(cutoff * x) * window;
        }
        output.push(sum as f32);
    }
    output
}

fn sinc(x: f64) -> f64 {
    if x.abs() < 1e-9 { 1.0 } else { (PI * x).sin() / (PI * x) }
}
