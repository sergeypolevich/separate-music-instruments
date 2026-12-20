"""Song sections (version 31): the All-In-One port, its weights, the background analysis and the API."""
import hashlib
import os
from uuid import uuid4

import numpy as np
import pytest
import soundfile

from audio_stems import analysis, sections
from audio_stems.models import MediaAsset, MediaAssetType
from tests.test_analysis import add_song
from tests.test_plugins import _app


def _labels(spans, n):
    """Label probabilities: each (start s, end s, label) span sure of its label."""
    out = np.full((n, len(sections.LABELS)), 0.01, np.float32)
    for start, end, label in spans:
        out[int(start * sections.FPS):int(end * sections.FPS), sections.LABELS.index(label)] = 1
    return out


def test_boundaries_are_clear_peaks_and_parts_take_their_mean_label():
    n = 120 * sections.FPS
    boundary = np.full(n, 0.02, np.float32)
    for second, height in ((2, 0.9), (30, 0.8), (31, 0.3), (60, 0.7), (90, 0.85), (118, 0.9)):
        boundary[second * sections.FPS] = height  # 31 s: beside a higher one, not a boundary of its own
    spans = [(0, 2, "start"), (2, 30, "intro"), (30, 60, "verse"), (60, 90, "verse"), (90, 118, "chorus"), (118, 120, "end")]
    found = sections.sections(boundary, _labels(spans, n))
    # The silence at both ends joins its neighbour; two verses in a row are one part.
    assert found == [{"start": 0.0, "end": 30.0, "label": "intro"}, {"start": 30.0, "end": 90.0, "label": "verse"},
                     {"start": 90.0, "end": 120.0, "label": "chorus"}]
    assert sections.sections(np.zeros(0, np.float32), np.zeros((0, 10), np.float32)) == []


def test_the_spectrogram_has_100_frames_a_second_and_81_bands():
    signal = np.random.default_rng(0).standard_normal(sections.RATE * 2).astype(np.float32)
    spec = sections.spectrogram(signal)
    assert spec.shape == (200, 81) and np.isfinite(spec).all() and spec.min() >= 0
    assert sections.filters().shape == (81, 1024)


def test_a_small_model_of_the_same_shape_runs_on_four_stems():
    torch = pytest.importorskip("torch")
    config = {"dim_embed": 8, "num_heads": 2, "depth": 2, "dilation_factor": 2, "dilation_max": 4}
    model = sections._model_classes()(config).eval()
    with torch.inference_mode():
        out = model(torch.randn(4, 37, 81))
    assert out.shape == (37, 13)


def test_the_weights_are_downloaded_once_and_checked(tmp_path, monkeypatch):
    good = b"weights"
    monkeypatch.setattr(sections, "WEIGHTS", {"one.pth": hashlib.sha256(good).hexdigest()})
    fetched = []

    def download(url, path, content=good):
        fetched.append(url)
        open(path, "wb").write(content)

    assert sections.checkpoints(tmp_path, download) == [tmp_path / "allinone-one.pth"]
    sections.checkpoints(tmp_path, download)
    assert fetched == ["https://huggingface.co/taejunkim/allinone/resolve/main/one.pth"]  # once
    (tmp_path / "allinone-one.pth").write_bytes(b"tampered")
    with pytest.raises(RuntimeError, match="integrity"):
        sections.checkpoints(tmp_path, download)
    assert not (tmp_path / "allinone-one.pth").exists()  # fetched again next time


def test_detect_sections_reads_every_stem_and_answers_in_song_time(tmp_path, monkeypatch):
    torch = pytest.importorskip("torch")
    rate, seconds = sections.RATE, 40
    read = []
    monkeypatch.setattr(analysis, "decode_mono", lambda path, wanted: read.append((path.name, wanted)) or np.zeros(rate * seconds, np.float32))
    monkeypatch.setattr(sections, "checkpoints", lambda folder: ["a", "b"])
    n = seconds * sections.FPS
    boundary = np.full(n, -4.0, np.float32)
    boundary[20 * sections.FPS] = 4.0
    labels = np.log(_labels([(0, 20, "intro"), (20, 40, "chorus")], n))
    monkeypatch.setattr(sections, "load", lambda path: lambda x: torch.from_numpy(
        np.concatenate([np.zeros((n, 2), np.float32), boundary[:, None], labels], 1)))
    stems = {name: str(tmp_path / f"{name}.flac") for name in ("vocals", "drums", "bass", "guitar", "piano", "other")}

    result = analysis.detect_sections({"stem_paths": stems, "start_seconds": 1.5})

    assert sorted(name for name, _ in read) == sorted(f"{name}.flac" for name in stems) and {r for _, r in read} == {rate}
    assert result == {"sections": [{"start": 0.0, "end": 18.5, "label": "intro"}, {"start": 18.5, "end": 38.5, "label": "chorus"}],
                      "algorithm": sections.ALGORITHM}


def test_sections_are_found_in_the_background_from_all_the_stems(tmp_path):
    call, repository, storage, queued, _settings = _app(tmp_path)
    project_id = add_song(repository, storage)  # a vocals stem only, 1.25 s before the music
    assert call("GET", f"/api/v1/projects/{project_id}/sections").json()["status"] == "none"
    assert call("POST", f"/api/v1/projects/{project_id}/sections").status_code == 409  # no bass and drums
    job_id = repository.list_projects("local")[-1].job_id
    for name in ("bass", "drums", "other"):
        stem = storage.stem_file_target("Song", name, "song-1")
        soundfile.write(stem.path, np.zeros(8000, np.float32), 8000)
        repository.add_asset(MediaAsset(uuid4(), job_id, MediaAssetType.STEM, stem.storage_key, 4, name, "flac"))

    assert call("POST", f"/api/v1/projects/{project_id}/sections").status_code == 202 and queued
    seen = []

    def fake_detect(request):
        seen.append(request)
        return {"sections": [{"start": 0.0, "end": 9.0, "label": "verse"}], "algorithm": sections.ALGORITHM}

    analysis.run_queue(repository, fake_detect, kind="sections", tick=0.01)
    assert sorted(seen[0]["stem_paths"]) == ["bass", "drums", "other", "vocals"] and seen[0]["start_seconds"] == 1.25
    state = call("GET", f"/api/v1/projects/{project_id}/sections").json()
    assert state["status"] == "done" and state["result"]["sections"][0]["label"] == "verse" and state["outdated"] is False
    assert call("POST", f"/api/v1/projects/{project_id}/sections").status_code == 200  # found once

    analysis.run_queue(repository, lambda request: 1 / 0, kind="sections", tick=0.01)  # nothing queued: nothing runs
    repository.queue_analysis(project_id, "sections", seen[0], redo=True)
    analysis.run_queue(repository, lambda request: 1 / 0, kind="sections", tick=0.01)
    failed = call("GET", f"/api/v1/projects/{project_id}/sections").json()
    assert failed["status"] == "failed" and failed["error"] == "Could not find the sections of this song"
    assert call("POST", f"/api/v1/projects/{project_id}/sections").status_code == 202  # asked again after a failure


@pytest.mark.e2e
def test_the_real_models_find_sections_in_a_made_up_song(tmp_path, monkeypatch):
    """Opt-in: downloads the eight models (11 MB, into a temporary folder) and runs them on 60 s of two textures."""
    if os.getenv("RUN_LIVE_E2E") != "1":
        pytest.skip("Set RUN_LIVE_E2E=1 to download and run the All-In-One models")
    torch = pytest.importorskip("torch")
    torch.hub.set_dir(str(tmp_path))
    rate = sections.RATE
    t = np.arange(rate * 60) / rate
    calm, loud = t < 30, t >= 30
    drums = (np.sin(2 * np.pi * 2 * t) > 0.95) * np.random.default_rng(0).standard_normal(len(t)) * (0.2 + 0.6 * loud)
    stems = {"bass": 0.3 * np.sin(2 * np.pi * np.where(calm, 55, 73.4) * t), "drums": drums,
             "other": 0.2 * np.sin(2 * np.pi * np.where(calm, 220, 293.7) * t), "vocals": 0.2 * loud * np.sin(2 * np.pi * 440 * t)}
    paths = {}
    for name, signal in stems.items():
        paths[name] = str(tmp_path / f"{name}.flac")
        soundfile.write(paths[name], signal.astype(np.float32), rate)

    result = analysis.detect_sections({"stem_paths": paths, "start_seconds": 0.0})

    found = result["sections"]
    assert found and found[0]["start"] == 0.0 and abs(found[-1]["end"] - 60) < 0.5
    assert all(part["label"] in sections.LABELS for part in found)
