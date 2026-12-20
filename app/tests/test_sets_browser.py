"""Sets of songs in the page, against the real local API (a temporary database, no worker, no network)."""
import hashlib
import json
import socket
import threading
import time
from dataclasses import replace

import httpx
import pytest
import uvicorn

from audio_stems.api import create_app
from audio_stems.config import Settings
from audio_stems.db import SqliteMetadataStore
from audio_stems.models import SourceKind, SourceRequest, YouTubeSourceAdapter
from audio_stems.separator import StemSeparator
from tests.test_ui_browser import _launch_browser, _silent_wav

WAV = _silent_wav()
OWN = f"{hashlib.sha256(WAV).hexdigest()[:16]}.wav/Mine.wav"  # the user's own file, named by its content


@pytest.fixture
def served(tmp_path):
    settings = replace(
        Settings.load(environ={}, dotenv_path=tmp_path / "missing.env"),
        database_url=f"sqlite:///{(tmp_path / 'sets.db').as_posix()}",
        storage_root=tmp_path / "media",
    )
    repository = SqliteMetadataStore(tmp_path / "sets.db")
    for title in ("Alpha", "Bravo", "Charlie"):
        repository.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, title)])
    opened = []
    app = create_app(repository=repository, settings=settings, separator=StemSeparator(), reveal=opened.append,
                     source_adapter=YouTubeSourceAdapter(settings.allowed_source_hosts))
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="error", log_config=None))
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    deadline = time.monotonic() + 5
    while True:
        try:
            httpx.get(f"http://127.0.0.1:{port}/api/v1/health")
            break
        except httpx.TransportError:
            assert time.monotonic() < deadline
            time.sleep(0.05)
    yield f"http://127.0.0.1:{port}", repository, opened
    server.should_exit = True
    thread.join(timeout=5)


@pytest.mark.browser
@pytest.mark.parametrize("viewport", [(1365, 768), (360, 740)], ids=["desktop", "phone"])
def test_a_set_of_songs_is_made_filled_ordered_remembered_and_deleted(served, viewport):
    sync_playwright = pytest.importorskip("playwright.sync_api").sync_playwright
    url, repository, _ = served
    ids = {p.input_value: str(p.project_id) for p in repository.list_projects("local")}
    tabs = "() => [...document.querySelectorAll('.project-tab')].map(t => t.textContent)"
    with sync_playwright() as playwright:
        browser, error = _launch_browser(playwright)
        if browser is None:
            pytest.skip(f"no browser: {error}")
        try:
            page = browser.new_page(viewport={"width": viewport[0], "height": viewport[1]})
            page.goto(url)
            page.wait_for_function(f"({tabs})().join() === 'Alpha,Bravo,Charlie'")
            page.wait_for_selector("#confirm-dialog[open]")  # «Audio Stems is installed»: not now
            page.locator("#confirm-cancel").click()
            # Without sets nothing changes but one small button left of the tabs.
            trigger = page.locator("#sets-trigger")
            assert trigger.is_visible() and not page.locator("#sets-name").is_visible()
            assert trigger.bounding_box()["x"] + trigger.bounding_box()["width"] <= page.locator("#project-tabs").bounding_box()["x"]
            trigger.click()
            assert page.locator("#sets-list .sets-item").count() == 0
            assert page.locator("#sets-list .sets-action").all_inner_texts() == ["New set", "Open a set file"]

            page.locator(".sets-action", has_text="New set").click()
            assert page.locator("#sets-popover").is_visible()  # the button turned into a field inside it
            page.locator(".sets-name-field").fill("Rehearsal")
            page.keyboard.press("Enter")
            page.wait_for_function("document.querySelector('#sets-name').textContent === 'Rehearsal'")
            assert page.locator("#sets-popover").is_hidden()
            assert page.locator("#project-tabs .tabs-empty").inner_text() == "No songs in this set yet: mark them in the list of all songs"

            # The list of all songs marks the set's songs; a mark adds a song and the list stays open.
            page.locator("#tabs-trigger").click()
            assert page.locator("#tabs-list .set-mark").count() == 3
            page.locator(f'#tabs-list [data-project-id="{ids["Charlie"]}"] .set-mark').click()
            page.locator(f'#tabs-list [data-project-id="{ids["Alpha"]}"] .set-mark').click()
            assert page.locator("#tabs-popover").is_visible()
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Alpha'")
            assert page.locator(f'#tabs-list [data-project-id="{ids["Alpha"]}"] .set-mark').get_attribute("aria-pressed") == "true"
            _wait(lambda: repository.list_sets("local")[0]["project_ids"] == [ids["Charlie"], ids["Alpha"]])
            page.keyboard.press("Escape")

            # Remembered after a reload; a song added while the set is shown joins it.
            page.reload()
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Alpha'")
            page.locator("#search-trigger").click()
            page.locator("#inputs").fill("Delta")
            page.locator("#submit-button").click()
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Alpha,Delta'")
            _wait(lambda: len(repository.list_sets("local")[0]["project_ids"]) == 3)

            # «All songs» shows the library in its own order; the set again shows its own.
            trigger.click()
            page.locator(".sets-item", has_text="All songs").click()
            page.wait_for_function(f"({tabs})().join() === 'Alpha,Bravo,Charlie,Delta'")
            assert page.locator("#sets-name").inner_text() == "All songs"
            assert page.locator("#tabs-list .set-mark").count() == 0
            trigger.click()
            page.locator(".sets-item", has_text="Rehearsal").click()
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Alpha,Delta'")

            # Renamed in place; deleted after a question, its songs stay.
            trigger.click()
            page.locator(".sets-action", has_text="Rename the set").click()
            page.locator(".sets-name-field").fill("Band A")
            page.keyboard.press("Enter")
            page.wait_for_function("document.querySelector('#sets-name').textContent === 'Band A'")
            assert repository.list_sets("local")[0]["name"] == "Band A"
            if not page.locator("#sets-popover").is_visible():
                trigger.click()
            page.locator(".sets-action", has_text="Delete the set").click()
            assert "Its songs stay in the library." in page.locator("#confirm-description").inner_text()
            page.locator("#confirm-action").click()
            page.wait_for_function(f"({tabs})().join() === 'Alpha,Bravo,Charlie,Delta'")
            assert repository.list_sets("local") == []
            assert not page.locator("#sets-name").is_visible()
        finally:
            browser.close()


@pytest.mark.browser
def test_a_shared_set_carries_no_audio_and_opens_as_a_new_set(served, tmp_path):
    sync_playwright = pytest.importorskip("playwright.sync_api").sync_playwright
    url, repository, opened = served
    api = httpx.Client(base_url=url)
    mine = repository.create_batch("local", [SourceRequest(SourceKind.LOCAL_FILE, OWN)])
    repository.update_project_source(mine.job_ids[0], OWN[:16], "Mine")
    ids = {p.input_value: str(p.project_id) for p in repository.list_projects("local")}
    set_id = api.post("/api/v1/sets", json={"name": "Rehearsal"}).json()["set_id"]
    api.put(f"/api/v1/sets/{set_id}/songs", json={"project_ids": [ids["Charlie"], ids["Bravo"], ids[OWN]]})
    api.put("/api/v1/plugins/trim", json={"enabled": True})
    trim = lambda title: f"/api/v1/projects/{ids[title]}/plugins/trim"
    api.put(trim("Charlie"), json={"data": {"start": 1.5, "end": 30}})
    api.put(trim("Bravo"), json={"data": {"start": 2, "end": 40}})
    tabs = "() => [...document.querySelectorAll('.project-tab')].map(t => t.textContent)"
    with sync_playwright() as playwright:
        browser, error = _launch_browser(playwright)
        if browser is None:
            pytest.skip(f"no browser: {error}")
        try:
            page = browser.new_page(viewport={"width": 1365, "height": 768})
            page.goto(url)
            page.wait_for_selector("#confirm-dialog[open]")
            page.locator("#confirm-cancel").click()
            page.locator("#sets-trigger").click()
            page.locator(".sets-item", has_text="Rehearsal").click()
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Bravo,Mine'")

            # Shared with the changes (checked at first): the file is in Music/Exports and its folder is shown.
            page.locator("#sets-trigger").click()
            page.locator(".sets-action", has_text="Share the set").click()
            assert page.locator("#confirm-option input").is_checked()
            page.locator("#confirm-action").click()
            _wait(lambda: opened)
            shared = json.loads(opened[0].read_text(encoding="utf-8"))
            assert opened[0].name == "Rehearsal.audiostems" and opened[0].parent.name == "Exports"
            assert [(s["title"], s["query"], s["file"]) for s in shared["songs"]] == [
                ("Charlie", "Charlie", None), ("Bravo", "Bravo", None), ("Mine", None, {"hash": OWN[:16], "name": "Mine.wav"})]
            assert shared["songs"][0]["work"] == {"trim": {"start": 1.5, "end": 30}}
            assert "RIFF" not in opened[0].read_text(encoding="utf-8")  # no audio

            # Somewhere without Charlie and Mine, and with other changes of Bravo: a new set, Charlie queued with its
            # changes, Bravo's changes replaced only after the question, Mine chosen by hand and checked.
            api.delete(f"/api/v1/sets/{set_id}")
            for title in ("Charlie", OWN):
                assert api.delete(f"/api/v1/projects/{ids[title]}").status_code == 204
            api.put(trim("Bravo"), json={"data": {"start": 9, "end": 10}})
            page.reload()
            page.wait_for_function(f"({tabs})().join() === 'Alpha,Bravo'")
            page.locator("#set-file-input").set_input_files(str(opened[0]))
            page.wait_for_selector("#confirm-dialog[open]")
            assert page.locator("#confirm-title").inner_text() == "Replace your changes?"
            page.locator("#confirm-action").click()
            page.wait_for_selector("#set-files-dialog[open]")
            _wait(lambda: api.get(trim("Bravo")).json()["data"] == {"start": 2, "end": 40})
            charlie = next(p for p in repository.list_projects("local") if p.input_value == "Charlie")
            assert api.get(f"/api/v1/projects/{charlie.project_id}/plugins/trim").json()["data"] == {"start": 1.5, "end": 30}
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Bravo'")
            assert page.locator("#sets-name").inner_text() == "Rehearsal"

            other = tmp_path / "Other.wav"
            other.write_bytes(WAV[:-4] + b"\1\0\1\0")
            page.locator(".set-file button").click()
            page.locator("#set-audio-input").set_input_files(str(other))
            page.wait_for_function("document.querySelector('.set-file-state').textContent.includes('another recording')")
            same = tmp_path / "Mine.wav"
            same.write_bytes(WAV)
            page.locator(".set-file button").click()
            page.locator("#set-audio-input").set_input_files(str(same))
            page.wait_for_function("document.querySelector('.set-file-state').textContent === 'Added'")
            page.wait_for_function(f"({tabs})().join() === 'Charlie,Bravo,Mine'")
            assert len(repository.list_sets("local")[0]["project_ids"]) == 3

            # A file that is not a set is refused with the reason.
            broken = tmp_path / "broken.audiostems"
            broken.write_text('{"format": "audiostems-set", "version": 7}', encoding="utf-8")
            page.locator("#set-files-dialog button[value=done]").click()
            page.locator("#set-file-input").set_input_files(str(broken))
            page.wait_for_selector("#confirm-dialog[open]")
            assert "newer version" in page.locator("#confirm-description").inner_text()
        finally:
            browser.close()


def _wait(condition, seconds=5):
    deadline = time.monotonic() + seconds
    while not condition():
        assert time.monotonic() < deadline
        time.sleep(0.05)
