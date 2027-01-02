"""The page's resources («before» for the native apps, docs/NATIVE.md): memory, CPU, start and latency of the
real app (API, worker, the installed Chrome) on one 4-minute project with six stems.

Everything runs in a temporary folder that is also the processes' home, so ~/Einspila is never read or written;
the stems are generated (no music of the user's). Steps: start the API and the worker, open the page, play
60 s at 100 %, 60 s at 75 % (the stretch engine), 30 s paused. Memory: private bytes on Windows, USS on a Mac,
summed over the app's processes (Chrome's and Python's) 4 times a second; CPU: the time all of them used per
phase (100 % = one core). Latency: what the page's AudioContext reports.

Usage (from app/): .venv\\Scripts\\python.exe tools/measure/page.py <out.json>   (psutil on PYTHONPATH)"""
import json
import os
import platform
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from pathlib import Path
from uuid import uuid4

import numpy as np
import psutil
import soundfile

APP = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(APP))
SIX, SECONDS, RATE, TITLE = ("vocals", "drums", "bass", "guitar", "piano", "other"), 240, 44100, "Measure song"
HOOK = "window.__contexts = []; const Base = window.AudioContext; window.AudioContext = class extends Base { constructor(...a) { super(...a); window.__contexts.push(this); } };"


def stems(folder: Path) -> None:
    """Six stereo stems, 4 minutes: notes and noise bursts, so FLAC compresses them like music, not silence."""
    rng = np.random.default_rng(1)
    t = np.arange(SECONDS * RATE) / RATE
    beat = (t * 2) % 1  # 120 bpm
    for number, name in enumerate(SIX):
        tone = np.sin(2 * np.pi * (110 * (number + 1)) * t * (1 + 0.05 * np.sin(t / 3)))
        burst = rng.standard_normal(t.size) * np.exp(-beat * (8 + number * 4))
        mono = 0.3 * tone * (0.6 + 0.4 * np.sin(t * (number + 1))) + 0.2 * burst
        stereo = np.stack([mono, np.roll(mono, 50 * (number + 1))], axis=1)
        soundfile.write(folder / f"{name}.flac", stereo.astype(np.float32), RATE, subtype="PCM_16")


def seed(root: Path) -> None:
    from dataclasses import replace
    from audio_stems.config import Settings
    from audio_stems.db import SqliteMetadataStore
    from audio_stems.models import JobStatus, MediaAsset, MediaAssetType, SeparationOptions, SourceKind, SourceRequest
    from audio_stems.storage import LocalMediaStorage

    settings = replace(Settings.load(environ={}, dotenv_path=root / "missing.env"), storage_root=root / "Music")
    repository = SqliteMetadataStore(root / "audio_stems.db")
    storage = LocalMediaStorage(settings.storage_root, temp_root=root / "tmp")
    job = repository.create_batch("local", [SourceRequest(SourceKind.SEARCH_QUERY, TITLE)],
                                  separation_options=SeparationOptions("htdemucs_6s", "cpu")).job_ids[0]
    repository.update_project_source(job, "measure-song", TITLE)
    for status, stage in ((JobStatus.DOWNLOADING, "download"), (JobStatus.DOWNLOADED, "download"),
                          (JobStatus.SEPARATING, "separation")):
        repository.transition_job(job, status, stage=stage)
    material = root / "material"
    material.mkdir()
    stems(material)
    for name in SIX:
        target = storage.stem_file_target(TITLE, name, "measure-song", "flac")
        target.path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(material / f"{name}.flac", target.path)
        repository.add_asset(MediaAsset(uuid4(), job, MediaAssetType.STEM, target.storage_key,
                                        target.path.stat().st_size, stem_name=name, media_format="flac"))
    repository.transition_job(job, JobStatus.COMPLETED, stage="separation")


def memory(process: psutil.Process) -> int:
    """Private bytes on Windows; on a Mac USS, or RSS where reading another process's USS is not allowed (no root)."""
    if sys.platform == "win32":
        return process.memory_info().private
    try:
        return process.memory_full_info().uss
    except psutil.AccessDenied:
        return process.memory_info().rss


class Sampler(threading.Thread):
    """The app's processes: every descendant of this script except Playwright's driver (node)."""

    def __init__(self):
        super().__init__(daemon=True)
        self.samples, self.stop = [], False

    @staticmethod
    def processes():
        found = []
        for process in psutil.Process().children(recursive=True):
            try:
                name = process.name().lower()
                if not name.startswith("node"):
                    found.append((process, "browser" if name.startswith(("chrome", "msedge", "google chrome")) else "python"))
            except psutil.Error:
                pass
        return found

    def run(self):
        while not self.stop:
            row = {"t": time.time(), "browser": 0, "python": 0}
            for process, kind in self.processes():
                try:
                    row[kind] += memory(process)
                except psutil.Error:
                    pass
            self.samples.append(row)
            time.sleep(0.25)

    def window(self, start, end):
        rows = [r for r in self.samples if start <= r["t"] <= end]
        total = [r["browser"] + r["python"] for r in rows]
        return {"peak_mb": round(max(total) / 1e6), "mean_mb": round(sum(total) / len(total) / 1e6),
                "browser_mean_mb": round(sum(r["browser"] for r in rows) / len(rows) / 1e6),
                "python_mean_mb": round(sum(r["python"] for r in rows) / len(rows) / 1e6)}


def cpu_seconds():
    total = 0.0
    for process, _kind in Sampler.processes():
        try:
            times = process.cpu_times()
            total += times.user + times.system
        except psutil.Error:
            pass
    return total


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def scenario(page, results: dict, phase, opened: float) -> None:
    """The steps every platform is measured on, from a page that is loading (`opened`: when it started)."""
    page.wait_for_selector(".project-tab", timeout=60000)
    try:  # the first start asks whether to tell the author it works: no
        page.locator("#confirm-dialog button", has_text="No, thanks").click(timeout=5000)
    except Exception:
        pass
    if len(page.query_selector_all("#playback-panel audio")) < 6:
        page.click(".project-tab")
    page.wait_for_function("(() => { const a = [...document.querySelectorAll('#playback-panel audio')];"
                           " return a.length === 6 && a.every((x) => x.readyState >= 3); })()", timeout=120000)
    results["open_ready_s"] = round(time.time() - opened, 2)
    phase("opened_idle", 15)
    pressed = time.time()
    page.keyboard.press("Space")
    page.wait_for_function("(() => { const a = document.querySelector('#playback-panel audio');"
                           " return !a.paused && a.currentTime > 0.05; })()", timeout=30000)
    results["first_sound_s"] = round(time.time() - pressed, 2)
    phase("play_100", 60)
    changed = time.time()
    page.evaluate("(() => { const s = document.querySelector('[data-control=speed]'); s.value = '75';"
                  " s.dispatchEvent(new Event('input', { bubbles: true })); })()")
    page.wait_for_function("document.querySelector('.footer-speed').dataset.engine === 'stretch'", timeout=300000)
    results["speed_ready_s"] = round(time.time() - changed, 2)
    phase("play_75", 60)
    page.keyboard.press("Space")
    phase("paused", 30)
    results["latency"] = page.evaluate("(window.__contexts || []).map((c) => ({ rate: c.sampleRate,"
                                       " base_ms: Math.round(c.baseLatency * 1000), output_ms: Math.round((c.outputLatency || 0) * 1000) }))")


def main(out: Path) -> None:
    from playwright.sync_api import sync_playwright  # here: android.py and native.py import this file without Playwright
    scratch = Path(tempfile.mkdtemp(prefix="einspila-measure-"))
    results = {"memory": "private" if sys.platform == "win32" else "uss or rss", "system": f"{platform.system()} {platform.release()}", "machine": platform.machine(),
               "cpu": platform.processor(), "cores": psutil.cpu_count(), "ram_gb": round(psutil.virtual_memory().total / 2**30, 1)}
    processes = []
    try:
        root = scratch / "Einspila"
        root.mkdir()
        seed(root)
        port = free_port()
        env = {**os.environ, "USERPROFILE": str(scratch), "HOME": str(scratch), "AUDIO_STEMS_API_PORT": str(port),
               "AUDIO_STEMS_DATABASE_URL": "sqlite:///" + (root / "audio_stems.db").as_posix(),
               "AUDIO_STEMS_STORAGE_ROOT": str(root / "Music"), "AUDIO_STEMS_TEMP_ROOT": str(root / "tmp"),
               "AUDIO_STEMS_ANALYTICS_FILE": str(root / "analytics.db"), "AUDIO_STEMS_LOG_FILE": str(root / "logs" / "app.jsonl"),
               "AUDIO_STEMS_GITHUB_STATS": "0"}
        sampler = Sampler()
        sampler.start()
        started = time.time()
        for module in ("audio_stems.api", "audio_stems.pipeline"):
            processes.append(subprocess.Popen([sys.executable, "-m", module], cwd=APP, env=env,
                                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
        base = f"http://127.0.0.1:{port}"
        while True:
            try:
                urllib.request.urlopen(base + "/api/v1/health", timeout=1)
                break
            except OSError:
                if time.time() - started > 120:
                    raise TimeoutError("the API did not start")
                time.sleep(0.1)
        results["api_ready_s"] = round(time.time() - started, 2)
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(channel=os.environ.get("MEASURE_BROWSER", "chrome"), headless=False,
                                                 args=["--autoplay-policy=no-user-gesture-required", "--mute-audio"])
            results["browser"] = browser.version
            page = browser.new_page(viewport={"width": 1400, "height": 900})
            page.add_init_script(HOOK)
            opened = time.time()
            page.goto(base + "/")

            def phase(name, seconds):
                cpu, start = cpu_seconds(), time.time()
                time.sleep(seconds)
                end = time.time()
                results[name] = {**sampler.window(start, end), "cpu_percent": round((cpu_seconds() - cpu) / (end - start) * 100)}

            scenario(page, results, phase, opened)
            results["start_to_ready_s"] = round(results["open_ready_s"] + opened - started, 2)
            browser.close()
        sampler.stop = True
    finally:
        for process in psutil.Process().children(recursive=True):
            try:
                process.kill()
            except psutil.Error:
                pass
        time.sleep(1)
        shutil.rmtree(scratch, ignore_errors=True)
    out.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
