import json

import numpy as np
import soundfile

from audio_stems.db import SqliteMetadataStore
from audio_stems.library import export
from audio_stems.storage import LocalMediaStorage

NOW = "2027-01-02T00:00:00+00:00"


def test_export_lists_separated_projects_with_files_and_waveforms_and_writes_nothing(tmp_path):
    database = tmp_path / "audio_stems.db"
    repository = SqliteMetadataStore(database)
    root = tmp_path / "Music"
    stem = root / "Stems" / "Song" / "vocals.flac"
    stem.parent.mkdir(parents=True)
    soundfile.write(stem, np.full((44100, 2), 0.25, dtype=np.float32), 44100, subtype="PCM_16")
    with repository._connection() as db:
        db.execute("INSERT INTO clients VALUES ('local', 'Local', ?)", (NOW,))
        db.execute("INSERT INTO batches (id, owner_id, submission_method, status, created_at, updated_at) VALUES ('b', 'local', 'web', 'completed', ?, ?)", (NOW, NOW))
        for project, status in (("p1", "completed"), ("p2", "separating")):
            db.execute("INSERT INTO projects (id, owner_id, input_type, input_value, title, created_at, updated_at, name) VALUES (?, 'local', 'search_query', 'Song', 'Song', ?, ?, ?)",
                       (project, NOW, NOW, "Mine" if project == "p1" else None))
            db.execute("INSERT INTO jobs (id, batch_id, project_id, owner_id, input_type, normalized_source, status, created_at, updated_at, start_seconds, separation_options_json) "
                       "VALUES (?, 'b', ?, 'local', 'search_query', 'Song', ?, ?, ?, 0.5, '{\"model_name\": \"hdemucs_mmi\"}')", ("j" + project, project, status, NOW, NOW))
        db.execute("INSERT INTO media_assets (id, job_id, asset_type, stem_name, storage_key, media_format, byte_size, created_at) "
                   "VALUES ('a1', 'jp1', 'stem', 'vocals', 'Stems/Song/vocals.flac', 'flac', ?, ?)", (stem.stat().st_size, NOW))
        db.execute("INSERT INTO media_assets (id, job_id, asset_type, stem_name, storage_key, media_format, byte_size, created_at) "
                   "VALUES ('a2', 'jp1', 'stem', 'drums', '../outside.flac', 'flac', 1, ?)", (NOW,))
        for kind, status in (("beats", "done"), ("chords", "running"), ("upgrade", "done")):
            db.execute("INSERT INTO analyses (project_id, kind, status, request_json, result_json, updated_at) VALUES ('p1', ?, ?, '{}', ?, ?)",
                       (kind, status, '{"beats": [0.5, 1.0]}' if status == "done" else None, NOW))
    before = database.read_bytes()

    projects = export(database, LocalMediaStorage(root))

    assert database.read_bytes() == before
    assert [p["project_id"] for p in projects] == ["p1"]  # one being separated belongs to the worker
    project = projects[0]
    assert (project["name"], project["start_seconds"], project["model_name"]) == ("Mine", 0.5, "hdemucs_mmi")
    [asset] = project["assets"]  # a key outside the storage root is left out
    assert asset["path"] == str(stem) and asset["available"]
    assert project["analyses"] == {"beats": {"beats": [0.5, 1.0]}}  # only finished ones, and no upgrade
    assert len(asset["waveforms"]["1024"]["levels"]) <= 1024 and len(asset["waveforms"]["8192"]["levels"]) <= 8192
    json.dumps(projects)


def test_export_skips_the_waveforms_the_native_app_keeps(tmp_path):
    database = tmp_path / "audio_stems.db"
    repository = SqliteMetadataStore(database)
    stem = tmp_path / "Music" / "v.flac"
    stem.parent.mkdir()
    soundfile.write(stem, np.zeros((4410, 2), dtype=np.float32), 44100, subtype="PCM_16")
    with repository._connection() as db:
        db.execute("INSERT INTO clients VALUES ('local', 'Local', ?)", (NOW,))
        db.execute("INSERT INTO batches (id, owner_id, submission_method, status, created_at, updated_at) VALUES ('b', 'local', 'web', 'completed', ?, ?)", (NOW, NOW))
        db.execute("INSERT INTO projects (id, owner_id, input_type, input_value, created_at, updated_at) VALUES ('p', 'local', 'local_file', 'v.flac', ?, ?)", (NOW, NOW))
        db.execute("INSERT INTO jobs (id, batch_id, project_id, owner_id, input_type, normalized_source, status, created_at, updated_at) VALUES ('j', 'b', 'p', 'local', 'local_file', 'v', 'completed', ?, ?)", (NOW, NOW))
        db.execute("INSERT INTO media_assets (id, job_id, asset_type, stem_name, storage_key, media_format, byte_size, created_at) VALUES ('a', 'j', 'stem', 'vocals', 'v.flac', 'flac', 1, ?)", (NOW,))
    [project] = export(database, LocalMediaStorage(tmp_path / "Music"), frozenset({"a"}))
    assert "waveforms" not in project["assets"][0]
