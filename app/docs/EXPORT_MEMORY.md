# Export memory: long songs (measured 2026-12-11)

**Question.** Does Practice's **Save as FLAC** hold too much memory on long songs, and where is the peak? Version 26 noted "about 50 MB for a 5-minute song". That figure was an estimate, not a measurement, and it is wrong.

**Answer.**
- **Browser.** Saving a song costs about **+96 MB per minute of the song**, and the cost grows in a straight line: +0.54 GB at 5 minutes, +0.97 GB at 10, +1.93 GB at 20. All of it is freed again, and every export succeeded.
- **Server.** It stays flat at +25 MB.
- **Decision.** Leave the export as it is: no streaming export, no rework now.
- **Two real costs remain, both outside the export itself:**
  - while Practice is open, the decoded stems hold about **85 MB per song minute**: 1.7 GB at 20 minutes, 2.2 GB for the whole browser;
  - each save freezes the page for **1.2–4.6 s twice**.

How to repeat the measurement: [`tools/export_memory/README.md`](../tools/export_memory/README.md).

## What one click does (version 27)

Practice's `exportTake` calls the host's `exportMix` twice: first for the mix (`show=false`), then for the take as recorded, with the mix's number. Each call goes through the same stages.

**In the page (`app.js`, `exportMix`):**
1. `OfflineAudioContext(2, duration × rate, rate)` with the AudioContext's rate.
2. The mix plays the stems' decoded buffers. Practice already holds them for its exact engine (`exactLoading`), so nothing is decoded again; otherwise they are fetched and decoded here.
3. The take's runs are copied into new `AudioBuffer`s (`createBuffer` + `copyToChannel`).
4. `startRendering()` returns a stereo Float32 `AudioBuffer`, the whole song long.
5. `exportGain` scans it for the peak, and `wavFile` writes a 16-bit WAV `ArrayBuffer`. Both run on the main thread. (Since version 28 they run in a Worker, `web/wav-worker.mjs`; see «Found on the way» 2.)
6. `fetch` POSTs the `ArrayBuffer`. Chrome copies the body into the browser process and the network process.

**On the server:**
1. `POST /api/v1/projects/{id}/exports` streams the body to a temporary file in chunks, up to `upload_limit_mb` (500 MB).
2. `LocalMediaStorage.save_export` converts it to FLAC in blocks of 1,048,576 frames and writes `.part`, then renames it.
3. The temporary WAV is deleted in `finally`, after success and after an error.

## Setup

- **Machine.** Windows 10 (19045), Chrome 133.0.6943.127 headless with a fresh profile, app version 27.
  - The AudioContext ran at 44.1 kHz. A 48 kHz output device makes every buffer about 9 % larger.
- **Material.** The first 5, 10 and 20 minutes of a 31.7-minute live recording (YouTube `NyydSocn5dM`).
  - Stems: four stereo files made by ffmpeg filters (low-pass, band-pass, high-pass and full), 44.1 kHz 16-bit FLAC.
  - Take: the recording's mono mix at 48 kHz, as long as the song, on the bass.
  - These are not separated stems. Memory depends on length, rate and channels only.
- **Procedure.**
  - The real API ran on a temporary folder, with the real page and the real button.
  - Each length opened in its own page: one warm-up, then three measured exports, one after another.
  - Memory was sampled 20 times a second: private bytes of every Chrome process by kind, and of the server.
  - Each export was followed by 30 s of quiet and a forced garbage collection, the last only to tell retained objects from garbage not yet collected.
- **A first attempt with Playwright is not counted.**
  - Its network interception copies every request body, which made the upload look three times larger (+1.5 GB at 5 minutes).
  - Its driver crashed on the 10-minute WAV.

## Expected sizes (computed from the code, 44.1 kHz, 4 stems; the take at 48 kHz)

| Object | Where | Format | 5 min | 10 min | 20 min | Needed until |
|---|---|---|---|---|---|---|
| Decoded stems (Practice, not the export) | page | 4 × stereo Float32 | 423 MB | 847 MB | 1693 MB | Practice is closed |
| Take, in memory | page | mono Float32 | 58 | 115 | 230 | the take is replaced |
| Take copied into an AudioBuffer (each call) | page | mono Float32 | 58 | 115 | 230 | the render ends |
| Rendered AudioBuffer | page | stereo Float32 | 106 | 212 | 423 | the WAV is written |
| WAV `ArrayBuffer` | page | 16-bit PCM | 53 | 106 | 212 | the request ends |
| Request body | browser and network processes | WAV bytes | 1–2 copies | | | the request ends |
| Received WAV | server, temporary file on disk | 16-bit PCM | 53 | 106 | 212 | FLAC written |
| Conversion block | server | 1 M frames × 2 × Float32 | 8 | 8 | 8 | each block |
| FLAC (kept) | `Music/Exports/` | 16-bit FLAC | 30 + 15 | 59 + 30 | 115 + 59 | kept |

## Results (three measured exports each: median [min–max], MB)

**Browser** (all Chrome processes):

| Length | Before | Peak | Rise | +30 s | After forced GC | Tab peak |
|---|---|---|---|---|---|---|
| 5 min | 766 [765–780] | 1306 [1305–1465] | 540 [539–685] | 1034 [1034–1080] | 766 [765–780] | 1068 |
| 10 min | 1253 [1253–1256] | 2227 [2220–2227] | 974 [964–974] | 1793 | 1253 [1253–1256] | 1878 [1878–1984] |
| 20 min | 2225 [2224–2225] | 4153 [4153–4170] | 1930 [1928–1945] | 3302 | 2225 [2224–2225] | 3715 [3715–3927] |

**Server** (private bytes) and **time**:

| Length | Before / peak / +30 s | Save time, s | Longest freeze, s |
|---|---|---|---|
| 5 min | 288 / 313 / 288 | 13.5 [10.1–13.7] | 1.5 [1.2–1.6] |
| 10 min | 289 / 315 / 289 | 18.2 [16.6–19.7] | 2.2 [1.9–2.9] |
| 20 min | 291 / 316 / 291 | 36.0 [34.5–36.6] | 4.4 [4.0–4.6] |

The save time covers the mix and the take together.

**Every run:**

| Length | Run | Browser before | Browser peak | Tab peak | Browser +30 s | After forced GC | Server before / peak / +30 s | Time, s | Longest freeze, s | WAV mix / take, MB | FLAC mix / take, MB | Result |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 5 min | 1 | 766 | 1306 | 1068 | 1034 | 765 | 288 / 314 / 288 | 10.1 | 1.2 | 53 / 53 | 30 / 15 | ok |
| 5 min | 2 | 765 | 1305 | 1068 | 1080 | 780 | 288 / 312 / 288 | 13.7 | 1.5 | 53 / 53 | 30 / 15 | ok |
| 5 min | 3 | 780 | 1465 | 1068 | 1034 | 766 | 288 / 313 / 288 | 13.5 | 1.6 | 53 / 53 | 30 / 15 | ok |
| 10 min | 1 | 1253 | 2227 | 1984 | 1793 | 1256 | 288 / 314 / 289 | 19.7 | 2.9 | 106 / 106 | 59 / 30 | ok |
| 10 min | 2 | 1256 | 2220 | 1878 | 1793 | 1253 | 289 / 315 / 289 | 16.6 | 2.2 | 106 / 106 | 59 / 30 | ok |
| 10 min | 3 | 1253 | 2227 | 1878 | 1793 | 1253 | 289 / 315 / 289 | 18.2 | 1.9 | 106 / 106 | 59 / 30 | ok |
| 20 min | 1 | 2225 | 4153 | 3715 | 3302 | 2224 | 291 / 316 / 291 | 34.5 | 4.0 | 212 / 212 | 115 / 59 | ok |
| 20 min | 2 | 2224 | 4153 | 3715 | 3302 | 2225 | 291 / 316 / 291 | 36.6 | 4.4 | 212 / 212 | 115 / 59 | ok |
| 20 min | 3 | 2225 | 4170 | 3927 | 3302 | 2225 | 291 / 316 / 291 | 36.0 | 4.6 | 212 / 212 | 115 / 59 | ok |

The repeated 5-minute check with the committed scripts gave a rise of +506 to +592 MB, all exports ok.

## Where the memory goes (20 minutes, run 2)

Before the click: tab 2010 MB, mostly the decoded stems; browser process 54; network 17.

| Stage | Time, s | Tab | Browser process | Network | What |
|---|---|---|---|---|---|
| Mix render | 0.1–3.9 | 2665 (+655) | 54 | 17 | rendered buffer 423 + take copy 230 |
| Encode WAV | 3.9–7.9 | 3089 (+424) | 54 | 17 | the WAV (212) and another buffer of the same size |
| Upload | 7.9–10.7 | 3302 (+213) | 478 (+424) | 229 (+212) | the body copied for the request: once in the tab, twice in the browser process, once in the network process |
| FLAC on server | 10.7–21.5 | 3302 | 478 | 229 | waiting; the server +25 |
| Take render, encode, upload | 21.6–29.5 | up to 3744 | 478 | 229 | the mix's buffers are not yet collected when the take's are made |
| FLAC on server | 29.5–36.6 | 3303 | 478 | 229 | waiting |

The 4.4 s freeze ends when the request leaves: it is the WAV encoding (`exportGain` + `wavFile`) on the main thread. The 5- and 10-minute exports show the same stages at a half and a quarter of the size.

## Analysis

The four cases in the plan:

- **A. Expected temporary peak: yes.**
  - The rise grows in a straight line with length: 540, 974 and 1930 MB, about 96 MB per minute.
  - After a forced collection the browser is back to its exact starting value (766, 1253 and 2225 MB), and the starting value is the same before every run.
  - Without a forced collection, 30 s later it still holds 0.27, 0.54 and 1.08 GB: garbage not yet collected, not retained objects.
- **B. Extra copies: some, by Chrome's design.**
  - The code keeps one rendered buffer, one take copy and one WAV, as expected.
  - On top of that, Chrome copies the request body into three more places: the tab once, the browser process twice and the network process once.
  - Encoding holds one more buffer the size of the WAV.
  - In all, about nine times the WAV's size at the peak.
- **C. Memory retained after the export: no.**
  - The JS heap stays at 1–2 MB.
  - The baseline does not grow over four exports in a row.
- **D. Scaling or stability problem: not found up to 20 minutes.**
  - No failure, no crash, no cut file.
  - The server stays flat at +25 MB at any length, because it streams to disk and converts in blocks.

## Decision

**Option 1: leave the export unchanged.** The peak is predictable, it is all freed, and it is about as large as the decoded stems Practice already holds. Streaming export is not needed.

Two low-risk changes would only trim the moment when the take's export starts, about 0.4 GB at 20 minutes:
- dropping the mix's buffers before the take's render;
- sending a `Blob` instead of the `ArrayBuffer`.

They are not worth doing without a user who hits the limit.

## Found on the way (separate tasks if long songs matter)

1. **Practice holds the decoded stems all the time:** 4 stereo Float32 tracks, about 85 MB per song minute at 44.1 kHz (1.7 GB at 20 minutes, before any export; the browser as a whole measured 2.2 GB). That memory, not the export, sets how long a song Practice can handle.
2. **The page froze 1.2–4.6 s twice per save**, while the WAV was written on the main thread. **Fixed in version 28:** the rendered channels are handed over (not copied) to a Worker that writes the WAV, and `wavFile` writes the samples through an `Int16Array` instead of `DataView.setInt16`, 3 times faster with the same bytes. Re-measured on 20 minutes, 3 runs each after a warm-up, old and new code alternated on the same machine:

   | 20 minutes | Longest stall | WAV encoding (mix) | Whole save | Browser rise |
   |---|---|---|---|---|
   | Before (main thread) | 4.1 s [3.9–4.7] | 3.5–4 s | 36 s [34–46] | +1947 MB |
   | Worker, `DataView` | 0.5 s [0.4–0.7] | 6–10 s | 45 s [40–51] | +1930 MB |
   | Worker, `Int16Array` (version 28) | 0.5 s [0.4–0.7] | 2.5–3 s | 41 s [39–43] | +1932 MB |

   The 0.5 s left is the page taking the rendered buffer's channels. Memory is unchanged. The machine was noisy that day: the same WAV took 3.7–6.4 s in node.
3. **A take over about 18 minutes at 48 kHz is not kept.** The plugin's space is 100 MB a project, and the take is saved as 16-bit mono WAV.
4. **The upload limit is 500 MB:** a WAV of about 47 minutes at 44.1 kHz, or 43 minutes at 48 kHz. A longer export answers 413.

## Not checked

- A real Chrome window with a 48 kHz output device (expect about +9 %).
- Edge, Safari and macOS.
- A machine with little RAM.
- Songs over 20 minutes.
- Projects with six stems: expect +50 % of the stems' share.

The raw logs (`runs.jsonl`, with every sample) were kept outside the repository; `analyze.py` reproduces every table here from them.
