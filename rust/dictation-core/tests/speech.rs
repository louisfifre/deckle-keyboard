//! The whole chain on a real model and a long recording: these tests run only when the machine
//! names them, through three variables, and are skipped otherwise.
//!
//! - `DICTATION_ORT`: ONNX Runtime's library (onnxruntime.dll on Windows);
//! - `DICTATION_MODEL`: the folder holding the model's files (see `parakeet::MODEL_FILES`);
//! - `DICTATION_SPEECH`: a WAV of speech, with beside it the same name in `.txt`, its text.
//!
//! The emulator check builds such a recording from `scripts/fixtures/long-dictation.fr.txt`.

use std::fs;
use std::path::{Path, PathBuf};

use dictation_core::parakeet::{Engine, Model};
use dictation_core::transcription::{Journal, Transcriber, journal_of};

struct Setup {
    model: Model,
    speech: PathBuf,
    reference: String,
    dir: PathBuf,
}

fn setup(name: &str) -> Option<Setup> {
    let (Ok(ort), Ok(model), Ok(speech)) =
        (std::env::var("DICTATION_ORT"), std::env::var("DICTATION_MODEL"), std::env::var("DICTATION_SPEECH"))
    else {
        eprintln!("skipped: DICTATION_ORT, DICTATION_MODEL and DICTATION_SPEECH are not all set");
        return None;
    };
    let dir = std::env::temp_dir().join(format!("dictation-speech-test-{}-{name}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    let copy = dir.join("dictation-2026-12-04T18-00-00.wav");
    fs::copy(&speech, &copy).unwrap();
    let reference = fs::read_to_string(Path::new(&speech).with_extension("txt")).unwrap();
    let model = Model::load(Path::new(&ort), Path::new(&model), false, &dir.join("cache"), 4).unwrap();
    assert_eq!(model.engine(), Engine::Processor);
    Some(Setup { model, speech: copy, reference, dir })
}

impl Drop for Setup {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.dir);
    }
}

/// Lower case, letters and digits only, one word per item.
fn words(text: &str) -> Vec<String> {
    text.to_lowercase()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_string)
        .collect()
}

/// Words of the reference missing from the text, and words wrong or added, by edit distance.
fn compare(reference: &str, text: &str) -> (usize, usize, usize) {
    let (r, t) = (words(reference), words(text));
    // cost[i][j], with the operations behind it: (edits, deletions).
    let mut row: Vec<(usize, usize)> = (0..=t.len()).map(|j| (j, 0)).collect();
    for i in 1..=r.len() {
        let mut next = vec![(i, i); t.len() + 1];
        for j in 1..=t.len() {
            let substitute = (row[j - 1].0 + usize::from(r[i - 1] != t[j - 1]), row[j - 1].1);
            let delete = (row[j].0 + 1, row[j].1 + 1);
            let insert = (next[j - 1].0 + 1, next[j - 1].1);
            next[j] = [substitute, delete, insert].into_iter().min().unwrap();
        }
        row = next;
    }
    let (edits, deletions) = row[t.len()];
    (r.len(), edits, deletions)
}

fn run_to_end(transcriber: &mut Transcriber, model: &mut Model) {
    while !transcriber.step(model, true).unwrap().whole {}
}

#[test]
fn a_long_dictation_comes_out_whole() {
    let Some(mut s) = setup("whole") else { return };
    let mut transcriber = Transcriber::open(&s.speech).unwrap();
    run_to_end(&mut transcriber, &mut s.model);

    let journal = Journal::read(&journal_of(&s.speech)).unwrap();
    let (count, edits, missing) = compare(&s.reference, &journal.text);
    eprintln!("{count} words, {edits} edits ({:.1} %), {missing} missing; {:.1} times real time", 100.0 * edits as f64 / count as f64, s.model.speed());
    eprintln!("{}", journal.text);
    assert!(journal.whole);
    assert!(missing * 100 <= count, "more than 1 % of the words are missing");
    assert!(edits * 100 <= count * 8, "more than 8 % of the words are wrong");
}

#[test]
fn a_dictation_cut_in_the_middle_goes_on_where_its_text_stops() {
    let Some(mut s) = setup("resumed") else { return };
    // The app dies after a few steps: the transcriber is dropped with its text half made.
    let mut first = Transcriber::open(&s.speech).unwrap();
    let mut steps = 0;
    while Journal::read(&journal_of(&s.speech)).unwrap().text.split(' ').count() < 200 {
        first.step(&mut s.model, true).unwrap();
        steps += 1;
    }
    drop(first);
    let half = Journal::read(&journal_of(&s.speech)).unwrap();
    assert!(!half.whole, "the cut came after the end, after {steps} steps");

    let mut second = Transcriber::open(&s.speech).unwrap();
    run_to_end(&mut second, &mut s.model);

    let journal = Journal::read(&journal_of(&s.speech)).unwrap();
    assert!(journal.text.starts_with(&half.text));
    let (count, edits, missing) = compare(&s.reference, &journal.text);
    eprintln!("{count} words, {edits} edits, {missing} missing after the restart");
    assert!(missing * 100 <= count, "more than 1 % of the words are missing");
}

#[test]
fn noise_without_a_voice_is_not_taken_for_speech() {
    let Some(mut s) = setup("noise") else { return };
    let mut seed = 7u32;
    let noise: Vec<f32> = (0..3 * 16_000)
        .map(|_| {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (seed >> 8) as f32 / (1u32 << 24) as f32 * 0.2 - 0.1
        })
        .collect();
    assert!(!s.model.speaks(&noise).unwrap());
    assert_eq!(s.model.transcribe(&noise).unwrap(), "");
}

#[test]
fn a_voice_is_taken_for_speech() {
    let Some(mut s) = setup("voice") else { return };
    let rate = dictation_core::wav::rate(&s.speech).unwrap();
    let samples = dictation_core::wav::read_samples(&s.speech, u64::from(rate), 5 * rate as usize).unwrap();
    let speech = dictation_core::resample::to_model_rate(&samples, rate);
    assert!(s.model.speaks(&speech).unwrap());
}
