//! Cuts the voice into utterances: spans of speech between two silences, each transcribed on
//! its own while the user goes on speaking. It is not a model: 50 ms at a time, it is told
//! whether the frame is voice, and decides where a span starts and ends. The transcription
//! asks the voice detector (`voice`), so that a span ends when the voice stops, in any noise.
//! Before the model is loaded, the recording has only the level of the sound to tell whether a
//! voice was heard at all, by the rule below.
//!
//! Its first duty is to lose no word, before cutting well. So it leans towards keeping: a frame
//! is voice from a few decibels above the background, each span keeps some sound before its
//! first voiced frame and after its last, and only long stretches with no voice at all are
//! left out. What the model then hears in a span that holds no speech, it does not write.
//!
//! The background is measured, never set: it is the level that a tenth of the last 30 s stay
//! under. Words leave gaps between them, so the background stays under the voice even while
//! the user talks without a pause, and it follows the room, a street or a pocket.

use std::collections::VecDeque;

/// Length of a frame, the unit every decision is made in.
pub const FRAME_MS: u32 = 50;
const FRAMES_PER_SECOND: u64 = 1000 / FRAME_MS as u64;

/// How far above the background a frame is voice.
pub(crate) const VOICE_ABOVE_BACKGROUND_DB: f32 = 6.0;
/// Under this level a frame is never voice, whatever the background: the digital silence a
/// microphone gives when another use holds it.
pub(crate) const VOICE_FLOOR_DB: f32 = -70.0;
/// Frames the background is measured over: the last 30 s.
pub(crate) const BACKGROUND_FRAMES: usize = 30 * FRAMES_PER_SECOND as usize;
/// The share of those frames the background stays above.
pub(crate) const BACKGROUND_QUANTILE: f32 = 0.1;

/// Sound kept before the first voiced frame and after the last one of a span, so that a soft
/// start or end of word below the threshold stays in it.
pub const MARGIN_FRAMES: u64 = 6; // 300 ms
/// A span shorter than this in voiced frames is a click, not a word.
const MIN_VOICED_FRAMES: u64 = 2;

/// The silence that ends a span depends on how long the span already is: a short one waits the
/// user's choice (2 s unless told), so that a hesitation does not split a sentence; past 15 s,
/// the wait shrinks to 0.5 s at 28 s, so that the span ends at the next breath before it reaches
/// the longest one. A shorter wait gives the text sooner and splits more hesitations.
pub const DEFAULT_WAIT_MS: u32 = 2000;
const SHORT_WAIT_FRAMES: u64 = FRAMES_PER_SECOND / 2;
/// The silence after which the next span begins after a pause, whatever the wait.
const PAUSE_FRAMES: u64 = 2 * FRAMES_PER_SECOND;
const SHRINK_FROM_FRAMES: u64 = 15 * FRAMES_PER_SECOND;
const SHRINK_TO_FRAMES: u64 = 28 * FRAMES_PER_SECOND;

/// The longest span: what the speech model takes at once on every engine (30 s). A span that
/// reaches it without a silence is cut at its quietest 200 ms within the last 8 s.
pub const MAX_SPAN_FRAMES: u64 = 30 * FRAMES_PER_SECOND;
const QUIET_SEARCH_FRAMES: u64 = 8 * FRAMES_PER_SECOND;
const QUIET_WIDTH_FRAMES: u64 = 4;

/// A span of the sound to transcribe, in frames from the start of what the segmenter was given:
/// `start` included, `end` excluded. `pause` says the span begins after a pause: at least 2 s
/// without a voice since the span before. A breath that ends a long span is not one.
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

/// Takes the level of each frame in order, and gives back a span each time one ends.
pub struct Segmenter {
    /// Levels of the last frames, newest last, for the background and the quiet cut.
    levels: VecDeque<f32>,
    /// Index of the next frame pushed.
    next: u64,
    /// No span starts before this frame: the end of the last one.
    free_from: u64,
    open: Option<Open>,
    /// The last voiced frame of the last span given back.
    last_voiced: Option<u64>,
    heard: bool,
    /// The silence, in frames, that ends a short span.
    wait: u64,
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
            wait: u64::from(DEFAULT_WAIT_MS / FRAME_MS),
        }
    }
}

impl Segmenter {
    /// A segmenter whose short spans end after `wait_ms` of silence, at least one frame.
    pub fn with_wait(wait_ms: u32) -> Segmenter {
        Segmenter { wait: u64::from(wait_ms / FRAME_MS).max(1), ..Segmenter::default() }
    }

    /// The level of a frame of 16-bit samples, in dB below full scale.
    pub fn level_db(samples: &[i16]) -> f32 {
        if samples.is_empty() {
            return f32::NEG_INFINITY;
        }
        let energy: f64 = samples.iter().map(|&s| f64::from(s) * f64::from(s)).sum::<f64>() / samples.len() as f64;
        (10.0 * (energy / (32768.0 * 32768.0)).log10()) as f32
    }

    /// Takes the next frame's level, which alone says whether the frame is voice; gives back
    /// the span this frame ends, if any.
    pub fn push(&mut self, level_db: f32) -> Option<Span> {
        self.keep(level_db);
        let voiced = level_db >= VOICE_FLOOR_DB && level_db >= self.background() + VOICE_ABOVE_BACKGROUND_DB;
        self.advance(voiced)
    }

    /// Takes the next frame with the word of a voice detector on it: `voiced` says whether the
    /// frame is voice, whatever its level, so that a noise never keeps a span open. The level
    /// still places the cut of a span that reaches the longest length.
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
                let pause = self.last_voiced.is_some_and(|last| frame - last > PAUSE_FRAMES);
                self.open = Some(Open { start, last_voiced: frame, voiced: 1, pause });
            }
            return None;
        };
        if voiced {
            open.last_voiced = frame;
            open.voiced += 1;
            self.heard |= open.voiced >= MIN_VOICED_FRAMES;
        }
        let speech = open.last_voiced + 1 - open.start;
        if frame - open.last_voiced >= wait_for(speech, self.wait) {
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

    /// Whether voice was pushed that no span given back holds yet: words said, not yet sent.
    pub fn holds_voice(&self) -> bool {
        self.open.as_ref().is_some_and(|open| open.voiced >= MIN_VOICED_FRAMES)
    }

    /// Ends the open span with what was pushed so far, at the end of the sound.
    pub fn flush(&mut self) -> Option<Span> {
        self.close(self.next)
    }

    /// The span holding the sound read so far that no span has taken yet, and that a span may
    /// still need: everything before it can be forgotten.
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

    /// The span reached the longest length: it ends in the middle of its quietest 200 ms, and
    /// the rest goes on as a new span.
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
            // <=: on a tie the later place wins, which keeps the first span longer.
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

    fn background(&self) -> f32 {
        let mut sorted: Vec<f32> = self.levels.iter().copied().filter(|l| l.is_finite()).collect();
        if sorted.is_empty() {
            return f32::NEG_INFINITY;
        }
        sorted.sort_by(f32::total_cmp);
        sorted[((sorted.len() - 1) as f32 * BACKGROUND_QUANTILE) as usize]
    }
}

/// The silence, in frames, that ends a span holding `speech` frames up to its last voiced one,
/// when a short span waits `wait` frames.
fn wait_for(speech: u64, wait: u64) -> u64 {
    if speech <= SHRINK_FROM_FRAMES || wait <= SHORT_WAIT_FRAMES {
        return wait;
    }
    if speech >= SHRINK_TO_FRAMES {
        return SHORT_WAIT_FRAMES;
    }
    let done = (speech - SHRINK_FROM_FRAMES) as f64 / (SHRINK_TO_FRAMES - SHRINK_FROM_FRAMES) as f64;
    (wait as f64 - (wait - SHORT_WAIT_FRAMES) as f64 * done).round() as u64
}
