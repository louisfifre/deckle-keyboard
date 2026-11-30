//! The core of a take, shared by every system: it knows files and bytes, never a platform.
//!
//! A take is a WAV file of 16 kHz, 16-bit, mono sound, named by the moment it started.
//! It is written as the sound comes, so its header cannot know the length yet: `wav::close`
//! writes the real length once the take ends, or later, on a take whose end was never seen.

use std::fmt;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

pub const SAMPLE_RATE: u32 = 16_000;
pub const BYTES_PER_SAMPLE: u32 = 2;
pub const HEADER_SIZE: u64 = 44;

const PREFIX: &str = "take-";
const SUFFIX: &str = ".wav";

/// A local date and time to the second: the moment a take started.
// Field order as written, so derived Ord sorts chronologically.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub struct Moment {
    pub year: u16,
    pub month: u8,
    pub day: u8,
    pub hour: u8,
    pub minute: u8,
    pub second: u8,
}

impl Moment {
    /// "take-2026-11-30T16-21-31.wav"
    pub fn file_name(&self) -> String {
        format!(
            "{PREFIX}{:04}-{:02}-{:02}T{:02}-{:02}-{:02}{SUFFIX}",
            self.year, self.month, self.day, self.hour, self.minute, self.second
        )
    }

    /// The inverse of `file_name`; None for any other name (wrong prefix, suffix, or digits).
    pub fn from_file_name(name: &str) -> Option<Moment> {
        let body = name.strip_prefix(PREFIX)?.strip_suffix(SUFFIX)?;
        // "YYYY-MM-DDTHH-MM-SS": digits only at fixed places, so "+1" or " 1" never pass.
        let b = body.as_bytes();
        if b.len() != 19 {
            return None;
        }
        for (i, c) in b.iter().enumerate() {
            let ok = match i {
                4 | 7 | 13 | 16 => *c == b'-',
                10 => *c == b'T',
                _ => c.is_ascii_digit(),
            };
            if !ok {
                return None;
            }
        }
        let part = |from: usize, to: usize| body[from..to].parse::<u16>().ok();
        let year = part(0, 4)?;
        let month = u8::try_from(part(5, 7)?).ok()?;
        let day = u8::try_from(part(8, 10)?).ok()?;
        let hour = u8::try_from(part(11, 13)?).ok()?;
        let minute = u8::try_from(part(14, 16)?).ok()?;
        let second = u8::try_from(part(17, 19)?).ok()?;
        if !(1..=12).contains(&month)
            || !(1..=31).contains(&day)
            || hour >= 24
            || minute >= 60
            || second >= 60
        {
            return None;
        }
        Some(Moment { year, month, day, hour, minute, second })
    }
}

/// ISO 8601 local form "2026-11-30T16:21:31", which Kotlin's LocalDateTime.parse reads.
impl fmt::Display for Moment {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "{:04}-{:02}-{:02}T{:02}:{:02}:{:02}",
            self.year, self.month, self.day, self.hour, self.minute, self.second
        )
    }
}

/// A take on disk.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Take {
    pub path: PathBuf,
    pub start: Moment,
    pub seconds: u64,
}

/// A take being written. Each append goes straight to the file, unbuffered,
/// so a crash loses at most the packet in flight.
pub struct Recording {
    file: File,
    path: PathBuf,
}

impl Recording {
    /// Creates `dir` if needed, creates the take's file with `create_new`
    /// (never overwrites an existing take), and writes a header with length 0.
    pub fn start(dir: &Path, start: Moment) -> io::Result<Recording> {
        fs::create_dir_all(dir)?;
        let path = dir.join(start.file_name());
        let mut file = OpenOptions::new().write(true).create_new(true).open(&path)?;
        file.write_all(&wav::header(0))?;
        Ok(Recording { file, path })
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Writes the bytes to the file at once (no buffer between the sound and the disk).
    pub fn append(&mut self, sound: &[u8]) -> io::Result<()> {
        self.file.write_all(sound)
    }

    /// Ends the take: writes the real length into the header.
    pub fn finish(self) -> io::Result<()> {
        let Recording { file, path } = self;
        drop(file);
        wav::close(&path)
    }
}

/// Every take in `dir`, newest first. Files whose name is not a take name are ignored.
/// A missing dir gives an empty list.
pub fn list(dir: &Path) -> Vec<Take> {
    let Ok(entries) = fs::read_dir(dir) else {
        return Vec::new();
    };
    let mut takes: Vec<Take> = entries
        .flatten()
        .filter_map(|entry| {
            let start = Moment::from_file_name(entry.file_name().to_str()?)?;
            let path = entry.path();
            let seconds = wav::duration_seconds(&path).unwrap_or(0);
            Some(Take { path, start, seconds })
        })
        .collect();
    takes.sort_by(|a, b| b.start.cmp(&a.start));
    takes
}

/// Closes every take in `dir` the app stopped writing without closing it, all but `recording`.
/// Every take is tried; the first error, if any, is returned at the end.
pub fn repair(dir: &Path, recording: Option<&Path>) -> io::Result<()> {
    let mut first_error = None;
    for take in list(dir) {
        if Some(take.path.as_path()) == recording {
            continue;
        }
        let result = wav::is_closed(&take.path).and_then(|closed| {
            if closed { Ok(()) } else { wav::close(&take.path) }
        });
        if let Err(e) = result {
            first_error.get_or_insert(e);
        }
    }
    first_error.map_or(Ok(()), Err)
}

pub mod wav {
    use super::{BYTES_PER_SAMPLE, HEADER_SIZE, SAMPLE_RATE};
    use std::fs::{self, File, OpenOptions};
    use std::io::{self, Read, Seek, SeekFrom, Write};
    use std::path::Path;

    /// The 44-byte header of 16 kHz, 16-bit, mono PCM holding `data_size` bytes of sound.
    pub fn header(data_size: u32) -> [u8; 44] {
        let mut h = [0u8; 44];
        h[0..4].copy_from_slice(b"RIFF");
        h[4..8].copy_from_slice(&36u32.wrapping_add(data_size).to_le_bytes());
        h[8..12].copy_from_slice(b"WAVE");
        h[12..16].copy_from_slice(b"fmt ");
        h[16..20].copy_from_slice(&16u32.to_le_bytes());
        h[20..22].copy_from_slice(&1u16.to_le_bytes()); // PCM
        h[22..24].copy_from_slice(&1u16.to_le_bytes()); // mono
        h[24..28].copy_from_slice(&SAMPLE_RATE.to_le_bytes());
        h[28..32].copy_from_slice(&(SAMPLE_RATE * BYTES_PER_SAMPLE).to_le_bytes());
        h[32..34].copy_from_slice(&(BYTES_PER_SAMPLE as u16).to_le_bytes());
        h[34..36].copy_from_slice(&16u16.to_le_bytes());
        h[36..40].copy_from_slice(b"data");
        h[40..44].copy_from_slice(&data_size.to_le_bytes());
        h
    }

    /// Writes into the header the length of the sound the file holds. A take cut in the
    /// middle of a sample keeps every whole sample: the file is truncated to an even data size.
    pub fn close(path: &Path) -> io::Result<()> {
        let mut file = OpenOptions::new().read(true).write(true).open(path)?;
        let data_size = file.metadata()?.len().saturating_sub(HEADER_SIZE) & !1;
        file.set_len(HEADER_SIZE + data_size)?;
        file.seek(SeekFrom::Start(0))?;
        // A WAV cannot hold more than 4 GiB: a longer take is closed at the largest size it can say.
        file.write_all(&header(u32::try_from(data_size).unwrap_or(u32::MAX)))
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

    /// Whole seconds of sound, from the file size.
    pub fn duration_seconds(path: &Path) -> io::Result<u64> {
        let length = fs::metadata(path)?.len();
        Ok(length.saturating_sub(HEADER_SIZE) / u64::from(SAMPLE_RATE * BYTES_PER_SAMPLE))
    }
}
