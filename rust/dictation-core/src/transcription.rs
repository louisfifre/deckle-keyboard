//! The text of a dictation, made from its sound as the sound is written, utterance by
//! utterance, and kept beside it so that nothing is lost when the app dies.
//!
//! Beside `dictation-<moment>.wav` lies `dictation-<moment>.txt`, the dictation's journal: one
//! line per utterance, `<end>\t<text>`, or `<end>\tpause\t<text>` when the utterance began after
//! a pause, where `<end>` is the sample of the sound where the utterance ends. A line is written
//! whole and synced before the next utterance starts, so the journal always says how far the
//! text goes; after a crash, transcription starts again from there. A last line holding only the sound's last sample, with no tab, says the text is whole.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use crate::parakeet::Model;
use crate::resample::{MODEL_RATE, to_model_rate};
use crate::segmenter::{FRAME_MS, Segmenter, Span};
use crate::voice::Listening;
use crate::wav;

/// The journal of the dictation whose sound is `sound`.
pub fn journal_of(sound: &Path) -> PathBuf {
    sound.with_extension("txt")
}

/// What the journal of a dictation holds.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Journal {
    /// The text so far, utterances joined by a space, or by a paragraph break after a pause.
    pub text: String,
    /// A pause was met since the last text: the next text starts a paragraph.
    pub pause: bool,
    /// The sample of the sound up to which the text is made.
    pub done_until: u64,
    /// Whether the last line marks the text as whole.
    pub whole: bool,
}

impl Journal {
    /// Reads a journal; a missing one is empty. A last line cut by a crash is ignored.
    pub fn read(path: &Path) -> io::Result<Journal> {
        let content = match fs::read(path) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Journal::default()),
            Err(e) => return Err(e),
        };
        let content = String::from_utf8_lossy(&content);
        let mut journal = Journal::default();
        let complete = match content.rfind('\n') {
            Some(i) => &content[..=i],
            None => "",
        };
        for line in complete.lines() {
            let Some((end, text)) = line.split_once('\t') else {
                if let Ok(end) = line.trim().parse::<u64>() {
                    journal.done_until = end;
                    journal.whole = true;
                }
                continue;
            };
            let Ok(end) = end.parse::<u64>() else { continue };
            journal.done_until = end;
            journal.whole = false;
            let (pause, text) = match text.split_once('\t') {
                Some(("pause", text)) => (true, text),
                _ => (false, text),
            };
            journal.pause |= pause;
            if !text.is_empty() {
                if !journal.text.is_empty() {
                    journal.text.push_str(if journal.pause { "\n\n" } else { " " });
                }
                journal.text.push_str(text);
                journal.pause = false;
            }
        }
        Ok(journal)
    }
}

/// What one step of transcription did.
#[derive(Debug, Default)]
pub struct Step {
    /// The text the step added, if any.
    pub text: String,
    /// The text of the whole dictation is made.
    pub whole: bool,
    /// The step found no new sound to read.
    pub idle: bool,
}

/// Makes the text of one dictation, one step at a time, from its sound on disk.
pub struct Transcriber {
    sound: PathBuf,
    journal: File,
    rate: u32,
    frame_samples: u64,
    /// The sample the segmenter's frame 0 is.
    origin: u64,
    /// The next sample to read from the sound.
    read_until: u64,
    /// The samples read and still needed, from `buffer_start`.
    buffer: Vec<i16>,
    buffer_start: u64,
    segmenter: Segmenter,
    /// What the voice detector remembers of the sound read so far.
    listening: Listening,
    /// The voice detector failed during this take: the rest counts as voice, cut only at the longest span.
    deaf: bool,
    whole: bool,
    pause: bool,
}

/// At most this much sound is read per step, so that a long backlog is transcribed a piece at
/// a time and a step always ends soon.
const READ_PER_STEP_SECONDS: u64 = 10;

impl Transcriber {
    /// Opens the dictation whose sound is `sound`, ready to go on where its journal stops.
    pub fn open(sound: &Path) -> io::Result<Transcriber> {
        let rate = wav::rate(sound)?;
        if rate < 1000 {
            return Err(io::Error::new(io::ErrorKind::InvalidData, format!("rate {rate} Hz")));
        }
        let path = journal_of(sound);
        let journal_now = Journal::read(&path)?;
        // A line cut by a crash is removed, so that the next line starts on its own.
        let mut journal = OpenOptions::new().create(true).read(true).append(true).open(&path)?;
        let mut content = Vec::new();
        journal.read_to_end(&mut content)?;
        let keep = content.iter().rposition(|&b| b == b'\n').map_or(0, |i| i + 1);
        if keep < content.len() {
            journal.set_len(keep as u64)?;
            journal.seek(SeekFrom::End(0))?;
        }
        let frame_samples = u64::from(rate) * u64::from(FRAME_MS) / 1000;
        Ok(Transcriber {
            sound: sound.to_path_buf(),
            journal,
            rate,
            frame_samples,
            origin: journal_now.done_until,
            read_until: journal_now.done_until,
            buffer: Vec::new(),
            buffer_start: journal_now.done_until,
            segmenter: Segmenter::default(),
            listening: Listening::default(),
            deaf: false,
            whole: journal_now.whole,
            pause: journal_now.pause,
        })
    }

    pub fn sound(&self) -> &Path {
        &self.sound
    }

    /// Whether the text of the whole dictation is made.
    pub fn whole(&self) -> bool {
        self.whole
    }

    /// Sets the cut and paragraph silences in ms (see `Segmenter::with_lengths`); called before the first step.
    pub fn set_lengths(&mut self, cut_ms: u32, paragraph_ms: u32) {
        self.segmenter = Segmenter::with_lengths(cut_ms, paragraph_ms);
    }

    /// Whether words were heard in the sound read so far that have no text yet.
    pub fn holds_voice(&self) -> bool {
        self.segmenter.holds_voice()
    }

    /// Reads the sound written since the last step, and transcribes each utterance it ends.
    /// `ended` says the sound is complete: its last utterance is then transcribed too, and the
    /// text marked whole.
    pub fn step(&mut self, model: &mut Model, ended: bool) -> Result<Step, String> {
        if self.whole {
            return Ok(Step { whole: true, idle: true, ..Step::default() });
        }
        let available = wav::sample_count(&self.sound).map_err(|e| e.to_string())?;
        let frames_ready = (available.saturating_sub(self.read_until)) / self.frame_samples;
        let frames = frames_ready.min(READ_PER_STEP_SECONDS * 1000 / u64::from(FRAME_MS));
        let mut step = Step { idle: frames == 0, ..Step::default() };

        if frames > 0 {
            let samples = wav::read_samples(&self.sound, self.read_until, (frames * self.frame_samples) as usize)
                .map_err(|e| e.to_string())?;
            self.buffer.extend_from_slice(&samples);
            // The voice detector hears the same frames, at the rate it takes.
            let heard = to_model_rate(&samples, self.rate);
            let heard_frames = heard.chunks((MODEL_RATE * FRAME_MS / 1000) as usize);
            for (frame, heard) in samples.chunks_exact(self.frame_samples as usize).zip(heard_frames) {
                self.read_until += self.frame_samples;
                let voiced = if self.deaf {
                    true
                } else {
                    match model.hears(&mut self.listening, heard) {
                        Ok(voiced) => voiced,
                        Err(_) => {
                            self.deaf = true;
                            true
                        }
                    }
                };
                if let Some(span) = self.segmenter.push_judged(Segmenter::level_db(frame), voiced) {
                    self.transcribe(model, span, &mut step)?;
                }
            }
            self.forget_unneeded();
        }

        let at_end = self.read_until + self.frame_samples > available;
        if ended && at_end {
            if let Some(span) = self.segmenter.flush() {
                self.transcribe(model, span, &mut step)?;
            }
            self.write(&format!("{available}\n"))?;
            self.whole = true;
            step.whole = true;
        }
        Ok(step)
    }

    fn transcribe(&mut self, model: &mut Model, span: Span, step: &mut Step) -> Result<(), String> {
        let start = self.origin + span.start * self.frame_samples;
        let end = self.origin + span.end * self.frame_samples;
        let from = (start - self.buffer_start) as usize;
        let to = ((end - self.buffer_start) as usize).min(self.buffer.len());
        let text = model.transcribe(&to_model_rate(&self.buffer[from..to], self.rate))?;
        // Tabs and line breaks would break the journal's lines.
        let text: String = text.chars().map(|c| if c == '\t' || c == '\n' || c == '\r' { ' ' } else { c }).collect();
        let text = text.trim();
        self.write_line(end, span.pause, text)?;
        self.pause |= span.pause;
        if !text.is_empty() {
            if !step.text.is_empty() {
                step.text.push_str(if self.pause { "\n\n" } else { " " });
            }
            step.text.push_str(text);
            self.pause = false;
        }
        Ok(())
    }

    fn write_line(&mut self, end: u64, pause: bool, text: &str) -> Result<(), String> {
        let mark = if pause { "pause\t" } else { "" };
        self.write(&format!("{end}\t{mark}{text}\n"))
    }

    fn write(&mut self, line: &str) -> Result<(), String> {
        self.journal
            .write_all(line.as_bytes())
            .and_then(|()| self.journal.sync_data())
            .map_err(|e| format!("journal not written: {e}"))
    }

    /// Drops the samples no span can need any more.
    fn forget_unneeded(&mut self) {
        let needed = self.origin + self.segmenter.needed_from() * self.frame_samples;
        if needed > self.buffer_start {
            let drop = ((needed - self.buffer_start) as usize).min(self.buffer.len());
            self.buffer.drain(..drop);
            self.buffer_start += drop as u64;
        }
    }
}
