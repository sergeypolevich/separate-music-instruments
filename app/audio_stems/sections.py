"""Song sections (version 31): the All-In-One music structure analyzer (Taejun Kim, Juhan Nam, 2023; code and weights
MIT, https://github.com/mir-aidj/all-in-one), rewritten on plain torch and numpy (no natten, no madmom) and compared
with the original's numbers once (docs/SONG_SECTIONS.md). It reads the spectrograms of four stems and gives each
100th of a second a boundary probability and a label; an ensemble of the eight published models is averaged."""
from __future__ import annotations

import math
from pathlib import Path
from typing import Callable

import numpy as np

ALGORITHM = "all-in-one-8"
LABELS = ["start", "end", "intro", "outro", "break", "bridge", "inst", "solo", "verse", "chorus"]
FPS = 100
RATE = 44100
WEIGHTS_URL = "https://huggingface.co/taejunkim/allinone/resolve/main/{name}"
# The eight Harmonix folds, pinned by SHA-256 (the same as Hugging Face's ETag).
WEIGHTS = {
    "harmonix-fold0-0vra4ys2.pth": "0db596dfb0995f41d62f6267d76a9d54c046f1649bd35e1dbeca0c5f9a7b8acd",
    "harmonix-fold1-3ozjhtsj.pth": "607b4864eaabccd4f6951410d5ea6676666ad1cfa6ce2e18bc99f3824b77c3b7",
    "harmonix-fold2-gmgo0nsy.pth": "67c28ec7ca612d365e5fcb152f6530eb53e34c4303940afb30fd17a295c958a4",
    "harmonix-fold3-i92b7m8p.pth": "446d05672b2669cdb7d9b8bbbc228a4f3592484335a7995cca89a744e3950ddc",
    "harmonix-fold4-1bql5qo0.pth": "96327222ab9b33c005388b788ba602f529aa03cc4dde1c859c011f1004490493",
    "harmonix-fold5-x4z5zeef.pth": "c87f162a1090290bcbb863688746784919cf912c56744fb3d81a1a7dba3b114e",
    "harmonix-fold6-x7t226rq.pth": "13e7e639bf30fcd3fa049ad863088773a4e57b06d7c68581385b3ef625c60688",
    "harmonix-fold7-qwwskhg6.pth": "b888b7fba95efa3d5a37ca013fe7efe2741621ea9ca335e6b2723e4fd0fade57",
}
K = 5  # the attention's window


def checkpoints(folder: Path, download: Callable[[str, str], None] | None = None) -> list[Path]:
    """The eight models, downloaded once into `folder` and checked against their pinned SHA-256; a file that fails
    is deleted (fetched again next time) and the analysis fails."""
    from audio_stems.separator import sha256_file

    paths = []
    for name, digest in WEIGHTS.items():
        path = folder / f"allinone-{name}"
        if not path.is_file():
            folder.mkdir(parents=True, exist_ok=True)
            if download is None:
                import torch

                download = torch.hub.download_url_to_file
            download(WEIGHTS_URL.format(name=name), str(path))
        if sha256_file(path) != digest:
            path.unlink()
            raise RuntimeError("Song sections weights failed the integrity check")
        paths.append(path)
    return paths


def _model_classes():
    """The network, built only in the analysis process (torch is heavy)."""
    import torch
    from torch import nn

    def neighbours(n: int, step: int):
        """For each of n places: the K places `step` apart around it (moved inside at the edges) and their offsets."""
        i = torch.arange(n)
        r, pos = i % step, i // step
        count = (n - 1 - r) // step + 1
        first = torch.minimum((pos - K // 2).clamp(min=0), count - K)
        j = first[:, None] + torch.arange(K)
        return j * step + r[:, None], j - pos[:, None] + K - 1

    class Attention(nn.Module):
        def __init__(self, dim, heads, step, two):
            super().__init__()
            self.heads, self.step, self.two = heads, step, two
            self.self = nn.Module()
            self.self.query, self.self.key, self.self.value = nn.Linear(dim, dim), nn.Linear(dim, dim), nn.Linear(dim, dim)
            self.self.rpb = nn.Parameter(torch.zeros((heads, 9, 9) if two else (heads, 9)))
            self.output = nn.Module()
            self.output.dense = nn.Linear(dim, dim)

        def forward(self, x):
            def split(layer):
                y = layer(x)
                return y.reshape(*y.shape[:-1], self.heads, -1)

            q = split(self.self.query) / math.sqrt(x.shape[-1] // self.heads)
            k, v = split(self.self.key), split(self.self.value)
            if not self.two:  # over time: N T h c
                j, p = neighbours(x.shape[1], self.step)
                a = torch.einsum("nthc,ntkhc->nhtk", q, k[:, j]) + self.self.rpb[:, p][None]
                o = torch.einsum("nhtk,ntkhc->nthc", a.softmax(-1), v[:, j])
            else:  # over the stems and time: N H T h c
                jh, ph = neighbours(x.shape[1], 1)
                jt, pt = neighbours(x.shape[2], 1)
                out = []
                for y in range(x.shape[1]):
                    kk, vv = k[:, jh[y]][:, :, jt], v[:, jh[y]][:, :, jt]  # N K T K h c
                    a = torch.einsum("nthc,natbhc->nhtab", q[:, y], kk) + self.self.rpb[:, ph[y]][:, :, pt].permute(0, 2, 1, 3)[None]
                    a = a.flatten(-2).softmax(-1).unflatten(-1, (K, K))
                    out.append(torch.einsum("nhtab,natbhc->nthc", a, vv))
                o = torch.stack(out, 1)
            return self.output.dense(o.flatten(-2))

    class Layer(nn.Module):
        def __init__(self, dim, heads, step, two):
            super().__init__()
            self.two, self.step = two, step
            width = dim if two else 2 * dim
            self.layernorm_before = nn.LayerNorm(dim, eps=1e-5)
            self.layernorm_after = nn.LayerNorm(width, eps=1e-5)
            self.attention = Attention(dim, heads, step, two)
            if not two:
                self.attention2 = Attention(dim, heads, 2 * step, False)
            self.intermediate = nn.Module()
            self.intermediate.dense = nn.Linear(width, 4 * width)
            self.output = nn.Module()
            self.output.dense = nn.Linear(4 * width, dim)

        def forward(self, x):
            y = self.layernorm_before(x)
            if self.two:
                stems, frames = x.shape[1:3]
                y = nn.functional.pad(y, (0, 0, 0, max(0, K - frames), 0, max(0, K - stems)))
                h = x + self.attention(y)[:, :stems, :frames]
                short = h
            else:
                frames = x.shape[1]
                y = nn.functional.pad(y, (0, 0, 0, max(0, 2 * K * self.step - frames)))
                a, b = x + self.attention(y)[:, :frames], x + self.attention2(y)[:, :frames]
                h = torch.cat([a, b], -1)
                short = (a + b) / 2
            return short + self.output.dense(nn.functional.gelu(self.intermediate.dense(self.layernorm_after(h))))

    class Model(nn.Module):
        def __init__(self, config):
            super().__init__()
            dim, heads = config["dim_embed"], config["num_heads"]
            e = self.embeddings = nn.Module()
            e.conv0 = nn.Conv2d(1, dim // 2, (3, 3), padding=(1, 0))
            e.conv1 = nn.Conv2d(dim // 2, dim, (1, 12))
            e.conv2 = nn.Conv2d(dim, dim, (3, 3), padding=(1, 0))
            e.norm = nn.LayerNorm(dim)
            self.encoder = nn.Module()
            self.encoder.layers = nn.ModuleList()
            for i in range(config["depth"]):
                block = nn.Module()
                step = min(config["dilation_factor"] ** i, config["dilation_max"])
                block.timelayer, block.instlayer = Layer(dim, heads, step, False), Layer(dim, heads, 1, True)
                self.encoder.layers.append(block)
            self.norm = nn.LayerNorm(dim, eps=1e-5)
            for name, size in (("beat", 1), ("downbeat", 1), ("section", 1), ("function", 10)):
                head = nn.Module()
                head.classifier = nn.Linear(4 * dim, size)
                setattr(self, f"{name}_classifier", head)

        def forward(self, x):  # 4 stems x T frames x 81 bands -> T x 13
            e = self.embeddings
            x = x[:, None]
            for conv in (e.conv0, e.conv1, e.conv2):
                x = nn.functional.elu(nn.functional.max_pool2d(conv(x), (1, 3)))
            x = e.norm(x.squeeze(-1).permute(0, 2, 1))
            for block in self.encoder.layers:
                x = block.instlayer(block.timelayer(x)[None])[0]
            x = self.norm(x).permute(1, 0, 2).flatten(1)
            return torch.cat([getattr(self, f"{name}_classifier").classifier(x) for name in ("beat", "downbeat", "section", "function")], 1)

    return Model


def load(path: Path):
    import torch

    saved = torch.load(path, map_location="cpu", weights_only=True)
    model = _model_classes()(saved["config"])
    model.load_state_dict(saved["state_dict"])
    return model.eval()


def filters() -> np.ndarray:
    """81 triangular filters on the semitones from 30 Hz to 17 kHz over a 2048-point FFT at 44.1 kHz (madmom's)."""
    bins = np.fft.fftfreq(2048, 1 / RATE)[:1024]
    f = 440 * 2 ** (np.arange(np.floor(np.log2(30 / 440) * 12), np.ceil(np.log2(17000 / 440) * 12)) / 12)
    f = f[(f >= 30) & (f <= 17000)]
    i = np.clip(np.searchsorted(bins, f), 1, 1023)
    i = i - ((f - bins[i - 1]) < (bins[i] - f))
    b = np.unique(i)
    rows = []
    for a, c, z in zip(b, b[1:], b[2:]):
        if z - a < 2:
            c, z = a, a + 1
        row = np.zeros(1024)
        row[a:c] = np.linspace(0, 1, c - a, endpoint=False)
        row[c:z] = np.linspace(1, 0, z - c, endpoint=False)
        rows.append(row / row.sum())
    return np.array(rows, np.float32)


def spectrogram(signal: np.ndarray) -> np.ndarray:
    """One stem at 44.1 kHz -> (frames at 100 per second, 81) log-filtered magnitudes."""
    n = int(np.ceil(len(signal) / 441))
    padded = np.pad(signal.astype(np.float32), (1024, 2048 + 441))
    frames = np.lib.stride_tricks.sliding_window_view(padded, 2048)[::441][:n]
    window = np.hanning(2048).astype(np.float32)
    bank = filters().T
    out = [np.log10(np.abs(np.fft.rfft(frames[i:i + 2000] * window, axis=1))[:, :1024].astype(np.float32) @ bank + 1)
           for i in range(0, n, 2000)]
    return np.concatenate(out) if out else np.zeros((0, bank.shape[1]), np.float32)


def sections(boundary: np.ndarray, labels: np.ndarray) -> list[dict[str, object]]:
    """Boundaries where the probability is a local peak (±0.48 s) above the mean of the 12 s before and after;
    each part labelled by its mean label probabilities. The model's own "start" and "end" (silence) join the part next
    to them, and parts with the same label in a row become one. Seconds from the file's start."""
    n = len(boundary)
    if n == 0:
        return []
    peak = np.lib.stride_tricks.sliding_window_view(np.pad(boundary, 48, constant_values=-np.inf), 97).max(1)
    p = np.where(boundary == peak, boundary, 0)
    window = 12 * FPS
    q = np.pad(p, window)
    widest = np.lib.stride_tricks.sliding_window_view(q, 2 * window + 1).max(1)
    total = np.concatenate([[0], np.cumsum(q)])
    i = np.arange(n)
    around = ((total[i + window] - total[i]) + (total[i + 2 * window + 1] - total[i + window + 1])) / (2 * window)
    found = np.flatnonzero((p == widest) & (p > 0) & (p - around > 0))
    edges = [0, *found[found > 0], n]
    parts = [[a / FPS, z / FPS, LABELS[int(labels[a:z].mean(0).argmax())]] for a, z in zip(edges, edges[1:])]
    if len(parts) > 1 and parts[0][2] == "start":
        parts[1][0] = parts[0][0]
        parts = parts[1:]
    if len(parts) > 1 and parts[-1][2] == "end":
        parts[-2][1] = parts[-1][1]
        parts = parts[:-1]
    merged: list[list] = []
    for part in parts:
        if merged and merged[-1][2] == part[2]:
            merged[-1][1] = part[1]
        else:
            merged.append(part)
    return [{"start": round(a, 2), "end": round(z, 2), "label": label} for a, z, label in merged]


def detect(stems: dict[str, np.ndarray], models: list, progress: Callable[[float], None] = lambda _done: None) -> list[dict[str, object]]:
    """Sections from the stems by name (44.1 kHz mono): bass, drums, vocals and the rest summed as "other"."""
    import torch

    other = sum(signal for name, signal in stems.items() if name not in ("bass", "drums", "vocals"))
    length = max(len(signal) for signal in stems.values())
    fit = lambda signal: np.pad(signal, (0, length - len(signal)))
    x = torch.from_numpy(np.stack([spectrogram(fit(stems[name] if name != "other" else other))
                                   for name in ("bass", "drums", "other", "vocals")]))
    total = None
    with torch.inference_mode():
        for done, model in enumerate(models, 1):  # one at a time: the memory of one
            out = model(x)
            total = out if total is None else total + out
            progress(done / len(models))
    mean = total / len(models)
    return sections(mean[:, 2].sigmoid().numpy(), mean[:, 3:].softmax(1).numpy())
