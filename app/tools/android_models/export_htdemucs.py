"""Export htdemucs for the Android app and check it against PyTorch (docs/ANDROID.md, stage 0).

Only the network goes into ONNX: the STFT and its inverse stay outside, in the app's code, because as ONNX
constants they weigh 139 MB and as convolutions they are much slower than an FFT. The numpy functions below are
the reference the app's Kotlin follows (same padding, window, normalisation and chunk weights as Demucs).

Needs, besides the app's .venv (torch, demucs): onnx, onnxscript and demucs-onnx (MIT; its three tracing patches
are reused), installed apart, e.g. `pip install --target <dir> onnx onnxscript` and `pip install --no-deps
--target <dir> demucs-onnx`, then `--pylib <dir>`. Downloads the htdemucs weights through Demucs on first use.

    .venv\\Scripts\\python.exe tools\\android_models\\export_htdemucs.py --out <dir> --pylib <dir>
"""
from __future__ import annotations

import argparse
import json
import sys
import time
import types
from pathlib import Path

import numpy as np

RATE = 44100
SEGMENT = 343980  # 7.8 s, the length the model was trained on
NFFT, HOP = 4096, 1024
FRAMES = -(-SEGMENT // HOP)  # 336
OVERLAP = 0.25


# ---- the reference for the app: numpy only ----

def _window() -> np.ndarray:
    return (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float64)  # periodic Hann


def spec(mix: np.ndarray) -> np.ndarray:
    """(2, SEGMENT) -> (4, 2048, FRAMES): HTDemucs._spec and _magnitude (cac), torch.stft(normalized, center)."""
    pad = HOP // 2 * 3
    x = np.pad(mix, ((0, 0), (pad, pad + FRAMES * HOP - mix.shape[-1])), mode="reflect")
    x = np.pad(x, ((0, 0), (NFFT // 2, NFFT // 2)), mode="reflect")  # stft's own centring
    count = 1 + (x.shape[-1] - NFFT) // HOP
    frames = np.stack([x[:, i * HOP:i * HOP + NFFT] for i in range(count)], axis=1) * _window()
    z = np.fft.rfft(frames, axis=-1) / np.sqrt(NFFT)  # (2, count, 2049)
    z = z[:, 2:2 + FRAMES, :-1].transpose(0, 2, 1)  # drop the top bin, keep FRAMES frames -> (2, 2048, FRAMES)
    return np.stack([z.real, z.imag], axis=1).reshape(4, NFFT // 2, FRAMES).astype(np.float32)


def ispec(m: np.ndarray, length: int = SEGMENT) -> np.ndarray:
    """(S, 4, 2048, FRAMES) -> (S, 2, length): HTDemucs._mask (cac) and _ispec, torch.istft(normalized, center)."""
    sources = m.shape[0]
    z = m.reshape(sources, 2, 2, NFFT // 2, FRAMES).astype(np.float64)
    z = z[:, :, 0] + 1j * z[:, :, 1]  # (S, 2, 2048, FRAMES)
    z = np.pad(z, ((0, 0), (0, 0), (0, 1), (2, 2)))  # the top bin back, two frames each side
    frames = np.fft.irfft(z.transpose(0, 1, 3, 2), n=NFFT, axis=-1) * np.sqrt(NFFT) * _window()
    count = frames.shape[2]
    pad = HOP // 2 * 3
    le = HOP * -(-length // HOP) + 2 * pad
    total = NFFT + HOP * (count - 1)
    out = np.zeros((sources, 2, total))
    norm = np.zeros(total)
    for i in range(count):
        out[:, :, i * HOP:i * HOP + NFFT] += frames[:, :, i]
        norm[i * HOP:i * HOP + NFFT] += _window() ** 2
    out = out[:, :, NFFT // 2:NFFT // 2 + le] / norm[NFFT // 2:NFFT // 2 + le]
    return out[:, :, pad:pad + length].astype(np.float32)


def separate(mix: np.ndarray, core) -> np.ndarray:
    """(2, n) -> (4, 2, n), as `demucs` separates with shifts 0: the song normalised, chunks of SEGMENT every
    0.75 SEGMENT joined with triangular weights, a short chunk centred in real neighbouring audio.
    `core(spec, segment) -> (spec_out, wave_out)` runs the network on one segment."""
    ref = mix.mean(0)
    mean, std = ref.mean(), ref.std(ddof=1)  # torch's std, as `demucs` normalises
    mix = (mix - mean) / std
    n = mix.shape[-1]
    stride = int((1 - OVERLAP) * SEGMENT)
    half = SEGMENT // 2
    weight = np.concatenate([np.arange(1, half + 1), np.arange(SEGMENT - half, 0, -1)]).astype(np.float32)
    weight /= weight.max()
    out = np.zeros((4, 2, n), np.float32)
    total = np.zeros(n, np.float32)
    for offset in range(0, n, stride):
        length = min(SEGMENT, n - offset)
        start = offset - (SEGMENT - length) // 2  # TensorChunk.padded: centred, real audio where there is some
        piece = np.zeros((2, SEGMENT), np.float32)
        lo, hi = max(start, 0), min(start + SEGMENT, n)
        piece[:, lo - start:hi - start] = mix[:, lo:hi]
        spec_out, wave_out = core(spec(piece)[None], piece[None])
        y = ispec(spec_out[0]) + wave_out[0]
        trim = (SEGMENT - length) // 2  # center_trim
        y = y[..., trim:trim + length]
        out[..., offset:offset + length] += weight[:length] * y
        total[offset:offset + length] += weight[:length]
    return out / total * std + mean


def test_signal(seconds: float) -> np.ndarray:
    """A deterministic stereo signal the Kotlin tests build too (in float64, then float32): tones, a drum-like
    pulse and a quiet sweep."""
    t = np.arange(int(seconds * RATE)) / RATE
    tones = 0.3 * np.sin(2 * np.pi * 110 * t) + 0.2 * np.sin(2 * np.pi * 440 * t) + 0.1 * np.sin(2 * np.pi * 1320 * t)
    pulse = 0.5 * np.exp(-30 * (t % 0.5)) * np.sin(2 * np.pi * 60 * t)
    sweep = 0.05 * np.sin(2 * np.pi * (200 * t + 300 * t * t))
    return np.stack([tones + pulse + sweep, 0.8 * tones + pulse - sweep]).astype(np.float32)


# ---- export and checks: torch, demucs, onnx ----

def _attention_by_head(self, query, key, value, *args, **kwargs):
    """nn.MultiheadAttention.forward without the fused kernel ONNX lacks, one head at a time: all eight heads'
    2688x2688 weights at once take 220 MB per tensor, and a 4 GB phone kills the app."""
    import torch
    import torch.nn.functional as F

    assert self._qkv_same_embed_dim and self.in_proj_bias is not None
    if self.batch_first:
        query, key, value = (x.transpose(0, 1) for x in (query, key, value))
    width = self.embed_dim // self.num_heads
    w_q, w_k, w_v = self.in_proj_weight.chunk(3)
    b_q, b_k, b_v = self.in_proj_bias.chunk(3)
    q = (F.linear(query, w_q, b_q) * width ** -0.5).transpose(0, 1)  # (batch, time, embed)
    k = F.linear(key, w_k, b_k).transpose(0, 1)
    v = F.linear(value, w_v, b_v).transpose(0, 1)
    heads = []
    for h in range(self.num_heads):
        part = slice(h * width, (h + 1) * width)
        weights = torch.softmax(q[..., part] @ k[..., part].transpose(1, 2), dim=-1)
        heads.append(weights @ v[..., part])
    out = self.out_proj(torch.cat(heads, dim=-1))
    return (out if self.batch_first else out.transpose(0, 1)), None


def _load_model():
    import torch
    from demucs.pretrained import get_model
    from demucs_onnx.export.pos_embed import disable_random_pos_shift
    from demucs_onnx.export.segment import coerce_segment_to_float

    bag = get_model("htdemucs")
    model = bag.models[0].eval()
    coerce_segment_to_float(model)
    disable_random_pos_shift(model)
    for module in model.modules():
        if isinstance(module, torch.nn.MultiheadAttention):
            module.forward = types.MethodType(_attention_by_head, module)
    return bag, model


class _Core:
    """The network between the spectrogram and its inverse: HTDemucs.forward with _spec, _magnitude, _mask and
    _ispec swapped, so the exporter traces the unchanged forward and nothing of the STFT."""

    def __new__(cls, model):
        import torch

        class Core(torch.nn.Module):
            def __init__(self):
                super().__init__()
                self.model = model
                model._spec = lambda mix: self.spec_in
                model._magnitude = lambda z: z
                model._mask = lambda z, m: self._keep(m)
                model._ispec = lambda z, length=None, scale=0: z.new_zeros(z.shape[0], z.shape[1], 2, length)

            def _keep(self, m):
                self.spec_out = m
                return m

            def forward(self, spec_in, mix):
                self.spec_in = spec_in
                wave_out = self.model(mix)  # the time branch only: _ispec gave zeros
                return self.spec_out, wave_out

        return Core().eval()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--pylib", type=Path, help="where onnx, onnxscript and demucs-onnx are installed")
    args = parser.parse_args()
    if args.pylib:
        sys.path.append(str(args.pylib))  # after .venv, so its torch and numpy win
    import onnxruntime as ort
    import torch
    from demucs.apply import apply_model

    args.out.mkdir(parents=True, exist_ok=True)
    bag, model = _load_model()

    # 1. The numpy STFT and its inverse equal the model's own.
    x = torch.from_numpy(test_signal(SEGMENT / RATE)[None])
    with torch.no_grad():
        z = model._spec(x)
        assert np.abs(spec(x[0].numpy()) - model._magnitude(z)[0].numpy()).max() < 1e-4
        back = model._ispec(z, SEGMENT)[0].numpy()
    m = np.repeat(spec(x[0].numpy())[None], 4, axis=0)
    assert np.abs(ispec(m)[0] - back).max() < 1e-4
    print("numpy STFT and inverse: equal to the model's")

    # The reference first: _Core below takes over the model's spectral methods.
    song = test_signal(20.0)
    with torch.no_grad():
        wav = torch.from_numpy(song)
        ref = wav.mean(0)
        normalised = (wav - ref.mean()) / ref.std()
        theirs = (apply_model(bag, normalised[None], shifts=0, split=True, overlap=OVERLAP)[0] * ref.std()
                  + ref.mean()).numpy()

    # 2. Export the network alone.
    path = args.out / "htdemucs_core.onnx"
    core = _Core(model)
    spec_in = torch.from_numpy(spec(x[0].numpy())[None])
    with torch.no_grad():
        torch.onnx.export(core, (spec_in, x), str(path), opset_version=17, dynamo=False,
                          input_names=["spec", "mix"], output_names=["spec_out", "wave_out"],
                          do_constant_folding=True)
    print(f"{path.name}: {path.stat().st_size / 2**20:.1f} MB")

    # 3. The whole separation through ONNX equals Demucs on a 20 s signal (three chunks and a short last one).
    session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    run = lambda s, w: session.run(None, {"spec": s, "mix": w})  # noqa: E731
    started = time.perf_counter()
    ours = separate(song, run)
    seconds = time.perf_counter() - started
    diff = float(np.abs(ours - theirs).max())
    print(f"separation of 20 s: max difference to Demucs {diff:.2e} (peak {np.abs(theirs).max():.2f}), "
          f"{seconds:.1f} s on this computer")
    assert diff < 2e-3

    # 4. A few numbers the Kotlin tests check their STFT, inverse and joining against.
    probe = spec(test_signal(SEGMENT / RATE))
    back = ispec(probe[None])[0]  # not the signal at the edges: the model drops two frames each side
    fixtures = {
        "ispec_points": [[c, i, float(back[c, i])] for c, i in [(0, 0), (0, 100), (1, 2000), (0, 100000),
                                                                 (1, 343000), (0, 343979)]],
        "spec_sum": float(np.abs(probe).sum()), "spec_points": [[c, f, t, float(probe[c, f, t])]
            for c, f, t in [(0, 0, 0), (1, 10, 5), (2, 41, 100), (3, 123, 335), (0, 2047, 200)]],
        "separation_20s": {"sum_abs": [float(np.abs(s).sum()) for s in ours],
                           "points": [[s, c, i, float(ours[s, c, i])] for s, c, i in
                                      [(0, 0, 1000), (1, 1, 300000), (2, 0, 520000), (3, 1, 881999)]]},
    }
    (args.out / "htdemucs_fixtures.json").write_text(json.dumps(fixtures, indent=1))
    print("wrote", args.out / "htdemucs_fixtures.json")


if __name__ == "__main__":
    main()
