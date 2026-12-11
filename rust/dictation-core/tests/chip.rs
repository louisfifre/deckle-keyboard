//! The chips at the model's load, on a machine without them: this test runs only when the
//! machine names ONNX Runtime's library in `DICTATION_ORT` and the model's folder in
//! `DICTATION_MODEL` (see `speech.rs`), and is skipped otherwise.

use std::fs;
use std::path::PathBuf;

use dictation_core::parakeet::{Engine, Model};

struct Setup {
    ort: PathBuf,
    model: PathBuf,
    dir: PathBuf,
}

fn setup(name: &str) -> Option<Setup> {
    let (Ok(ort), Ok(model)) = (std::env::var("DICTATION_ORT"), std::env::var("DICTATION_MODEL")) else {
        eprintln!("skipped: DICTATION_ORT and DICTATION_MODEL are not both set");
        return None;
    };
    let dir = std::env::temp_dir().join(format!("dictation-chip-test-{}-{name}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    Some(Setup { ort: ort.into(), model: model.into(), dir })
}

impl Drop for Setup {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.dir);
    }
}

#[test]
fn a_chip_that_refuses_leaves_the_encoder_on_the_processor_and_no_rewritten_encoder_behind() {
    // This machine has no Qualcomm chip: both chips refuse.
    let Some(s) = setup("refused") else { return };
    let cache = s.dir.join("cache");
    let model = Model::load(&s.ort, &s.model, true, &cache, 4).unwrap();

    assert_eq!(model.engine(), Engine::Processor);
    assert!(model.npu_refusal().is_some_and(|r| r.contains("graphics chip")), "{:?}", model.npu_refusal());
    let left: Vec<_> = fs::read_dir(&cache).unwrap().flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
    assert!(left.iter().all(|name| !name.starts_with("encoder-chip")), "left in the cache: {left:?}");
}
