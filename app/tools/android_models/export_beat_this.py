"""Export beat_this "final0" for the Android app and write the reference its Kotlin is tested against.

Only the network goes into ONNX (input: a log-mel spectrogram chunk (1, frames, 128), output: beat and downbeat
logits (1, frames)); the mel spectrogram, the 1500-frame chunks and the peaks stay in the app's Kotlin
(engine/BeatThis.kt), which follows beat_this's LogMelSpect, split_predict_aggregate and Postprocessor("minimal").
The weights (MIT, as the code) are the desktop's checked checkpoint (analysis.beat_checkpoint). Writes:

- beat_this.onnx: the network, its float weights stored as float16 (half the size; ONNX Runtime widens them once);
- beat_this_check.json: a test signal's log-mel frames and logits from beat_this itself, for the Kotlin test.

Needs onnx besides the app's .venv (as export_htdemucs.py: `pip install --target <dir> onnx`, then `--pylib <dir>`).

    .venv\\Scripts\\python.exe tools\\android_models\\export_beat_this.py --out <dir> --pylib <dir>
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))


def test_signal(rate: int = 22050, seconds: float = 40.0) -> np.ndarray:
    """Clicks at 120 BPM, louder on every fourth, over a quiet chord: the same samples as BeatThisTest's."""
    n = np.arange(int(rate * seconds))
    t = n / rate
    signal = 0.1 * (np.sin(2 * np.pi * 220.0 * t) + np.sin(2 * np.pi * 277.18 * t) + np.sin(2 * np.pi * 329.63 * t))
    since = (n % (rate // 2)) / rate  # seconds since the last beat
    strength = np.where((n // (rate // 2)) % 4 == 0, 1.0, 0.5)
    signal += strength * np.exp(-since * 60) * np.sin(2 * np.pi * 1000.0 * t)
    return signal.astype(np.float32)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--pylib", type=Path)
    args = parser.parse_args()
    if args.pylib:
        sys.path.append(str(args.pylib))
    import onnx
    import torch
    from onnx import numpy_helper
    from beat_this.inference import load_model, split_predict_aggregate
    from beat_this.preprocessing import LogMelSpect

    from audio_stems.analysis import beat_checkpoint

    model = load_model(str(beat_checkpoint()), "cpu")

    class Logits(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.model = model

        def forward(self, spect):
            found = self.model(spect)
            return found["beat"], found["downbeat"]

    args.out.mkdir(parents=True, exist_ok=True)
    full = args.out / "beat_this_fp32.onnx"
    with torch.inference_mode():
        torch.onnx.export(Logits().eval(), (torch.zeros(1, 1500, 128),), str(full), input_names=["spect"],
                          output_names=["beat", "downbeat"], opset_version=17, dynamo=False,
                          dynamic_axes={"spect": {1: "frames"}, "beat": {1: "frames"}, "downbeat": {1: "frames"}})

    # float16 storage: each float initializer becomes a float16 one and a Cast back to float right after it.
    graph = onnx.load(str(full))
    casts = []
    for init in list(graph.graph.initializer):
        if init.data_type != onnx.TensorProto.FLOAT or np.prod(init.dims) < 1024:
            continue
        half = numpy_helper.from_array(numpy_helper.to_array(init).astype(np.float16), init.name + "_fp16")
        graph.graph.initializer.remove(init)
        graph.graph.initializer.append(half)
        casts.append(onnx.helper.make_node("Cast", [half.name], [init.name], to=onnx.TensorProto.FLOAT))
    for cast in reversed(casts):
        graph.graph.node.insert(0, cast)
    onnx.checker.check_model(graph)
    onnx.save(graph, str(args.out / "beat_this.onnx"))
    full.unlink()

    # The reference: beat_this's own mel and logits for the test signal, and ONNX Runtime's for the same mel.
    signal = test_signal()
    with torch.inference_mode():
        spect = LogMelSpect()(torch.from_numpy(signal))
        beat, downbeat = split_predict_aggregate(spect, 1500, 6, "keep_first", model).values()
    import onnxruntime

    session = onnxruntime.InferenceSession(str(args.out / "beat_this.onnx"))
    chunk = spect[:1500].numpy()[None]
    onnx_beat = session.run(["beat"], {"spect": chunk})[0][0]
    with torch.inference_mode():
        torch_beat = model(torch.from_numpy(chunk))["beat"][0].numpy()
    error = float(np.abs(onnx_beat - torch_beat).max())
    print(f"frames {len(spect)}, ONNX against PyTorch (float16 weights): max logit difference {error:.4f}")
    (args.out / "beat_this_check.json").write_text(json.dumps({
        "mel": np.round(spect.numpy(), 5).tolist(),
        "beat": np.round(beat.numpy(), 4).tolist(),
        "downbeat": np.round(downbeat.numpy(), 4).tolist(),
    }))
    return 0 if error < 0.05 else 1


if __name__ == "__main__":
    raise SystemExit(main())
