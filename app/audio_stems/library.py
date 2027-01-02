"""The desktop library for the native app (docs/NATIVE.md), read only: `python -m audio_stems.library` prints every
separated project with its name, source, start, model and files (absolute paths) and their waveforms as one JSON
array. The database is opened read-only and nothing is written: a waveform the page never stored is computed here
and not kept."""
from __future__ import annotations

import json
from pathlib import Path
import sqlite3
import sys

from audio_stems.config import Settings
from audio_stems.models import AdapterError
from audio_stems.storage import LocalMediaStorage

_OWNER_ID = "local"  # api._OWNER_ID
_POINTS = (1024, 8192)  # api.WAVEFORM_POINTS, api.DETAIL_POINTS


def _waveforms(stored: str | None, path: Path, start: float) -> dict[str, object]:
    from audio_stems.api import waveform_data  # FastAPI's import is slow: only when the page never drew one

    data = json.loads(stored) if stored else {}
    stat = path.stat()
    fresh = data.get("byte_size") == stat.st_size and data.get("mtime_ns") == stat.st_mtime_ns and data.get("start_seconds", 0.0) == start
    result = {}
    for points in _POINTS:
        key = "waveform" if points == 1024 else f"waveform_{points}"
        result[str(points)] = data[key] if fresh and key in data else waveform_data(path, points, start)
    return result


def export(database: Path, storage: LocalMediaStorage, have: frozenset[str] = frozenset()) -> list[dict[str, object]]:
    """[have]: assets whose waveforms the native app keeps already (a stem's file never changes under its id)."""
    connection = sqlite3.connect(f"{database.resolve().as_uri()}?mode=ro", uri=True)
    connection.row_factory = sqlite3.Row
    try:
        rows = connection.execute(
            "SELECT p.*, j.id AS job_id, j.start_seconds, j.separation_options_json FROM projects p JOIN jobs j ON j.project_id = p.id "
            "WHERE p.owner_id = ? AND j.status = 'completed' ORDER BY p.position IS NULL, p.position, p.created_at, p.rowid",
            (_OWNER_ID,)).fetchall()
        projects = []
        for row in rows:
            start = row["start_seconds"] or 0.0
            assets = []
            for asset in connection.execute("SELECT * FROM media_assets WHERE job_id = ? ORDER BY created_at, rowid", (row["job_id"],)):
                try:
                    path = storage.resolve_path(asset["storage_key"])
                except AdapterError:
                    continue
                item = {"asset_id": asset["id"], "asset_type": asset["asset_type"], "stem_name": asset["stem_name"],
                        "media_format": asset["media_format"], "byte_size": asset["byte_size"], "path": str(path),
                        "available": path.is_file()}
                if item["available"] and asset["asset_type"] == "stem" and asset["id"] not in have:
                    item["waveforms"] = _waveforms(asset["waveform_json"], path, start)
                assets.append(item)
            options = json.loads(row["separation_options_json"]) if row["separation_options_json"] else {}
            # the finished beats, chords and sections: the metronome, loops and count-in use the same beats
            analyses = {found["kind"]: json.loads(found["result_json"]) for found in connection.execute(
                "SELECT kind, result_json FROM analyses WHERE project_id = ? AND status = 'done' AND result_json IS NOT NULL "
                "AND kind IN ('beats', 'chords', 'sections')", (row["id"],))}
            projects.append({key: row[key] for key in ("input_type", "input_value", "source_id", "title", "name", "created_at")}
                            | {"project_id": row["id"], "job_id": row["job_id"], "start_seconds": start,
                               "model_name": options.get("model_name"), "assets": assets, "analyses": analyses})
        return projects
    finally:
        connection.close()


def main(argv: list[str] = ()) -> int:
    """argv: the path of a file with the asset ids that need no waveform, one per line."""
    settings = Settings.load()
    have = frozenset(Path(argv[0]).read_text(encoding="utf-8").split()) if argv else frozenset()
    database = Path(settings.database_url.removeprefix("sqlite:///"))
    if not database.is_file():
        print("[]")
        return 0
    print(json.dumps(export(database, LocalMediaStorage(settings.storage_root, temp_root=settings.temp_root), have)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
