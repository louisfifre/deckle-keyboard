use std::collections::VecDeque;

use crate::segmenter::{BACKGROUND_FRAMES, BACKGROUND_QUANTILE, VOICE_ABOVE_BACKGROUND_DB, VOICE_FLOOR_DB};

pub const RANGE_DB: f32 = 20.0;
pub const SMOOTHING: f32 = 0.5;

pub fn of_db(db: f32, background: f32) -> f32 {
    if db.is_nan() {
        return 0.0;
    }
    ((db - background - VOICE_ABOVE_BACKGROUND_DB) / RANGE_DB).clamp(0.0, 1.0).sqrt()
}

#[derive(Default)]
pub struct VoiceLevel {
    levels: VecDeque<f32>,
    value: f32,
}

impl VoiceLevel {
    pub fn push(&mut self, db: f32) {
        if self.levels.len() == BACKGROUND_FRAMES {
            self.levels.pop_front();
        }
        self.levels.push_back(if db >= VOICE_FLOOR_DB { db } else { VOICE_FLOOR_DB });
        self.value += SMOOTHING * (of_db(db, self.background()) - self.value);
    }

    pub fn value(&self) -> f32 {
        self.value
    }

    fn background(&self) -> f32 {
        let mut sorted: Vec<f32> = self.levels.iter().copied().collect();
        let index = ((sorted.len() - 1) as f32 * BACKGROUND_QUANTILE) as usize;
        *sorted.select_nth_unstable_by(index, f32::total_cmp).1
    }
}
