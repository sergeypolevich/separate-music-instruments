"""Memory of «Save as FLAC» in Practice (a mix, then the take as recorded), measured from outside the app.

The real API runs on a scratch folder (serve.py); a separate headless Chrome with a fresh profile opens the real page
and is driven by bare DevTools calls: Page and Runtime only. No network interception: Playwright's copies every request
body and tripled the measured upload (and its driver crashes on a 10-minute WAV). Every Chrome process and the server
are sampled 20 times a second; stages come from hooks added to the page (render start and end, the export request
leaving and answered) and from the server's log (upload received, FLAC written). Each length runs in its own page:
a warm-up, then RUNS measured exports, one after another, never in parallel; after each, 30 s of quiet and a forced
garbage collection (only to tell retained objects from garbage not yet collected).

Usage: measure.py <material dir> <out dir> [minutes ...]   (CHROME=<path to chrome.exe> to use another Chrome)
Writes <out dir>/runs.jsonl (one export a line, with its samples) and meta.json; see analyze.py."""
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from pathlib import Path

import psutil
from websockets.sync.client import connect

HERE = Path(__file__).resolve().parent
APP = HERE.parents[1]
CHROME = os.environ.get("CHROME", "C:/Program Files/Google/Chrome/Application/chrome.exe")
material, out = Path(sys.argv[1]), Path(sys.argv[2])
MINUTES = [int(m) for m in sys.argv[3:]] or [5, 10, 20]
RUNS, MB = 3, 1e6

HOOKS = """
window.__marks = [];
const mark = (name, extra) => window.__marks.push({ name, t: Date.now(), ...extra });
const render = OfflineAudioContext.prototype.startRendering;
OfflineAudioContext.prototype.startRendering = function () {
  mark('before_render', { frames: this.length, rate: this.sampleRate, channels: this.destination.channelCount });
  return render.call(this).then((buffer) => { mark('after_render'); return buffer; });
};
const send = window.fetch;  // the WAV is encoded before fetch is called: its start is the end of encoding
window.fetch = function (url, options) {
  if (!String(url).includes('/exports')) return send.apply(this, arguments);
  const kind = String(url).includes('kind=raw') ? 'raw' : 'mix';
  mark('upload_start', { kind, bytes: options && options.body ? options.body.byteLength : null });
  return send.apply(this, arguments).then((response) => { mark('response', { kind, status: response.status }); return response; },
                                         (error) => { mark('response', { kind, error: String(error) }); throw error; });
};
window.__gaps = [];  // main-thread stalls: a 50 ms timer that ran more than 250 ms late (the page froze)
let last = performance.now();
setInterval(() => { const now = performance.now(); if (now - last > 300) window.__gaps.push({ t: Date.now(), ms: Math.round(now - last - 50) }); last = now; }, 50);
"""


class Sampler(threading.Thread):
    """Private bytes of every Chrome process (by kind: renderer, network, gpu-process, browser...) and of the server."""
    def __init__(self, server):
        super().__init__(daemon=True)
        self.server = (server.children(recursive=True) or [server])[-1]  # .venv's python.exe starts the real one
        self.samples, self.stop, self.processes, self.listed = [], False, {}, 0

    def browser(self):
        if time.time() - self.listed > 1:  # listing every process is slow: once a second
            self.listed, found = time.time(), {}
            for process in psutil.Process(os.getpid()).children(recursive=True):
                try:
                    if not process.name().lower().startswith("chrome"):
                        continue
                    if process.pid not in self.processes:
                        line = " ".join(process.cmdline())
                        kind = line.split("--type=")[1].split()[0] if "--type=" in line else "browser"
                        self.processes[process.pid] = (process, "network" if "network.mojom" in line else kind)
                    found[process.pid] = self.processes[process.pid]
                except psutil.Error:
                    continue
            self.processes = found
        return list(self.processes.values())

    def run(self):
        while not self.stop:
            row = {"t": time.time(), "browser_private": 0, "renderer_private": 0}
            for process, kind in self.browser():
                try:
                    private = getattr(process.memory_info(), "private", 0)
                except psutil.Error:
                    continue
                row["browser_private"] += private
                row[f"{kind}_sum"] = row.get(f"{kind}_sum", 0) + private
                if kind == "renderer":
                    row["renderer_private"] = max(row["renderer_private"], private)
            try:
                row["server_private"] = getattr(self.server.memory_info(), "private", None)
            except psutil.Error:
                row["server_private"] = None
            self.samples.append(row)
            time.sleep(0.05)

    def at(self, t, key):
        rows = [s for s in self.samples if s["t"] <= t and s.get(key) is not None]
        return rows[-1][key] if rows else None

    def peak(self, a, b, key):
        rows = [s[key] for s in self.samples if a <= s["t"] <= b and s.get(key) is not None]
        return max(rows) if rows else None

    def settle(self, seconds=4, timeout=180):
        """Wait until the browser's memory holds within 2 % for `seconds` (stems decoded, waveforms drawn)."""
        start = time.time()
        while time.time() - start < timeout:
            time.sleep(1)
            rows = [s["browser_private"] for s in self.samples if s["t"] >= time.time() - seconds]
            if len(rows) > 10 and max(rows) - min(rows) < 0.02 * max(rows):
                return


class Page:
    """One page's DevTools connection."""
    def __init__(self, url):
        self.ws, self.id = connect(url, max_size=None, open_timeout=30), 0

    def send(self, method, **params):
        self.id += 1
        self.ws.send(json.dumps({"id": self.id, "method": method, "params": params}))
        while True:
            message = json.loads(self.ws.recv(timeout=1800))
            if message.get("id") == self.id:
                if "error" in message:
                    raise RuntimeError(f"{method}: {message['error']}")
                return message.get("result", {})

    def eval(self, expression):
        result = self.send("Runtime.evaluate", expression=expression, returnByValue=True, awaitPromise=True)
        if "exceptionDetails" in result:
            raise RuntimeError(result["exceptionDetails"])
        return result["result"].get("value")

    def until(self, expression, timeout, every=0.1):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.eval(expression):
                return
            time.sleep(every)
        raise TimeoutError(expression)


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def main():
    out.mkdir(parents=True, exist_ok=True)
    scratch = Path(tempfile.mkdtemp(prefix="export-memory-"))
    server = subprocess.Popen([sys.executable, str(HERE / "serve.py"), str(scratch / "app"), str(material)],
                              stdout=subprocess.PIPE, text=True)
    line = server.stdout.readline()
    if not line.startswith("READY"):
        raise RuntimeError(f"the server did not start: {line!r}")
    port, chrome = free_port(), None
    try:
        chrome = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={port}",
                                   f"--user-data-dir={scratch / 'chrome'}", "--no-first-run", "--no-default-browser-check",
                                   "--autoplay-policy=no-user-gesture-required", "about:blank"])
        sampler = Sampler(psutil.Process(server.pid))
        sampler.start()
        measure(f"http://127.0.0.1:{line.split()[1]}", port, scratch / "app", sampler)
        sampler.stop = True
    finally:
        for process in psutil.Process(os.getpid()).children(recursive=True):
            try:
                process.kill()
            except psutil.Error:
                pass
        time.sleep(1)
        shutil.rmtree(scratch, ignore_errors=True)


def measure(base, port, root, sampler):
    devtools = lambda path, method="GET": urllib.request.urlopen(
        urllib.request.Request(f"http://127.0.0.1:{port}{path}", method=method), timeout=30).read()
    for _ in range(150):
        try:
            version = json.loads(devtools("/json/version"))
            break
        except OSError:
            time.sleep(0.2)
    else:
        raise RuntimeError("Chrome did not open DevTools")
    meta = {"browser": version["Browser"], "os": f"{sys.platform} {getattr(sys, 'getwindowsversion', lambda: '')()}",
            "app_version": (APP / "VERSION").read_text().strip(), "material": str(material), "runs": RUNS}
    log = open(out / "runs.jsonl", "w", encoding="utf-8")
    server_log = root / "server_events.jsonl"
    for minutes in MINUTES:  # each length in its own page: its decoded stems are not counted for the next
        target = json.loads(devtools("/json/new?about:blank", "PUT"))
        page = Page(target["webSocketDebuggerUrl"])
        page.send("Page.enable")  # without it the hooks are not added to the page
        page.send("Page.addScriptToEvaluateOnNewDocument", source=HOOKS)
        page.send("Page.navigate", url=base)
        page.until("document.readyState === 'complete' && !!document.querySelector('.project-tab')", 60)
        try:  # the first start asks whether to tell the author it works: no
            page.until("document.querySelector('#confirm-dialog').open", 5)
            page.eval("document.querySelector('#confirm-cancel').click()")
        except TimeoutError:
            pass
        page.eval(f"[...document.querySelectorAll('.project-tab')].find((tab) => tab.textContent.includes('Track {minutes} min')).click()")
        page.until("(() => { const b = document.querySelector('[data-action=\"practice-save\"]'); return !!b && !!b.offsetParent; })()",
                   900, every=0.5)  # the take has loaded
        sampler.settle()
        meta["context_rate"] = page.eval("activeAudioContext.sampleRate")
        for run in range(RUNS + 1):  # run 0 warms up and is not counted
            page.eval("window.__marks = []; window.__gaps = []; true")
            skip = len(server_log.read_text().splitlines()) if server_log.exists() else 0
            heap_before = page.send("Runtime.getHeapUsage")["usedSize"]
            start = time.time()
            page.eval("document.querySelector('[data-action=\"practice-save\"]').click(); true")
            page.until("window.__marks.filter((m) => m.name === 'response').length >= 2 || "
                       "document.querySelector('.practice-status').textContent.startsWith('Not saved')", 1800, every=0.2)
            status = page.eval("document.querySelector('.practice-status').textContent")
            marks = page.eval("window.__marks")
            done = [m for m in marks if m["name"] == "response"]
            end = done[-1]["t"] / 1000 if done else time.time()  # the page's clock
            time.sleep(max(0, end + 10 - time.time()))
            after10 = time.time()
            time.sleep(max(0, end + 30 - time.time()))
            after30 = time.time()
            heap_after30 = page.send("Runtime.getHeapUsage")["usedSize"]
            page.send("HeapProfiler.collectGarbage")
            time.sleep(2)
            after_gc = time.time()
            gaps = page.eval("window.__gaps")
            ok = len(done) == 2 and all(m.get("status") == 200 for m in done)
            record = {"minutes": minutes, "run": run, "warmup": run == 0, "ok": ok, "status": status,
                      "start": start, "end": end, "marks": marks, "gaps": gaps,
                      "server": [json.loads(line) for line in server_log.read_text().splitlines()[skip:]],
                      "max_main_thread_block_ms": max([g["ms"] for g in gaps], default=0),
                      "heap_before": heap_before, "heap_after30": heap_after30,
                      "samples": [s for s in sampler.samples if start - 1 <= s["t"] <= after_gc]}
            record.update({name: sampler.at(t, key) for name, t, key in (
                ("browser_before", start, "browser_private"), ("browser_end", end, "browser_private"),
                ("browser_after10", after10, "browser_private"), ("browser_after30", after30, "browser_private"),
                ("browser_after_gc", after_gc, "browser_private"), ("server_before", start, "server_private"),
                ("server_end", end, "server_private"), ("server_after30", after30, "server_private"))})
            for key in ("browser", "renderer", "server"):
                record[f"{key}_peak"] = sampler.peak(start, end, f"{key}_private")
            log.write(json.dumps({**record, "meta": meta}) + "\n")
            log.flush()
            print(minutes, "min", "warm-up" if run == 0 else f"run {run}", "ok" if ok else f"FAILED {status!r}",
                  "peak +%.0f MB" % ((record["browser_peak"] - record["browser_before"]) / MB), "%.1f s" % (end - start), flush=True)
        page.ws.close()
        devtools(f"/json/close/{target['id']}")  # answers plain text
        time.sleep(3)
    (out / "meta.json").write_text(json.dumps(meta, indent=1))


main()
