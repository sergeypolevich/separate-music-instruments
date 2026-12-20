"""Sets of songs in the page, against the real local API (a temporary database, no worker, no network)."""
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
from tests.test_ui_browser import _launch_browser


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
    app = create_app(repository=repository, settings=settings, separator=StemSeparator(),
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
    yield f"http://127.0.0.1:{port}", repository
    server.should_exit = True
    thread.join(timeout=5)


@pytest.mark.browser
@pytest.mark.parametrize("viewport", [(1365, 768), (360, 740)], ids=["desktop", "phone"])
def test_a_set_of_songs_is_made_filled_ordered_remembered_and_deleted(served, viewport):
    sync_playwright = pytest.importorskip("playwright.sync_api").sync_playwright
    url, repository = served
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
            assert page.locator("#sets-list .sets-action").all_inner_texts() == ["New set"]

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


def _wait(condition, seconds=5):
    deadline = time.monotonic() + seconds
    while not condition():
        assert time.monotonic() < deadline
        time.sleep(0.05)
