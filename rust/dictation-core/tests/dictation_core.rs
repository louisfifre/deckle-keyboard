use std::fs;
use std::path::{Path, PathBuf};
use takes::{Moment, Recording, list, repair, wav};

const SECOND: usize = 32_000;

/// A fresh folder per test, removed when the test ends (even on failure).
struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("takes-test-{}-{name}", std::process::id()));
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

fn moment(day: u8, hour: u8, minute: u8, second: u8) -> Moment {
    Moment { year: 2026, month: 11, day, hour, minute, second }
}

fn sound(length: usize) -> Vec<u8> {
    (0..length).map(|i| (i % 251) as u8).collect()
}

#[test]
fn a_take_never_finished_is_repaired_with_all_its_sound() {
    let dir = Dir::new("repaired");
    let bytes = sound(3 * SECOND);
    let mut rec = Recording::start(dir.path(), moment(30, 16, 21, 31)).unwrap();
    let path = rec.path().to_path_buf();
    rec.append(&bytes).unwrap();
    drop(rec);
    assert!(!wav::is_closed(&path).unwrap());

    repair(dir.path(), None).unwrap();

    assert!(wav::is_closed(&path).unwrap());
    assert_eq!(wav::duration_seconds(&path).unwrap(), 3);
    let file = fs::read(&path).unwrap();
    assert_eq!(file[..44], wav::header(3 * SECOND as u32));
    assert_eq!(file[44..], bytes[..]);
}

#[test]
fn the_take_being_recorded_is_left_as_it_is() {
    let dir = Dir::new("being-recorded");
    let mut rec = Recording::start(dir.path(), moment(30, 16, 21, 31)).unwrap();
    rec.append(&sound(3 * SECOND)).unwrap();

    repair(dir.path(), Some(rec.path())).unwrap();

    assert!(!wav::is_closed(rec.path()).unwrap());
}

#[test]
fn a_take_cut_mid_sample_keeps_every_whole_sample() {
    let dir = Dir::new("mid-sample");
    let mut rec = Recording::start(dir.path(), moment(30, 16, 21, 31)).unwrap();
    let path = rec.path().to_path_buf();
    rec.append(&sound(SECOND + 1)).unwrap();
    drop(rec);

    wav::close(&path).unwrap();

    assert_eq!(fs::metadata(&path).unwrap().len(), 44 + SECOND as u64);
    assert!(wav::is_closed(&path).unwrap());
}

#[test]
fn takes_are_listed_newest_first_with_their_start() {
    let dir = Dir::new("listed");
    let older = moment(29, 23, 59, 59);
    let newer = moment(30, 8, 0, 0);
    Recording::start(dir.path(), older).unwrap();
    Recording::start(dir.path(), newer).unwrap();
    fs::write(dir.path().join("something-else.wav"), b"x").unwrap();

    let starts: Vec<Moment> = list(dir.path()).iter().map(|t| t.start).collect();

    assert_eq!(starts, vec![newer, older]);
}

#[test]
fn a_finished_take_is_closed_and_listed_with_its_length() {
    let dir = Dir::new("finished");
    let mut rec = Recording::start(dir.path(), moment(30, 16, 21, 31)).unwrap();
    rec.append(&sound(2 * SECOND)).unwrap();
    let path = rec.path().to_path_buf();
    rec.finish().unwrap();

    let takes = list(dir.path());

    assert_eq!(takes.len(), 1);
    assert_eq!(takes[0].path, path);
    assert_eq!(takes[0].seconds, 2);
    assert!(wav::is_closed(&path).unwrap());
}

#[test]
fn a_second_take_in_the_same_second_does_not_overwrite_the_first() {
    let dir = Dir::new("same-second");
    let at = moment(30, 16, 21, 31);
    let bytes = sound(1000);
    let mut first = Recording::start(dir.path(), at).unwrap();
    first.append(&bytes).unwrap();

    assert!(Recording::start(dir.path(), at).is_err());

    let file = fs::read(first.path()).unwrap();
    assert_eq!(file[44..], bytes[..]);
}

#[test]
fn a_moment_reads_back_from_its_file_name_and_prints_as_iso() {
    let at = moment(30, 16, 21, 31);

    assert_eq!(at.file_name(), "take-2026-11-30T16-21-31.wav");
    assert_eq!(Moment::from_file_name(&at.file_name()), Some(at));
    assert_eq!(at.to_string(), "2026-11-30T16:21:31");
    assert_eq!(Moment::from_file_name("take-2026-13-30T16-21-31.wav"), None);
    assert_eq!(Moment::from_file_name("notes.wav"), None);
}
