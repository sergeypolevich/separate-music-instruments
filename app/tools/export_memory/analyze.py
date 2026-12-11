"""Per-stage memory of each export in measure.py's runs.jsonl (Chrome's processes by kind, the server), then a summary
with median and range over the measured runs (the warm-up left out) and a Markdown table of those runs.
Usage: analyze.py <runs.jsonl> [--timeline]"""
import json
import statistics
import sys

MB = 1e6
runs = [json.loads(line) for line in open(sys.argv[1], encoding="utf-8")]


def stages(r):
    """(name, from, to) in seconds since the click, from the page's marks and the server's log."""
    t0, m = r["start"], r["marks"]
    at = lambda name, kind=None, nth=0: [x["t"] / 1000 - t0 for x in m if x["name"] == name and (kind is None or x.get("kind") == kind)][nth]
    server = {(e["event"], e["kind"]): e["t"] - t0 for e in r["server"]}
    out, last = [], 0.0
    for i, kind in enumerate(("mix", "raw")):
        points = [("render", at("before_render", nth=i), at("after_render", nth=i)),
                  ("encode WAV", at("after_render", nth=i), at("upload_start", kind)),
                  ("upload", at("upload_start", kind), server[("upload_received", kind)]),
                  ("FLAC on server", server[("upload_received", kind)], server[("flac_written", kind)]),
                  ("response", server[("flac_written", kind)], at("response", kind))]
        out.append((f"{kind}: start", last, points[0][1]))
        out += [(f"{kind}: {name}", a, b) for name, a, b in points]
        last = points[-1][2]
    return out


def peak(r, a, b, key):
    t0 = r["start"]
    values = [s.get(key, 0) for s in r["samples"] if a - 0.06 <= s["t"] - t0 <= b + 0.06]
    return max(values) / MB if values else float("nan")


for r in runs:
    t0 = r["start"]
    base = [s for s in r["samples"] if s["t"] <= t0][-1]
    kinds = sorted({k for s in r["samples"] for k in s if k.endswith("_sum")})
    print(f"\n{r['minutes']} min run {r['run']}{' (warm-up)' if r['warmup'] else ''}: ok={r['ok']} "
          f"total {r['end'] - t0:.1f} s, main-thread stalls {[(round(g['t'] / 1000 - t0, 1), g['ms']) for g in r['gaps']]}")
    print("  before:", ", ".join(f"{k[:-4]} {base.get(k, 0) / MB:.0f}" for k in kinds), f"server {base['server_private'] / MB:.0f} MB")
    for name, a, b in stages(r):
        print(f"  {name:22s} {a:6.1f}-{b:6.1f} s  peak:", ", ".join(f"{k[:-4]} {peak(r, a, b, k):.0f}" for k in kinds),
              f"| all {peak(r, a, b, 'browser_private'):.0f} | server {peak(r, a, b, 'server_private'):.0f}")
    sizes = {(e["event"], e["kind"]): e.get("wav_bytes") or e.get("flac_bytes") for e in r["server"]}
    print("  WAV mix/raw %.1f/%.1f MB, FLAC mix/raw %.1f/%.1f MB" % tuple(
        sizes[(ev, k)] / MB for ev in ("upload_received", "flac_written") for k in ("mix", "raw")))
    print("  browser after: end %.0f, +10 s %.0f, +30 s %.0f, after forced GC %.0f MB; JS heap %.0f -> %.0f MB" % (
        r["browser_end"] / MB, r["browser_after10"] / MB, r["browser_after30"] / MB, r["browser_after_gc"] / MB,
        r["heap_before"] / MB, r["heap_after30"] / MB))
    if "--timeline" in sys.argv:
        last = -1
        for s in r["samples"]:
            if s["t"] - t0 >= last + 0.5:
                last = s["t"] - t0
                print(f"    {last:5.1f}", " ".join(f"{k[:-4]} {s.get(k, 0) / MB:5.0f}" for k in kinds))

print("\nSummary (measured runs; median [min-max]):")
groups = {}
for r in runs:
    if not r["warmup"]:
        groups.setdefault(r["minutes"], []).append(r)
f = lambda xs: f"{statistics.median(xs):.0f} [{min(xs):.0f}-{max(xs):.0f}]"
for minutes, rs in sorted(groups.items()):
    print(f"{minutes} min, {len(rs)} runs, ok {sum(r['ok'] for r in rs)}/{len(rs)}:")
    print("  browser before", f([r["browser_before"] / MB for r in rs]), "peak", f([r["browser_peak"] / MB for r in rs]),
          "rise", f([(r["browser_peak"] - r["browser_before"]) / MB for r in rs]),
          "+30 s", f([r["browser_after30"] / MB for r in rs]), "after GC", f([r["browser_after_gc"] / MB for r in rs]))
    print("  renderer peak", f([r["renderer_peak"] / MB for r in rs]),
          "| server before", f([r["server_before"] / MB for r in rs]), "peak", f([r["server_peak"] / MB for r in rs]),
          "+30 s", f([r["server_after30"] / MB for r in rs]))
    print("  time s", f([r["end"] - r["start"] for r in rs]), "longest stall ms", f([r["max_main_thread_block_ms"] for r in rs]))

print("\n| Length | Run | Browser before | Browser peak | Tab peak | Browser +30 s | After forced GC | Server before / peak / +30 s"
      " | Time, s | Longest stall, s | WAV mix / take, MB | FLAC mix / take, MB | Result |")
print("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
for r in runs:
    if r["warmup"]:
        continue
    size = {(e["event"], e["kind"]): (e.get("wav_bytes") or e.get("flac_bytes")) / MB for e in r["server"]}
    mb = lambda key: f"{r[key] / MB:.0f}"
    print(f"| {r['minutes']} min | {r['run']} | {mb('browser_before')} | {mb('browser_peak')} | {mb('renderer_peak')} | "
          f"{mb('browser_after30')} | {mb('browser_after_gc')} | {mb('server_before')} / {mb('server_peak')} / {mb('server_after30')} | "
          f"{r['end'] - r['start']:.1f} | {r['max_main_thread_block_ms'] / 1000:.1f} | "
          f"{size[('upload_received', 'mix')]:.0f} / {size[('upload_received', 'raw')]:.0f} | "
          f"{size[('flac_written', 'mix')]:.0f} / {size[('flac_written', 'raw')]:.0f} | {'ok' if r['ok'] else 'failed'} |")
