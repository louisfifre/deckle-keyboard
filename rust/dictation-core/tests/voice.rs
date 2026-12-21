use std::path::Path;

use dictation_core::resample::{MODEL_RATE, to_model_rate};
use dictation_core::segmenter::{FRAME_MS, MARGIN_FRAMES, Segmenter, Span};
use dictation_core::voice::{Listening, Voice};
use dictation_core::wav;

const FRAMES_PER_SECOND: u64 = 1000 / FRAME_MS as u64;

struct Setup {
    voice: Voice,
    speech: Vec<i16>,
    rate: u32,
}

const SPEECH_SECONDS: usize = 20;
// Where Android's raw microphone puts a quiet voice at arm's length: 520 RMS for 94 dB SPL (compatibility requirement 5.11 C-1-5), so -75 dBFS for 55 dB SPL.
const RAW_VOICE_DB: f32 = -75.0;

fn setup() -> Option<Setup> {
    let (Ok(ort), Ok(model), Ok(speech)) =
        (std::env::var("DICTATION_ORT"), std::env::var("DICTATION_MODEL"), std::env::var("DICTATION_SPEECH"))
    else {
        eprintln!("skipped: DICTATION_ORT, DICTATION_MODEL and DICTATION_SPEECH are not all set");
        return None;
    };
    let voice = Voice::load(Path::new(&ort), &Path::new(&model).join("silero_vad.onnx")).unwrap();
    let rate = wav::rate(Path::new(&speech)).unwrap();
    let speech = wav::read_samples(Path::new(&speech), 0, SPEECH_SECONDS * rate as usize).unwrap();
    assert_eq!(speech.len(), SPEECH_SECONDS * rate as usize, "the speech recording is too short");
    Some(Setup { voice, speech, rate })
}

fn changing_noise(samples: usize, rate: u32) -> Vec<i16> {
    let mut seed = 7u32;
    let mut random = move || {
        seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        (seed >> 8) as f32 / (1u32 << 24) as f32
    };
    let mut noise = Vec::with_capacity(samples);
    while noise.len() < samples {
        let amplitude = 32768.0 * 10f32.powf((-55.0 + 30.0 * random()) / 20.0) * 3f32.sqrt();
        let length = ((0.2 + 1.8 * random()) * rate as f32) as usize;
        for _ in 0..length.min(samples - noise.len()) {
            noise.push((amplitude * (2.0 * random() - 1.0)) as i16);
        }
    }
    noise
}

fn mixed(a: &[i16], b: &[i16]) -> Vec<i16> {
    a.iter().zip(b).map(|(a, b)| a.saturating_add(*b)).collect()
}

fn utterances(voice: &mut Voice, samples: &[i16], rate: u32) -> Vec<Span> {
    let frame_samples = (rate * FRAME_MS / 1000) as usize;
    let heard = to_model_rate(samples, rate);
    let mut listening = Listening::default();
    let mut segmenter = Segmenter::default();
    let mut spans = Vec::new();
    for (frame, heard) in samples.chunks_exact(frame_samples).zip(heard.chunks((MODEL_RATE * FRAME_MS / 1000) as usize)) {
        let voiced = voice.hears(&mut listening, heard).unwrap();
        spans.extend(segmenter.push_judged(Segmenter::level_db(frame), voiced));
    }
    spans.extend(segmenter.flush());
    spans
}

fn utterances_by_level(samples: &[i16], rate: u32) -> Vec<Span> {
    let mut segmenter = Segmenter::default();
    let mut spans: Vec<Span> =
        samples.chunks_exact((rate * FRAME_MS / 1000) as usize).filter_map(|f| segmenter.push(Segmenter::level_db(f))).collect();
    spans.extend(segmenter.flush());
    spans
}

#[test]
fn a_noise_that_changes_gives_no_utterance() {
    let Some(mut s) = setup() else { return };
    let noise = changing_noise(60 * s.rate as usize, s.rate);
    eprintln!("by level alone: {:?}", utterances_by_level(&noise, s.rate));
    assert_eq!(utterances(&mut s.voice, &noise, s.rate), vec![]);
}

#[test]
fn a_voice_is_heard() {
    let Some(mut s) = setup() else { return };
    let found = utterances(&mut s.voice, &s.speech, s.rate);
    let kept: u64 = found.iter().map(|u| u.end - u.start).sum();
    eprintln!("{found:?}");
    assert!(kept >= SPEECH_SECONDS as u64 * FRAMES_PER_SECOND / 2, "less than half of the speech is in an utterance: {found:?}");
}

#[test]
fn in_a_noise_that_changes_the_utterances_end_when_the_voice_stops() {
    let Some(mut s) = setup() else { return };
    let noise = changing_noise((SPEECH_SECONDS + 60) * s.rate as usize, s.rate);
    let mut sound = mixed(&s.speech, &noise);
    sound.extend_from_slice(&noise[s.speech.len()..]);

    let quiet = utterances(&mut s.voice, &s.speech, s.rate);
    let found = utterances(&mut s.voice, &sound, s.rate);
    eprintln!("without the noise: {quiet:?}\nin the noise: {found:?}\nby level alone: {:?}", utterances_by_level(&sound, s.rate));
    let (last_quiet, last) = (quiet.last().unwrap().end, found.last().unwrap().end);
    assert!(last <= last_quiet + FRAMES_PER_SECOND, "an utterance goes on {} frames into the noise: {found:?}", last - last_quiet);
    let kept = |spans: &[Span]| spans.iter().map(|u| u.end - u.start).sum::<u64>();
    assert!(kept(&found) * 10 >= kept(&quiet) * 9, "the noise hides the voice: {found:?}");
}

#[test]
fn a_weak_voice_keeps_the_start_of_its_utterances() {
    let Some(mut s) = setup() else { return };
    let weaker = 10f32.powf((RAW_VOICE_DB - Segmenter::level_db(&s.speech)) / 20.0);
    let weak: Vec<i16> = s.speech.iter().map(|&sample| (f32::from(sample) * weaker).round() as i16).collect();

    let strong = utterances(&mut s.voice, &s.speech, s.rate);
    let found = utterances(&mut s.voice, &weak, s.rate);
    eprintln!("strong: {strong:?}\nweak: {found:?}");
    for utterance in &strong {
        let first_word = utterance.start + MARGIN_FRAMES;
        assert!(
            found.iter().any(|u| u.start <= first_word && first_word < u.end),
            "the weak voice loses the start of {utterance:?}: {found:?}"
        );
    }
}
