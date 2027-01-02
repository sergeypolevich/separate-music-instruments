"""The page's resources in the Android app (WebView) on an emulator: the same project and steps as page.py.

A finished six-stem project is put straight into the app's project folder (no separation), the app is started,
its WebView is driven through DevTools (debug builds allow it) by CdpPage: Playwright's connect_over_cdp fails on a
WebView («Browser context management is not supported»). Memory: PSS of the app's process and the WebView's
renderer (Android 8+ runs it apart), summed, once a second; CPU: their /proc times per phase. Needs `adb root`
(a google_apis emulator image) and the debug APK installed.

Usage: python tools/measure/android.py <out.json>"""
import json
import re
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import uuid
from pathlib import Path

import numpy as np
import soundfile
import websocket  # websocket-client

sys.path.insert(0, str(Path(__file__).resolve().parent))
from page import HOOK, SIX, TITLE, scenario, stems  # noqa: E402

PACKAGE = "com.einspila.app"
PROJECTS = f"/sdcard/Android/data/{PACKAGE}/files/projects"


class CdpPage:
    """The part of Playwright's Page that page.scenario uses, over the WebView's DevTools socket."""

    def __init__(self, port: int):
        target = next(t for t in json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/json").read()) if t["type"] == "page")
        self.socket = websocket.create_connection(target["webSocketDebuggerUrl"], suppress_origin=True)
        self.next_id = 0
        self.keyboard = self

    def send(self, method: str, **params):
        self.next_id += 1
        self.socket.send(json.dumps({"id": self.next_id, "method": method, "params": params}))
        while True:
            reply = json.loads(self.socket.recv())
            if reply.get("id") == self.next_id:
                if "error" in reply:
                    raise RuntimeError(f"{method}: {reply['error']}")
                return reply["result"]

    def evaluate(self, expression: str):
        result = self.send("Runtime.evaluate", expression=expression, returnByValue=True, awaitPromise=True)
        if "exceptionDetails" in result:
            raise RuntimeError(result["exceptionDetails"])
        return result["result"].get("value")

    def wait_for_function(self, expression: str, timeout: int = 30000) -> None:
        deadline = time.time() + timeout / 1000
        while not self.evaluate(f"!!({expression})"):
            if time.time() > deadline:
                raise TimeoutError(expression)
            time.sleep(0.1)

    def wait_for_selector(self, selector: str, timeout: int = 30000) -> None:
        self.wait_for_function(f"document.querySelector({json.dumps(selector)})", timeout)

    def query_selector_all(self, selector: str) -> list:
        return [None] * self.evaluate(f"document.querySelectorAll({json.dumps(selector)}).length")

    def click(self, selector: str) -> None:
        self.evaluate(f"document.querySelector({json.dumps(selector)}).click()")

    def locator(self, selector: str, has_text: str):
        find = (f"[...document.querySelectorAll({json.dumps(selector)})].find((e) => e.offsetParent"
                f" && e.textContent.includes({json.dumps(has_text)}))")
        page = self

        class Locator:
            def click(self, timeout: int = 30000) -> None:
                page.wait_for_function(find, timeout)
                page.evaluate(f"{find}.click()")
        return Locator()

    def press(self, key: str) -> None:  # keyboard.press; scenario presses only Space
        assert key == "Space", key
        for kind in ("keyDown", "keyUp"):
            self.send("Input.dispatchKeyEvent", type=kind, key=" ", code="Space", windowsVirtualKeyCode=32, text=" " if kind == "keyDown" else "")

    def add_init_script(self, script: str) -> None:
        self.send("Page.enable")
        self.send("Page.addScriptToEvaluateOnNewDocument", source=script)

    def reload(self) -> None:
        self.send("Page.reload")
        self.wait_for_function("document.readyState === 'complete'", 60000)


def adb(*arguments: str) -> str:
    return subprocess.run(["adb", *arguments], check=True, capture_output=True, text=True).stdout


def peaks(path: Path, asset: str, points: int) -> dict:
    """The waveform file the app's worker writes next to a stem (Worker.waveform), from numpy."""
    audio, rate = soundfile.read(path, dtype="float32")
    level = np.abs(audio).max(axis=1)
    buckets = np.array_split(level, points)
    return {"asset_id": asset, "sample_rate": rate, "channels": 2, "frame_count": len(level),
            "duration_seconds": len(level) / rate, "start_seconds": 0.0,
            "levels": [float(min(1.0, b.max())) for b in buckets]}


def seed(folder: Path) -> str:
    project_id = str(uuid.uuid4())
    project = folder / project_id
    project.mkdir()
    stems(project)
    source = (project / "vocals.flac").read_bytes()
    (project / "source.flac").write_bytes(source)
    assets = [{"asset_id": str(uuid.uuid4()), "asset_type": "source_audio", "stem_name": None, "media_format": "flac",
               "byte_size": len(source), "available": True}]
    for name in SIX:
        asset = str(uuid.uuid4())
        (project / f"{name}.flac").rename(project / f"{asset}.flac")
        for points in (1024, 8192):
            (project / f"{asset}.{points}.json").write_text(json.dumps(peaks(project / f"{asset}.flac", asset, points)))
        assets.append({"asset_id": asset, "asset_type": "stem", "stem_name": name, "media_format": "flac",
                       "byte_size": (project / f"{asset}.flac").stat().st_size, "available": True})
    (project / "project.json").write_text(json.dumps({
        "project_id": project_id, "batch_id": str(uuid.uuid4()), "input_type": "local_file",
        "input_value": "0000000000000000.flac/Measure song.flac", "source_id": None, "title": TITLE, "name": None,
        "created_at": "2027-01-01T00:00:00Z", "start_seconds": 0.0, "shared_bytes": 0, "progress": 1.0,
        "source": "source.flac", "disk_bytes": sum(a["byte_size"] for a in assets), "assets": assets,
        "job": {"job_id": str(uuid.uuid4()), "status": "completed", "current_stage": "separation", "retry_count": 0,
                "error_summary": None, "input_value": "0000000000000000.flac/Measure song.flac",
                "separation_options": {"model_name": "bs_roformer_sw", "device": "cpu"}}}, indent=1))
    return project_id


class Sampler(threading.Thread):
    """PSS (kB) and CPU ticks of the app's processes: the app and WebView's sandboxed renderer."""

    SCRIPT = ("for p in $(pidof " + PACKAGE + ") $(pgrep -f sandboxed_process); do echo PID $p; "
              "grep -E '^Pss:' /proc/$p/smaps_rollup; cat /proc/$p/stat; done; true")  # a process gone meanwhile is no error

    def __init__(self):
        super().__init__(daemon=True)
        self.samples, self.stop = [], False

    def read(self):
        memory, ticks = 0, 0
        for line in adb("shell", self.SCRIPT).splitlines():
            if line.startswith("Pss:"):
                memory += int(line.split()[1]) * 1024
            elif ")" in line:
                fields = line.rsplit(")", 1)[1].split()
                ticks += int(fields[11]) + int(fields[12])  # utime and stime, fields 14 and 15 of /proc/pid/stat
        return memory, ticks

    def run(self):
        while not self.stop:
            try:
                memory, _ticks = self.read()
                self.samples.append({"t": time.time(), "total": memory})
            except subprocess.CalledProcessError:
                pass
            time.sleep(1)

    def window(self, start, end):
        rows = [r["total"] for r in self.samples if start <= r["t"] <= end]
        return {"peak_mb": round(max(rows) / 1e6), "mean_mb": round(sum(rows) / len(rows) / 1e6)}


def main(out: Path) -> None:
    adb("root")
    time.sleep(3)
    results = {"device": adb("shell", "getprop", "ro.product.model").strip(),
               "android": adb("shell", "getprop", "ro.build.version.release").strip(),
               "ram_mb": int(re.search(r"MemTotal:\s+(\d+)", adb("shell", "cat", "/proc/meminfo"))[1]) // 1024}
    with tempfile.TemporaryDirectory() as scratch:
        project_id = seed(Path(scratch))
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "mkdir", "-p", PROJECTS)
        adb("push", str(Path(scratch) / project_id), f"{PROJECTS}/{project_id}")
    # the stems were written by adb: hand them to the app's user
    owner = adb("shell", "stat", "-c", "%u:%g", f"/sdcard/Android/data/{PACKAGE}/files").strip()
    adb("shell", "chown", "-R", owner, f"{PROJECTS}/{project_id}")
    launched = adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/audiostems.app.MainActivity")
    results["activity_start_ms"] = int(re.search(r"TotalTime: (\d+)", launched)[1])
    pid = ""
    for _ in range(60):
        pid = adb("shell", "pidof", PACKAGE).strip()
        if pid and f"webview_devtools_remote_{pid}" in adb("shell", "cat", "/proc/net/unix"):
            break
        time.sleep(1)
    adb("forward", "tcp:9222", f"localabstract:webview_devtools_remote_{pid}")
    sampler = Sampler()
    sampler.start()
    page = CdpPage(9222)
    results["webview"] = json.loads(urllib.request.urlopen("http://127.0.0.1:9222/json/version").read()).get("Browser")
    page.add_init_script(HOOK)
    opened = time.time()
    page.reload()

    def phase(name, seconds):
        _memory, ticks = sampler.read()
        start = time.time()
        time.sleep(seconds)
        end = time.time()
        _memory, after = sampler.read()
        results[name] = {**sampler.window(start, end), "cpu_percent": round((after - ticks) / (end - start))}  # 100 ticks a second

    scenario(page, results, phase, opened)
    sampler.stop = True
    adb("shell", "am", "force-stop", PACKAGE)
    out.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
