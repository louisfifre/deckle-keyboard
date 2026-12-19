use std::fs;
use std::path::{Path, PathBuf};

use dictation_core::dictations;
use dictation_core::transcription::journal_of;

struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("dictation-texts-test-{}-{name}", std::process::id()));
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

fn dictation(dir: &Path, journal: &str) -> PathBuf {
    let sound = dir.join("dictation-2026-12-19T17-00-00.wav");
    fs::write(&sound, [0u8; 44]).unwrap();
    fs::write(journal_of(&sound), journal).unwrap();
    sound
}

#[test]
fn the_saved_text_file_holds_the_whole_text_under_the_name_of_the_sound() {
    let dir = Dir::new("whole");
    let texts = dir.path().join("texts");
    let sound = dictation(dir.path(), "100\tUn.\n200\tpause\tDeux.\n300\tTrois.\n400\n");

    dictations::save_text(&sound, &texts).unwrap();

    let saved = fs::read_to_string(texts.join("dictation-2026-12-19T17-00-00.txt")).unwrap();
    assert_eq!(saved, "Un.\n\nDeux. Trois.");
}

#[test]
fn a_dictation_with_no_text_yet_writes_no_file() {
    let dir = Dir::new("empty");
    let texts = dir.path().join("texts");
    let sound = dictation(dir.path(), "100\t\n");

    dictations::save_text(&sound, &texts).unwrap();

    assert!(!texts.exists());
}

#[test]
fn saving_again_replaces_the_file_with_the_longer_text_and_leaves_no_part_file() {
    let dir = Dir::new("again");
    let texts = dir.path().join("texts");
    let sound = dictation(dir.path(), "100\tUn.\n");
    dictations::save_text(&sound, &texts).unwrap();

    fs::write(journal_of(&sound), "100\tUn.\n200\tDeux.\n").unwrap();
    dictations::save_text(&sound, &texts).unwrap();

    let saved = fs::read_to_string(texts.join("dictation-2026-12-19T17-00-00.txt")).unwrap();
    assert_eq!(saved, "Un. Deux.");
    let names: Vec<_> = fs::read_dir(&texts).unwrap().flatten().map(|e| e.file_name()).collect();
    assert_eq!(names.len(), 1);
}

#[test]
fn clearing_the_dictations_leaves_the_saved_text_file() {
    let dir = Dir::new("clear");
    let texts = dir.path().join("texts");
    let dictations_dir = dir.path().join("dictations");
    fs::create_dir_all(&dictations_dir).unwrap();
    let sound = dictation(&dictations_dir, "100\tUn.\n4800\n");
    dictations::save_text(&sound, &texts).unwrap();

    dictations::clear(&dictations_dir);

    assert!(!sound.exists());
    assert!(texts.join("dictation-2026-12-19T17-00-00.txt").exists());
}
