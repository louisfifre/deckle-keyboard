use dictation_core::events::{self, LIMIT, RECIPIENT};
use std::fs;
use std::path::{Path, PathBuf};

/// A fresh folder per test, removed when the test ends (even on failure).
struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Dir {
        let path = std::env::temp_dir().join(format!("dictation-core-events-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&path);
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

fn text(dir: &Path) -> String {
    String::from_utf8(events::read(dir).unwrap()).unwrap()
}

#[test]
fn the_lines_come_back_in_order() {
    let dir = Dir::new("order");
    assert!(events::read(dir.path()).unwrap().is_empty());
    events::append(dir.path(), "first").unwrap();
    events::append(dir.path(), "second").unwrap();
    assert_eq!(text(dir.path()), "first\nsecond\n");
}

#[test]
fn past_the_limit_the_log_rotates_and_the_oldest_lines_go() {
    let dir = Dir::new("rotation");
    let filler = "x".repeat(1000);
    let count = 3 * LIMIT / 1000;
    for i in 0..count {
        events::append(dir.path(), &format!("{i:08} {filler}")).unwrap();
    }
    let all = text(dir.path());
    let lines: Vec<&str> = all.lines().collect();
    assert!(all.len() as u64 <= 2 * LIMIT + 1010);
    assert!(lines.last().unwrap().starts_with(&format!("{:08} ", count - 1)));
    assert!(!lines.first().unwrap().starts_with("00000000 "));
    let numbers: Vec<u64> = lines.iter().map(|l| l[..8].parse().unwrap()).collect();
    assert!(numbers.windows(2).all(|w| w[1] == w[0] + 1));
}

#[test]
fn a_multi_line_event_is_one_entry_with_indented_continuation() {
    let dir = Dir::new("multi");
    events::append(dir.path(), "crash\nat one\nat two").unwrap();
    events::append(dir.path(), "next").unwrap();
    assert_eq!(text(dir.path()), "crash\n  at one\n  at two\nnext\n");
}

#[test]
#[allow(deprecated)]
fn a_sealed_log_opens_with_its_identity_only() {
    let identity = age::x25519::Identity::generate();
    let plain = b"header\nline one\nline two\n";
    let sealed = events::seal(plain, &identity.to_public().to_string()).unwrap();
    assert!(sealed.starts_with(b"age-encryption.org/v1\n"));
    assert_eq!(age::decrypt(&identity, &sealed).unwrap(), plain);
    assert!(age::decrypt(&age::x25519::Identity::generate(), &sealed).is_err());
}

#[test]
fn the_kept_recipient_parses_and_a_bad_one_is_an_error() {
    assert!(events::seal(b"plain", RECIPIENT).is_ok());
    assert!(events::seal(b"plain", "age1nothing").is_err());
}

#[test]
fn a_release_is_newer_only_when_its_version_is_greater() {
    assert!(events::newer("dictation-v0.16.0", "0.15.1"));
    assert!(events::newer("v1.0.0", "0.99.99"));
    assert!(!events::newer("0.15.1", "dictation-v0.15.1"));
    assert!(!events::newer("0.9.0", "0.10.0"));
    assert!(!events::newer("garbage", "0.1.0"));
    assert!(!events::newer("0.16.0", "garbage"));
    assert!(!events::newer("0.16", "0.15.1"));
}
