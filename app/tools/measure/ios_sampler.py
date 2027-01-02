"""The page's resources in the iPhone/iPad app in a simulator, from the Mac that runs it (AppTests.testMeasurePlayback).

`sample <samples.jsonl> <stop file>`: 4 times a second, the USS and CPU time of the simulated app (AudioStems.app)
and its WebKit processes (the page's content, GPU and network), summed, until the stop file exists.
`summary <samples.jsonl> <xcodebuild log> <out.json> <device>`: the test's «MEASURE <name> <start> <end>» lines
as the same phases as page.py."""
import json
import sys
import time
from pathlib import Path

import psutil


def ours(process: psutil.Process) -> bool:
    try:
        path = process.exe()
    except psutil.Error:
        return False
    # the simulator runs the app and the WebKit services it starts as ordinary Mac processes
    return "AudioStems.app/" in path or ("CoreSimulator" in path and "/com.apple.WebKit." in path)


def sample(out: Path, stop: Path) -> None:
    with out.open("w", encoding="utf-8") as file:
        while not stop.exists():
            memory, cpu = 0, 0.0
            for process in psutil.process_iter():
                if not ours(process):
                    continue
                try:
                    try:
                        memory += process.memory_full_info().uss
                    except psutil.AccessDenied:  # no root: RSS
                        memory += process.memory_info().rss
                    times = process.cpu_times()
                    cpu += times.user + times.system
                except psutil.Error:
                    pass
            file.write(json.dumps({"t": time.time(), "total": memory, "cpu": cpu}) + "\n")
            file.flush()
            time.sleep(0.25)


def summary(samples: Path, log: Path, out: Path, device: str) -> None:
    rows = [json.loads(line) for line in samples.read_text(encoding="utf-8").splitlines() if line]
    results = {"device": device}
    for line in log.read_text(encoding="utf-8", errors="replace").splitlines():
        if not line.startswith("MEASURE "):
            continue
        _, name, start, end = line.split()
        start, end = float(start), float(end)
        if name in ("open_ready", "speed_ready"):
            results[f"{name}_s"] = round(end - start, 2)
            continue
        window = [r for r in rows if start <= r["t"] <= end]
        total = [r["total"] for r in window]
        results[name] = {"peak_mb": round(max(total) / 1e6), "mean_mb": round(sum(total) / len(total) / 1e6),
                         "cpu_percent": round((window[-1]["cpu"] - window[0]["cpu"]) / (window[-1]["t"] - window[0]["t"]) * 100)}
    out.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    if sys.argv[1] == "sample":
        sample(Path(sys.argv[2]), Path(sys.argv[3]))
    else:
        summary(Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]), sys.argv[5])
