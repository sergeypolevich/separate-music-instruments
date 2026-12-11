# Export memory measurement

Measures the memory and time of Practice's **Save as FLAC**: one click renders and saves the mix, then the take as recorded. Results and the decision are in [`docs/EXPORT_MEMORY.md`](../../docs/EXPORT_MEMORY.md).

Nothing here changes the app. The scripts run the real API and the real page from outside:

- `serve.py` starts the API on a temporary folder with three projects: 5, 10 and 20 minutes, each with four stereo stems and a take on the bass. It never touches `~/Audio Stems`, opens no folders and sends no reports.
- `measure.py` drives a separate headless Chrome (a fresh profile) through the bare DevTools protocol and samples memory 20 times a second. It covers every Chrome process by kind and the server. For each length it runs a warm-up and then three exports, one after another, and records 10 s and 30 s after each one plus a reading after a forced garbage collection.
- `analyze.py` prints each export by stage (render, WAV encoding, upload, FLAC on the server, response), a summary with median and range, and a Markdown table.

Do not drive the page with Playwright for this: it intercepts every request body, which triples the measured upload, and its driver crashes on a 10-minute WAV.

## Run it (Windows, from `app/`)

1. Put the two measuring-only packages in a folder of their own (not in `.venv`):

   ```powershell
   .venv\Scripts\python.exe -m pip install --target $env:TEMP\export-memory-deps psutil websockets
   ```

2. Cut the material from any long track you may use: 20+ minutes, stereo. `<track>` is its file and `<material>` an empty folder. Each length becomes four "stems" made by filters, plus the take as the track's mono mix at 48 kHz:

   ```powershell
   foreach ($m in 5, 10, 20) {
     $d = "<material>\$m"; New-Item -ItemType Directory -Force $d | Out-Null
     ffmpeg -v error -y -t ($m * 60) -i <track> -filter_complex "[0:a]asplit=4[a][b][c][e];[a]lowpass=f=200[bass];[b]bandpass=f=1000:width_type=o:w=2[vocals];[c]highpass=f=3000[drums]" `
       -map "[bass]" -ar 44100 -sample_fmt s16 $d\bass.flac -map "[vocals]" -ar 44100 -sample_fmt s16 $d\vocals.flac `
       -map "[drums]" -ar 44100 -sample_fmt s16 $d\drums.flac -map "[e]" -ar 44100 -sample_fmt s16 $d\other.flac `
       -map 0:a -ac 1 -ar 48000 -c:a pcm_s16le -bitexact $d\take.wav
   }
   ```

   Memory depends on length, sample rate and channels, not on what the stems sound like.

3. Measure, then read the results. One length takes about 3 minutes, 20 minutes about 6. Close other heavy programs first.

   ```powershell
   $env:PYTHONPATH = "$env:TEMP\export-memory-deps"
   .venv\Scripts\python.exe tools\export_memory\measure.py <material> <out> 5 10 20
   .venv\Scripts\python.exe tools\export_memory\analyze.py <out>\runs.jsonl
   ```

   Pass `--timeline` to `analyze.py` to print memory every 0.5 s of each export. Set `CHROME=<path to chrome.exe>` to use a Chrome other than the default install.

## What the numbers are

- **Memory** is each process's private bytes (commit), from psutil.
  - "Browser" is the sum over all Chrome processes; "tab" is the largest renderer.
  - The JS heap (`Runtime.getHeapUsage`) is printed too, but audio buffers live outside it, so it says little here.
- **Stages** come from three sources:
  - hooks the script adds to the page: `OfflineAudioContext.startRendering`, and `fetch` to `/exports`, whose start marks the end of WAV encoding;
  - the server's log, with the time the upload was received and the FLAC written;
  - a timer in the page that records main-thread stalls longer than 250 ms.
- **Headless Chrome** runs its AudioContext at 44.1 kHz. A Chrome with a 48 kHz output device makes every buffer about 9 % larger.
