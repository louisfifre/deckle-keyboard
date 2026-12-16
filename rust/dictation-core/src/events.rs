//! The app's event log: one line per event, kept in two files of at most `LIMIT` bytes each,
//! `events.log` for the newest and `events.1.log` for the ones before; sealed with age before
//! it leaves the phone.

use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::Path;

/// The public key the log is sealed to.
pub const RECIPIENT: &str = "age15hqsqv9d6w3m0clepursw2k29h35mruhedvklm2ujx5g7ywa3p5qks8wtd";
pub const LIMIT: u64 = 1024 * 1024;

const CURRENT: &str = "events.log";
const PREVIOUS: &str = "events.1.log";

/// Appends `line` to the log in `dir`; a line break inside it becomes an indented continuation,
/// so one event stays one entry. A full `events.log` becomes `events.1.log` first.
pub fn append(dir: &Path, line: &str) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    let current = dir.join(CURRENT);
    if fs::metadata(&current).is_ok_and(|m| m.len() >= LIMIT) {
        fs::rename(&current, dir.join(PREVIOUS))?;
    }
    let mut file = OpenOptions::new().create(true).append(true).open(&current)?;
    file.write_all(format!("{}\n", line.replace('\n', "\n  ")).as_bytes())
}

/// The whole log, oldest first.
pub fn read(dir: &Path) -> io::Result<Vec<u8>> {
    let mut all = Vec::new();
    for name in [PREVIOUS, CURRENT] {
        match fs::read(dir.join(name)) {
            Ok(bytes) => all.extend(bytes),
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(e),
        }
    }
    Ok(all)
}

/// `plain` encrypted with age to the X25519 `recipient`, in the binary age format.
#[allow(deprecated)]
pub fn seal(plain: &[u8], recipient: &str) -> io::Result<Vec<u8>> {
    let recipient: age::x25519::Recipient = recipient.parse().map_err(|e: &str| io::Error::new(io::ErrorKind::InvalidInput, e))?;
    age::encrypt(&recipient, plain).map_err(io::Error::other)
}

/// Whether the release `latest` is strictly newer than `current`; both are "X.Y.Z", possibly
/// after "dictation-v" or "v". False when either does not parse.
pub fn newer(latest: &str, current: &str) -> bool {
    match (version(latest), version(current)) {
        (Some(l), Some(c)) => l > c,
        _ => false,
    }
}

fn version(s: &str) -> Option<[u64; 3]> {
    let s = s.trim();
    let s = s.strip_prefix("dictation-v").or_else(|| s.strip_prefix('v')).unwrap_or(s);
    let parts: Vec<u64> = s.split('.').map(|p| p.parse().ok()).collect::<Option<_>>()?;
    parts.try_into().ok()
}
