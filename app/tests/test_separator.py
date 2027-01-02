import json
import math
from pathlib import Path
import struct
import subprocess
import sys
import time
import wave

import imageio_ffmpeg
import numpy as np
import pytest
import soundfile

import audio_stems.separator as separator_module
from audio_stems.models import AdapterError, FailureCategory, SeparationOptions, SeparationResult, StemArtifact
from audio_stems.models import OperationCancelled
from audio_stems.separator import StemSeparator, audio_duration, decode_to_wav, detect_compute_devices, run_with_progress

_REAL_VERIFY = StemSeparator.verify_weights


@pytest.fixture(autouse=True)
def _no_weights_download(monkeypatch):
    # Unit tests never fetch model weights; verify_weights has its own tests below.
    monkeypatch.setattr(StemSeparator, "verify_weights", lambda self, model_name, hub=None: None)


def test_separator_reports_model_names_and_supported_options():
    separator = StemSeparator()

    models = separator.available_models()

    stems = {model.name: model.stems for model in models}
    # The fast and the quality model chosen in the listening studies; htdemucs_6s is no longer offered.
    assert set(stems) == {"hdemucs_mmi", "bs_roformer_sw"}
    assert stems["hdemucs_mmi"] == ("vocals", "drums", "bass", "other")
    assert stems["bs_roformer_sw"] == ("vocals", "drums", "bass", "guitar", "piano", "other")
    assert all(model.label and model.description for model in models)
    speed = {model.name: model.seconds_per_audio_second for model in models}
    assert speed == {"hdemucs_mmi": 1.2, "bs_roformer_sw": 7.1}  # estimates for the test laptop
    assert separator.model_stems("bs_roformer_sw") == stems["bs_roformer_sw"]
    # Earlier projects keep their model for «Separate again».
    assert separator.model_stems("htdemucs_6s") == stems["bs_roformer_sw"]
    with pytest.raises(AdapterError):
        separator.model_stems("made-up-model")


def test_device_detection_lists_only_available_torch_backends_in_priority_order():
    class Torch:
        class cuda:
            @staticmethod
            def is_available():
                return True

        class backends:
            class mps:
                @staticmethod
                def is_available():
                    return True

    assert detect_compute_devices(Torch) == ("cuda", "mps", "cpu")


def test_device_detection_handles_cpu_only_and_backend_errors():
    class CpuOnlyTorch:
        class cuda:
            @staticmethod
            def is_available():
                return False

        class backends:
            class mps:
                @staticmethod
                def is_available():
                    return False

    class BrokenTorch:
        class cuda:
            @staticmethod
            def is_available():
                raise RuntimeError("backend probe failed")

    cpu = ("cpu",)
    assert detect_compute_devices(CpuOnlyTorch) == cpu
    assert detect_compute_devices(BrokenTorch) == cpu


def test_device_detection_falls_back_to_cpu_when_torch_is_missing(monkeypatch):
    import builtins

    original_import = builtins.__import__

    def without_torch(name, *args, **kwargs):
        if name == "torch":
            raise ImportError("torch is missing")
        return original_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", without_torch)
    assert detect_compute_devices() == ("cpu",)


def test_separator_passes_selected_model_and_device(monkeypatch, tmp_path):
    calls = []

    def fake_run(command, *, check, **_kwargs):
        calls.append((command, check))
        if "-m" not in command:  # the bundled ffmpeg decoding the source first
            _decode_only(command)
            return
        result = tmp_path / "output" / "htdemucs_6s" / "source"
        result.mkdir(parents=True)
        for name in ("vocals", "drums", "bass", "guitar", "piano", "other"):
            (result / f"{name}.wav").write_bytes(b"wav")

    monkeypatch.setattr("audio_stems.separator.subprocess.run", fake_run)
    monkeypatch.setattr("audio_stems.separator.run_with_progress", lambda command, _passes, _progress: fake_run(command, check=True))
    source = tmp_path / "source.wav"
    source.write_bytes(b"RIFF0000WAVE")
    options = SeparationOptions("htdemucs_6s", "cpu")

    result = StemSeparator().separate(source, tmp_path / "output", options)

    decode, _ = calls[0]
    assert decode[0] == imageio_ffmpeg.get_ffmpeg_exe() and decode[decode.index("-i") + 1] == str(source)
    command, checked = calls[1]
    assert checked is True
    assert command[-1] == str(tmp_path / "output" / "source.wav")  # Demucs gets the decoded, scaled copy
    assert result.level == 2.0  # the fake decode peaks at 0.25, scaled to 0.5
    assert command[command.index("-n") + 1] == "htdemucs_6s"
    assert command[command.index("-d") + 1] == "cpu"
    assert "--shifts" not in command and "--overlap" not in command
    # Float output with no per-stem clipping control; storage applies one shared gain later.
    assert "--float32" in command and command[command.index("--clip-mode") + 1] == "none"
    assert not Path(command[-1]).exists() and not Path(decode[-1]).exists()  # decoded copies are removed
    assert len(result.stems) == 6


def test_fast_model_runs_hdemucs_mmi_with_two_shifts(monkeypatch, tmp_path):
    commands = []

    def fake_run(command, *, check, **_kwargs):
        if "-m" not in command:
            _decode_only(command)
            return
        commands.append(command)
        result = tmp_path / "output" / "hdemucs_mmi" / "source"
        result.mkdir(parents=True)
        for name in ("vocals", "drums", "bass", "other"):
            (result / f"{name}.wav").write_bytes(b"wav")

    monkeypatch.setattr("audio_stems.separator.subprocess.run", fake_run)
    passes = []
    monkeypatch.setattr("audio_stems.separator.run_with_progress",
                        lambda command, n, _progress: (passes.append(n), fake_run(command, check=True)))
    source = tmp_path / "source.wav"
    source.write_bytes(b"RIFF0000WAVE")

    result = StemSeparator().separate(source, tmp_path / "output", SeparationOptions("hdemucs_mmi", "cpu"))

    command = commands[0]
    assert command[command.index("-n") + 1] == "hdemucs_mmi"
    assert command[command.index("--shifts") + 1] == "2"
    assert command[-1] == str(tmp_path / "output" / "source.wav")
    assert passes == [2]  # one progress bar per shift
    assert [stem.name for stem in result.stems] == ["vocals", "drums", "bass", "other"]


@pytest.mark.parametrize("options", [SeparationOptions("made-up-model", "cpu")])
def test_separator_rejects_unsupported_model(options, tmp_path):
    with pytest.raises(AdapterError) as error:
        StemSeparator().separate(tmp_path / "source.wav", tmp_path / "out", options)

    assert error.value.category is FailureCategory.INVALID_INPUT


def test_separator_rejects_hardware_backend_that_is_not_available(monkeypatch, tmp_path):
    monkeypatch.setattr(
        "audio_stems.separator.detect_compute_devices",
        lambda: ("cpu",),
    )
    with pytest.raises(AdapterError) as error:
        StemSeparator().validate_options(SeparationOptions("htdemucs_6s", "mps"))
    assert error.value.category is FailureCategory.INVALID_INPUT


def _decode_only(command, **_kwargs):
    if "-m" not in command:  # ffmpeg: leave a decoded float file; Demucs: produce nothing
        soundfile.write(command[-1], np.full((32, 2), 0.25, np.float32), 48000, subtype="FLOAT")


@pytest.mark.parametrize("parts_from, lengths_expected, reported_expected", [
    (3.0, [8000, 10000, 10000, 6000], [0.25, 0.5, 0.75, 1.0]),  # 1 s parts, each but the first starting 0.25 s early
    (3.5, [28000], [1.0]),  # a song no longer than the threshold runs whole
])
def test_a_long_song_is_separated_in_overlapping_parts_and_joined_seamlessly(
        monkeypatch, tmp_path, parts_from, lengths_expected, reported_expected):
    song = np.stack([np.linspace(-0.4, 0.4, 28000), np.linspace(0.4, -0.4, 28000)], axis=1).astype(np.float32)
    monkeypatch.setattr("audio_stems.separator._PART_OVERLAP_SECONDS", 0.25)
    monkeypatch.setattr("audio_stems.separator.subprocess.run",
                        lambda command, **_: soundfile.write(command[-1], song, 8000, subtype="FLOAT"))
    lengths = []

    def model(command, _passes, progress):  # each stem: its input at twice the rate (as a model resampling to 44.1 kHz)
        piece, _ = soundfile.read(command[-1], dtype="float32", always_2d=True)
        lengths.append(len(piece))
        folder = Path(command[command.index("-o") + 1]) / "hdemucs_mmi" / Path(command[-1]).stem
        folder.mkdir(parents=True)
        for name in ("vocals", "drums", "bass", "other"):
            soundfile.write(folder / f"{name}.wav", np.repeat(piece, 2, axis=0), 16000, subtype="FLOAT")
        progress(1.0)

    monkeypatch.setattr("audio_stems.separator.run_with_progress", model)
    reported = []

    result = StemSeparator(part_seconds=1.0, parts_from_seconds=parts_from).separate(tmp_path / "song.webm", tmp_path / "out",
        SeparationOptions("hdemucs_mmi", "cpu"), progress=reported.append)

    assert lengths == lengths_expected
    assert reported == reported_expected
    for stem in result.stems:
        joined, rate = soundfile.read(stem.path, dtype="float32", always_2d=True)
        assert rate == 16000 and np.allclose(joined, np.repeat(song * result.level, 2, axis=0), atol=1e-6)
    assert not (tmp_path / "out" / "part").exists() and not (tmp_path / "out" / "song.wav").exists()


def test_separator_reports_missing_demucs_outputs_as_permanent(monkeypatch, tmp_path):
    monkeypatch.setattr("audio_stems.separator.subprocess.run", _decode_only)
    monkeypatch.setattr("audio_stems.separator.run_with_progress", lambda command, _passes, _progress: _decode_only(command, check=True))
    source = tmp_path / "source.wav"
    source.touch()

    with pytest.raises(AdapterError) as error:
        StemSeparator().separate(source, tmp_path / "out", SeparationOptions("htdemucs_6s", "cpu"))

    assert error.value.category is FailureCategory.PERMANENT


def test_auto_device_resolves_to_the_best_available_backend(monkeypatch):
    monkeypatch.setattr("audio_stems.separator.detect_compute_devices", lambda: ("mps", "cpu"))

    assert StemSeparator().resolve_device("auto") == "mps"
    assert StemSeparator().resolve_device("cpu") == "cpu"


def test_bundled_ffmpeg_decodes_audio_to_float_wav(tmp_path):
    source = tmp_path / "tone.wav"
    with wave.open(str(source), "wb") as out:
        out.setnchannels(2)
        out.setsampwidth(2)
        out.setframerate(48000)
        out.writeframes(b"".join(struct.pack("<hh", v, v) for v in (int(30000 * math.sin(i / 10)) for i in range(4800))))

    target = tmp_path / "decoded.wav"
    level = decode_to_wav(source, target)

    samples, rate = soundfile.read(target, dtype="float32")
    assert soundfile.info(target).subtype == "FLOAT" and rate == 48000 and samples.shape == (4800, 2)
    assert abs(np.abs(samples).max() - 0.5) < 1e-6  # scaled to a 0.5 peak for headroom
    assert abs(level * np.abs(samples).max() / 0.5 - level) < 1e-6 and 0.54 < level < 0.56
    assert sorted(path.name for path in tmp_path.iterdir()) == ["decoded.wav", "tone.wav"]


def test_undecodable_source_is_a_permanent_separation_failure(tmp_path):
    broken = tmp_path / "broken.webm"
    broken.write_bytes(b"not audio")
    with pytest.raises(AdapterError) as error:
        decode_to_wav(broken, tmp_path / "out.wav")
    assert error.value.category is FailureCategory.PERMANENT


def test_separation_stops_before_demucs_when_the_disk_is_too_full(monkeypatch, tmp_path):
    calls = []

    def fake_run(command, **kwargs):
        calls.append(command)
        _decode_only(command, **kwargs)

    monkeypatch.setattr("audio_stems.separator.subprocess.run", fake_run)
    monkeypatch.setattr("audio_stems.separator.run_with_progress", lambda command, _passes, _progress: fake_run(command, check=True))
    monkeypatch.setattr("audio_stems.separator.shutil.disk_usage", lambda _path: type("Usage", (), {"free": 10})())
    source = tmp_path / "source.webm"
    source.write_bytes(b"audio")

    with pytest.raises(AdapterError) as error:
        StemSeparator().separate(source, tmp_path / "out", SeparationOptions("htdemucs_6s", "cpu"))

    assert error.value.category is FailureCategory.DISK_FULL
    assert "Not enough disk space" in str(error.value) and "0 MB free" in str(error.value)
    assert len(calls) == 1  # only the decode ran
    assert not (tmp_path / "out" / "source.wav").exists()


_TQDM_SCRIPT = r"""
import sys
for total in (10.0, 10.0):  # two model passes, each redrawing its bar with \r like tqdm
    for done in (0.0, 2.5, 5.0, 10.0):
        sys.stderr.write(f"\r {int(done * 10)}%|##   | {done}/{total} [00:01<00:02, 1.0seconds/s]")
        sys.stderr.flush()
    sys.stderr.write("\n")
sys.exit(int(sys.argv[1]))
"""


def test_tqdm_bars_of_every_model_pass_become_one_rising_progress():
    seen = []
    run_with_progress([sys.executable, "-c", _TQDM_SCRIPT, "0"], 2, seen.append)

    assert seen == [0.0, 0.125, 0.25, 0.5, 0.625, 0.75, 1.0]


def test_a_failing_separator_run_raises_with_the_end_of_its_output():
    with pytest.raises(subprocess.CalledProcessError) as error:
        run_with_progress([sys.executable, "-c", _TQDM_SCRIPT, "3"], 1, None)
    assert error.value.returncode == 3 and b"10.0/10.0" in error.value.stderr


def test_roformer_runs_audio_separator_in_its_own_process_and_maps_its_file_names(monkeypatch, tmp_path):
    runs = []

    def fake_run(command, passes, progress):
        runs.append((command, passes))
        arguments = json.loads(command[-1])
        out = Path(arguments["out"])
        out.mkdir(parents=True)
        for stem in ("Vocals", "Drums", "Bass", "Guitar", "Piano", "Other"):
            (out / f"source_({stem})_BS-Roformer-SW.wav").write_bytes(b"RIFF")

    monkeypatch.setattr("audio_stems.separator.subprocess.run", _decode_only)
    monkeypatch.setattr("audio_stems.separator.run_with_progress", fake_run)
    source = tmp_path / "source.webm"
    source.write_bytes(b"audio")

    result = StemSeparator(tmp_path / "models").separate(source, tmp_path / "out", SeparationOptions("bs_roformer_sw", "cpu"))

    command, passes = runs[0]
    arguments = json.loads(command[-1])
    assert command[:2] == [sys.executable, "-c"] and "audio_separator.separator" in command[2]
    assert arguments["checkpoint"] == "BS-Roformer-SW.ckpt" and arguments["models"] == str(tmp_path / "models")
    assert arguments["overlap"] == 1.1  # windows joined by a Tukey crossfade, ~10 % more work than overlap 1
    assert arguments["input"] == str(tmp_path / "out" / "source.wav") and passes == 1
    assert [stem.name for stem in result.stems] == ["vocals", "drums", "bass", "guitar", "piano", "other"]
    assert result.stems[0].path.name == "source_(Vocals)_BS-Roformer-SW.wav"


_FAKE_AUDIO_SEPARATOR = """
import json, os, pathlib, subprocess


class Separator:
    def __init__(self, **kwargs):
        self.kwargs = kwargs

    def check_ffmpeg_installed(self):
        subprocess.check_output(["ffmpeg", "-version"])  # the real check: fails where no system ffmpeg is installed

    def load_model(self, model_filename):
        self.check_ffmpeg_installed()

    def separate(self, path):
        out = pathlib.Path(self.kwargs["output_dir"])
        out.mkdir(parents=True)
        (out / "kwargs.json").write_text(json.dumps(self.kwargs))
"""


def test_audio_separator_runs_without_a_system_ffmpeg(monkeypatch, tmp_path):
    # The user's Mac had none: audio-separator's own check stopped every run of the best model.
    package = tmp_path / "fake" / "audio_separator" / "separator"
    package.mkdir(parents=True)
    (package.parent / "__init__.py").write_text("")
    (package / "__init__.py").write_text(_FAKE_AUDIO_SEPARATOR)
    (package / "architectures").mkdir()
    (package / "architectures" / "__init__.py").write_text("")
    (package / "architectures" / "mdxc_separator.py").write_text(
        "from scipy import signal\nclass MDXCSeparator:\n    _roformer_chunk_starts = staticmethod(lambda n, c, s: [])\n")
    monkeypatch.setenv("PYTHONPATH", str(tmp_path / "fake"))
    monkeypatch.setenv("PATH", str(tmp_path))  # no ffmpeg anywhere
    arguments = {"out": str(tmp_path / "out"), "models": str(tmp_path), "checkpoint": "x.ckpt", "overlap": 1, "input": "in.wav"}

    run_with_progress([sys.executable, "-c", separator_module._AUDIO_SEPARATOR, json.dumps(arguments)], 1, None)

    kwargs = json.loads((tmp_path / "out" / "kwargs.json").read_text())
    assert kwargs["use_soundfile"] is True and kwargs["output_format"] == "WAV"  # soundfile writes without ffmpeg


def test_the_pinned_audio_separator_still_has_what_the_ffmpeg_bypass_relies_on():
    import inspect

    from audio_separator.separator import Separator

    assert "use_soundfile" in inspect.signature(Separator).parameters
    assert "self.check_ffmpeg_installed()" in inspect.getsource(Separator.setup_accelerated_inferencing_device)


def test_roformer_windows_are_joined_by_a_smooth_crossfade_in_the_pinned_audio_separator():
    # In a child process: the patch replaces scipy's Hamming window for the whole process.
    check = (
        "import json, sys\n"
        "import numpy as np\n"
        "a = {'overlap': 1.1}\n"
        + separator_module._SMOOTH_WINDOWS +
        "n = 409600\n"
        "step = int(n // 1.1)\n"
        "w = m.signal.windows.hamming(n)\n"
        "joined = w[step:] + w[:n - step]\n"
        "starts = m.MDXCSeparator._roformer_chunk_starts(3 * n, n, n / 1.1)\n"
        "import inspect\n"
        "source = inspect.getsource(m.MDXCSeparator)\n"
        "print(json.dumps({'ends': [float(w[0]), float(w[-1])], 'flat': float(w[n - step:step].min()),\n"
        "                  'joined': [float(joined.min()), float(joined.max())], 'jump': float(np.abs(np.diff(w)).max()),\n"
        "                  'starts': starts, 'hamming_used': 'signal.windows.hamming(chunk_size)' in source,\n"
        "                  'step': 'step = chunk_size // self.overlap' in source}))\n"
    )
    result = json.loads(subprocess.run([sys.executable, "-c", check], capture_output=True, text=True, check=True).stdout)

    assert result["hamming_used"] and result["step"]  # what the patch replaces is still there
    assert result["ends"] == [0.0, 0.0] and result["flat"] == 1.0
    assert 0.9999 < result["joined"][0] and result["joined"][1] <= 1.0  # the two windows always add up to one
    assert result["jump"] < 1e-4  # no step anywhere, unlike Hamming's 0.08 edges
    assert result["starts"][:3] == [0, 372363, 744726]  # a whole step for a fractional overlap


def test_a_failed_separator_names_its_last_error_line_in_the_log(monkeypatch, tmp_path):
    def failing_run(command, passes, progress):
        raise subprocess.CalledProcessError(1, command, stderr=b"Traceback ...\nFileNotFoundError: no ffmpeg\n\n")

    monkeypatch.setattr("audio_stems.separator.subprocess.run", _decode_only)
    monkeypatch.setattr("audio_stems.separator.run_with_progress", failing_run)
    source = tmp_path / "source.webm"
    source.write_bytes(b"audio")

    with pytest.raises(AdapterError) as error:
        StemSeparator(tmp_path / "models").separate(source, tmp_path / "out", SeparationOptions("bs_roformer_sw", "cpu"))
    assert str(error.value) == "Separator exited with status 1: FileNotFoundError: no ffmpeg"
    assert error.value.category is FailureCategory.PERMANENT


def test_progress_arrives_while_the_separator_runs_not_at_its_exit():
    # Like tqdm in a pipe: carriage-return redraws, no explicit flush, then a pause before exit.
    script = "\n".join([
        "import sys, time",
        "sys.stderr.write('\\r 1/2 [00:01<00:01]')",
        "time.sleep(2)",
        "sys.stderr.write('\\r 2/2 [00:02<00:00]\\n')",
    ])
    started = time.perf_counter()
    seen = []
    run_with_progress([sys.executable, "-c", script], 1, lambda value: seen.append((value, time.perf_counter() - started)))
    finished = time.perf_counter() - started

    assert [value for value, _ in seen] == [0.5, 1.0]
    assert seen[0][1] < finished - 1.5  # the half-way value was not held back until exit


def test_the_song_length_is_read_from_the_header(tmp_path):
    path = tmp_path / "five.wav"
    soundfile.write(path, np.zeros((5 * 8000, 2), np.float32), 8000)
    broken = tmp_path / "broken.webm"
    broken.write_bytes(b"not audio")

    assert abs(audio_duration(path) - 5.0) < 0.05
    assert audio_duration(broken) is None


def test_every_model_has_pinned_weights():
    assert set(separator_module._WEIGHTS) == set(separator_module._MODELS)


def test_demucs_weights_are_fetched_when_missing_and_must_match_their_hash(monkeypatch, tmp_path):
    good, bad = tmp_path / "good.safetensors", tmp_path / "bad.safetensors"
    good.write_bytes(b"weights")
    bad.write_bytes(b"swapped")
    monkeypatch.setitem(separator_module._WEIGHTS, "hdemucs_mmi",
                        ("someone/model", {"m.safetensors": separator_module.sha256_file(good)}))
    downloads = []

    class Hub:
        def __init__(self, cached, file):
            self.cached, self.file = cached, file

        def try_to_load_from_cache(self, repository, name):
            return self.cached

        def hf_hub_download(self, repository, name):
            downloads.append((repository, name))
            if self.file is None:
                raise OSError("offline")
            return str(self.file)

    separator = StemSeparator(tmp_path)
    _REAL_VERIFY(separator, "hdemucs_mmi", Hub(None, good))  # not cached yet: downloaded, then checked
    assert downloads == [("someone/model", "m.safetensors")]
    _REAL_VERIFY(separator, "hdemucs_mmi", Hub(str(good), None))  # cached: no network
    assert len(downloads) == 1
    with pytest.raises(AdapterError) as swapped:
        _REAL_VERIFY(separator, "hdemucs_mmi", Hub(str(bad), None))
    assert swapped.value.category is FailureCategory.PERMANENT
    with pytest.raises(AdapterError) as offline:
        _REAL_VERIFY(separator, "hdemucs_mmi", Hub(None, None))
    assert offline.value.category is FailureCategory.TRANSIENT


def test_audio_separator_weights_are_checked_once_present(monkeypatch, tmp_path):
    monkeypatch.setitem(separator_module._WEIGHTS, "bs_roformer_sw", (None, {"m.ckpt": "0" * 64}))
    separator = StemSeparator(tmp_path)
    _REAL_VERIFY(separator, "bs_roformer_sw")  # not downloaded yet: audio-separator fetches it, checked after the run
    (tmp_path / "m.ckpt").write_bytes(b"swapped")
    with pytest.raises(AdapterError):
        _REAL_VERIFY(separator, "bs_roformer_sw")


def test_separator_children_run_with_the_hub_offline():
    run_with_progress([sys.executable, "-c", "import os, sys; sys.exit(os.environ.get('HF_HUB_OFFLINE') != '1')"], 1, None)


def test_a_cancel_from_the_progress_callback_stops_the_model_process():
    # A separator that would run for a minute, reporting a bar every 0.1 s: the cancel kills it at once.
    script = "import sys, time\nfor i in range(600):\n    sys.stderr.write(f'\\r{i}/600 [00:00<00:00]'); sys.stderr.flush(); time.sleep(0.1)"

    def cancel(_value):
        raise OperationCancelled()

    started = time.monotonic()
    with pytest.raises(OperationCancelled):
        run_with_progress([sys.executable, "-c", script], 1, cancel)
    assert time.monotonic() - started < 10


def test_onnx_runtime_sends_nothing_to_microsoft() -> None:
    """PRIVACY.md: its builds upload usage events unless this is set before it loads, in the separating process too."""
    result = subprocess.run([sys.executable, "-c", "import audio_stems, subprocess, sys; print(subprocess.check_output("
                             "[sys.executable, '-c', 'import os; print(os.environ[\"ORT_DISABLE_TELEMETRY\"], os.environ[\"HF_HUB_DISABLE_TELEMETRY\"])']).decode())"],
                            capture_output=True, text=True, check=True, cwd=Path(__file__).parents[1])
    assert result.stdout.strip() == "1 1"
    script = separator_module._AUDIO_SEPARATOR  # Windows: before anything else uses the library
    assert script.index("onnxruntime.disable_telemetry_events()") < script.index("import Separator")


def test_main_prints_progress_then_the_stems_and_level(tmp_path, monkeypatch, capsys):
    from audio_stems import separator as module

    def fake(self, audio_path, output_dir, options, progress=None):
        assert (audio_path, output_dir, options.model_name) == (tmp_path / "song.wav", tmp_path / "work", "hdemucs_mmi")
        progress(0.5)
        return SeparationResult((StemArtifact("vocals", output_dir / "vocals.wav"),), level=0.25)

    monkeypatch.setattr(module.StemSeparator, "separate", fake)
    assert module.main([str(tmp_path / "song.wav"), str(tmp_path / "work"), "hdemucs_mmi"]) == 0
    lines = capsys.readouterr().out.splitlines()
    assert lines[0] == "progress 0.5000"
    assert json.loads(lines[1]) == {"stems": {"vocals": str(tmp_path / "work" / "vocals.wav")}, "level": 0.25}


def test_main_prints_the_workers_message_on_a_failure(tmp_path, monkeypatch, capsys):
    from audio_stems import separator as module

    def fail(self, *args, **kwargs):
        raise AdapterError("Audio could not be decoded for separation", FailureCategory.PERMANENT)

    monkeypatch.setattr(module.StemSeparator, "separate", fail)
    assert module.main([str(tmp_path / "x.mp3"), str(tmp_path / "work"), "hdemucs_mmi"]) == 1
    assert capsys.readouterr().out == "error Audio could not be decoded for separation\n"
