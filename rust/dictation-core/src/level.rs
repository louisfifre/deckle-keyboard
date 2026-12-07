//! The voice level the screen shows while the user speaks, so that they see the microphone hears
//! them. Each 50 ms frame's level, in dB below full scale, is placed on a window of 20 dB that
//! starts where the app counts a frame as voice: a few decibels above the background, measured as
//! the segmenter measures it. Deckle starts its window at a set level; the phone cannot, because
//! its raw microphone has no gain and a voice at arm's length stays far below that level. The
//! place on the window is lifted by a square root so that a soft voice already shows, and
//! smoothed from frame to frame.

use std::collections::VecDeque;

use crate::segmenter::{BACKGROUND_FRAMES, BACKGROUND_QUANTILE, VOICE_ABOVE_BACKGROUND_DB, VOICE_FLOOR_DB};

/// The window above the first level that counts as voice; a frame louder than its top shows full.
pub const RANGE_DB: f32 = 20.0;
/// The share of the way to the new frame's level the shown level takes at each frame.
pub const SMOOTHING: f32 = 0.5;

/// The level of a frame at `db` over a background at `background`, from 0 (no voice) to 1 (full voice).
pub fn of_db(db: f32, background: f32) -> f32 {
    if db.is_nan() {
        return 0.0;
    }
    ((db - background - VOICE_ABOVE_BACKGROUND_DB) / RANGE_DB).clamp(0.0, 1.0).sqrt()
}

/// The level shown, following the frames as they come.
#[derive(Default)]
pub struct VoiceLevel {
    /// Levels of the last 30 s, newest last, none under the floor.
    levels: VecDeque<f32>,
    value: f32,
}

impl VoiceLevel {
    pub fn push(&mut self, db: f32) {
        if self.levels.len() == BACKGROUND_FRAMES {
            self.levels.pop_front();
        }
        // Digital silence counts as the quietest sound a microphone gives.
        self.levels.push_back(if db >= VOICE_FLOOR_DB { db } else { VOICE_FLOOR_DB });
        self.value += SMOOTHING * (of_db(db, self.background()) - self.value);
    }

    pub fn value(&self) -> f32 {
        self.value
    }

    /// The level a tenth of the last 30 s stay under.
    fn background(&self) -> f32 {
        let mut sorted: Vec<f32> = self.levels.iter().copied().collect();
        sorted.sort_by(f32::total_cmp);
        sorted[((sorted.len() - 1) as f32 * BACKGROUND_QUANTILE) as usize]
    }
}
