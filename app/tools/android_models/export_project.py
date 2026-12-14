"""A project for the Android app, made by the desktop app itself: its stems plus the API answers the page reads.

The desktop server runs in a temporary folder with one completed project built from the given stems; what it
answers for that project is saved next to the stems, so the phone serves the same JSON the desktop does:

    <out>/<project_id>/project.json          GET /api/v1/projects/{id}
    <out>/<project_id>/<asset_id>.flac       the stems (16-bit FLAC, as the desktop stores them)
    <out>/<project_id>/<asset_id>.1024.json  GET /api/v1/assets/{id}/waveform
    <out>/<project_id>/<asset_id>.8192.json  GET /api/v1/assets/{id}/waveform?points=8192
    <out>/api/*.json                         the project-independent answers (list, queue, models, ...)

Run from app/:  .venv\\Scripts\\python.exe tools\\android_models\\export_project.py --stems <dir> --title <t> --out <dir>
Nothing outside the temporary folder and <out> is read or written.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
import tempfile
from dataclasses import replace
from pathlib import Path
from uuid import uuid4

import httpx
import soundfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from audio_stems.api import create_app  # noqa: E402
from audio_stems.config import Settings  # noqa: E402
from audio_stems.db import SqliteMetadataStore  # noqa: E402
from audio_stems.models import (  # noqa: E402
    JobStatus, MediaAsset, MediaAssetType, SeparationOptions, SourceKind, SourceRequest, YouTubeSourceAdapter)
from audio_stems.separator import StemSeparator  # noqa: E402
from audio_stems.storage import LocalMediaStorage  # noqa: E402

STEMS = ("vocals", "drums", "bass", "other")
GLOBAL = {"projects": "/api/v1/projects", "queue": "/api/v1/queue", "models": "/api/v1/models",
          "health": "/api/v1/health", "storage": "/api/v1/storage", "plugins": "/api/v1/plugins",
          "reports_install": "/api/v1/reports/install"}


def export(stems: Path, title: str, out: Path, work: Path) -> Path:
    settings = replace(Settings.load(environ={}, dotenv_path=work / "missing.env"),
                       database_url=f"sqlite:///{(work / 'db.sqlite').as_posix()}", storage_root=work / "media")
    store, storage = SqliteMetadataStore(work / "db.sqlite"), LocalMediaStorage(work / "media")
    receipt = store.create_batch("local", [SourceRequest(SourceKind.LOCAL_FILE, f"0000000000000000.wav/{title}.wav")],
                                 separation_options=SeparationOptions("htdemucs", "cpu"))
    job_id = receipt.job_ids[0]
    store.update_project_source(job_id, None, title)
    for state, stage in ((JobStatus.DOWNLOADING, "download"), (JobStatus.DOWNLOADED, "download"),
                         (JobStatus.SEPARATING, "separation"), (JobStatus.COMPLETED, "separation")):
        store.transition_job(job_id, state, stage=stage)
    files = {}
    for name in STEMS:
        audio, rate = soundfile.read(str(stems / f"{name}.wav"), dtype="float32")
        target = storage.stem_file_target(title, name, None, "flac").path
        target.parent.mkdir(parents=True, exist_ok=True)
        soundfile.write(str(target), audio, rate, subtype="PCM_16")
        key = target.relative_to(storage.root).as_posix()
        asset = MediaAsset(uuid4(), job_id, MediaAssetType.STEM, key, target.stat().st_size, stem_name=name,
                           media_format="flac")
        store.add_asset(asset)
        files[str(asset.asset_id)] = target
        store.set_audio_seconds(job_id, len(audio) / rate)
    app = create_app(repository=store, settings=settings, separator=StemSeparator(), storage=storage,
                     source_adapter=YouTubeSourceAdapter(settings.allowed_source_hosts))

    async def answers() -> dict[str, object]:
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://testserver") as client:
            async def get(path: str):
                response = await client.get(path)
                response.raise_for_status()
                return response.json()
            found = {name: await get(path) for name, path in GLOBAL.items()}
            project_id = found["projects"][0]["project_id"]
            found["project"] = await get(f"/api/v1/projects/{project_id}")
            for asset_id in files:
                for points in (1024, 8192):
                    found[f"{asset_id}.{points}"] = await get(f"/api/v1/assets/{asset_id}/waveform?points={points}")
            return found

    found = asyncio.run(answers())
    del found["project"]["upgrade"]  # the phone has no better model: the page then hides «Improve quality»
    project = out / found["project"]["project_id"]
    project.mkdir(parents=True)
    (out / "api").mkdir(exist_ok=True)
    for name in GLOBAL:
        (out / "api" / f"{name}.json").write_text(json.dumps(found[name], ensure_ascii=False, indent=1), encoding="utf-8")
    (project / "project.json").write_text(json.dumps(found["project"], ensure_ascii=False, indent=1), encoding="utf-8")
    for asset_id, path in files.items():
        (project / f"{asset_id}.flac").write_bytes(path.read_bytes())
        for points in (1024, 8192):
            (project / f"{asset_id}.{points}.json").write_text(json.dumps(found[f"{asset_id}.{points}"]), encoding="utf-8")
    return project


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--stems", type=Path, required=True, help="vocals.wav, drums.wav, bass.wav, other.wav")
    parser.add_argument("--title", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as work:
        print("wrote", export(args.stems, args.title, args.out, Path(work)))


if __name__ == "__main__":
    main()
