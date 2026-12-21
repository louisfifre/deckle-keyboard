
use std::collections::VecDeque;

pub const FRAME_MS: u32 = 50;
const FRAMES_PER_SECOND: u64 = 1000 / FRAME_MS as u64;

pub(crate) const VOICE_ABOVE_BACKGROUND_DB: f32 = 6.0;
pub(crate) const VOICE_FLOOR_DB: f32 = -70.0;
pub(crate) const BACKGROUND_FRAMES: usize = 30 * FRAMES_PER_SECOND as usize;
pub(crate) const BACKGROUND_QUANTILE: f32 = 0.1;

pub const MARGIN_FRAMES: u64 = 6;
const MIN_VOICED_FRAMES: u64 = 2;

pub const DEFAULT_CUT_MS: u32 = 1000;
pub const DEFAULT_PARAGRAPH_MS: u32 = 5000;

pub const MAX_SPAN_FRAMES: u64 = 30 * FRAMES_PER_SECOND;
const QUIET_SEARCH_FRAMES: u64 = 8 * FRAMES_PER_SECOND;
const QUIET_WIDTH_FRAMES: u64 = 4;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Span {
    pub start: u64,
    pub end: u64,
    pub pause: bool,
}

struct Open {
    start: u64,
    last_voiced: u64,
    voiced: u64,
    pause: bool,
}

pub struct Segmenter {
    levels: VecDeque<f32>,
    next: u64,
    free_from: u64,
    open: Option<Open>,
    last_voiced: Option<u64>,
    heard: bool,
    cut: u64,
    paragraph: u64,
}

impl Default for Segmenter {
    fn default() -> Self {
        Segmenter {
            levels: VecDeque::with_capacity(BACKGROUND_FRAMES),
            next: 0,
            free_from: 0,
            open: None,
            last_voiced: None,
            heard: false,
            cut: u64::from(DEFAULT_CUT_MS / FRAME_MS),
            paragraph: u64::from(DEFAULT_PARAGRAPH_MS / FRAME_MS),
        }
    }
}

impl Segmenter {
    pub fn with_lengths(cut_ms: u32, paragraph_ms: u32) -> Segmenter {
        let cut = u64::from(cut_ms / FRAME_MS).max(1);
        let paragraph = u64::from(paragraph_ms / FRAME_MS).max(cut + 1);
        Segmenter { cut, paragraph, ..Segmenter::default() }
    }

    pub fn level_db(samples: &[i16]) -> f32 {
        if samples.is_empty() {
            return f32::NEG_INFINITY;
        }
        let energy: f64 = samples.iter().map(|&s| f64::from(s) * f64::from(s)).sum::<f64>() / samples.len() as f64;
        (10.0 * (energy / (32768.0 * 32768.0)).log10()) as f32
    }

    pub fn push(&mut self, level_db: f32) -> Option<Span> {
        self.keep(level_db);
        let voiced = level_db >= VOICE_FLOOR_DB && level_db >= self.background() + VOICE_ABOVE_BACKGROUND_DB;
        self.advance(voiced)
    }

    pub fn push_judged(&mut self, level_db: f32, voiced: bool) -> Option<Span> {
        self.keep(level_db);
        self.advance(voiced)
    }

    fn keep(&mut self, level_db: f32) {
        if self.levels.len() == BACKGROUND_FRAMES {
            self.levels.pop_front();
        }
        self.levels.push_back(level_db);
    }

    fn advance(&mut self, voiced: bool) -> Option<Span> {
        let frame = self.next;
        self.next += 1;

        let Some(open) = &mut self.open else {
            if voiced {
                let start = frame.saturating_sub(MARGIN_FRAMES).max(self.free_from);
                let pause = self.last_voiced.is_some_and(|last| frame - last > self.paragraph);
                self.open = Some(Open { start, last_voiced: frame, voiced: 1, pause });
            }
            return None;
        };
        if voiced {
            open.last_voiced = frame;
            open.voiced += 1;
            self.heard |= open.voiced >= MIN_VOICED_FRAMES;
        }
        if frame - open.last_voiced >= self.cut {
            return self.close(frame + 1);
        }
        if frame + 1 - open.start >= MAX_SPAN_FRAMES {
            return self.cut_at_quietest(frame);
        }
        None
    }

    pub fn heard_voice(&self) -> bool {
        self.heard
    }

    pub fn holds_voice(&self) -> bool {
        self.open.as_ref().is_some_and(|open| open.voiced >= MIN_VOICED_FRAMES)
    }

    pub fn flush(&mut self) -> Option<Span> {
        self.close(self.next)
    }

    pub fn needed_from(&self) -> u64 {
        match &self.open {
            Some(open) => open.start,
            None => self.next.saturating_sub(MARGIN_FRAMES).max(self.free_from),
        }
    }

    fn close(&mut self, limit: u64) -> Option<Span> {
        let open = self.open.take()?;
        let end = (open.last_voiced + 1 + MARGIN_FRAMES).min(limit);
        self.free_from = end;
        if open.voiced < MIN_VOICED_FRAMES {
            return None;
        }
        self.last_voiced = Some(open.last_voiced);
        Some(Span { start: open.start, end, pause: open.pause })
    }

    fn cut_at_quietest(&mut self, frame: u64) -> Option<Span> {
        let open = self.open.as_ref()?;
        let oldest_kept = self.next - self.levels.len() as u64;
        let search_from = (frame + 1).saturating_sub(QUIET_SEARCH_FRAMES).max(open.start + 1).max(oldest_kept);
        let mut best = (f32::INFINITY, frame + 1 - QUIET_WIDTH_FRAMES);
        let mut first = search_from;
        while first + QUIET_WIDTH_FRAMES <= frame + 1 {
            let energy: f32 = (first..first + QUIET_WIDTH_FRAMES)
                .map(|f| 10f32.powf(self.levels[(f - oldest_kept) as usize] / 10.0))
                .sum();
            if energy <= best.0 {
                best = (energy, first);
            }
            first += 1;
        }
        let cut = best.1 + QUIET_WIDTH_FRAMES / 2;
        let span = Span { start: open.start, end: cut, pause: open.pause };
        let voiced = open.voiced;
        let last_voiced = open.last_voiced.max(cut);
        self.free_from = cut;
        self.open = Some(Open { start: cut, last_voiced, voiced, pause: false });
        Some(span)
    }

    pub fn background(&self) -> f32 {
        let mut sorted: Vec<f32> = self.levels.iter().copied().filter(|l| l.is_finite()).collect();
        if sorted.is_empty() {
            return f32::NEG_INFINITY;
        }
        let index = ((sorted.len() - 1) as f32 * BACKGROUND_QUANTILE) as usize;
        *sorted.select_nth_unstable_by(index, f32::total_cmp).1
    }
}
