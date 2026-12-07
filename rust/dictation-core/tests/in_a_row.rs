//! Several dictations in a row, as the user makes them: what the frame shows at each start and
//! stop, what goes once a text is copied, and the voice level shown while they speak. No model
//! is needed: a journal is written as the transcription would write it.

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};

use dictation_core::level::{self, RANGE_DB, SMOOTHING, VoiceLevel};
use dictation_core::transcription::journal_of;
use dictation_core::{Moment, Recording, dictations};

/// A fresh folder per test, removed when the test ends.
struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("dictation-in-a-row-test-{}-{name}", std::process::id()));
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

/// A dictation started at `minute`, its sound closed, its journal as the transcription left it.
fn dictation(dir: &Path, minute: u8, journal: &str) -> PathBuf {
    let at = Moment { year: 2026, month: 12, day: 7, hour: 9, minute, second: 0 };
    let mut recording = Recording::start(dir, at, 48_000).unwrap();
    recording.append(&[0u8; 9600]).unwrap();
    let sound = recording.path().to_path_buf();
    recording.finish().unwrap();
    fs::write(journal_of(&sound), journal).unwrap();
    sound
}

/// What the service does at a stop once the text is whole: the frame's text is what gets
/// copied, then the sounds whose text is whole go.
fn stop_and_copy(dir: &Path) -> String {
    let copied = dictations::text(dir);
    dictations::give_back(dir);
    copied
}

#[test]
fn each_dictation_in_a_row_shows_and_copies_only_its_own_text() {
    let dir = Dir::new("three");

    dictations::clear(dir.path());
    let first = dictation(dir.path(), 0, "100\tUn.\n4800\n");
    assert_eq!(stop_and_copy(dir.path()), "Un.");
    assert!(!first.exists(), "the sound of a copied text goes");
    assert_eq!(dictations::text(dir.path()), "Un.", "the text stays in the frame after the stop");

    dictations::clear(dir.path());
    assert_eq!(dictations::text(dir.path()), "", "the frame empties at the start");
    dictation(dir.path(), 1, "100\tDeux.\n4800\n");
    assert_eq!(stop_and_copy(dir.path()), "Deux.");

    dictations::clear(dir.path());
    let silent = dictation(dir.path(), 2, "4800\n");
    assert_eq!(dictations::text(dir.path()), "", "nothing said gives nothing to copy");
    assert!(dictations::untranscribed(dir.path(), None).is_empty());
    dictations::clear(dir.path());
    assert!(!silent.exists() && !journal_of(&silent).exists(), "a silent dictation leaves nothing behind");
}

#[test]
fn a_dictation_whose_text_is_not_whole_survives_a_start_and_comes_back() {
    let dir = Dir::new("survives");
    let cut = dictation(dir.path(), 0, "100\tUn.\n");
    dictation(dir.path(), 1, "100\tAvant.\n4800\n");

    dictations::clear(dir.path());
    assert!(cut.exists() && journal_of(&cut).exists(), "a text not whole is never lost");
    assert_eq!(dictations::untranscribed(dir.path(), None), vec![cut.clone()]);
    assert_eq!(dictations::text(dir.path()), "Un.", "only the whole text left the frame");

    dictation(dir.path(), 2, "100\tDeux.\n4800\n");
    OpenOptions::new().append(true).open(journal_of(&cut)).unwrap().write_all(b"4800\n").unwrap();
    assert_eq!(stop_and_copy(dir.path()), "Un.\n\nDeux.", "the text that came back is copied with the new one");
    assert!(!cut.exists());
}

#[test]
fn a_text_never_copied_still_leaves_the_frame_at_the_next_start() {
    let dir = Dir::new("never-copied");
    let kept = dictation(dir.path(), 0, "100\tUn.\n4800\n");
    dictations::clear(dir.path());
    assert!(!kept.exists() && !journal_of(&kept).exists());
    assert_eq!(dictations::text(dir.path()), "");
}

// ── The voice level ─────────────────────────────────────────────────────────────────────────

/// A quiet room on a raw microphone, and the first level that counts as voice above it.
const ROOM: f32 = -65.0;
const FIRST_VOICE: f32 = ROOM + 6.0;

#[test]
fn the_level_is_nothing_up_to_the_first_voice_and_full_above_its_window() {
    assert_eq!(level::of_db(f32::NEG_INFINITY, ROOM), 0.0);
    assert_eq!(level::of_db(ROOM, ROOM), 0.0);
    assert_eq!(level::of_db(FIRST_VOICE, ROOM), 0.0);
    assert_eq!(level::of_db(FIRST_VOICE + RANGE_DB, ROOM), 1.0);
    assert_eq!(level::of_db(0.0, ROOM), 1.0);
}

#[test]
fn a_soft_voice_already_shows_well() {
    // The square root lifts the low part of the window.
    let quarter = level::of_db(FIRST_VOICE + RANGE_DB / 4.0, ROOM);
    assert!((quarter - 0.5).abs() < 1e-6, "{quarter}");
}

fn in_a_room() -> VoiceLevel {
    let mut shown = VoiceLevel::default();
    for _ in 0..20 {
        shown.push(ROOM);
    }
    shown
}

#[test]
fn the_level_glides_towards_the_voice_frame_by_frame() {
    let mut shown = in_a_room();
    assert_eq!(shown.value(), 0.0);
    shown.push(0.0);
    assert!((shown.value() - SMOOTHING).abs() < 1e-6);
    let mut last = shown.value();
    for _ in 0..20 {
        shown.push(0.0);
        assert!(shown.value() > last && shown.value() <= 1.0);
        last = shown.value();
    }
    assert!(last > 0.99);
    shown.push(f32::NEG_INFINITY);
    assert!(shown.value() < last);
}

#[test]
fn a_voice_far_below_full_scale_shows_over_a_quiet_room() {
    // A raw microphone has no gain: a voice at arm's length stays near -45 dB.
    let mut shown = in_a_room();
    for _ in 0..10 {
        shown.push(-45.0);
    }
    assert!(shown.value() > 0.8, "{}", shown.value());
}

#[test]
fn a_noisy_place_alone_shows_nothing() {
    let mut shown = VoiceLevel::default();
    for _ in 0..100 {
        shown.push(-35.0);
    }
    assert_eq!(shown.value(), 0.0);
}

fn tone(rate: u32, seconds: f64, amplitude: f64) -> Vec<u8> {
    (0..(f64::from(rate) * seconds) as usize)
        .map(|i| (amplitude * 32767.0 * (i as f64 * 2.0 * std::f64::consts::PI * 220.0 / f64::from(rate)).sin()) as i16)
        .flat_map(i16::to_le_bytes)
        .collect()
}

#[test]
fn a_recording_shows_the_voice_level_while_one_speaks_and_after() {
    let dir = Dir::new("level");
    let at = Moment { year: 2026, month: 12, day: 7, hour: 9, minute: 0, second: 0 };
    let mut recording = Recording::start(dir.path(), at, 48_000).unwrap();
    recording.append(&tone(48_000, 1.0, 0.0)).unwrap();
    assert_eq!(recording.level(), 0.0, "silence shows nothing");
    recording.append(&tone(48_000, 1.0, 0.5)).unwrap();
    assert!(recording.level() > 0.95, "a voice shows: {}", recording.level());
    recording.append(&tone(48_000, 1.0, 0.0)).unwrap();
    assert!(recording.level() < 0.05, "the level falls back once the voice stops: {}", recording.level());
    recording.append(&tone(48_000, 1.0, 0.5)).unwrap();
    assert!(recording.level() > 0.95, "it still follows the voice after the first words: {}", recording.level());
    recording.finish().unwrap();
}
