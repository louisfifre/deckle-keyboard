//! The dictations kept in the app's folder, seen together: which still need their text, the
//! text to show, and what goes once the text is given back.
//!
//! A dictation's sound stays until its text is whole and copied: copying is how the text is
//! given back. Its text stays on screen until the frame is cleared, at the next start by
//! default, so that it can be copied again and again.

use std::fs;
use std::path::{Path, PathBuf};

use crate::transcription::{Journal, journal_of};
use crate::{PREFIX, wav};

/// The sounds of the dictations in `dir`, oldest first (their names carry their start).
pub fn sounds(dir: &Path) -> Vec<PathBuf> {
    files_ending(dir, ".wav")
}

/// The sounds whose text is not whole yet, oldest first, all but the one being recorded.
pub fn untranscribed(dir: &Path, recording: Option<&Path>) -> Vec<PathBuf> {
    sounds(dir)
        .into_iter()
        .filter(|s| Some(s.as_path()) != recording)
        .filter(|s| !Journal::read(&journal_of(s)).is_ok_and(|j| j.whole))
        .collect()
}

/// The text of every dictation kept, oldest first, one paragraph each; the empty ones left out.
pub fn text(dir: &Path) -> String {
    files_ending(dir, ".txt")
        .iter()
        .filter_map(|j| Journal::read(j).ok())
        .map(|j| j.text)
        .filter(|t| !t.is_empty())
        .collect::<Vec<_>>()
        .join("\n\n")
}

/// The text was copied: the sound of each dictation whose text is whole goes. Gives back how
/// many sounds went.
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

/// The frame empties, at the start of a dictation or on the user's word: every dictation whose
/// text is whole leaves, its sound and its text. One whose text is not whole yet stays, so that
/// nothing said is lost: its text comes back into the frame once it is made.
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
