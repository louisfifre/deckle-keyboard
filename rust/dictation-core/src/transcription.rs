
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use crate::parakeet::Model;
use crate::resample::{MODEL_RATE, to_model_rate};
use crate::segmenter::{FRAME_MS, Segmenter, Span};
use crate::voice::Listening;
use crate::wav;

pub fn journal_of(sound: &Path) -> PathBuf {
    sound.with_extension("txt")
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct Journal {
    pub text: String,
    pub pause: bool,
    pub done_until: u64,
    pub whole: bool,
}

impl Journal {
    pub fn read(path: &Path) -> io::Result<Journal> {
        let content = match fs::read(path) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Journal::default()),
            Err(e) => return Err(e),
        };
        Ok(Journal::parse(&content))
    }

    fn parse(content: &[u8]) -> Journal {
        let content = String::from_utf8_lossy(content);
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
        journal
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Heard {
    pub voice_db: f32,
    pub peak_db: f32,
    pub background_db: f32,
}

pub struct Transcriber {
    sound: PathBuf,
    journal: File,
    rate: u32,
    frame_samples: u64,
    origin: u64,
    read_until: u64,
    buffer: Vec<i16>,
    buffer_start: u64,
    segmenter: Segmenter,
    listening: Listening,
    deaf: bool,
    whole: bool,
    pause: bool,
    heard: Option<Heard>,
}

const READ_PER_STEP_SECONDS: u64 = 10;

impl Transcriber {
    pub fn open(sound: &Path) -> io::Result<Transcriber> {
        let rate = wav::rate(sound)?;
        if rate < 1000 {
            return Err(io::Error::new(io::ErrorKind::InvalidData, format!("rate {rate} Hz")));
        }
        let path = journal_of(sound);
        let mut journal = OpenOptions::new().create(true).read(true).append(true).open(&path)?;
        let mut content = Vec::new();
        journal.read_to_end(&mut content)?;
        let journal_now = Journal::parse(&content);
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
            heard: None,
        })
    }

    pub fn whole(&self) -> bool {
        self.whole
    }

    pub fn set_lengths(&mut self, cut_ms: u32, paragraph_ms: u32) {
        self.segmenter = Segmenter::with_lengths(cut_ms, paragraph_ms);
    }

    pub fn holds_voice(&self) -> bool {
        self.segmenter.holds_voice()
    }

    pub fn heard(&self) -> Option<Heard> {
        self.heard
    }

    pub fn step(&mut self, model: &mut Model, ended: bool) -> Result<String, String> {
        if self.whole {
            return Ok(String::new());
        }
        let available = wav::sample_count(&self.sound).map_err(|e| e.to_string())?;
        let frames_ready = (available.saturating_sub(self.read_until)) / self.frame_samples;
        let frames = frames_ready.min(READ_PER_STEP_SECONDS * 1000 / u64::from(FRAME_MS));
        let mut text = String::new();

        if frames > 0 {
            let samples = wav::read_samples(&self.sound, self.read_until, (frames * self.frame_samples) as usize)
                .map_err(|e| e.to_string())?;
            self.buffer.extend_from_slice(&samples);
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
                    self.transcribe(model, span, &mut text)?;
                }
            }
            self.forget_unneeded();
        }

        let at_end = self.read_until + self.frame_samples > available;
        if ended && at_end {
            if let Some(span) = self.segmenter.flush() {
                self.transcribe(model, span, &mut text)?;
            }
            self.write(&format!("{available}\n"))?;
            self.whole = true;
        }
        Ok(text)
    }

    fn transcribe(&mut self, model: &mut Model, span: Span, out: &mut String) -> Result<(), String> {
        let start = self.origin + span.start * self.frame_samples;
        let end = self.origin + span.end * self.frame_samples;
        let from = (start - self.buffer_start) as usize;
        let to = ((end - self.buffer_start) as usize).min(self.buffer.len());
        let sound = &self.buffer[from..to];
        let peak = sound.iter().map(|s| s.unsigned_abs()).max().unwrap_or(0);
        self.heard = Some(Heard {
            voice_db: Segmenter::level_db(sound),
            peak_db: 20.0 * (f32::from(peak) / 32768.0).log10(),
            background_db: self.segmenter.background(),
        });
        let text = model.transcribe(&to_model_rate(sound, self.rate))?;
        let text: String = text.chars().map(|c| if c == '\t' || c == '\n' || c == '\r' { ' ' } else { c }).collect();
        let text = text.trim();
        self.write_line(end, span.pause, text)?;
        self.pause |= span.pause;
        if !text.is_empty() {
            if !out.is_empty() {
                out.push_str(if self.pause { "\n\n" } else { " " });
            }
            out.push_str(text);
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

    fn forget_unneeded(&mut self) {
        let needed = self.origin + self.segmenter.needed_from() * self.frame_samples;
        if needed > self.buffer_start {
            let drop = ((needed - self.buffer_start) as usize).min(self.buffer.len());
            self.buffer.drain(..drop);
            self.buffer_start += drop as u64;
        }
    }
}
