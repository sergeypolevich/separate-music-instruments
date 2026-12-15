"""Export BS-RoFormer SW («Improve quality») for the Android app and check it against PyTorch (docs/ANDROID.md, step 8).

Only the network goes into ONNX, as for htdemucs: the STFT, the masks' complex product and the inverse STFT stay in
the app's code (the numpy functions below are their reference). The network takes one 9.3-second window's spectrum
as features (1, 801, 4100) and gives the six stems' masks (1, 6, 801, 4100).

The time transformers attend over 801 frames in each of 62 bands: all bands at once would hold 62 x 8 x 801 x 801
attention weights (1.3 GB per tensor). The export runs them `--group` bands at a time instead, the same arithmetic,
so ONNX Runtime needs a fraction of that memory. `--measure` reports ONNX Runtime's peak memory per group size, which
the app's memory check is set from.

The weights are not redistributed (no license is published): the app fetches the checkpoint audio-separator uses.

    .venv\\Scripts\\python.exe tools\\android_models\\export_bs_roformer.py --models "%USERPROFILE%\\Audio Stems\\models" --out <dir>
"""
from __future__ import annotations

import argparse
import ctypes
import json
import subprocess
import sys
import time
from pathlib import Path

import numpy as np

from export_htdemucs import test_signal  # the signal the Kotlin tests build too

RATE = 44100
NFFT, HOP = 2048, 512
FRAMES = 801  # inference.dim_t: the window audio-separator runs
CHUNK = HOP * (FRAMES - 1)  # 409600 samples, 9.29 s
OVERLAP = 1.1  # separator.py: windows per window length
INPUT_PEAK = 0.5  # separator.py's _INPUT_PEAK
STEMS = ["bass", "drums", "other", "vocals", "guitar", "piano"]  # training.instruments, the masks' order
BANDS = 62
FEATURES = 4100  # 1025 bins x 2 channels x (real, imaginary)


# ---- the reference for the app: numpy only ----

def window() -> np.ndarray:
    return (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float32)  # torch.hann_window(periodic)


def spec(chunk: np.ndarray) -> np.ndarray:
    """(2, CHUNK) -> (FRAMES, 4100): torch.stft(center, reflect, not normalized), features as bins x channels x re/im."""
    x = np.pad(chunk.astype(np.float64), ((0, 0), (NFFT // 2, NFFT // 2)), mode="reflect")
    frames = np.stack([x[:, t * HOP:t * HOP + NFFT] * window() for t in range(FRAMES)], axis=1)  # (2, T, NFFT)
    z = np.fft.rfft(frames, axis=-1)  # (2, T, 1025)
    out = np.stack([z.real, z.imag], axis=-1)  # (2, T, 1025, 2)
    return out.transpose(1, 2, 0, 3).reshape(FRAMES, FEATURES).astype(np.float32)


def ispec(features: np.ndarray, masks: np.ndarray) -> np.ndarray:
    """features (FRAMES, 4100), masks (6, FRAMES, 4100) -> (6, 2, CHUNK): complex product, torch.istft(center)."""
    z = features.reshape(FRAMES, 1025, 2, 2).astype(np.float64)
    m = masks.reshape(len(masks), FRAMES, 1025, 2, 2).astype(np.float64)
    re = z[..., 0] * m[..., 0] - z[..., 1] * m[..., 1]
    im = z[..., 0] * m[..., 1] + z[..., 1] * m[..., 0]
    spectrum = (re + 1j * im).transpose(0, 3, 1, 2)  # (6, 2, T, 1025)
    frames = np.fft.irfft(spectrum, n=NFFT, axis=-1) * window()  # (6, 2, T, NFFT)
    length = HOP * (FRAMES - 1) + NFFT
    out = np.zeros(frames.shape[:2] + (length,))
    norm = np.zeros(length)
    for t in range(FRAMES):
        out[..., t * HOP:t * HOP + NFFT] += frames[:, :, t]
        norm[t * HOP:t * HOP + NFFT] += window().astype(np.float64) ** 2
    return (out / np.where(norm > 1e-11, norm, 1.0))[..., NFFT // 2:NFFT // 2 + CHUNK].astype(np.float32)


def starts(length: int) -> list[int]:
    """audio-separator's _roformer_chunk_starts with separator.py's whole step."""
    step = int(CHUNK // OVERLAP)
    out = []
    for offset in range(0, length, step):
        if offset + CHUNK >= length:
            tail = max(length - CHUNK, 0)
            if not out or out[-1] != tail:
                out.append(tail)
            break
        out.append(offset)
    return out


def weights() -> np.ndarray:
    """separator.py's Tukey window in place of audio-separator's Hamming: flat, falling to 0 over the overlap."""
    from scipy.signal import windows
    n = CHUNK
    return windows.tukey(n, 2 * (n - int(n // OVERLAP)) / (n - 1)).astype(np.float32)


def separate(mix: np.ndarray, run) -> np.ndarray:
    """(2, n) -> (6, 2, n), the windows joined as audio-separator joins them; a song under one window is padded.
    The song is brought to a peak of 0.5 first and the stems back to its level, as separator.py does."""
    n = mix.shape[1]
    peak = float(np.abs(mix).max())
    level = INPUT_PEAK / peak if peak > 0 else 1.0
    padded = np.pad(mix * np.float32(level), ((0, 0), (0, max(0, CHUNK - n))))
    result = np.zeros((6, 2, padded.shape[1]), np.float64)
    counter = np.zeros(padded.shape[1], np.float64)
    w = weights()
    for s in starts(padded.shape[1]):
        features = spec(padded[:, s:s + CHUNK])
        result[..., s:s + CHUNK] += ispec(features, run(features)) * w
        counter[s:s + CHUNK] += w
    return (result / np.maximum(counter, 1e-10) / level)[..., :n].astype(np.float32)


# ---- export and checks: torch, audio-separator, onnx ----

def load_model(models: Path):
    import torch
    import yaml
    from audio_separator.separator.uvr_lib_v5.roformer.bs_roformer import BSRoformer

    config = yaml.load((models / "BS-Roformer-SW.yaml").read_text(), Loader=yaml.FullLoader)
    model = BSRoformer(**config["model"])
    model.load_state_dict(torch.load(models / "BS-Roformer-SW.ckpt", map_location="cpu"))
    return model.eval()


def core(model, group: int):
    """BSRoformer.forward between the STFT and the masks, the time transformers run `group` bands at a time."""
    import torch
    from einops import rearrange

    class Core(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.model = model

        def forward(self, features):
            x = self.model.band_split(features)  # (1, T, F, d)
            for time_transformer, freq_transformer in self.model.layers:
                x = rearrange(x, "b t f d -> (b f) t d")
                x = torch.cat([time_transformer(x[i:i + group]) for i in range(0, x.shape[0], group)])
                x = rearrange(x, "(b f) t d -> (b t) f d", b=1)
                x = freq_transformer(x)
                x = rearrange(x, "(b t) f d -> b t f d", b=1)
            x = self.model.final_norm(x)
            return torch.stack([fn(x) for fn in self.model.mask_estimators], dim=1)  # (1, 6, T, 4100)

    return Core().eval()


def merge_constants(path: Path) -> None:
    """One Constant node per distinct value: the time attention run by groups repeats the rotary tables (801 x 64) in
    every group of every layer, 39 MB of copies in the graph and in memory."""
    import hashlib
    import onnx

    model = onnx.load(str(path))
    first, renamed, kept = {}, {}, []
    for node in model.graph.node:
        if node.op_type == "Constant" and len(node.attribute) == 1 and node.attribute[0].name == "value":
            digest = hashlib.sha1(node.attribute[0].t.SerializeToString()).hexdigest()
            if digest in first:
                renamed[node.output[0]] = first[digest]
                continue
            first[digest] = node.output[0]
        kept.append(node)
    for node in kept:
        for i, name in enumerate(node.input):
            if name in renamed:
                node.input[i] = renamed[name]
    del model.graph.node[:]
    model.graph.node.extend(kept)
    onnx.save(model, str(path))


def private_peak() -> int:
    """This process's peak private bytes (Windows)."""
    class Counters(ctypes.Structure):
        _fields_ = [("cb", ctypes.c_ulong), ("PageFaultCount", ctypes.c_ulong)] + [
            (name, ctypes.c_size_t) for name in ("PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage",
                                                 "QuotaPagedPoolUsage", "QuotaPeakNonPagedPoolUsage",
                                                 "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage")]
    counters = Counters(cb=ctypes.sizeof(Counters))
    # the current process's pseudo-handle is -1, which ctypes would pass as a 32-bit int
    ctypes.windll.psapi.GetProcessMemoryInfo(ctypes.c_void_p(-1), ctypes.byref(counters), counters.cb)
    return counters.PeakPagefileUsage


def measure(path: Path) -> None:
    """In its own process: ONNX Runtime as the app opens it (no arena, no memory patterns), one window run."""
    import onnxruntime as ort
    options = ort.SessionOptions()
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    before = private_peak()
    session = ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])
    opened = private_peak()
    features = spec(test_signal(CHUNK / RATE))[None]
    started = time.perf_counter()
    session.run(None, {"features": features})
    print(json.dumps({"start_mb": before / 2**20, "opened_mb": opened / 2**20, "peak_mb": private_peak() / 2**20,
                      "seconds": time.perf_counter() - started}))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--models", type=Path, help="the folder with BS-Roformer-SW.ckpt and .yaml")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--group", type=int, default=8, help="bands per time-attention run in the exported model")
    parser.add_argument("--measure", type=Path, help="(internal) measure one exported model and exit")
    args = parser.parse_args()
    if args.measure:
        return measure(args.measure)
    import onnxruntime as ort
    import torch

    args.out.mkdir(parents=True, exist_ok=True)
    model = load_model(args.models)

    # 1. The numpy STFT and its inverse equal the model's own.
    chunk = test_signal(CHUNK / RATE)
    with torch.no_grad():
        z = torch.stft(torch.from_numpy(chunk), n_fft=NFFT, hop_length=HOP, win_length=NFFT,
                       window=torch.hann_window(NFFT), return_complex=True)  # (2, 1025, T)
        theirs = torch.view_as_real(z).permute(2, 1, 0, 3).reshape(FRAMES, FEATURES).numpy()
    assert np.abs(spec(chunk) - theirs).max() < 1e-3, np.abs(spec(chunk) - theirs).max()
    ones = np.zeros((1, FRAMES, FEATURES), np.float32)
    ones[..., 0::2] = 1  # a mask of 1 + 0j gives the signal back
    assert np.abs(ispec(spec(chunk), ones)[0] - chunk).max() < 1e-4
    print("numpy STFT and inverse: equal to the model's")

    # 2. The model on one window, then the core alone exported.
    # Noise has energy in every band; on the test signal's empty bands RMSNorm magnifies float32 rounding (6e-3).
    noise = (np.random.default_rng(0).standard_normal((2, CHUNK)) * 0.1).astype(np.float32)
    with torch.no_grad():
        reference = model(torch.from_numpy(noise)[None])[0].numpy()  # (6, 2, CHUNK)
    features = torch.from_numpy(spec(chunk)[None])
    exported = {}
    for group in sorted({args.group, 62, 16, 8, 4}):
        path = args.out / (f"bs_roformer_core_g{group}.onnx")
        with torch.no_grad():
            torch.onnx.export(core(model, group), (features,), str(path), opset_version=17, dynamo=False,
                              input_names=["features"], output_names=["masks"], do_constant_folding=True)
        merge_constants(path)
        exported[group] = path
    print(f"exported, {exported[args.group].stat().st_size / 2**20:.0f} MB each")

    # 3. ONNX through the numpy STFT equals the model, for every grouping.
    for group, path in exported.items():
        session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        masks = session.run(None, {"features": spec(noise)[None]})[0][0]
        diff = float(np.abs(ispec(spec(noise), masks) - reference).max())
        print(f"group {group}: max difference to PyTorch {diff:.2e} on noise (peak {np.abs(reference).max():.2f})")
        assert diff < 1e-5

    # 4. Peak memory and time per grouping, each in a fresh process as the phone opens the model.
    rows = {}
    for group, path in exported.items():
        out = subprocess.run([sys.executable, __file__, "--measure", str(path)], capture_output=True, text=True, check=True)
        rows[group] = json.loads(out.stdout.strip().splitlines()[-1])
        print(f"group {group}: {rows[group]}")

    # 5. A 20 s separation through ONNX (three windows, the last one moved back) for the Kotlin tests.
    session = ort.InferenceSession(str(exported[args.group]), providers=["CPUExecutionProvider"])
    song = test_signal(20.0)
    ours = separate(song, lambda f: session.run(None, {"features": f[None]})[0][0])
    probe = spec(chunk)
    fixtures = {
        "group": args.group, "memory": {str(g): r for g, r in rows.items()},
        "spec_sum": float(np.abs(probe).sum()),
        "spec_points": [[t, f, float(probe[t, f])] for t, f in [(0, 0), (5, 11), (400, 2049), (800, 4099), (200, 1234)]],
        "starts_20s": starts(song.shape[1]),
        "separation_20s": {"sum_abs": [float(np.abs(s).sum()) for s in ours],
                           "points": [[s, c, i, float(ours[s, c, i])] for s, c, i in [(0, 0, 1000), (3, 1, 300000),
                                                                                       (5, 0, 881999), (1, 1, 450000)]]},
    }
    (args.out / "bs_roformer_check.json").write_text(json.dumps(fixtures, indent=1))
    print("wrote bs_roformer_check.json")


if __name__ == "__main__":
    main()
