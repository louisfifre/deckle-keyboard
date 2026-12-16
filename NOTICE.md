# Third-party notices

Deckle Keyboard is under the GPL-3.0 (see `LICENSE`). It carries or downloads the following third-party components. This file records where each comes from and under which license; the linked upstream projects carry the authoritative license texts.

## Inside the APK

### Qualcomm AI Engine Direct runtime (QNN)

- Source : `com.qualcomm.qti:qnn-runtime` 2.42.0, on Maven Central, pulled in by ONNX Runtime's QNN build.
- License : Qualcomm AI Hub Model License, https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf. It is not an open-source license: the libraries may be distributed only in object code and as part of an application, unmodified, and may not be reverse engineered.
- Used as : the `libQnn*.so` libraries that let the speech model run on the AI chip and the graphics chip of Qualcomm phones. Qualcomm's own notice and license ship unchanged inside the APK, under `assets/licenses/qualcomm/`.

### ONNX Runtime

- Repository : https://github.com/microsoft/onnxruntime
- License : MIT, Copyright (c) Microsoft Corporation.
- Used as : `com.microsoft.onnxruntime:onnxruntime-android-qnn`, the engine that runs the speech model on the phone.

### Android Jetpack (Compose, Material 3, Activity)

- Repository : https://developer.android.com/jetpack/androidx
- License : Apache-2.0, Copyright The Android Open Source Project.
- Used as : the app's screen.

### Material Icons and Material Symbols

- Repository : https://github.com/google/material-design-icons
- License : Apache-2.0, Copyright Google LLC.
- Used as : the vector drawables of the app's buttons and keys: `backspace` (Icons), `clear_all` (Icons), `content_copy` (Icons), `keyboard_return` (Icons), `info` (Symbols), `keyboard` (Symbols), `mic` (Symbols), `content_paste` (Icons), `pause` (Symbols), `play_arrow` (Symbols), `tune` (Icons), `space_bar` (Icons), `stop` (Symbols), `undo` (Icons).

### Rust crates

- License : that of each crate; the crates and their versions are listed in `rust/Cargo.lock`. The main ones are `ort` (MIT or Apache-2.0), the Rust binding of ONNX Runtime, and `jni` (MIT or Apache-2.0), the bridge between Kotlin and the Rust core.

## Downloaded at first launch, not shipped

The app downloads the speech model through Android's download manager, about 1.3 GB, straight from the sources below. None of these files is in this repository or in the APK.

### Parakeet TDT 0.6B v3

- Original : NVIDIA, https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3, CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/).
- Modified by : moondream (`moondream/parakeet-ultra`), then converted to ONNX and quantized by Olicorne, https://huggingface.co/Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx, CC BY 4.0. The app downloads its files at commit `db1fd7a2d89672e8e52383505f0149076faab6f7`: `vocab.txt`, `nemo128.onnx`, the FP16 encoder and the FP32 decoder.

### Silero VAD

- Repository : https://github.com/snakers4/silero-vad
- License : MIT, Copyright (c) 2020-present Silero Team.
- Used as : `silero_vad.onnx`, version 6.2, which tells voice from silence.
