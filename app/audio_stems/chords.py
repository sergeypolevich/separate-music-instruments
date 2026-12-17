"""Chords of a song for the chords plugin (version 22), from its stems without vocals and drums.

A chroma (energy per pitch class) per beat, or per half second when the beats are not known, is matched against
the 24 major and minor triads; a Viterbi pass prefers keeping a chord to changing it, so one off frame does not
flicker. Numpy only, a few seconds on a CPU. It is a starting point: the user corrects chords by hand.
"""
from __future__ import annotations

import numpy as np

ALGORITHM = 2  # 2: a window per note instead of one for all, which blurred the bass over three semitones
NAMES = ("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
RATE = 22050
_HOP = 2048
_NOTES = range(28, 84)  # E1, the bass guitar's lowest, to B5
_CYCLES = 34
_CHANGE = 0.12  # the price of a chord change, against cosine scores in 0..1
_QUIET = 0.08  # a segment quieter than this share of the song's median is "no chord"


def labels() -> list[str]:
    return [*NAMES, *(f"{name}m" for name in NAMES), ""]  # "" = no chord


def _hertz(note: int) -> float:
    return 440 * 2 ** ((note - 69) / 12)


def _templates() -> np.ndarray:
    rows = []
    for third in (4, 3):  # major, then minor
        for root in range(12):
            row = np.zeros(12)
            row[[root, (root + third) % 12, (root + 7) % 12]] = (1.0, 0.8, 0.9)
            rows.append(row / np.linalg.norm(row))
    return np.array(rows)


def chroma(signal: np.ndarray, rate: int = RATE) -> tuple[np.ndarray, np.ndarray]:
    """Frame centre times and a 12-bin chroma per frame (pitch classes from C). Every note is listened to through a
    window of _CYCLES of its own periods, the shortest in which its neighbours a semitone away are silent: long for
    the bass, which tells C#m from E, and short for the high notes."""
    half = round(_CYCLES * rate / _hertz(_NOTES[0])) // 2 + 1
    padded = np.pad(np.asarray(signal, np.float32), (half, half + _HOP))
    count = 1 + len(signal) // _HOP
    values = np.zeros((count, 12))
    for note in _NOTES:
        size = round(_CYCLES * rate / _hertz(note))
        window = np.hanning(size)
        turns = 2 * np.pi * _hertz(note) * np.arange(size) / rate
        real, imaginary = ((window / window.sum() * wave(turns)).astype(np.float32) for wave in (np.cos, np.sin))
        frames = np.lib.stride_tricks.sliding_window_view(padded[half - size // 2:], size)[::_HOP]
        for at in range(0, count, 256):  # a copy of some frames at a time: BLAS is fast on those, and the memory stays small
            block = np.ascontiguousarray(frames[at:min(at + 256, count)])
            level = np.hypot(block @ real, block @ imaginary)
            values[at:at + len(block), note % 12] += np.sqrt(level * np.sqrt(size))  # the bass a little louder
    return np.arange(count) * _HOP / rate, values


def detect(signal: np.ndarray, beats: list[float] | None = None, rate: int = RATE) -> list[dict[str, object]]:
    """[{"start", "end", "chord"}] in the signal's time; spans without a chord are left out."""
    times, values = chroma(np.asarray(signal, np.float32), rate)
    end_time = len(signal) / rate
    beats = [b for b in (beats or []) if 0 <= b < end_time]
    edges = np.array(beats + [end_time]) if len(beats) >= 8 else np.arange(0, end_time + 0.5, 0.5)
    edges = np.unique(np.clip(np.concatenate([[0.0], edges]), 0, end_time))
    if len(edges) < 2:
        return []
    which = np.clip(np.searchsorted(edges, times, side="right") - 1, 0, len(edges) - 2)
    segments = np.zeros((len(edges) - 1, 12))
    np.add.at(segments, which, values)
    energy = np.linalg.norm(segments, axis=1)
    loud = energy > _QUIET * max(np.median(energy[energy > 0]) if (energy > 0).any() else 0, 1e-9)
    scores = np.zeros((len(segments), 25))
    scores[:, :24] = (segments / np.maximum(energy, 1e-9)[:, None]) @ _templates().T
    scores[~loud, :24] = 0
    scores[~loud, 24] = 1.0
    scores[loud, 24] = 0.3
    # Viterbi: the best path of chords with _CHANGE paid at every change.
    best, back = scores[0].copy(), np.zeros((len(segments), 25), dtype=int)
    for i in range(1, len(segments)):
        stay = best
        move = best.max() - _CHANGE
        back[i] = np.where(stay >= move, np.arange(25), best.argmax())
        best = np.maximum(stay, move) + scores[i]
    path = [int(best.argmax())]
    for i in range(len(segments) - 1, 0, -1):
        path.append(int(back[i][path[-1]]))
    path.reverse()
    names, found = labels(), []
    for i, label in enumerate(path):
        if found and found[-1]["chord"] == names[label] and found[-1]["end"] == round(float(edges[i]), 3):
            found[-1]["end"] = round(float(edges[i + 1]), 3)
        else:
            found.append({"start": round(float(edges[i]), 3), "end": round(float(edges[i + 1]), 3), "chord": names[label]})
    return [span for span in found if span["chord"]]
