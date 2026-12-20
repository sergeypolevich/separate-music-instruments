import asyncio
import json
from dataclasses import replace
from uuid import uuid4

import httpx

from audio_stems.api import create_app
from audio_stems.models import (
    JobStatus,
    MediaAsset,
    MediaAssetType,
    SeparationOptions,
    SourceKind,
    SourceRequest,
)
from audio_stems.separator import StemSeparator
from audio_stems.storage import LocalMediaStorage
from audio_stems.db import SqliteMetadataStore
from audio_stems.config import Settings
from audio_stems.models import YouTubeSourceAdapter


def build_reopened_client(tmp_path):
    database = tmp_path / "library.db"
    media_root = tmp_path / "media"
    settings = replace(
        Settings.load(environ={}, dotenv_path=tmp_path / "missing.env"),
        database_url=f"sqlite:///{database.as_posix()}",
        storage_root=media_root,
    )
    first_store = SqliteMetadataStore(database)
    storage = LocalMediaStorage(media_root)
    options = SeparationOptions("htdemucs_6s", "cpu")
    receipt = first_store.create_batch(
        "local", [SourceRequest(SourceKind.SEARCH_QUERY, "Search query")],
        separation_options=options,
    )
    job_id = receipt.job_ids[0]
    first_store.update_project_source(job_id, "video-1", "Actual Song Title")
    first_store.transition_job(job_id, JobStatus.DOWNLOADING, stage="download")
    first_store.transition_job(job_id, JobStatus.DOWNLOADED, stage="download")
    first_store.transition_job(job_id, JobStatus.SEPARATING, stage="separation")

    audio_path = storage.root / "Actual Song Title.webm"
    audio_path.parent.mkdir(parents=True, exist_ok=True)
    audio_path.write_bytes(b"audio")
    first_store.add_asset(
        MediaAsset(uuid4(), job_id, MediaAssetType.SOURCE_AUDIO, "Actual Song Title.webm", 5, media_format="webm")
    )
    stem_path = storage.stem_file_target("Actual Song Title", "vocals", "video-1", "wav").path
    stem_path.write_bytes(b"stem")
    first_store.add_asset(
        MediaAsset(
            uuid4(), job_id, MediaAssetType.STEM, "Stems/Actual Song Title/vocals.wav",
            4, stem_name="vocals", media_format="wav",
        )
    )
    missing_path = storage.stem_file_target("Actual Song Title", "drums", "video-1", "wav").path
    first_store.add_asset(
        MediaAsset(
            uuid4(), job_id, MediaAssetType.STEM, "Stems/Actual Song Title/drums.wav",
            0, stem_name="drums", media_format="wav",
        )
    )

    reopened = SqliteMetadataStore(database)
    app = create_app(
        repository=reopened,
        settings=settings,
        source_adapter=YouTubeSourceAdapter(settings.allowed_source_hosts),
        separator=StemSeparator(),
        storage=storage,
    )

    async def send(method, path, **kwargs):
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://testserver"
        ) as client:
            return await client.request(method, path, **kwargs)

    return lambda method, path, **kwargs: asyncio.run(send(method, path, **kwargs)), receipt, options, missing_path


def test_library_reopens_project_with_title_status_options_and_asset_availability(tmp_path):
    request, receipt, options, missing_path = build_reopened_client(tmp_path)
    missing_path.unlink(missing_ok=True)

    projects = request("GET", "/api/v1/projects")
    project = projects.json()[0]
    detail = request("GET", f"/api/v1/projects/{project['project_id']}")
    body = detail.json()

    assert project["title"] == "Actual Song Title"
    assert project["source_id"] == "video-1"
    assert project["job_status"] == "separating"
    assert body["job"]["status"] == "separating"
    assert body["job"]["separation_options"] == {
        "model_name": options.model_name, "device": options.device
    }
    assets = {asset["stem_name"] or "source_audio": asset for asset in body["assets"]}
    assert assets["source_audio"]["available"] is True
    assert assets["vocals"]["available"] is True
    assert assets["drums"]["available"] is False
    assert all("storage_key" not in asset and "path" not in asset for asset in body["assets"])
    assert body["project_id"] == str(project["project_id"])
    assert body["job"]["job_id"] == str(receipt.job_ids[0])


def test_a_project_is_renamed_without_touching_its_source_title_and_files(tmp_path):
    request, _, _, _ = build_reopened_client(tmp_path)
    project_id = request("GET", "/api/v1/projects").json()[0]["project_id"]
    files = sorted(path.relative_to(tmp_path) for path in (tmp_path / "media").rglob("*"))

    assert request("PATCH", f"/api/v1/projects/{project_id}", json={"name": "  My practice take  "}).status_code == 204
    listed = request("GET", "/api/v1/projects").json()[0]
    detail = request("GET", f"/api/v1/projects/{project_id}").json()
    queued = request("GET", "/api/v1/queue").json()[0]

    assert listed["name"] == detail["name"] == queued["title"] == "My practice take"
    assert listed["title"] == detail["title"] == "Actual Song Title"  # the files are named after it
    assert sorted(path.relative_to(tmp_path) for path in (tmp_path / "media").rglob("*")) == files
    # An empty name shows the source title again.
    assert request("PATCH", f"/api/v1/projects/{project_id}", json={"name": " "}).status_code == 204
    assert request("GET", f"/api/v1/projects/{project_id}").json()["name"] is None
    assert request("PATCH", f"/api/v1/projects/{project_id}", json={"name": "x" * 201}).status_code == 422
    assert request("PATCH", f"/api/v1/projects/{project_id}", json={"title": "x"}).status_code == 422
    missing = request("PATCH", f"/api/v1/projects/{uuid4()}", json={"name": "x"})
    assert missing.status_code == 404 and missing.json()["error"]["code"] == "not_found"


def test_projects_keep_the_order_they_were_dragged_into_and_a_new_one_comes_last(tmp_path):
    request, _, _, _ = build_reopened_client(tmp_path)
    store = SqliteMetadataStore(tmp_path / "library.db")
    for query in ("Second", "Third"):
        store.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, query)])
    first, second, third = (project["project_id"] for project in request("GET", "/api/v1/projects").json())

    assert request("PUT", "/api/v1/projects/order", json={"project_ids": [third, first, second]}).status_code == 204
    store.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, "Fourth")])
    listed = [project["project_id"] for project in request("GET", "/api/v1/projects").json()]
    assert listed[:3] == [third, first, second] and len(listed) == 4
    # Only the whole list, each project once: otherwise nothing changes.
    for wrong in ([third, first, second], listed + [str(uuid4())], [listed[0]] * 4, listed[:3] + [str(uuid4())]):
        response = request("PUT", "/api/v1/projects/order", json={"project_ids": wrong})
        assert response.status_code == 409 and response.json()["error"]["code"] == "conflict"
    foreign = store.create_batch("foreign-owner", [SourceRequest(SourceKind.SEARCH_QUERY, "Private")])
    assert request("PUT", "/api/v1/projects/order", json={"project_ids": listed[:3] + [str(store.list_projects("foreign-owner")[0].project_id)]}).status_code == 409
    assert [project["project_id"] for project in request("GET", "/api/v1/projects").json()] == listed


def test_sets_of_songs_keep_their_order_share_songs_and_lose_a_deleted_project(tmp_path):
    request, _, _, _ = build_reopened_client(tmp_path)
    store = SqliteMetadataStore(tmp_path / "library.db")
    for query in ("Second", "Third"):
        store.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, query)])
    first, second, third = (project["project_id"] for project in request("GET", "/api/v1/projects").json())
    assert request("GET", "/api/v1/sets").json() == []

    rehearsal = request("POST", "/api/v1/sets", json={"name": "  Rehearsal,   20 December "}).json()
    band = request("POST", "/api/v1/sets", json={"name": "Band A"}).json()
    assert rehearsal["name"] == "Rehearsal, 20 December" and rehearsal["project_ids"] == []
    assert request("PUT", f"/api/v1/sets/{rehearsal['set_id']}/songs", json={"project_ids": [third, first]}).status_code == 204
    assert request("PUT", f"/api/v1/sets/{band['set_id']}/songs", json={"project_ids": [second, third]}).status_code == 204
    assert request("PATCH", f"/api/v1/sets/{band['set_id']}", json={"name": "Band B"}).status_code == 204
    assert request("GET", "/api/v1/sets").json() == [
        {"set_id": rehearsal["set_id"], "name": "Rehearsal, 20 December", "project_ids": [third, first]},
        {"set_id": band["set_id"], "name": "Band B", "project_ids": [second, third]},
    ]
    # The library's own order is not touched by a set's.
    assert [p["project_id"] for p in request("GET", "/api/v1/projects").json()] == [first, second, third]

    # A project deleted from the library leaves every set; a deleted set leaves its projects.
    assert request("DELETE", f"/api/v1/projects/{third}").status_code == 204
    assert [s["project_ids"] for s in request("GET", "/api/v1/sets").json()] == [[first], [second]]
    assert request("DELETE", f"/api/v1/sets/{band['set_id']}").status_code == 204
    assert [s["set_id"] for s in request("GET", "/api/v1/sets").json()] == [rehearsal["set_id"]]
    assert len(request("GET", "/api/v1/projects").json()) == 2

    # Unknown, repeated or foreign projects change nothing; an unknown set is 404; a blank or long name is 422.
    store.create_batch("foreign-owner", [SourceRequest(SourceKind.SEARCH_QUERY, "Private")])
    foreign = str(store.list_projects("foreign-owner")[0].project_id)
    for wrong in ([first, first], [first, third], [foreign]):
        response = request("PUT", f"/api/v1/sets/{rehearsal['set_id']}/songs", json={"project_ids": wrong})
        assert response.status_code == 409 and response.json()["error"]["code"] == "conflict"
    assert request("GET", "/api/v1/sets").json()[0]["project_ids"] == [first]
    for method, path, body in (("PATCH", "", {"name": "x"}), ("DELETE", "", None), ("PUT", "/songs", {"project_ids": []})):
        assert request(method, f"/api/v1/sets/{uuid4()}{path}", json=body).status_code == 404
    for name in ("   ", "x" * 201):
        assert request("POST", "/api/v1/sets", json={"name": name}).status_code == 422
    # Another owner's set is not seen or changed.
    hidden = store.create_set("foreign-owner", "Private set")
    assert [s["name"] for s in request("GET", "/api/v1/sets").json()] == ["Rehearsal, 20 December"]
    assert request("DELETE", f"/api/v1/sets/{hidden}").status_code == 404


def test_a_set_to_share_is_saved_in_exports_under_its_name_without_overwriting(tmp_path):
    request, _, _, _ = build_reopened_client(tmp_path)
    rehearsal = request("POST", "/api/v1/sets", json={"name": "Rehearsal: 20/12"}).json()
    content = {"format": "audiostems-set", "version": 1, "name": "Rehearsal: 20/12", "songs": [{"title": "Song — 1"}]}
    path = f"/api/v1/sets/{rehearsal['set_id']}/file?show=false"
    first, second = request("POST", path, json=content), request("POST", path, json=content)
    assert first.json() == {"name": "Rehearsal_ 20_12.audiostems"} and second.json() == {"name": "Rehearsal_ 20_12 2.audiostems"}
    saved = tmp_path / "media" / "Exports" / "Rehearsal_ 20_12.audiostems"
    assert json.loads(saved.read_text(encoding="utf-8")) == content
    assert request("POST", path, json={"format": "other"}).status_code == 422
    assert request("POST", f"/api/v1/sets/{uuid4()}/file?show=false", json=content).status_code == 404


def test_project_library_rejects_foreign_and_unknown_ids(tmp_path):
    request, _, _, _ = build_reopened_client(tmp_path)
    store = SqliteMetadataStore(tmp_path / "library.db")
    foreign = store.create_batch("foreign-owner", [SourceRequest(SourceKind.SEARCH_QUERY, "Private")])
    foreign_project = store.list_projects("foreign-owner")[0]

    hidden = request("GET", f"/api/v1/projects/{foreign_project.project_id}")
    missing = request("GET", f"/api/v1/projects/{uuid4()}")

    assert hidden.status_code == missing.status_code == 404
    assert hidden.json()["error"]["code"] == "not_found"
    assert missing.json()["error"]["code"] == "not_found"


def test_ui_has_project_list_and_reopen_detail_controls():
    from pathlib import Path

    page = Path(__file__).parents[1] / "web" / "index.html"
    script = page.with_name("app.js")
    markup = page.read_text(encoding="utf-8")
    source = script.read_text(encoding="utf-8")

    assert 'id="project-tabs"' in markup
    assert 'id="project-workspace"' in markup
    assert 'id="playback-panel"' in markup
    assert 'id="delete-project"' in markup
    assert 'method: "DELETE"' in source
    assert 'id="confirm-dialog"' in markup
    assert "confirmDialog.showModal()" in source
    assert "window.confirm(" not in source and "window.alert(" not in source  # the app's own dialog everywhere
    assert "/api/v1/projects/" in source
    assert 'await import("./playback.mjs")' in source
    assert '!["wav", "flac"].includes(asset.media_format)' in source
    assert "const path = `/api/v1/assets/${encodeURIComponent(asset.asset_id)}`" in source
    assert 'audio.crossOrigin = "anonymous"' in source
    assert 'new MixerSession(gainNodes,' in source
    assert 'mixer.setGain(index, percent / 100)' in source
    assert 'mixer.setMute(index, muted)' in source
    assert 'mixer.setSolo(index, selected)' in source
    assert "available" in source
