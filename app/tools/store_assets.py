"""Store pictures (docs/DISTRIBUTION.md, step 2): phone and tablet screenshots for Google Play and the App Store, the
Play feature graphic and the 512 px icon.

A demo song is synthesized here (no one's music), stored as a finished project with its beats, chords and sections in
a temporary library, served by the real API and photographed in the page at each store's size. Nothing touches the
user's data. From app/:  .venv\\Scripts\\python.exe -m tools.store_assets [output folder, default store/]
"""
import socket
import sys
import tempfile
import threading
import time
from dataclasses import replace
from pathlib import Path

import httpx
import numpy as np
import soundfile
import uvicorn
from PIL import Image
from playwright.sync_api import sync_playwright

from audio_stems import beats, chords, sections
from audio_stems.api import create_app
from audio_stems.config import Settings
from audio_stems.db import SqliteMetadataStore
from audio_stems.models import JobStatus, SourceKind, SourceRequest, StemArtifact, YouTubeSourceAdapter
from audio_stems.storage import LocalMediaStorage

ROOT = Path(__file__).resolve().parents[1]
RATE, BAR, BARS = 44_100, 2.0, 12  # 120 bpm in 4/4: a bar every 2 s, 24 s (a chord a bar stays readable)
PROGRESSION = [("Am", 220.0), ("F", 174.61), ("C", 261.63), ("G", 196.0)]
TRIADS = {"Am": (0, 3, 7), "F": (0, 4, 7), "C": (0, 4, 7), "G": (0, 4, 7)}
SECTIONS = [("intro", 0, 2), ("verse", 2, 6), ("chorus", 6, 10), ("outro", 10, 12)]  # in bars
TITLES = ["Demo — Evening Groove", "Practice song in A minor", "Band warm-up", "Slow blues 70 bpm", "Rehearsal take 3"]
# name: (viewport, device scale) giving the stores' pixel sizes
SCREENS = {
    "android": ((360, 640), 3),  # 1080 × 1920, Play phone
    "iphone": ((440, 956), 3),  # 1320 × 2868, App Store 6.9″
    "ipad": ((1376, 1032), 2),  # 2752 × 2064 landscape, App Store 13″ (portrait leaves half the screen empty)
}


def _song() -> dict[str, np.ndarray]:
    """Four stems of a made-up song: drums, bass, a chord pad as «other», and a sung-like melody."""
    t = np.arange(int(RATE * BAR * BARS)) / RATE
    stems = {name: np.zeros_like(t) for name in ("vocals", "drums", "bass", "other")}
    rng = np.random.default_rng(31)

    def hit(stem, at, sound, length):
        start = int(at * RATE)
        stems[stem][start:start + length] += sound[:len(stems[stem]) - start]

    n = int(0.4 * RATE)
    local = np.arange(n) / RATE
    kick = np.sin(2 * np.pi * (45 + 60 * np.exp(-local * 30)) * local) * np.exp(-local * 9)
    snare = (rng.standard_normal(n) * 0.6 + np.sin(2 * np.pi * 190 * local)) * np.exp(-local * 18) * 0.7
    hat = np.diff(rng.standard_normal(n + 1)) * np.exp(-local * 70) * 0.12
    for bar in range(BARS):
        chord, root = PROGRESSION[bar % 4]
        start = bar * BAR
        part = next(name for name, first, last in SECTIONS if first <= bar < last)
        for beat in range(4):
            at = start + beat * BAR / 4
            if part != "intro" or beat % 2 == 0:
                hit("drums", at, kick if beat % 2 == 0 else snare, n)
            for eighth in (0, BAR / 8):
                hit("drums", at + eighth, hat, n)
                bass = np.sin(2 * np.pi * root / 4 * local) + 0.3 * np.sin(2 * np.pi * root / 2 * local)
                hit("bass", at + eighth, bass * np.exp(-local * 5) * 0.5, n)
        pad_t = np.arange(int(BAR * RATE)) / RATE
        pad = sum(np.sin(2 * np.pi * root * 2 ** (step / 12) * k * pad_t) / k for step in TRIADS[chord] for k in (1, 2, 3))
        hit("other", start, pad * np.minimum(1, pad_t * 4) * np.exp(-pad_t * 0.6) * 0.12, len(pad_t))
        if part in ("verse", "chorus"):  # a phrase of four notes on the chord's tones, a rest every other bar
            for index, step in enumerate((TRIADS[chord] + (12,)) if bar % 2 == 0 else TRIADS[chord][:2]):
                note_t = np.arange(int(BAR / 4 * 0.95 * RATE)) / RATE
                f = root * 2 * 2 ** (step / 12) * (1 + 0.006 * np.sin(2 * np.pi * 5.5 * note_t))
                phase = 2 * np.pi * np.cumsum(f) / RATE
                voice = np.sin(phase) + 0.4 * np.sin(2 * phase) + 0.2 * np.sin(3 * phase)
                envelope = np.minimum(1, note_t * 20) * np.minimum(1, (note_t[-1] - note_t) * 10)
                hit("vocals", start + index * BAR / 4, voice * envelope * (0.35 if part == "chorus" else 0.25), len(note_t))
    peak = max(np.abs(stem).max() for stem in stems.values())
    return {name: (stem / peak * 0.8).astype(np.float32) for name, stem in stems.items()}


def _library(folder: Path) -> tuple[SqliteMetadataStore, Settings]:
    settings = replace(Settings.load(environ={}, dotenv_path=folder / "missing.env"),
                       database_url=f"sqlite:///{(folder / 'store.db').as_posix()}", storage_root=folder / "media",
                       temp_root=folder / "temp", log_file=folder / "logs" / "app.jsonl",
                       analytics_file=folder / "analytics.db")
    repository = SqliteMetadataStore(folder / "store.db")
    storage = LocalMediaStorage(settings.storage_root, temp_root=settings.temp_root)
    stems = _song()
    beat_times = [round(i * BAR / 4, 3) for i in range(BARS * 4)]
    analyses = {
        "beats": {"beats": beat_times, "downbeats": beat_times[::4], "bpm": 120.0, "tempo": [[0.0, 120.0]],
                  "mode": "steady", "algorithm": beats.ALGORITHM},
        "chords": {"chords": [{"start": bar * BAR, "end": (bar + 1) * BAR, "chord": PROGRESSION[bar % 4][0]}
                              for bar in range(BARS)], "algorithm": chords.ALGORITHM},
        "sections": {"sections": [{"start": first * BAR, "end": last * BAR, "label": label} for label, first, last in SECTIONS],
                     "algorithm": sections.ALGORITHM},
    }
    for index, title in enumerate(TITLES):
        name = f"{index:016x}.wav/{title}.wav"
        job_id = repository.create_batch("local", [SourceRequest(SourceKind.LOCAL_FILE, name)]).job_ids[0]
        repository.update_project_source(job_id, name[:16], title)
        for status in (JobStatus.DOWNLOADING, JobStatus.DOWNLOADED, JobStatus.SEPARATING):
            repository.transition_job(job_id, status)
        floats = []
        for stem, signal in stems.items():
            path = folder / f"{index}-{stem}.wav"
            soundfile.write(path, np.stack([signal, signal], 1), RATE, subtype="FLOAT")
            floats.append(StemArtifact(stem, path))
        for asset in storage.save_stems(job_id, title, name[:16], floats):
            repository.add_asset(asset)
        repository.set_audio_seconds(job_id, BAR * BARS)
        repository.transition_job(job_id, JobStatus.COMPLETED)
        project_id = str(next(p.project_id for p in repository.list_projects("local") if p.job_id == job_id))
        for kind, result in analyses.items():
            repository.queue_analysis(project_id, kind, {})
            repository.claim_analysis(kind)
            repository.finish_analysis(project_id, kind, result)
    for plugin in ("chords", "sections", "eq", "trim", "practice"):
        repository.set_plugin(plugin, True)
    return repository, settings


def _serve(repository, settings) -> tuple[str, uvicorn.Server]:
    app = create_app(repository=repository, settings=settings, source_adapter=YouTubeSourceAdapter(settings.allowed_source_hosts),
                     reveal=lambda _path: None, send_report=lambda _report: None)
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="error", log_config=None))
    threading.Thread(target=server.run, daemon=True).start()
    url, deadline = f"http://127.0.0.1:{port}", time.monotonic() + 10
    while True:
        try:
            httpx.get(url + "/api/v1/health")
            return url, server
        except httpx.TransportError:
            assert time.monotonic() < deadline, "the API did not start"
            time.sleep(0.05)


def _shoot(browser, url: str, out: Path) -> None:
    for device, (viewport, scale) in SCREENS.items():
        folder = out / device
        folder.mkdir(parents=True, exist_ok=True)
        apple = device != "android"
        page = browser.new_page(viewport={"width": viewport[0], "height": viewport[1]}, device_scale_factor=scale,
                                locale="en-US", color_scheme="dark", has_touch=True, is_mobile=device != "ipad")
        # As the store builds of the phone apps: no YouTube, so no song search on the page
        page.route("**/api/v1/health", lambda route: route.fulfill(json={"status": "ok", "process": 0, "search": False}))
        page.goto(url)
        page.wait_for_selector(".project-tab")
        page.wait_for_timeout(1000)
        if page.locator("#confirm-dialog[open]").count():  # «Einspila is installed» (once): not now
            page.locator("#confirm-cancel").click()
        page.wait_for_timeout(1500)  # waveforms, beats, chords and sections drawn
        page.screenshot(path=folder / "1-mixer.png")
        page.locator("#tabs-trigger").click()
        page.wait_for_timeout(300)
        page.screenshot(path=folder / "2-songs.png")
        page.keyboard.press("Escape")
        page.locator('a[data-screen="settings"]').click()
        page.wait_for_timeout(500)
        page.screenshot(path=folder / "3-settings.png")
        page.close()
        for picture in folder.glob("[0-9]-*.png"):  # not the Play graphics beside them
            size = Image.open(picture).size
            assert size == (viewport[0] * scale, viewport[1] * scale), (picture, size, apple)


def _graphics(browser, out: Path) -> None:
    icon = Image.open(ROOT / "icons" / "icon.png").convert("RGBA")
    (out / "android").mkdir(parents=True, exist_ok=True)
    icon.resize((512, 512), Image.LANCZOS).save(out / "android" / "icon-512.png")
    page = browser.new_page(viewport={"width": 1024, "height": 500})
    page.set_content(f"""<body style="margin:0;width:1024px;height:500px;display:flex;align-items:center;gap:48px;
      padding:0 72px;box-sizing:border-box;background:#101418;color:#fff;font:600 64px system-ui,sans-serif">
      <img src="data:image/png;base64,{_base64(ROOT / 'icons' / 'icon.png')}" style="width:240px;height:240px;border-radius:48px">
      <div>Einspila<div style="font:400 30px system-ui,sans-serif;color:#b8c4d0;margin-top:16px">
      A practice tool for musicians: polish your part in the songs you love. Free, no ads.</div></div></body>""")
    page.screenshot(path=out / "android" / "feature-graphic.png")
    page.close()
    assert Image.open(out / "android" / "feature-graphic.png").size == (1024, 500)


def _base64(path: Path) -> str:
    import base64
    return base64.b64encode(path.read_bytes()).decode()


def main(out: Path) -> None:
    with tempfile.TemporaryDirectory() as folder:
        repository, settings = _library(Path(folder))
        url, server = _serve(repository, settings)
        try:
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(channel="msedge")
                _shoot(browser, url, out)
                _graphics(browser, out)
                browser.close()
        finally:
            server.should_exit = True
            time.sleep(0.5)
    print("written to", out)


if __name__ == "__main__":
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "store")
