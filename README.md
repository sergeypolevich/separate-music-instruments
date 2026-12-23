# Einspila

**English** · [Русский](README.ru.md) · [Deutsch](README.de.md)

A free practice tool for musicians, with no ads: take a song you love, mute your instrument and polish your
part with the rest of the band — slower, in a loop, with a metronome and a count-in. Einspila splits the song
into tracks right on your computer. Open your own audio file or drag it onto the window; you can also find a
song on YouTube.

## What it does

- **Opens your own audio file** — MP3, WAV, FLAC, M4A, OGG and others — with a button or dragged onto the
  window. You can also find a song on YouTube by name or paste a YouTube link.
- **Separates it into tracks.** A fast model gives four (vocals, drums, bass and everything else) in about
  a minute per minute of music; **Improve quality** re-separates a song into six — vocals, drums, bass, guitar,
  piano and everything else — with a much better, slower model.
- **Plays all tracks in sync**, with a volume fader, solo and mute for each, and a waveform you click to seek.
- **For practising**:
  - a metronome on the song's own beats;
  - a four-beat count-in before playing;
  - speed from 25 % to 150 % without changing the pitch;
  - the silence at the start is skipped.
- **Keeps your projects**: songs and tracks stay on your disk, and the settings show how much space they take,
  with buttons to free it.
- **Plugins** from the app's own store, when you need more: zoom the waveforms with the wheel, a beat grid, trim
  the start or the end, an equalizer for every track, and the song's chords. They change only what you see and
  hear, never your files.

Everything runs on your computer; your music never leaves it. The interface is in English and 19 more languages; pick one in Settings → Appearance → Language.

## Requirements

- **Windows** 10 or 11 (64-bit), or **macOS** on Apple Silicon (M1 or newer) with Chrome or Safari 16.4+.
  Intel Macs are not supported yet. Phones and tablets are not supported.
- About 3 GB of free disk space for the program and its models, plus about 20 MB per minute of music.
- Internet for the first start and for downloading songs.

## Download and start

**With an installer** (version 32 and later):
- **Windows**: **[Einspila-Setup.exe](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-Setup.exe)** installs for your user only, without an
  administrator password, and adds **Einspila** to the Start menu. The installer is not signed yet, so Windows may
  say *“Windows protected your PC”*: click **More info → Run anyway**. Or in a terminal: `winget install
  SergeyPolevich.Einspila` (once the package is published), which shows no warning.
- **macOS**: **[Einspila.dmg](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila.dmg)**: open it and drag **Einspila** to **Applications**. The
  app opens a Terminal window that shows the first start's progress. If macOS blocks the first opening, allow it in
  **System Settings → Privacy & Security → Open Anyway**, as described below.

Uninstalling (Windows: **Settings → Apps → Installed apps → Einspila → Uninstall**; macOS: move the app to the
Bin) keeps your songs in the `Einspila` folder.

**Or from an archive:**

1. Download the archive for your system — **[Einspila for Windows](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-Windows.zip)** or
   **[Einspila for macOS](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-macOS.zip)** — and unpack it anywhere, for example into your user folder
   (Windows: right-click → **Extract All**).
2. Start it:
   - **Windows**: double-click `Start Windows.bat`. The first start puts an **Einspila** shortcut on the
     desktop; from then on you can start the app from it.
   - **macOS**: double-click `Start MacOS.command`. The first time macOS says *“Apple could not verify "Start MacOS.command"
     is free of malware”*. This does not mean malware was found: the app is not signed with a paid Apple developer
     certificate, and macOS shows this for every unsigned file downloaded from the internet. To allow it once:
     click **Done**, open **System Settings → Privacy & Security**, scroll down to *“Start MacOS.command was blocked”*,
     click **Open Anyway** and confirm with your password. (Before macOS 15: right-click `Start MacOS.command` →
     **Open** → **Open**.) Afterwards a double-click is enough.
3. The app opens in your browser at `http://127.0.0.1:8000`. A console window shows what it is doing;
   close that window to stop the app.

**The first start takes 5–15 minutes**: it installs Python if needed (without an administrator password) and
downloads the components (about 1.5 GB). Each separation model downloads its weights the first time it is used
(the fast one about 160 MB, the best one about 650 MB, the beat detector about 80 MB). Later starts take a few
seconds.

## Updating

**Settings → Updates → Check** shows what is new in later versions. **Update to …** downloads the newest
one and restarts the app with it; the page reloads by itself. A song being downloaded or separated goes on after the
restart (a separation starts that song over). Your songs, stems and settings stay as they are. Versions before 19.3
do not restart by themselves: close the Einspila window and start the app again.

## Where your files are

Songs, tracks, the project database and logs are kept in the `Einspila` folder in your user folder, separate
from the program. The tracks are ordinary FLAC files: `Einspila/Music/Stems/<song>/vocals.flac` and
so on, so you can use them in any other program.

Before version 32 the app was called Audio Stems and kept them in the `Audio Stems` folder; the first start of a newer
version renames that folder to `Einspila`, with everything in it.

## What it connects to

Everything runs on your computer. What you do in the app is counted only there, in `Einspila/analytics.db`;
nothing about you or your music is sent anywhere unless you press Send on a report (see [PRIVACY.md](PRIVACY.md)).
It connects only to:

- **YouTube** (youtube.com and its media servers): when you search for a song or paste a link;
- **PyPI** (pypi.org) and **python.org** or **GitHub** (uv, on macOS): on the first start, to install Python and
  the libraries;
- **Hugging Face** (huggingface.co), **GitHub** (the releases that audio-separator uses) and
  **cloud.cp.jku.at**: once, to download a separation model or the beat model the first time you use it;
- **GitHub** (api.github.com, github.com, release-assets.githubusercontent.com): to check for a new version of Einspila, and to download it
  when you choose to install it;
- **audio-stems-reports.sergey-polevich.workers.dev** (Cloudflare, EU): only when you press Send on a report — once
  after the installation, when the setup fails, or on a failed project.

## Please note

Use it only for music you have the right to download and process. The app does not bypass any access restrictions.

Einspila is a free hobby project, provided as is, without any warranty (see [LICENSE](LICENSE)). You are
responsible for what you download, separate and share.

How the two models were chosen (listening tests, methodology, a summary report): [separate-music-instruments-research](https://github.com/sergeypolevich/separate-music-instruments-research).

The code is free under the [MIT License](LICENSE). The separation models, Python packages and ffmpeg it
downloads have their own licenses, listed in
[THIRD_PARTY.md](THIRD_PARTY.md).

---

For developers: setup by hand, tests, the API and worker, backups and maintenance are described in
[app/README.md](app/README.md).
