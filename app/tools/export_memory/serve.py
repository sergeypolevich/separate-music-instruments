"""The real Audio Stems API on a scratch folder, seeded with three projects (5, 10 and 20 minutes): four stereo stems
and a take recorded on the bass, taken from <material>/<minutes>/{vocals,drums,bass,other}.flac and take.wav.
save_export is wrapped here (not in the app) to log when the upload has arrived and when the FLAC is written, with the
server's memory. Folders never open (reveal does nothing), reports are never sent. Prints "READY <port>".
Usage: serve.py <scratch root> <material dir>"""
import json
import shutil
import socket
import sys
import time
from dataclasses import replace
from pathlib import Path
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
import psutil
import uvicorn

from audio_stems.api import create_app
from audio_stems.config import Settings
from audio_stems.db import SqliteMetadataStore
from audio_stems.models import (JobStatus, MediaAsset, MediaAssetType, SeparationOptions, SourceKind, SourceRequest,
                                YouTubeSourceAdapter)
from audio_stems.separator import StemSeparator
from audio_stems.storage import LocalMediaStorage

root, material = Path(sys.argv[1]), Path(sys.argv[2])
STEMS, MINUTES = ("vocals", "drums", "bass", "other"), (5, 10, 20)
root.mkdir(parents=True, exist_ok=True)
settings = replace(Settings.load(environ={}, dotenv_path=root / "missing.env"),
                   database_url=f"sqlite:///{(root / 'audio_stems.db').as_posix()}", storage_root=root / "Music",
                   temp_root=root / "tmp", analytics_file=root / "analytics.db")
repository = SqliteMetadataStore(root / "audio_stems.db")
storage = LocalMediaStorage(settings.storage_root, temp_root=settings.temp_root)
log = open(root / "server_events.jsonl", "a", encoding="utf-8")

if not (root / "seeded").exists():
    repository.set_plugin("practice", True)
    for minutes in MINUTES:
        title, seconds = f"Track {minutes} min", minutes * 60
        job = repository.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, title)],
                                      separation_options=SeparationOptions("hdemucs_mmi", "cpu")).job_ids[0]
        repository.update_project_source(job, f"track-{minutes}", title)
        for status, stage in ((JobStatus.DOWNLOADING, "download"), (JobStatus.DOWNLOADED, "download"),
                              (JobStatus.SEPARATING, "separation")):
            repository.transition_job(job, status, stage=stage)
        for stem in STEMS:
            target = storage.stem_file_target(title, stem, f"track-{minutes}", "flac")
            target.path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(material / str(minutes) / f"{stem}.flac", target.path)
            repository.add_asset(MediaAsset(uuid4(), job, MediaAssetType.STEM, target.storage_key,
                                            target.path.stat().st_size, stem_name=stem, media_format="flac"))
        repository.transition_job(job, JobStatus.COMPLETED, stage="separation")
        project = repository.job_project(job)
        # The take as Practice keeps it (mono 16-bit WAV with a 44-byte header), the whole song long. Over ~18 minutes
        # at 48 kHz the app itself would not keep it (the plugin's space is 100 MB a project); here it is put in place.
        path = storage.plugin_file("practice", project, "take-1-0.wav")
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(material / str(minutes) / "take.wav", path)
        repository.set_plugin_data("practice", project, {"stem": "bass", "takes": [{
            "stem": "bass", "at": "2026-01-01T00:00:00Z", "latency": 0,
            "runs": [{"file": "take-1-0.wav", "from": 0, "to": seconds}]}]})
    (root / "seeded").write_text("ok")

me = psutil.Process()
original = LocalMediaStorage.save_export


def measured(self, wav, title, kind, number=None):
    def event(name, **extra):
        info = me.memory_info()
        log.write(json.dumps({"t": time.time(), "event": name, "kind": kind, "rss": info.rss,
                              "private": getattr(info, "private", info.rss), **extra}) + "\n")
        log.flush()
    event("upload_received", wav_bytes=Path(wav).stat().st_size)
    path, number = original(self, wav, title, kind, number)
    event("flac_written", flac_bytes=path.stat().st_size)
    return path, number


LocalMediaStorage.save_export = measured
app = create_app(repository=repository, settings=settings, separator=StemSeparator(), storage=storage,
                 reveal=lambda path: None, source_adapter=YouTubeSourceAdapter(settings.allowed_source_hosts),
                 send_report=lambda report: None)
with socket.socket() as listener:
    listener.bind(("127.0.0.1", 0))
    port = listener.getsockname()[1]
print("READY", port, flush=True)
uvicorn.run(app, host="127.0.0.1", port=port, log_level="warning", log_config=None)
