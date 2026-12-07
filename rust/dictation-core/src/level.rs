//! The voice level the screen shows while the user speaks, so that they see the microphone hears
//! them. It is Deckle's: the level of each 50 ms frame in dB below full scale, placed on a window
//! that starts at the voice threshold and spans 20 dB above it, lifted by a square root so that a
//! soft voice already shows, and smoothed from frame to frame.

/// Under this level a frame shows nothing: Deckle's voice threshold.
pub const THRESHOLD_DB: f32 = -45.0;
/// The window above the threshold; a frame louder than its top shows full.
pub const RANGE_DB: f32 = 20.0;
/// The share of the way to the new frame's level the shown level takes at each frame.
pub const SMOOTHING: f32 = 0.25;

/// The level of a frame at `db`, from 0 (silence) to 1 (full voice).
pub fn of_db(db: f32) -> f32 {
    if db.is_nan() {
        return 0.0;
    }
    ((db - THRESHOLD_DB) / RANGE_DB).clamp(0.0, 1.0).sqrt()
}

/// The level shown, following the frames as they come.
#[derive(Default)]
pub struct VoiceLevel {
    value: f32,
}

impl VoiceLevel {
    pub fn push(&mut self, db: f32) {
        self.value += SMOOTHING * (of_db(db) - self.value);
    }

    pub fn value(&self) -> f32 {
        self.value
    }
}
