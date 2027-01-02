"""Stem separation through the Demucs and audio-separator command lines; no ML imports escape this boundary."""
from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import logging
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from typing import Callable

import imageio_ffmpeg
import numpy as np
import soundfile

from audio_stems.config import data_home
from audio_stems.models import (
    AdapterError,
    FailureCategory,
    SeparationOptions,
    SeparationResult,
    SeparatorModel,
    StemArtifact,
    disk_full_error,
)


_SIX = ("vocals", "drums", "bass", "guitar", "piano", "other")
_FOUR = ("vocals", "drums", "bass", "other")


@dataclass(frozen=True)
class _Model:
    label: str
    description: str
    stems: tuple[str, ...]
    engine: str  # "demucs" or "audio-separator"
    passes: int = 1  # tqdm bars per run: a bag of models draws one per model
    checkpoint: str | None = None
    overlap: float | None = None  # audio-separator: windows per window length (1.1: 10 % overlap)
    shifts: int | None = None  # Demucs: passes over randomly shifted input, averaged
    seconds_per_audio_second: float = 1.0  # CPU time per second of music on the test laptop
    offered: bool = True  # False: kept only so earlier projects can be separated again


# Chosen in the listening studies (repository separate-music-instruments-research): the best of the fast
# models and the best model at an acceptable speed (overlap 1 sounds like overlap 2, 1.6-2.5x faster; 1.1 with the
# Tukey join of _SMOOTH_WINDOWS removes the clicks at the window joins).
_MODELS = {
    "hdemucs_mmi": _Model(
        "Demucs, fast",
        "Fast separation into four stems: guitar and keys go to Other.",
        _FOUR, "demucs", passes=2, shifts=2, seconds_per_audio_second=1.2,
    ),
    "bs_roformer_sw": _Model(
        "BS-RoFormer SW",
        "Sounds clearly better, six stems with separate guitar and piano, but many times slower.",
        _SIX, "audio-separator", checkpoint="BS-Roformer-SW.ckpt", overlap=1.1, seconds_per_audio_second=7.1,
    ),
    "htdemucs_6s": _Model("Demucs htdemucs_6s", "The earlier fast six-stem model.", _SIX, "demucs",
                          seconds_per_audio_second=0.9, offered=False),
}
# «Improve quality» re-separates a project with this model.
BEST_MODEL = "bs_roformer_sw"
# SHA-256 of every weights file a model runs, checked before use (Hugging Face's LFS hashes confirm the Demucs
# ones). Demucs 4.1 builds the model class named in the file's own metadata, so a swapped file could run any code;
# its child runs offline, on exactly the files checked here. Repository None: files in model_dir (audio-separator).
_WEIGHTS = {
    "hdemucs_mmi": ("adefossez/Demucs-hdemucs_mmi", {
        "hdemucs_mmi.yaml": "be8b1c6ef2ca406c620917f3d94c15a0d240718604ce89bfa6765bcc52631f05",
        "75fc33f5.safetensors": "c6e881004aca0f7572a50fda722620d98ea331ecc6c18abd0214e67fcca3c4ba"}),
    "htdemucs_6s": ("adefossez/HTDemucs-6s", {
        "htdemucs_6s.yaml": "207405151270af8fd81c2373c25d27950916682ac91dca7884a11ce13dad6f58",
        "5c90dfd2.safetensors": "d2a1745f0744721f6b8ca5bf469b67c651ea5ed1b52998cab033b2158609d411"}),
    "bs_roformer_sw": (None, {
        "BS-Roformer-SW.ckpt": "24e7d35ee9c64415673d3fd33e06a67cac2c103c5df6267ba1576459c775916e",
        "BS-Roformer-SW.yaml": "b558996f1e25eb48798bd6502505a5de94c4f966d6edfb1a0420f06cc40b501a"}),
}


def sha256_file(path: Path) -> str:
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()
# BS-RoFormer runs 9.3-second windows and joins them weighted by a Hamming window, which stays at 0.08 at its ends:
# with overlap 1 every join clicked (bass most), and with a narrow overlap the next window cuts in at a third of the
# sound. A Tukey window, flat and falling to 0 exactly over the overlap, crossfades the windows instead (2026-12-12,
# no click heard at overlap 1.1, ~10 % more work). The chunk step is made whole: a fractional overlap gives a float.
_SMOOTH_WINDOWS = (
    "from audio_separator.separator.architectures import mdxc_separator as m\n"
    "from scipy.signal import windows\n"
    "_starts = m.MDXCSeparator._roformer_chunk_starts\n"
    "m.MDXCSeparator._roformer_chunk_starts = staticmethod(lambda n, c, s: _starts(n, c, int(s)))\n"
    "m.signal.windows.hamming = lambda n: windows.tukey(n, 2 * (n - int(n // a['overlap'])) / (n - 1))\n"
)
# Runs audio-separator in its own process so its memory is freed after every song. It writes the stems with soundfile
# (float, like its float WAV input) and reads only that WAV, so it needs no system ffmpeg: its check for one is skipped.
# ONNX Runtime for Windows ignores ORT_DISABLE_TELEMETRY (it hands its events to Windows): the call turns them off.
_AUDIO_SEPARATOR = (
    "import json, sys\n"
    "import onnxruntime\n"
    "onnxruntime.disable_telemetry_events()\n"
    "from audio_separator.separator import Separator\n"
    "Separator.check_ffmpeg_installed = lambda self: None\n"
    "a = json.loads(sys.argv[1])\n"
    + _SMOOTH_WINDOWS +
    "s = Separator(output_dir=a['out'], model_file_dir=a['models'], output_format='WAV', normalization_threshold=1.0,\n"
    "              use_soundfile=True,\n"
    "              mdxc_params={'segment_size': 256, 'override_model_segment_size': False, 'batch_size': 1,\n"
    "                           'overlap': a['overlap'], 'pitch_shift': 0})\n"
    "s.load_model(model_filename=a['checkpoint'])\n"
    "s.separate(a['input'])\n"
)


def detect_compute_devices(torch_module=None) -> tuple[str, ...]:
    """Return devices usable by the installed PyTorch build in preference order: CUDA, MPS, CPU."""
    if torch_module is None:
        try:
            import torch as torch_module
        except Exception:
            return ("cpu",)
    try:
        devices = []
        if torch_module.cuda.is_available():
            devices.append("cuda")
        mps_backend = getattr(getattr(torch_module, "backends", None), "mps", None)
        if mps_backend is not None and mps_backend.is_available():
            devices.append("mps")
        return (*devices, "cpu")
    except Exception:
        return ("cpu",)


logger = logging.getLogger("audio_stems.separator")
# tqdm prints "45%|####  | 52.6/117.0 [00:30<00:37, ...]" to stderr, redrawn with \r.
_TQDM = re.compile(rb"(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?) \[")
_INPUT_PEAK = 0.5
_BLOCK_FRAMES = 1 << 20
# A longer song is separated in parts of this length. BS-RoFormer on a 31.7-minute song (2026-12-12, 15 minutes each):
# whole 12.6 GB private memory and 2.0 song minutes done, 5-minute parts 4.7 GB / 2.1, 2-minute 3.8 GB / 2.6, 1-minute
# 3.5 GB / 2.5 (more seams for no gain).
PART_SECONDS = 120.0
PARTS_FROM_SECONDS = 300.0  # a song up to 5 minutes runs whole: no seams where the memory is not short
_PART_OVERLAP_SECONDS = 10.0


def run_with_progress(command: list[str], passes: int, progress: Callable[[float], None] | None) -> None:
    """Run a separator CLI and turn its tqdm bars, one per model pass, into 0..1 progress."""
    # Unbuffered: tqdm redraws with a carriage return and no newline, which a buffered child would hold back until exit.
    # Offline hub: Demucs must not fetch a newer model than the one verify_weights checked.
    process = subprocess.Popen(
        command, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
        env={**os.environ, "PYTHONUNBUFFERED": "1", "HF_HUB_OFFLINE": "1"},
    )
    done, last, reported, pending, tail = 0, 0.0, None, b"", b""
    assert process.stderr is not None
    try:
        while chunk := process.stderr.read1(4096):
            tail = (tail + chunk)[-4096:]
            *lines, pending = re.split(rb"[\r\n]", pending + chunk)
            # tqdm writes "\r<bar>", so the newest bar is the unterminated tail; it is read again once complete.
            for line in (*lines, pending):
                match = _TQDM.search(line)
                if not match or float(match[2]) <= 0:
                    continue
                fraction = min(1.0, float(match[1]) / float(match[2]))
                if fraction < last - 0.5:  # a new bar: the next model pass started
                    done += 1
                last = fraction
                value = min(1.0, (done + fraction) / passes)
                if progress is not None and value != reported:
                    reported = value
                    progress(value)
    except BaseException:  # a cancel raised by the progress callback (or Ctrl+C): the model must not run on alone
        process.kill()
        process.wait()
        raise
    if process.wait():
        logger.error("Separator failed: %s", tail.decode("utf-8", "replace")[-1500:], extra={"event": "separation_failed"})
        raise subprocess.CalledProcessError(process.returncode, command, stderr=tail)


def audio_duration(path: Path) -> float | None:
    """Length from the container header (ffmpeg reads no audio for this); None when unknown."""
    try:
        result = subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), "-hide_banner", "-i", str(path)],
                                capture_output=True, text=True, errors="replace", timeout=30)
    except (OSError, subprocess.SubprocessError):
        return None
    match = re.search(r"Duration: (\d+):(\d\d):(\d\d(?:\.\d+)?)", result.stderr)
    return int(match[1]) * 3600 + int(match[2]) * 60 + float(match[3]) if match else None


def decode_to_wav(source: Path, target: Path) -> float:
    """Decode the source to float WAV with the ffmpeg bundled by imageio-ffmpeg (no system ffmpeg
    needed) and scale it to a 0.5 peak. Demucs is scale-invariant but clamps its float output to
    +-1, so the headroom keeps loud stems from clipping. Returns the applied level."""
    decoded = target.with_name(target.stem + ".decoded.wav")
    command = [imageio_ffmpeg.get_ffmpeg_exe(), "-v", "error", "-y", "-i", str(source), "-vn", "-c:a", "pcm_f32le", str(decoded)]
    try:
        subprocess.run(command, check=True, capture_output=True)
        with soundfile.SoundFile(decoded) as audio:
            peak = max((float(abs(block).max()) for block in audio.blocks(_BLOCK_FRAMES, dtype="float32")), default=0.0)
            level = _INPUT_PEAK / peak if peak > 0 else 1.0
            audio.seek(0)
            with soundfile.SoundFile(target, "w", audio.samplerate, audio.channels, "FLOAT") as output:
                for block in audio.blocks(_BLOCK_FRAMES, dtype="float32"):
                    output.write(block * level)
    except (OSError, RuntimeError, subprocess.CalledProcessError) as exc:  # libsndfile raises RuntimeError
        raise AdapterError("Audio could not be decoded for separation", FailureCategory.PERMANENT) from exc
    finally:
        decoded.unlink(missing_ok=True)
    return level


class StemSeparator:
    """Run the chosen model and return its float WAV stems."""

    def __init__(self, model_dir: Path | None = None, part_seconds: float = PART_SECONDS,
                 parts_from_seconds: float = PARTS_FROM_SECONDS) -> None:
        # Weights that audio-separator downloads; Demucs keeps its own in the torch hub cache.
        self.model_dir = model_dir or data_home() / "models"
        self.part_seconds = part_seconds
        self.parts_from_seconds = parts_from_seconds

    def available_models(self) -> tuple[SeparatorModel, ...]:
        # The capability endpoint is intentionally independent of loading weights.
        return tuple(SeparatorModel(name, m.stems, m.label, m.description, m.seconds_per_audio_second)
                     for name, m in _MODELS.items() if m.offered)

    def model_stems(self, model_name: str) -> tuple[str, ...]:
        if model_name not in _MODELS:
            raise AdapterError("Unsupported separation model", FailureCategory.INVALID_INPUT)
        return _MODELS[model_name].stems

    def verify_weights(self, model_name: str, hub=None) -> None:
        """Fail unless the model's weights files match their pinned SHA-256. Demucs files are fetched from the
        hub first when missing; audio-separator downloads its own, so an absent one is checked after the run."""
        repository, files = _WEIGHTS[model_name]
        for name, expected in files.items():
            if repository is None:
                path = self.model_dir / name
                if not path.is_file():
                    continue
            else:
                if hub is None:
                    import huggingface_hub as hub
                cached = hub.try_to_load_from_cache(repository, name)
                try:
                    path = Path(cached if isinstance(cached, str) else hub.hf_hub_download(repository, name))
                except Exception as exc:  # no network on the first use: try again later
                    raise AdapterError("Model weights could not be downloaded", FailureCategory.TRANSIENT) from exc
            if sha256_file(path) != expected:
                logger.error("Weights file %s does not match its pinned hash", path, extra={"event": "separation_failed"})
                raise AdapterError("Model weights failed the integrity check", FailureCategory.PERMANENT)

    def resolve_device(self, configured: str) -> str:
        return detect_compute_devices()[0] if configured == "auto" else configured

    def separate(
        self,
        audio_path: Path,
        output_dir: Path,
        options: SeparationOptions,
        progress: Callable[[float], None] | None = None,
    ) -> SeparationResult:
        self.validate_options(options)
        self.verify_weights(options.model_name)
        output_dir.mkdir(parents=True, exist_ok=True)
        decoded = output_dir / f"{audio_path.stem}.wav"
        level = decode_to_wav(audio_path, decoded)
        # Float stems at 44.1 kHz take about as much space each as the 48 kHz float decode,
        # and the FLAC copies are written while the float files still exist.
        model = _MODELS[options.model_name]
        needed = decoded.stat().st_size * (len(model.stems) + 1)
        free = shutil.disk_usage(output_dir).free
        if free < needed:
            decoded.unlink(missing_ok=True)
            raise disk_full_error(needed, free)
        try:
            if soundfile.info(str(decoded)).duration <= max(self.parts_from_seconds, self.part_seconds + _PART_OVERLAP_SECONDS):
                files = self._run(model, options, decoded, output_dir, progress)
            else:
                files = self._run_in_parts(model, options, decoded, output_dir, progress)
        except subprocess.CalledProcessError as exc:
            if shutil.disk_usage(output_dir).free < needed // 2:
                raise disk_full_error(needed, shutil.disk_usage(output_dir).free) from exc
            # The last line of its output names the cause in the job's log record (the user sees the category only).
            cause = next((line for line in reversed((exc.stderr or b"").decode("utf-8", "replace").splitlines()) if line.strip()), "")
            raise AdapterError(f"Separator exited with status {exc.returncode}: {cause.strip()}".rstrip(": "),
                               FailureCategory.PERMANENT) from exc
        except FileNotFoundError as exc:
            raise AdapterError("Separator executable is unavailable", FailureCategory.PERMANENT) from exc
        except OSError as exc:
            raise AdapterError("Separator could not be started", FailureCategory.TRANSIENT) from exc
        finally:
            decoded.unlink(missing_ok=True)

        if model.engine != "demucs":
            self.verify_weights(options.model_name)  # weights audio-separator downloaded during this run
        artifacts = tuple(StemArtifact(name, files[name]) for name in model.stems if name in files and files[name].is_file())
        if len(artifacts) != len(model.stems):
            raise AdapterError("Separator did not produce all expected stems", FailureCategory.PERMANENT)
        return SeparationResult(artifacts, level)

    def _run(self, model: _Model, options: SeparationOptions, audio: Path, output_dir: Path,
             progress: Callable[[float], None] | None) -> dict[str, Path]:
        """Run the model's command line on one float WAV; return the stem files it wrote by stem name."""
        # Float output without per-stem rescaling, which would shift the balance; storage scales
        # all stems by one gain instead.
        if model.engine == "demucs":
            command = [
                sys.executable, "-m", "demucs", "-n", options.model_name,
                "-d", options.device, "-o", str(output_dir), "--float32", "--clip-mode", "none",
                *(["--shifts", str(model.shifts)] if model.shifts else []), str(audio),
            ]
        else:
            arguments = {"out": str(output_dir / options.model_name), "models": str(self.model_dir),
                         "checkpoint": model.checkpoint, "overlap": model.overlap, "input": str(audio)}
            command = [sys.executable, "-c", _AUDIO_SEPARATOR, json.dumps(arguments)]
        run_with_progress(command, model.passes, progress)
        model_output = output_dir / options.model_name
        if model.engine == "demucs":
            # Demucs writes <model>/<track>/<stem>.wav
            candidates = sorted((path for path in model_output.iterdir() if path.is_dir()), key=lambda p: p.name) if model_output.is_dir() else []
            track_dir = next((path for path in candidates if path.name == audio.stem), candidates[0] if candidates else None)
            return {path.stem: path for path in track_dir.glob("*.wav")} if track_dir else {}
        # audio-separator writes <track>_(Vocals)_<checkpoint>.wav
        return {path.stem.split("_(", 1)[1].split(")", 1)[0].lower(): path for path in model_output.glob("*_(*)*.wav")}

    def _run_in_parts(self, model: _Model, options: SeparationOptions, decoded: Path, output_dir: Path,
                      progress: Callable[[float], None] | None) -> dict[str, Path]:
        """A long song in parts of part_seconds that overlap by _PART_OVERLAP_SECONDS, so the model holds a short
        song in memory, not the whole one. Each stem is joined with a linear crossfade over the overlap (the parts'
        stems estimate the same signal there) and written as it comes, by position in the song."""
        info = soundfile.info(str(decoded))
        rate, frames = info.samplerate, info.frames
        part, overlap = round(self.part_seconds * rate), round(_PART_OVERLAP_SECONDS * rate)
        starts = [max(0, k * part - overlap) for k in range(-(-frames // part))]
        ends = [min(frames, (k + 1) * part) for k in range(len(starts))]
        joined, part_dir = output_dir / "joined", output_dir / "part"
        joined.mkdir(exist_ok=True)
        writers: dict[str, soundfile.SoundFile] = {}
        tails: dict[str, np.ndarray] = {}  # the end of the last part, from the next part's start on
        try:
            for k, (begin, end) in enumerate(zip(starts, ends)):
                shutil.rmtree(part_dir, ignore_errors=True)
                part_dir.mkdir()
                piece_input = part_dir / decoded.name
                with soundfile.SoundFile(decoded) as source:
                    source.seek(begin)
                    soundfile.write(piece_input, source.read(end - begin, dtype="float32", always_2d=True), rate, "FLOAT")
                files = self._run(model, options, piece_input, part_dir,
                                  None if progress is None else lambda value, k=k: progress((k + value) / len(starts)))
                if set(files) != set(model.stems):
                    return {}  # reported as missing stems by the caller
                for name, path in files.items():
                    piece, out_rate = soundfile.read(path, dtype="float32", always_2d=True)
                    if name not in writers:
                        writers[name] = soundfile.SoundFile(joined / f"{name}.wav", "w", out_rate, piece.shape[1], "FLOAT")
                    tail = tails.get(name, piece[:0])
                    n = min(len(tail), len(piece))
                    fade = np.linspace(0.0, 1.0, n, dtype=np.float32)[:, None]
                    writers[name].write(tail[:n] * (1 - fade) + piece[:n] * fade)
                    if k + 1 < len(starts):
                        keep = round(starts[k + 1] * out_rate / rate) - round(begin * out_rate / rate)
                        writers[name].write(piece[n:keep])
                        tails[name] = piece[keep:]
                    else:
                        writers[name].write(piece[n:])
        finally:
            for writer in writers.values():
                writer.close()
            shutil.rmtree(part_dir, ignore_errors=True)
        return {name: joined / f"{name}.wav" for name in writers}

    def validate_options(self, options: SeparationOptions) -> None:
        if options.model_name not in _MODELS:
            raise AdapterError("Unsupported separation model", FailureCategory.INVALID_INPUT)
        if options.device != "auto" and options.device not in detect_compute_devices():
            raise AdapterError("Unsupported compute device", FailureCategory.INVALID_INPUT)


def main(argv: list[str]) -> int:
    """`python -m audio_stems.separator <audio> <work dir> <model>`: one separation for the native desktop app.
    Prints «progress <0..1>» lines, then one JSON line {"stems": {name: float WAV}, "level": input level}; on a
    failure «error <message>» (the worker's message, which the app translates) and status 1."""
    audio, work, model_name = Path(argv[0]), Path(argv[1]), argv[2]
    separator = StemSeparator()
    try:
        device = separator.resolve_device(os.environ.get("AUDIO_STEMS_MODEL_DEVICE", "auto"))
        result = separator.separate(audio, work, SeparationOptions(model_name, device),
                                    lambda value: print(f"progress {value:.4f}", flush=True))
    except AdapterError as error:
        print(f"error {error}", flush=True)
        return 1
    print(json.dumps({"stems": {s.name: str(s.path) for s in result.stems}, "level": result.level}), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
