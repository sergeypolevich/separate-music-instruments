"""Export the Song sections models for the phones and write the reference their Kotlin is tested against.

The desktop averages the eight All-In-One models (audio_stems/sections.py); a phone runs two, folds 4 and 6, the
pair that agreed best with the eight on the user's ten trial songs (93 % of boundaries, 96 % of labels; one model:
89 % and 92 %, docs/SONG_SECTIONS.md). Only the network goes into ONNX (input: four stems' spectrograms (4, frames, 81),
output: (frames, 13) logits; the frame count is free, and the padding inside follows it as in PyTorch); the
spectrogram and the boundaries stay in the app's Kotlin (engine/AllInOne.kt), which follows sections.py. Writes:

- sections_4.onnx, sections_6.onnx: the networks (float32, 5 MB each);
- sections_check.json: a test signal's spectrogram, the two models' mean logits and its sections, and made-up
  probabilities with parts in them and their sections, for the Kotlin test.

The weights come from Hugging Face, checked against sections.WEIGHTS (in --weights, by default torch hub's folder,
the desktop's). Needs onnx and onnxscript besides the app's .venv (`pip install --target <dir> onnx onnxscript`, then
`--pylib <dir>`).

    .venv\\Scripts\\python.exe tools\\android_models\\export_sections.py --out <dir> --pylib <dir>
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

FOLDS = (4, 6)


def stems(seconds: float = 60.0) -> np.ndarray:
    """Bass, drums, other and vocals made of export_htdemucs.test_signal, as AllInOneTest makes them."""
    from export_htdemucs import test_signal

    left, right = test_signal(seconds)
    return np.stack([left, right, 0.5 * left, 0.3 * right]).astype(np.float32)


def made_up(frames: int = 12000) -> tuple[np.ndarray, np.ndarray]:
    """Boundary and label probabilities with a part every 10-20 s, for the boundaries' and labels' code."""
    rng = np.random.default_rng(0)
    boundary = 0.05 + 0.03 * rng.random(frames)
    labels = rng.random((frames, 10))
    at = 0
    while at < frames:
        width = int(rng.integers(1000, 2000))
        boundary += rng.uniform(0.2, 0.9) * np.exp(-0.5 * ((np.arange(frames) - at) / 15) ** 2)
        labels[at:at + width, rng.integers(0, 10)] += 2
        at += width
    labels /= labels.sum(1, keepdims=True)
    return np.round(boundary, 4), np.round(labels, 4)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--pylib", type=Path)
    parser.add_argument("--weights", type=Path)
    args = parser.parse_args()
    if args.pylib:
        sys.path.append(str(args.pylib))
    import onnxruntime
    import torch

    from audio_stems import sections

    folder = args.weights or Path(torch.hub.get_dir()) / "checkpoints"
    paths = [path for path in sections.checkpoints(folder) if any(f"fold{fold}-" in path.name for fold in FOLDS)]
    args.out.mkdir(parents=True, exist_ok=True)
    frames = torch.export.Dim("frames", min=200, max=66000)  # 2 s to 11 minutes
    worst = 0.0
    for fold, path in zip(FOLDS, paths):
        model = sections.load(path)
        target = args.out / f"sections_{fold}.onnx"
        torch.onnx.export(model, (torch.zeros(4, 3000, 81),), str(target), input_names=["spect"], output_names=["logits"],
                          dynamo=True, dynamic_shapes={"x": {1: frames}}, opset_version=18, external_data=False)
        session = onnxruntime.InferenceSession(str(target))
        for n in (1500, 20000):  # under and over the deepest layer's 2 x 5 x 1024 frames, padded or not
            x = torch.rand(4, n, 81) * 3
            with torch.inference_mode():
                worst = max(worst, float(np.abs(session.run(None, {"spect": x.numpy()})[0] - model(x).numpy()).max()))
    print(f"ONNX against PyTorch: max logit difference {worst:.2e}")

    signal = stems()
    spect = np.stack([sections.spectrogram(s) for s in signal])
    logits = np.mean([onnxruntime.InferenceSession(str(args.out / f"sections_{fold}.onnx")).run(None, {"spect": spect})[0]
                      for fold in FOLDS], 0)
    found = sections.sections(1 / (1 + np.exp(-logits[:, 2])), torch.from_numpy(logits[:, 3:]).softmax(1).numpy())
    boundary, labels = made_up()
    (args.out / "sections_check.json").write_text(json.dumps({
        "boundary": boundary.tolist(), "labels": labels.tolist(), "parts": sections.sections(boundary, labels),
        "spectrogram": np.round(spect[0, :1000], 5).tolist(),
        "logits": np.round(logits, 5).tolist(),
        "sections": found,
    }))
    print(f"{len(spect[0])} frames, {len(found)} sections")
    return 0 if worst < 1e-3 else 1


if __name__ == "__main__":
    raise SystemExit(main())
