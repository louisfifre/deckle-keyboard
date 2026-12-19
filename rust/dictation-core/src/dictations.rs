use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use crate::transcription::{Journal, journal_of};
use crate::{PREFIX, wav};

pub fn sounds(dir: &Path) -> Vec<PathBuf> {
    files_ending(dir, ".wav")
}

pub fn untranscribed(dir: &Path, recording: Option<&Path>) -> Vec<PathBuf> {
    sounds(dir)
        .into_iter()
        .filter(|s| Some(s.as_path()) != recording)
        .filter(|s| !Journal::read(&journal_of(s)).is_ok_and(|j| j.whole))
        .collect()
}

pub fn text(dir: &Path) -> String {
    files_ending(dir, ".txt")
        .iter()
        .filter_map(|j| Journal::read(j).ok())
        .map(|j| j.text)
        .filter(|t| !t.is_empty())
        .collect::<Vec<_>>()
        .join("\n\n")
}

pub fn save_text(sound: &Path, dir: &Path) -> io::Result<()> {
    let text = Journal::read(&journal_of(sound))?.text;
    let Some(stem) = sound.file_stem() else { return Ok(()) };
    if text.is_empty() {
        return Ok(());
    }
    fs::create_dir_all(dir)?;
    let mut name = stem.to_os_string();
    name.push(".txt");
    let target = dir.join(&name);
    name.push(".part");
    let part = dir.join(name);
    fs::write(&part, text)?;
    fs::rename(part, target)
}

pub fn give_back(dir: &Path) -> usize {
    let mut removed = 0;
    for sound in sounds(dir) {
        let whole = Journal::read(&journal_of(&sound)).is_ok_and(|j| j.whole);
        if whole && wav::is_closed(&sound).unwrap_or(false) && fs::remove_file(&sound).is_ok() {
            removed += 1;
        }
    }
    removed
}

pub fn clear(dir: &Path) {
    for journal in files_ending(dir, ".txt") {
        if Journal::read(&journal).is_ok_and(|j| j.whole) {
            let sound = journal.with_extension("wav");
            if !sound.exists() || fs::remove_file(&sound).is_ok() {
                let _ = fs::remove_file(journal);
            }
        }
    }
}

fn files_ending(dir: &Path, suffix: &str) -> Vec<PathBuf> {
    let Ok(entries) = fs::read_dir(dir) else { return Vec::new() };
    let mut files: Vec<PathBuf> = entries
        .flatten()
        .filter(|e| e.file_name().to_str().is_some_and(|n| n.starts_with(PREFIX) && n.ends_with(suffix)))
        .map(|e| e.path())
        .collect();
    files.sort();
    files
}
