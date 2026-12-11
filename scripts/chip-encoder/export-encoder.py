#!/usr/bin/env python3
"""Exports the model's encoder from its .nemo file in the shape Qualcomm's converter takes: one
fixed number of mel columns, and the sound's true length as an input. The length is a decimal
number, turned into a whole one inside the graph, so that the chip's inputs are all floats. With
it, the encoder ignores the padding of a sound shorter than the width, as the app's encoder
does; without it, the frames of a 9 s sound padded to 10 s agree with the app's at 0.59 only.

With the app's own encoder as a last argument, prints how the export agrees with it on the
processor, on a sound that fills the width and on two shorter ones.

usage: export-encoder.py <model.nemo> <mel columns> <out dir> [the app's encoder .onnx]
"""
import sys
from pathlib import Path

import numpy as np
import torch
import nemo.collections.asr as nemo_asr

nemo_path, width, out = sys.argv[1], int(sys.argv[2]), Path(sys.argv[3])
out.mkdir(parents=True, exist_ok=True)


class Encoder(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x: torch.Tensor, length: torch.Tensor):
        frames, _ = self.model.encoder(audio_signal=x, length=length.to(torch.int64))
        return frames


with torch.no_grad():
    model = nemo_asr.models.ASRModel.restore_from(nemo_path, map_location="cpu").eval()
    example = (torch.rand(1, 128, width), torch.tensor([float(width - 100)]))
    torch.onnx.export(Encoder(model).eval(), example, str(out / "encoder.onnx"), opset_version=13,
                      input_names=["x", "length"], output_names=["encoder_out"], dynamo=False)
print("exported", out / "encoder.onnx")

if len(sys.argv) > 4:
    import onnxruntime as ort

    def sound(valid):
        """Mel columns that vary like speech's, the same at every run, `valid` of them."""
        seed, mel = 7, np.zeros((128, width), dtype=np.float32)
        for band in range(128):
            for column in range(width):
                seed = (seed * 1664525 + 1013904223) & 0xFFFFFFFF
                if column < valid:
                    mel[band, column] = np.sin(band * 0.1 + column * 0.03) * 1.5 + (seed >> 8) / (1 << 24) - 0.5
        return mel[None]

    def agreement(a, b, frames):
        a, b = a[0].T[:frames].astype(np.float64), b[0].T[:frames].astype(np.float64)
        return float(np.mean([p @ q / (np.linalg.norm(p) * np.linalg.norm(q)) for p, q in zip(a, b)]))

    exported = ort.InferenceSession(str(out / "encoder.onnx"), providers=["CPUExecutionProvider"])
    app = ort.InferenceSession(sys.argv[4], providers=["CPUExecutionProvider"])
    for valid in (width, 901, 400):
        frames = valid
        for _ in range(3):
            frames = (frames - 1) // 2 + 1
        mel = sound(valid)
        ours = exported.run(None, {"x": mel, "length": np.array([valid], dtype=np.float32)})[0]
        theirs = app.run(["outputs"], {"audio_signal": mel, "length": np.array([valid], dtype=np.int64)})[0]
        print(f"{valid} columns of sound, {frames} frames: mean cosine by frame against the app's encoder {agreement(ours, theirs, frames):.6f}")
