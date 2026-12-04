use dictation_core::{Moment, Recording, repair, wav};
use std::fs;
use std::path::{Path, PathBuf};

/// A rate other than 16 kHz, so that a test fails if the core falls back on a fixed one.
const RATE: u32 = 48_000;
const SECOND: usize = (RATE * 2) as usize;

/// A fresh folder per test, removed when the test ends (even on failure).
struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("dictation-core-test-{}-{name}", std::process::id()));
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

fn moment() -> Moment {
    Moment { year: 2026, month: 11, day: 30, hour: 16, minute: 21, second: 31 }
}

fn sound(length: usize) -> Vec<u8> {
    (0..length).map(|i| (i % 251) as u8).collect()
}

#[test]
fn a_dictation_never_finished_is_repaired_with_all_its_sound_and_its_rate() {
    let dir = Dir::new("repaired");
    let bytes = sound(3 * SECOND);
    let mut rec = Recording::start(dir.path(), moment(), RATE).unwrap();
    let path = rec.path().to_path_buf();
    rec.append(&bytes).unwrap();
    drop(rec);
    assert!(!wav::is_closed(&path).unwrap());

    repair(dir.path(), None).unwrap();

    let file = fs::read(&path).unwrap();
    assert_eq!(file[..44], wav::header(RATE, bytes.len() as u32));
    assert_eq!(file[44..], bytes[..]);
}

#[test]
fn the_dictation_being_recorded_is_left_as_it_is() {
    let dir = Dir::new("being-recorded");
    let mut rec = Recording::start(dir.path(), moment(), RATE).unwrap();
    rec.append(&sound(3 * SECOND)).unwrap();

    repair(dir.path(), Some(rec.path())).unwrap();

    assert!(!wav::is_closed(rec.path()).unwrap());
}

#[test]
fn repair_leaves_other_files_alone() {
    let dir = Dir::new("other-files");
    let other = dir.path().join("notes.wav");
    fs::write(&other, b"not a dictation").unwrap();

    repair(dir.path(), None).unwrap();

    assert_eq!(fs::read(&other).unwrap(), b"not a dictation");
}

#[test]
fn a_dictation_cut_mid_sample_keeps_every_whole_sample() {
    let dir = Dir::new("mid-sample");
    let mut rec = Recording::start(dir.path(), moment(), RATE).unwrap();
    let path = rec.path().to_path_buf();
    rec.append(&sound(SECOND + 1)).unwrap();
    drop(rec);

    wav::close(&path).unwrap();

    assert_eq!(fs::metadata(&path).unwrap().len(), 44 + SECOND as u64);
    assert!(wav::is_closed(&path).unwrap());
}

#[test]
fn a_finished_dictation_is_closed_with_its_rate_and_length() {
    let dir = Dir::new("finished");
    let mut rec = Recording::start(dir.path(), moment(), RATE).unwrap();
    rec.append(&sound(2 * SECOND)).unwrap();
    let path = rec.path().to_path_buf();
    rec.finish().unwrap();

    let file = fs::read(&path).unwrap();
    assert_eq!(file[..44], wav::header(RATE, 2 * SECOND as u32));
}

#[test]
fn a_second_dictation_in_the_same_second_does_not_overwrite_the_first() {
    let dir = Dir::new("same-second");
    let bytes = sound(1000);
    let mut first = Recording::start(dir.path(), moment(), RATE).unwrap();
    first.append(&bytes).unwrap();

    assert!(Recording::start(dir.path(), moment(), RATE).is_err());

    let file = fs::read(first.path()).unwrap();
    assert_eq!(file[44..], bytes[..]);
}

#[test]
fn a_dictation_is_named_by_its_start() {
    assert_eq!(moment().file_name(), "dictation-2026-11-30T16-21-31.wav");
}

#[test]
fn a_recording_hears_a_voice_only_when_one_speaks() {
    let dir = Dir::new("heard-voice");
    let mut rec = Recording::start(dir.path(), moment(), 16_000).unwrap();
    let mut seed = 1u32;
    let quiet: Vec<u8> = (0..48_000)
        .flat_map(|_| {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (((seed >> 16) % 41) as i16 - 20).to_le_bytes()
        })
        .collect();
    for chunk in quiet.chunks(3200) {
        rec.append(chunk).unwrap();
    }
    assert!(!rec.heard_voice());

    let tone: Vec<u8> = (0..16_000)
        .flat_map(|i| {
            let phase = 2.0 * std::f64::consts::PI * 440.0 * i as f64 / 16_000.0;
            ((8000.0 * phase.sin()) as i16).to_le_bytes()
        })
        .collect();
    for chunk in tone.chunks(3200) {
        rec.append(chunk).unwrap();
    }
    assert!(rec.heard_voice());
    rec.finish().unwrap();
}
