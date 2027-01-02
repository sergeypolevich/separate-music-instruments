"""The native app's resources on an Android emulator («after», docs/NATIVE.md), as android.py measures the page:
the same six stems go to the app's own folder, the app runs the steps itself (extra `measure`) and prints
«MEASURE <name> <start> <end>» to logcat; memory is its process's PSS once a second, CPU its /proc times per phase.
Needs app/native's APK installed (CI measures the release one); without `adb root` (a phone) it reads the app's /proc as the app (run-as), which needs the debug APK.

Usage: python tools/measure/android_native.py <out.json>"""
import json
import re
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android import Sampler, adb  # noqa: E402
from page import stems  # noqa: E402

PACKAGE = "com.einspila.preview"
STEMS = f"/sdcard/Android/data/{PACKAGE}/files/stems"


class AppSampler(Sampler):
    SCRIPT = (f"for p in $(pidof {PACKAGE}); do echo PID $p; "
              "grep -E '^Pss:' /proc/$p/smaps_rollup; cat /proc/$p/stat; done; true")  # a process gone meanwhile is no error


def main(out: Path) -> None:
    answer = subprocess.run(["adb", "root"], capture_output=True, text=True)
    rooted = "cannot" not in answer.stdout + answer.stderr
    time.sleep(3)
    if not rooted:  # a phone: the debug app's own uid may read its /proc
        AppSampler.SCRIPT = f"run-as {PACKAGE} sh -c '{AppSampler.SCRIPT}'"
    results = {"device": adb("shell", "getprop", "ro.product.model").strip(),
               "android": adb("shell", "getprop", "ro.build.version.release").strip()}
    adb("shell", "am", "force-stop", PACKAGE)
    # the app's folder exists once it has started; a first start makes it
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/audiostems.android.MainActivity")
    adb("shell", "am", "force-stop", PACKAGE)
    with tempfile.TemporaryDirectory() as scratch:
        stems(Path(scratch))
        adb("shell", "rm", "-rf", STEMS)
        adb("shell", "mkdir", "-p", STEMS)
        for flac in sorted(Path(scratch).glob("*.flac")):
            adb("push", str(flac), f"{STEMS}/{flac.name}")
    if rooted:
        owner = adb("shell", "stat", "-c", "%u:%g", f"/sdcard/Android/data/{PACKAGE}/files").strip()
        adb("shell", "chown", "-R", owner, STEMS)
    adb("logcat", "-c")
    sampler = AppSampler()
    sampler.start()
    logcat = subprocess.Popen(["adb", "logcat", "-v", "raw", "-s", "System.out:I"], stdout=subprocess.PIPE, text=True)
    launched = adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/audiostems.android.MainActivity",
                   "--ez", "measure", "true", "--ez", "mute", "true")
    results["activity_start_ms"] = int(re.search(r"TotalTime: (\d+)", launched)[1])
    _memory, ticks = sampler.read()
    since = time.time()
    for line in logcat.stdout:
        parts = line.split()
        if line.startswith("MEASURE_LATENCY"):
            results["latency"] = [{"output_ms": int(parts[1])}]
            break
        if not line.startswith("MEASURE "):
            continue
        name, start, end = parts[1], float(parts[2]), float(parts[3])
        if name == "first_sound":  # which threads take the CPU, 20 s into playing at 100 %
            def threads():
                time.sleep(20)
                pid = adb("shell", "pidof", PACKAGE).strip()
                results["threads_play_100"] = adb("shell", *([] if rooted else ["run-as", PACKAGE]), "top", "-H", "-b", "-n", "2", "-d", "5", "-p", pid).split("Tasks:")[-1].splitlines()[:20]  # the second look, busiest first
            threading.Thread(target=threads, daemon=True).start()
        if name == "open_ready":
            results["start_to_ready_s"] = round(end - start, 2)
        elif name in ("first_sound", "speed_ready"):
            results[f"{name}_s"] = round(end - start, 2)
        else:
            # the window is the host's time between this line and the one before (the emulator's clock may differ)
            now = time.time()
            _memory, after = sampler.read()
            results[name] = {**sampler.window(since, now), "cpu_percent": round((after - ticks) / (now - since))}  # 100 ticks a second
        _memory, ticks = sampler.read()
        since = time.time()
    logcat.kill()
    sampler.stop = True
    adb("shell", "am", "force-stop", PACKAGE)
    out.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
