"""Beat analysis in its own process: the API queues a project, this runner works the queue and stores
the result in SQLite. Kept out of the worker so it never waits behind a long separation."""
from __future__ import annotations

import logging
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Callable

import imageio_ffmpeg
import numpy as np

from audio_stems import beats, chords, sections
from audio_stems.config import Settings, configure_logging
from audio_stems.db import SqliteMetadataStore
from audio_stems.separator import sha256_file


logger = logging.getLogger("audio_stems.analysis")
# beat_this "final0" on a 4-core laptop CPU: ~25 s per 4-minute song plus ~12 s to start the process
# and load torch and the model (DEVELOPMENT_STATUS, version 11).
SECONDS_PER_MINUTE = 6.5
STARTUP_SECONDS = 12.0
# Song sections, eight All-In-One models on a desktop CPU: 80-100 s per 4-minute song (docs/SONG_SECTIONS.md).
SECTIONS_SECONDS_PER_MINUTE = 22.0
BEAT_CHECKPOINT_URL = "https://cloud.cp.jku.at/public.php/dav/files/7ik4RrBKTS273gp/final0.ckpt"
BEAT_CHECKPOINT_SHA256 = "8c328b45f59d8dd3dff219253ff6a8d6482be57d0133a29140e2febbf8eb8331"


def decode_mono(audio_path: Path, rate: int = 44100) -> np.ndarray:
    command = [imageio_ffmpeg.get_ffmpeg_exe(), "-v", "error", "-i", str(audio_path), "-ac", "1", "-ar", str(rate), "-f", "f32le", "-"]
    return np.frombuffer(subprocess.run(command, capture_output=True, check=True).stdout, np.float32)


def beat_checkpoint(download: Callable[[str, str], None] | None = None) -> Path:
    """beat_this "final0", downloaded once and checked against its pinned SHA-256. Given by its name, beat_this
    itself would fetch it unchecked and unpickle it in full; given a local file, it loads with weights_only."""
    import torch

    path = Path(torch.hub.get_dir()) / "checkpoints" / "beat_this-final0.ckpt"
    if not path.is_file():
        path.parent.mkdir(parents=True, exist_ok=True)
        (download or torch.hub.download_url_to_file)(BEAT_CHECKPOINT_URL, str(path))
    if sha256_file(path) != BEAT_CHECKPOINT_SHA256:
        path.unlink()  # a broken download is fetched again next time
        raise RuntimeError("beat_this weights failed the integrity check")
    return path


def detect_beats(audio_path: Path, start_seconds: float) -> dict[str, object]:
    """Metronome beats in song time (0 = where the music starts): beat_this's frame activations, then the chain
    and tempo runs of `beats.track`, the bar starts of `beats.bars`, and the tempo of each run."""
    from beat_this.inference import Audio2Frames, Postprocessor  # heavy (torch); imported only in this process

    beat_logits, downbeat_logits = Audio2Frames(checkpoint_path=str(beat_checkpoint()), device="cpu")(
        decode_mono(audio_path), 44100)
    peaks, _ = Postprocessor(type="minimal")(beat_logits, downbeat_logits)
    found, tempo, mode = beats.track(beat_logits.cpu().numpy(), peaks)
    return song_result(found, beats.bars(found, downbeat_logits.cpu().numpy()), mode, start_seconds, tempo)


def song_result(found, downbeats, mode: str, start_seconds: float, runs=()) -> dict[str, object]:
    """Song time (0 = where the music starts). `runs`: [[file time, bpm]] of each tempo run; `bpm` is the
    longest run's."""
    found = np.asarray(found, float) - start_seconds
    found = found[found >= -0.05]
    downbeats = sorted(d - start_seconds for d in downbeats if d - start_seconds >= -0.05)
    if len(found) < 2:
        return {"beats": found.round(4).tolist(), "downbeats": [round(d, 4) for d in downbeats], "bpm": None,
                "tempo": [], "mode": mode, "algorithm": beats.ALGORITHM}
    runs = list(runs) or [[float(found[0]) + start_seconds, round(60 / float(np.median(np.diff(found))), 1)]]
    tempo = [[round(max(float(found[0]), start - start_seconds), 3), bpm] for start, bpm in runs
             if start - start_seconds < float(found[-1])]
    ends = [start for start, _ in tempo[1:]] + [float(found[-1])]
    bpm = max(zip(tempo, ends), key=lambda run: run[1] - run[0][0])[0][1]
    return {"beats": found.round(4).tolist(), "downbeats": [round(d, 4) for d in downbeats], "bpm": bpm,
            "tempo": tempo, "mode": mode, "algorithm": beats.ALGORITHM}


def detect_chords(request: dict[str, object]) -> dict[str, object]:
    """Chords in song time from the stems without vocals and drums (summed), on the beats when they are known."""
    start = float(request.get("start_seconds", 0.0))
    signals = [decode_mono(Path(path), chords.RATE) for path in request["stem_paths"]]
    mix = np.zeros(max(len(signal) for signal in signals), np.float32)
    for signal in signals:
        mix[:len(signal)] += signal
    found = chords.detect(mix, [b + start for b in request.get("beats", [])])
    spans = [{**span, "start": round(max(0.0, span["start"] - start), 3), "end": round(span["end"] - start, 3)}
             for span in found if span["end"] - start > 0]
    return {"chords": spans, "algorithm": chords.ALGORITHM}


def detect_sections(request: dict[str, object]) -> dict[str, object]:
    """Song sections in song time from all the stems (by name); the page puts their boundaries on the bars."""
    import torch

    start = float(request.get("start_seconds", 0.0))
    stems = {name: decode_mono(Path(path), sections.RATE) for name, path in request["stem_paths"].items()}
    models = [sections.load(path) for path in sections.checkpoints(Path(torch.hub.get_dir()) / "checkpoints")]
    found = sections.detect(stems, models)
    parts = [{**part, "start": round(max(0.0, part["start"] - start), 2), "end": round(part["end"] - start, 2)}
             for part in found if part["end"] - start > 0]
    return {"sections": parts, "algorithm": sections.ALGORITHM}


def run_queue(
    store: SqliteMetadataStore,
    detect: Callable[..., dict[str, object]] = detect_beats,
    *,
    tick: float = 0.5,
    kind: str = "beats",
) -> int:
    """Work queued analyses of a kind (beats, chords, sections) one by one until none is left; return how many ran."""
    done = 0
    while (task := store.claim_analysis(kind)) is not None:
        project_id, request = task
        minutes = request.get("minutes", 4)
        expected = (max(5.0, STARTUP_SECONDS + minutes * SECONDS_PER_MINUTE) if kind == "beats"
                    else STARTUP_SECONDS + minutes * SECTIONS_SECONDS_PER_MINUTE if kind == "sections" else 2.0 + minutes)
        finished = threading.Event()

        def report(started=time.monotonic()):
            # beat_this has no progress callback: estimate from elapsed time, never past 95 %.
            while not finished.wait(tick):
                store.set_analysis_progress(project_id, kind, min(0.95, (time.monotonic() - started) / expected))

        reporter = threading.Thread(target=report, daemon=True)
        reporter.start()
        try:
            if kind == "beats":
                result = detect(Path(request["audio_path"]), float(request.get("start_seconds", 0.0)))
            else:
                result = detect(request)
        except Exception:
            logger.exception("Analysis failed", extra={"event": f"{kind}_analysis_failed", "project_id": project_id})
            finished.set()
            # literal calls: the i18n catalog collects the messages from fail_analysis(...)
            if kind == "beats":
                store.fail_analysis(project_id, kind, "Could not find the beats of this song")
            elif kind == "sections":
                store.fail_analysis(project_id, kind, "Could not find the sections of this song")
            else:
                store.fail_analysis(project_id, kind, "Could not find the chords of this song")
        else:
            finished.set()
            store.finish_analysis(project_id, kind, result)
        reporter.join()
        done += 1
    return done


def main(argv: list[str] | None = None) -> int:
    arguments = sys.argv[1:] if argv is None else argv
    settings = Settings.load()
    configure_logging(settings)
    store = SqliteMetadataStore(Path(arguments[0]))
    # Chords take seconds, beats half a minute and sections over a minute: chords first, and again after the others in
    # case one came meanwhile.
    while (run_queue(store, detect_chords, kind="chords") + run_queue(store)
           + run_queue(store, detect_sections, kind="sections") + run_queue(store, detect_chords, kind="chords")):
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
