//! What the core does with a dictation's sound before and after the speech model: where it
//! cuts utterances, the rate it hands over, what the journal says, and which files go when the
//! text is given back. No model is needed here.

use std::fs;
use std::path::{Path, PathBuf};

use dictation_core::dictations;
use dictation_core::resample::{MODEL_RATE, to_model_rate};
use dictation_core::segmenter::{MARGIN_FRAMES, MAX_SPAN_FRAMES, Segmenter, Span};
use dictation_core::transcription::{Journal, journal_of};
use dictation_core::{Moment, Recording};

const BACKGROUND: f32 = -65.0;
const VOICE: f32 = -30.0;

/// Pushes `frames` levels and collects the spans, then flushes.
fn spans(levels: impl IntoIterator<Item = f32>) -> Vec<Span> {
    let mut segmenter = Segmenter::default();
    let mut spans: Vec<Span> = levels.into_iter().filter_map(|l| segmenter.push(l)).collect();
    spans.extend(segmenter.flush());
    spans
}

fn seconds(s: f32) -> usize {
    (s * 20.0) as usize
}

/// Speech made of 250 ms words with 100 ms gaps for `speech` s.
fn talk(speech: f32) -> Vec<f32> {
    (0..seconds(speech)).map(|i| if i % 7 < 5 { VOICE } else { BACKGROUND }).collect()
}

fn quiet(duration: f32) -> Vec<f32> {
    vec![BACKGROUND; seconds(duration)]
}

#[test]
fn silence_alone_gives_no_utterance() {
    assert!(spans(quiet(60.0)).is_empty());
}

#[test]
fn a_long_silence_between_two_sentences_ends_an_utterance() {
    let levels = [quiet(5.0), talk(4.0), quiet(10.0), talk(3.0), quiet(5.0)].concat();
    assert_eq!(spans(levels).len(), 2);
}

#[test]
fn a_hesitation_inside_a_sentence_does_not_split_it() {
    let levels = [quiet(5.0), talk(4.0), quiet(0.6), talk(3.0), quiet(5.0)].concat();
    assert_eq!(spans(levels).len(), 1);
}

#[test]
fn every_voiced_frame_lies_in_an_utterance() {
    let levels = [quiet(5.0), talk(2.0), quiet(30.0), talk(70.0), quiet(0.5), talk(1.0), quiet(3.0)].concat();
    let found = spans(levels.iter().copied());
    for (frame, level) in levels.iter().enumerate() {
        if *level == VOICE {
            let frame = frame as u64;
            assert!(
                found.iter().any(|s| s.start <= frame && frame < s.end),
                "frame {frame} is in no utterance: {found:?}"
            );
        }
    }
}

#[test]
fn an_utterance_keeps_some_sound_before_its_first_word_and_after_its_last() {
    let levels = [quiet(5.0), talk(2.0), quiet(5.0)].concat();
    let first = levels.iter().position(|l| *l == VOICE).unwrap() as u64;
    let last = levels.iter().rposition(|l| *l == VOICE).unwrap() as u64;
    assert_eq!(spans(levels), vec![Span { start: first - MARGIN_FRAMES, end: last + 1 + MARGIN_FRAMES, pause: false }]);
}

#[test]
fn the_rest_of_an_utterance_cut_for_its_length_does_not_begin_after_a_pause() {
    let found = spans([quiet(5.0), talk(100.0), quiet(5.0)].concat());
    assert!(found.iter().all(|s| !s.pause), "{found:?}");
}

#[test]
fn an_utterance_after_a_long_silence_begins_after_a_pause() {
    let found = spans([quiet(5.0), talk(4.0), quiet(10.0), talk(3.0), quiet(5.0)].concat());
    assert_eq!((found[0].pause, found[1].pause), (false, true));
}

#[test]
fn a_breath_that_ends_a_long_utterance_is_not_a_pause() {
    // 1 s without a voice ends the utterance, and the sentence goes on: it is no paragraph.
    let found = spans([quiet(5.0), talk(26.0), quiet(1.0), talk(3.0), quiet(5.0)].concat());
    assert_eq!(found.len(), 2, "{found:?}");
    assert!(!found[1].pause);
}

#[test]
fn a_long_silence_after_a_long_utterance_is_a_pause() {
    let found = spans([quiet(5.0), talk(26.0), quiet(6.0), talk(3.0), quiet(5.0)].concat());
    assert_eq!(found.len(), 2, "{found:?}");
    assert!(found[1].pause);
}

#[test]
fn speech_without_a_pause_is_cut_into_utterances_the_model_can_take() {
    let found = spans([quiet(5.0), talk(100.0), quiet(5.0)].concat());
    assert!(found.len() >= 4);
    assert!(found.iter().all(|s| s.end - s.start <= MAX_SPAN_FRAMES), "{found:?}");
    assert!(found.windows(2).all(|w| w[0].end == w[1].start), "the cuts leave a gap: {found:?}");
}

#[test]
fn the_background_follows_a_noisy_place() {
    // A street 25 dB louder than the room: the voice above it still makes one utterance.
    let street = |s| vec![BACKGROUND + 25.0; seconds(s)];
    let loud_talk: Vec<f32> = (0..seconds(4.0)).map(|i| if i % 7 < 5 { VOICE + 15.0 } else { BACKGROUND + 25.0 }).collect();
    assert_eq!(spans([street(40.0), loud_talk, street(10.0)].concat()).len(), 1);
}

#[test]
fn a_voice_detector_decides_what_is_voice_whatever_the_level() {
    // A loud noise the detector hears no voice in, then a soft voice it hears, then the noise again.
    let frames = [vec![(VOICE, false); seconds(10.0)], vec![(BACKGROUND, true); seconds(3.0)], vec![(VOICE, false); seconds(10.0)]].concat();
    let mut segmenter = Segmenter::default();
    let mut found: Vec<Span> = frames.iter().filter_map(|(level, voiced)| segmenter.push_judged(*level, *voiced)).collect();
    found.extend(segmenter.flush());
    let first = seconds(10.0) as u64;
    let last = first + seconds(3.0) as u64 - 1;
    assert_eq!(found, vec![Span { start: first - MARGIN_FRAMES, end: last + 1 + MARGIN_FRAMES, pause: false }]);
}

#[test]
fn the_level_of_a_frame_is_measured_against_full_scale() {
    assert!((Segmenter::level_db(&[i16::MAX; 800]) - 0.0).abs() < 0.01);
    assert!((Segmenter::level_db(&[i16::MAX / 10; 800]) + 20.0).abs() < 0.01);
    assert_eq!(Segmenter::level_db(&[0; 800]), f32::NEG_INFINITY);
}

fn sine(rate: u32, frequency: f64, seconds: f64) -> Vec<i16> {
    (0..(f64::from(rate) * seconds) as usize)
        .map(|n| (16000.0 * (2.0 * std::f64::consts::PI * frequency * n as f64 / f64::from(rate)).sin()) as i16)
        .collect()
}

fn amplitude(samples: &[f32]) -> f32 {
    let middle = &samples[samples.len() / 4..samples.len() * 3 / 4];
    (middle.iter().map(|s| s * s).sum::<f32>() / middle.len() as f32).sqrt() * 2f32.sqrt()
}

#[test]
fn speech_reaches_the_model_at_its_rate_and_level() {
    for rate in [48_000, 44_100, 8_000] {
        let out = to_model_rate(&sine(rate, 1000.0, 1.0), rate);
        assert!((out.len() as i64 - i64::from(MODEL_RATE)).abs() <= 1, "{rate} Hz: {} samples", out.len());
        assert!((amplitude(&out) - 16000.0 / 32768.0).abs() < 0.01, "{rate} Hz: amplitude {}", amplitude(&out));
    }
    let at_model_rate = to_model_rate(&sine(MODEL_RATE, 1000.0, 1.0), MODEL_RATE);
    assert_eq!(at_model_rate.len(), MODEL_RATE as usize);
}

#[test]
fn sound_the_model_rate_cannot_hold_is_removed() {
    let out = to_model_rate(&sine(48_000, 12_000.0, 1.0), 48_000);
    assert!(amplitude(&out) < 0.01, "amplitude {}", amplitude(&out));
}

/// A fresh folder per test, removed when the test ends.
struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("dictation-utterances-test-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&path);
        fs::create_dir_all(&path).unwrap();
        Dir(path)
    }
    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for Dir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn dictation(dir: &Path, minute: u8, journal: &str) -> PathBuf {
    let at = Moment { year: 2026, month: 12, day: 4, hour: 18, minute, second: 0 };
    let mut recording = Recording::start(dir, at, 48_000).unwrap();
    recording.append(&[0u8; 9600]).unwrap();
    let sound = recording.path().to_path_buf();
    recording.finish().unwrap();
    fs::write(journal_of(&sound), journal).unwrap();
    sound
}

#[test]
fn a_journal_gives_the_text_and_how_far_it_goes() {
    let dir = Dir::new("journal");
    let sound = dictation(dir.path(), 0, "48000\tBonjour.\n96000\tÇa va ?\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert_eq!(journal, Journal { text: "Bonjour. Ça va ?".into(), done_until: 96000, whole: false, pause: false });
}

#[test]
fn an_utterance_after_a_pause_starts_a_new_paragraph() {
    let dir = Dir::new("paragraph");
    let sound = dictation(dir.path(), 0, "48000\tUn.\n96000\tpause\tDeux.\n144000\tTrois.\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert_eq!((journal.text.as_str(), journal.pause), ("Un.\n\nDeux. Trois.", false));
}

#[test]
fn a_pause_before_an_utterance_without_text_still_starts_a_paragraph() {
    let dir = Dir::new("empty-after-pause");
    let sound = dictation(dir.path(), 0, "48000\tUn.\n60000\tpause\t\n96000\tDeux.\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert_eq!(journal.text, "Un.\n\nDeux.");
}

#[test]
fn an_old_journal_line_reads_as_without_pause() {
    let dir = Dir::new("old-line");
    let sound = dictation(dir.path(), 0, "48000\tUn.\n96000\tDeux.\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert_eq!(journal.text, "Un. Deux.");
}

#[test]
fn a_journal_line_cut_by_a_crash_is_not_read() {
    let dir = Dir::new("cut-line");
    let sound = dictation(dir.path(), 0, "48000\tBonjour.\n96000\tÇa v");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert_eq!((journal.text.as_str(), journal.done_until), ("Bonjour.", 48000));
}

#[test]
fn a_journal_ending_with_the_sound_s_end_alone_is_whole() {
    let dir = Dir::new("whole");
    let sound = dictation(dir.path(), 0, "48000\tBonjour.\n96000\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert!(journal.whole);
    assert_eq!((journal.text.as_str(), journal.done_until), ("Bonjour.", 96000));
}

#[test]
fn an_utterance_that_gave_no_text_does_not_make_the_text_whole() {
    let dir = Dir::new("empty-utterance");
    let sound = dictation(dir.path(), 0, "48000\tBonjour.\n96000\t\n");
    let journal = Journal::read(&journal_of(&sound)).unwrap();
    assert!(!journal.whole);
    assert_eq!(journal.done_until, 96000);
}

#[test]
fn the_text_shown_holds_every_dictation_kept_oldest_first() {
    let dir = Dir::new("text");
    dictation(dir.path(), 1, "100\tDeux.\n");
    dictation(dir.path(), 0, "100\tUn.\n200\n");
    dictation(dir.path(), 2, "100\n");
    assert_eq!(dictations::text(dir.path()), "Un.\n\nDeux.");
}

#[test]
fn copying_removes_only_the_sounds_whose_text_is_whole() {
    let dir = Dir::new("give-back");
    let whole = dictation(dir.path(), 0, "100\tUn.\n4800\n");
    let half = dictation(dir.path(), 1, "100\tDeux.\n");
    assert_eq!(dictations::give_back(dir.path()), 1);
    assert!(!whole.exists());
    assert!(half.exists());
    assert_eq!(dictations::untranscribed(dir.path(), None), vec![half.clone()]);
    // The texts stay on screen until the next dictation starts; then the whole one goes.
    assert_eq!(dictations::text(dir.path()), "Un.\n\nDeux.");
    dictations::clear(dir.path());
    assert_eq!(dictations::text(dir.path()), "Deux.");
}

#[test]
fn the_dictation_being_recorded_is_not_waiting_for_its_text() {
    let dir = Dir::new("recording");
    let sound = dictation(dir.path(), 0, "");
    assert!(dictations::untranscribed(dir.path(), Some(&sound)).is_empty());
    assert_eq!(dictations::untranscribed(dir.path(), None), vec![sound]);
}

/// Pushes the levels into `segmenter` and collects the spans, then flushes.
fn spans_with(mut segmenter: Segmenter, levels: impl IntoIterator<Item = f32>) -> Vec<Span> {
    let mut spans: Vec<Span> = levels.into_iter().filter_map(|l| segmenter.push(l)).collect();
    spans.extend(segmenter.flush());
    spans
}

#[test]
fn a_longer_cut_keeps_inside_an_utterance_a_silence_the_default_cuts_at() {
    let levels = [quiet(5.0), talk(4.0), quiet(1.5), talk(3.0), quiet(5.0)].concat();
    assert_eq!(spans_with(Segmenter::default(), levels.iter().copied()).len(), 2);
    assert_eq!(spans_with(Segmenter::with_lengths(2000, 5000), levels).len(), 1);
}

#[test]
fn a_silence_shorter_than_the_paragraph_length_does_not_start_a_paragraph() {
    let levels = [quiet(5.0), talk(4.0), quiet(1.0), talk(3.0), quiet(3.0), talk(2.0), quiet(5.0)].concat();
    let found = spans_with(Segmenter::with_lengths(600, 5000), levels);
    assert_eq!(found.iter().map(|s| s.pause).collect::<Vec<_>>(), vec![false, false, false]);
}

#[test]
fn the_cut_silence_is_the_same_however_long_the_utterance() {
    let block = [talk(4.4), quiet(0.6)].concat();
    let levels = [quiet(5.0), block.repeat(5), quiet(2.0)].concat();
    let found = spans_with(Segmenter::with_lengths(1000, 5000), levels);
    assert_eq!(found.len(), 1, "{found:?}");
}

#[test]
fn a_silence_of_the_cut_length_ends_an_utterance() {
    let levels = [quiet(5.0), talk(3.0), quiet(1.0), talk(3.0), quiet(3.0)].concat();
    let found = spans_with(Segmenter::with_lengths(1000, 5000), levels);
    assert_eq!(found.len(), 2, "{found:?}");
    assert!(!found[1].pause);
}

#[test]
fn the_voice_resuming_after_the_paragraph_length_starts_a_paragraph() {
    let after = |silence| {
        let levels = [quiet(5.0), talk(3.0), quiet(silence), talk(3.0), quiet(3.0)].concat();
        spans_with(Segmenter::with_lengths(1000, 5000), levels)
    };
    let long = after(6.0);
    assert_eq!((long.len(), long[1].pause), (2, true));
    let short = after(4.0);
    assert_eq!((short.len(), short[1].pause), (2, false));
}

#[test]
fn the_paragraph_length_is_always_longer_than_the_cut_length() {
    let levels = [quiet(5.0), talk(3.0), quiet(2.0), talk(3.0), quiet(5.0)].concat();
    let found = spans_with(Segmenter::with_lengths(2000, 1000), levels);
    assert_eq!(found.len(), 2, "{found:?}");
    assert!(!found[1].pause);
}

#[test]
fn words_said_are_held_until_their_utterance_ends() {
    let mut segmenter = Segmenter::with_lengths(600, 5000);
    let mut ended = Vec::new();
    for level in [quiet(5.0), talk(2.0)].concat() {
        ended.extend(segmenter.push(level));
    }
    assert!(ended.is_empty() && segmenter.holds_voice());
    for level in quiet(1.0) {
        ended.extend(segmenter.push(level));
    }
    assert_eq!(ended.len(), 1);
    assert!(!segmenter.holds_voice());
}
