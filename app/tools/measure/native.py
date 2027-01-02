"""A native app's resources («after», docs/NATIVE.md) on this computer, as page.py measures the page: the app runs
its own steps (--measure) and prints «MEASURE <name> <start> <end>»; this script samples all its processes with
page.py's Sampler (memory 4 times a second, CPU per phase) and writes the same fields.

Usage: python tools/measure/native.py <out.json> <app command...>   (psutil on PYTHONPATH)"""
import json
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from page import Sampler, cpu_seconds  # noqa: E402


def main(out: Path, command: list[str]) -> None:
    sampler = Sampler()
    sampler.start()
    started = time.time()
    results, cpu_at = {"command": command[0]}, {}
    process = subprocess.Popen(command, stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
    for line in process.stdout:
        parts = line.split()
        if line.startswith("MEASURE_LATENCY"):
            results["latency"] = [{"output_ms": int(parts[1])}]
        elif line.startswith("MEASURE "):
            name, start, end = parts[1], float(parts[2]), float(parts[3])
            if name == "open_ready":
                results["start_to_ready_s"] = round(end - start, 2)
            elif name in ("first_sound", "speed_ready"):
                results[f"{name}_s"] = round(end - start, 2)
            else:
                # the phase began when the app printed the line before this one
                results[name] = {**sampler.window(start, end),
                                 "cpu_percent": round((cpu_seconds() - cpu_at["last"]) / (time.time() - cpu_at["t"]) * 100)}
            cpu_at = {"last": cpu_seconds(), "t": time.time()}  # the next phase starts right after this line
    process.wait()
    sampler.stop = True
    results["exit_code"] = process.returncode
    results["total_s"] = round(time.time() - started, 1)
    out.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2:])
