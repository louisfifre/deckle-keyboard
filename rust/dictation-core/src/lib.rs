//! The sound of a dictation, kept on disk until its text exists: shared by every system, it
//! knows files and bytes, never a platform.
//!
//! A dictation's sound is a WAV file of 16-bit mono sound at the rate the microphone gives,
//! named by the moment the dictation started. It is written as the sound comes, so its header
//! cannot know the length yet: `wav::close` writes the real length once the dictation ends,
//! or later, on a file whose end was never seen.
//!
//! Beside each sound, the core makes its text (`transcription`), utterance by utterance
//! (`segmenter`, on the word of the voice detector, `voice`), with the speech model (`parakeet`) at the rate it takes (`resample`), and
//! says which dictations still need their text and what to show (`dictations`).

pub mod chip_graph;
pub mod dictations;
pub mod events;
pub mod level;
pub mod parakeet;
pub mod resample;
pub mod segmenter;
pub mod transcription;
pub mod voice;

use crate::level::VoiceLevel;
use crate::segmenter::{Segmenter, FRAME_MS};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

pub const BYTES_PER_SAMPLE: u32 = 2;
pub const HEADER_SIZE: u64 = 44;

pub(crate) const PREFIX: &str = "dictation-";
const SUFFIX: &str = ".wav";

/// A local date and time to the second: the moment a dictation started.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Moment {
    pub year: u16,
    pub month: u8,
    pub day: u8,
    pub hour: u8,
    pub minute: u8,
    pub second: u8,
}

impl Moment {
    /// "dictation-2026-11-30T16-21-31.wav"
    pub fn file_name(&self) -> String {
        format!(
            "{PREFIX}{:04}-{:02}-{:02}T{:02}-{:02}-{:02}{SUFFIX}",
            self.year, self.month, self.day, self.hour, self.minute, self.second
        )
    }
}

/// The sound of a dictation being written. Each append goes straight to the file, unbuffered,
/// so a crash loses at most the packet in flight.
pub struct Recording {
    file: File,
    path: PathBuf,
    segmenter: Segmenter,
    level: VoiceLevel,
    frame_samples: usize,
    pending: Vec<i16>,
}

impl Recording {
    /// Creates `dir` if needed, creates the file with `create_new` (never overwrites an
    /// existing one), and writes a header for `sample_rate` with length 0, synced to the disk.
    pub fn start(dir: &Path, start: Moment, sample_rate: u32) -> io::Result<Recording> {
        fs::create_dir_all(dir)?;
        let path = dir.join(start.file_name());
        let mut file = OpenOptions::new().write(true).create_new(true).open(&path)?;
        file.write_all(&wav::header(sample_rate, 0))?;
        // The header carries the rate, without which the sound cannot be read: it reaches the
        // disk before any sound, even if the phone dies a second later.
        file.sync_all()?;
        let frame_samples = (sample_rate * FRAME_MS / 1000) as usize;
        Ok(Recording { file, path, segmenter: Segmenter::default(), level: VoiceLevel::default(), frame_samples, pending: Vec::new() })
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Writes the bytes to the file at once (no buffer between the sound and the disk).
    pub fn append(&mut self, sound: &[u8]) -> io::Result<()> {
        self.file.write_all(sound)?;
        if self.frame_samples > 0 {
            self.pending.extend(sound.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])));
            let whole = self.pending.len() / self.frame_samples * self.frame_samples;
            for frame in self.pending[..whole].chunks_exact(self.frame_samples) {
                let db = Segmenter::level_db(frame);
                self.level.push(db);
                if !self.segmenter.heard_voice() {
                    self.segmenter.push(db);
                }
            }
            self.pending.drain(..whole);
        }
        Ok(())
    }

    pub fn heard_voice(&self) -> bool {
        self.segmenter.heard_voice()
    }

    /// The voice level to show now, from 0 to 1 (see `level`).
    pub fn level(&self) -> f32 {
        self.level.value()
    }

    /// Ends the recording: writes the real length into the header.
    pub fn finish(self) -> io::Result<()> {
        let Recording { file, path, .. } = self;
        drop(file);
        wav::close(&path)
    }
}

/// Closes every dictation's sound in `dir` that the app stopped writing without closing it,
/// all but `recording`. Every file is tried; the first error, if any, is returned at the end.
pub fn repair(dir: &Path, recording: Option<&Path>) -> io::Result<()> {
    let Ok(entries) = fs::read_dir(dir) else {
        return Ok(());
    };
    let mut first_error = None;
    for entry in entries.flatten() {
        let path = entry.path();
        let name = entry.file_name();
        let ours = name.to_str().is_some_and(|n| n.starts_with(PREFIX) && n.ends_with(SUFFIX));
        if !ours || Some(path.as_path()) == recording {
            continue;
        }
        let result = wav::is_closed(&path).and_then(|closed| if closed { Ok(()) } else { wav::close(&path) });
        if let Err(e) = result {
            first_error.get_or_insert(e);
        }
    }
    first_error.map_or(Ok(()), Err)
}

pub mod wav {
    use super::{BYTES_PER_SAMPLE, HEADER_SIZE};
    use std::fs::{File, OpenOptions};
    use std::io::{self, Read, Seek, SeekFrom, Write};
    use std::path::Path;

    /// The 44-byte header of 16-bit mono PCM at `sample_rate`, holding `data_size` bytes of sound.
    pub fn header(sample_rate: u32, data_size: u32) -> [u8; 44] {
        let mut h = [0u8; 44];
        h[0..4].copy_from_slice(b"RIFF");
        h[4..8].copy_from_slice(&36u32.wrapping_add(data_size).to_le_bytes());
        h[8..12].copy_from_slice(b"WAVE");
        h[12..16].copy_from_slice(b"fmt ");
        h[16..20].copy_from_slice(&16u32.to_le_bytes());
        h[20..22].copy_from_slice(&1u16.to_le_bytes()); // PCM
        h[22..24].copy_from_slice(&1u16.to_le_bytes()); // mono
        h[24..28].copy_from_slice(&sample_rate.to_le_bytes());
        h[28..32].copy_from_slice(&(sample_rate * BYTES_PER_SAMPLE).to_le_bytes());
        h[32..34].copy_from_slice(&(BYTES_PER_SAMPLE as u16).to_le_bytes());
        h[34..36].copy_from_slice(&16u16.to_le_bytes());
        h[36..40].copy_from_slice(b"data");
        h[40..44].copy_from_slice(&data_size.to_le_bytes());
        h
    }

    /// Writes into the header the length of the sound the file holds; the rate written at the
    /// start stays. A file cut in the middle of a sample keeps every whole sample: it is
    /// truncated to an even data size.
    pub fn close(path: &Path) -> io::Result<()> {
        let mut file = OpenOptions::new().read(true).write(true).open(path)?;
        let data_size = file.metadata()?.len().saturating_sub(HEADER_SIZE) & !1;
        file.set_len(HEADER_SIZE + data_size)?;
        // A WAV cannot hold more than 4 GiB: a longer file is closed at the largest size it can say.
        let data_size = u32::try_from(data_size).unwrap_or(u32::MAX);
        file.seek(SeekFrom::Start(4))?;
        file.write_all(&36u32.wrapping_add(data_size).to_le_bytes())?;
        file.seek(SeekFrom::Start(40))?;
        file.write_all(&data_size.to_le_bytes())
    }

    /// The rate written in the header.
    pub fn rate(path: &Path) -> io::Result<u32> {
        let mut file = File::open(path)?;
        file.seek(SeekFrom::Start(24))?;
        let mut field = [0u8; 4];
        file.read_exact(&mut field)?;
        Ok(u32::from_le_bytes(field))
    }

    /// The whole samples the file holds now, whatever its header says: a file being written
    /// grows while its header still says 0.
    pub fn sample_count(path: &Path) -> io::Result<u64> {
        Ok(std::fs::metadata(path)?.len().saturating_sub(HEADER_SIZE) / u64::from(BYTES_PER_SAMPLE))
    }

    /// Up to `count` samples from sample `from`; fewer when the file ends before.
    pub fn read_samples(path: &Path, from: u64, count: usize) -> io::Result<Vec<i16>> {
        let mut file = File::open(path)?;
        file.seek(SeekFrom::Start(HEADER_SIZE + from * u64::from(BYTES_PER_SAMPLE)))?;
        let mut bytes = Vec::with_capacity(count * 2);
        file.take((count * 2) as u64).read_to_end(&mut bytes)?;
        Ok(bytes.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect())
    }

    /// Whether the header already carries the length of the sound in the file.
    pub fn is_closed(path: &Path) -> io::Result<bool> {
        let mut file = File::open(path)?;
        let length = file.metadata()?.len();
        if length < HEADER_SIZE {
            return Ok(false);
        }
        file.seek(SeekFrom::Start(40))?;
        let mut field = [0u8; 4];
        file.read_exact(&mut field)?;
        Ok(u64::from(u32::from_le_bytes(field)) == length - HEADER_SIZE)
    }
}
