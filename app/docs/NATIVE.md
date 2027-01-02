# Native apps — plan, decisions and assumptions

Asked for on 2027-01-01: replace the page (a browser tab on computers, a WebView on phones) with native apps for Windows, macOS, Android, iPhone and iPad that use less memory and CPU and respond faster; add an account that keeps settings, progress and projects (as their sources, never the stems); add project files. The page is removed only after the native apps are compared with it (the interface side by side and measured resources) and the user accepts the comparison.

## Why native, and what it changes

| What | The page now | Native | Expected |
|---|---|---|---|
| Memory while playing | on the desktop at 100 % the stems stream through `<audio>` elements; at other speeds and always on Apple devices every stem is decoded to float32 in memory: a 4-minute song with six stems is about 510 MB of audio, plus the stretch buffers | FLAC streamed from disk through small ring buffers | 30–60 MB of audio |
| CPU at another speed | Signalsmith Stretch in JS/WASM, one node per stem | the same Signalsmith Stretch in C++ with SIMD | 2–4× less, to be measured |
| Audio latency (practice) | Web Audio, 40–100+ ms depending on the browser | AAudio, CoreAudio, WASAPI in low-latency mode | 10–25 ms |
| Desktop install | Python and its libraries, 2–3 GB, downloaded in a terminal window on the first start | one app of about 150–250 MB; the models are downloaded as now | much faster, no Python |
| Start | launcher, Python API and worker, browser: 5–15 s | 1–3 s | faster |
| Separation on a computer | PyTorch (on the author's PC: CPU, Intel UHD) | ONNX Runtime (CPU; OpenVINO on Intel, CoreML on a Mac where faster) | to be measured; must not be slower |
| Separation on phones | ONNX Runtime already | the same | unchanged |

Separation quality does not change: the same models and settings, the stems compared with PyTorch's within a tolerance, as for Android.

## Stack

Kotlin Multiplatform and Compose Multiplatform: one interface for all five forms over the Kotlin core the phones already use (`android/{engine,api,youtube}`: separation, queue, chords, beats, sections, YouTube). Audio in one C++ core shared by all platforms (miniaudio for output and input, dr_flac, Signalsmith Stretch's C++ original), called through JNI and cinterop. ONNX Runtime everywhere. All libraries MIT, BSD, ISC or public domain (no GPL: Rubber Band is left out).

```
shared/   Kotlin: projects, queue, separation, chords, beats, YouTube, i18n, account, sync (android, ios, jvm targets)
audio/    C++: output and input, FLAC, stretch, mixer, metronome, count-in, takes, latency
ui/       Compose Multiplatform: screens, the built-in modules (former plugins), phone / tablet / window layouts
apps/     thin shells: Android, iOS (iPhone and iPad), desktop (Windows, macOS)
```

The risk is the JVM under Compose Desktop (150–250 MB by itself): version 35 is a prototype measured against the page before the real work; if it is not better, the desktop stack changes (the fallback: SwiftUI on Apple, Compose elsewhere) before anything else is built.

## Versions

| Version | What | Done when |
|---|---|---|
| 34 | a measurement tool (`tools/measure`) and the page's numbers («before») on Windows (this PC), macOS (CI runner), Android (CI emulator), iPhone and iPad (CI simulators) | the table in `DEVELOPMENT_STATUS.md` |
| 35 | prototype, not released: a Compose Desktop window playing six stems through the C++ core with a speed change, separation through ONNX Runtime on the CPU; the same core on Android | **go / no-go**: memory, CPU and latency better than the page, separation not slower than PyTorch, stems equal within the tolerance |
| 36 | the core: `android/{engine,api,youtube}` into one KMP module with a JVM target; the Python behaviour tests (two phases, retries, naming, reuse) ported to Kotlin | Kotlin tests green on every target; the page unchanged |
| 37 | the C++ audio core complete: mixer, stretch, metronome, count-in, loops, takes, latency | identical output at 100 %, within a tolerance when stretched |
| 38–40 | the Compose interface: projects, adding (file, link, search), queue, mixer with waveforms, the modules (Practice first), Settings, the store, updates, reports, 25 languages from the same JSON | every item of `docs/FUNCTIONALITY.md`; screenshot tests; native betas in `einspila` from 38 |
| 41 | computers: installers with their runtime, updates from `einspila`, `.einspila` opens the app, the Python-era data read in place | install and work on the author's PC without Python |
| 42 | iPad layouts (Split View, Stage Manager, keyboard, pointer, drag and drop) and iPhone | checks in the iPad and iPhone simulators |
| 43 | project files | a project moves between a PC, a Mac and a phone |
| 44 | the account | two devices share settings, progress and project sources |
| 45 | the comparison: measurements before and after on every platform and screenshots side by side | every number no worse, memory, latency and start better; the user's yes |
| 46 | the page removed: `app/web`, the Python API and worker, the launchers; `AGENTS.md`, READMEs, `THIRD_PARTY.md` updated | only after the yes in 45 |

## Project files

The music stays where it is now: the source audio in `~/Einspila/Music/`, the stems in `Music/Stems/<title>/` (`<title> (<model>)/` for other models), the takes in `Music/Plugins/practice/<project>/`, exports in `Music/Exports/`. The project file goes in a new folder, `~/Einspila/Projects/<title>.einspila`: JSON with a format version — the source (a YouTube link or the user's file with its size and SHA-256), the model, the mixer, loops, marks, sections, chords, practice progress, and the relative paths of its audio, stems and takes under `Music/`. Opening the file opens the project; a missing stems folder shows the project with «Separate again». The `audiostems-set` format stays readable.

## Account

Optional: the app works fully without it. Settings (last change wins per setting), practice progress (an event log merged without loss) and projects as sources (a YouTube link, or a file's name, size, length and SHA-256; never audio) are kept on the author's Cloudflare Worker with D1 in the EU, **end-to-end encrypted**: the server stores only encrypted blobs and can read none of them.

- No domain yet, so no e-mail can be sent: sign-in with an e-mail address (as the login name, not verified) and a password, and a recovery code shown once at registration. A domain later adds e-mail codes without changing the encryption.
- Keys: the password is stretched on the device (Argon2id) into a sign-in key (sent; the server keeps only its hash) and an encryption key (never leaves the device). A random data key encrypts the data (XChaCha20-Poly1305); it is stored on the server wrapped twice, by the encryption key and by the recovery code. A new password rewraps the data key; a lost password and a lost recovery code mean the data is gone, and the app says so at registration.
- Account deletion and a full export in the app (Apple 5.1.1(v), GDPR); `PRIVACY.md` updated in the same version.
- No Sign in with Apple or Google (Apple's needs the paid program, and offering Google's requires Apple's).

## Measurements

The same project (one 4-minute six-stem song) and steps everywhere (tools/measure: open, 15 s idle, 60 s at 100 %, 75 %, 60 s, 30 s paused), sound muted. Memory: Windows private bytes, Mac and simulators USS (RSS where it cannot be read), Android PSS; CPU: 100 % is one core. Page numbers are the «before»; the native prototype (app/native) is one run on the same Windows PC.

| | Windows page (3 runs) | Windows native prototype | macOS page, CI (3 runs, RSS) | Android page, emulator | iPhone SE 3 page, simulator | iPad 10 page, simulator |
|---|---|---|---|---|---|---|
| Start to ready | 28–29.5 s | 3.4–5.2 s | 3.5–14.8 s | 8.4 s | 5.9 s | 4.9 s |
| Idle | 1020 MB, 20–23 % | 237 MB, 1 % | 906–1016 MB, 17–25 % | 179 MB, 33 % | 446 MB, 24 % | 918 MB, 81 % |
| Playing at 100 % | 1145 MB, 11–13 % | 245 MB, 12 % | 1051–1207 MB, 31–45 % | 216 MB, 11 % | 516 MB, 74 % | 675 MB, 134 % |
| Switch to 75 % | about 90 s | 0.03 s | 90–97 s | 4.9 s | 0.3 s | 0.2 s |
| Playing at 75 % | 2150 MB, 34–38 % | 246 MB, 6 % | 1301–1901 MB, 56–61 % | 1134 MB, 26 % | 547 MB, 103 % | 626 MB, 113 % |
| Paused | 1865 MB, 8–9 % | 244 MB, 0 % | 1159–1835 MB | 828 MB, 5 % | 352 MB, 37 % | 392 MB, 5 % |
| Output latency | 48 ms (+11 base) | 30 ms | 16 ms (+5 base) | 144 ms (+99 base) | — | — |

The native prototype on the macOS CI runner (3 runs, RSS): start to ready 1.8–5.1 s, idle 209–211 MB and 2 %, playing at 100 % 219–222 MB and 8–9 %, switch to 75 % 0.04–0.14 s, at 75 % 222–237 MB and 5–6 %, paused 190–232 MB and 1 %, output latency 30 ms. On the Android emulator (one run, PSS): start to ready 2.1 s, 78–81 MB in every phase, switch to 75 % 0.1 s, output latency 90 ms, but 90–94 % CPU while playing (the page: 12 % and 29 %), which is looked into. Its 90–95 % CPU while playing was the RenderThread on the emulator's software GPU redrawing every playhead poll; with playheads redrawn only when they move a whole pixel and the release build measured (as users get it; the debug build runs Compose unoptimized), 2027-01-02: start to ready 1.6 s, idle 75 MB and 1 %, at 100 % 71 MB and 17 %, switch to 75 % 0.02 s, at 75 % 72 MB and 13 %, paused 70 MB and 1 % (the page in the same run: 170 MB and 29 % idle, 218 MB and 11 % at 100 %, 6.7 s to switch, 1127 MB and 25 % at 75 %, 829 MB and 8 % paused).

Separation on the Windows PC (Intel, 4 threads, CPU), 20 s of audio: PyTorch htdemucs 27.0 s (peak 1136 MB), PyTorch hdemucs_mmi with shifts 2 (the desktop's default) 20.3 s (peak 1790 MB), the phones' ONNX htdemucs on the JVM 33.3 s with ONNX Runtime 1.18 and 33.8 s with 1.32 (its phone options; ONNX Runtime's defaults: 36.7 s on 4 threads, 53.5 s on 8). Its stems match PyTorch's within 2e-3 (engine's SeparatorTest). hdemucs_mmi's network alone (STFT outside, as for htdemucs; LocalState's boolean `torch.eye` made from a float one, as ONNX Runtime has no boolean EyeLike), one 40 s chunk: PyTorch 26.9 s, ONNX Runtime 1.31 30.7 s with the phone options and 31.7 s with its defaults, outputs equal within 2.3e-4.

## Decisions (the user, 2027-01-01)

1. Domain for e-mail sign-in: not now.
2. Account data: on Cloudflare, encrypted.
3. Music files stay where they are; the project file goes in a new folder.
4. Plugins become built-in modules switched on in the store (Apple forbids downloading code).
5. Apple platforms are measured in simulators.
6. The interface first keeps today's look, adapted to windows, phones and tablets; a new design after the comparison.

## Assumptions

Questions that came up after the start, answered by the agent as agreed, newest last.

- 2027-01-02: «Encrypted» means end-to-end, not only at rest: at rest D1 is encrypted anyway, so the answer adds something only if the server cannot read the data.
- 2027-01-02: Without a domain the login name is an e-mail address kept for a later e-mail sign-in; it is not verified, and the server stores it only as a salted hash so a database leak does not list addresses.
- 2027-01-02: Minimum systems: Windows 10/11 x64 (ARM64 later), macOS 13 or later on Apple Silicon and Intel, Android 10 or later, iOS and iPadOS 16 or later.
- 2027-01-02: YouTube stays in the GitHub builds and out of store builds, as now.
- 2027-01-02: No signing for Apple and Windows yet: the same limits as the current builds.
- 2027-01-02: Android is measured in a CI emulator, not on the POCO, until the POCO allows installs again; numbers from an emulator are compared only with numbers from the same emulator.
- 2027-01-02: Latency is compared by what each audio stack reports (output and input latency) plus the practice tuner's measured offset; a hardware loopback is not available.
- 2027-01-02: Signalsmith Stretch 1.4.0 (with signalsmith-linear 0.6.4), not 1.3.x: 1.3.0 does not compile with MSVC (C2397, a narrowing `size_t = -1`).
- 2027-01-02: The desktop's default model, hdemucs_mmi, has no ONNX export yet (the phones run htdemucs); version 36 exports it and checks its stems against PyTorch's before the Python worker goes.
- 2027-01-02: The prototype moves the playhead 30 times a second and redraws only when it moves 1/4096 of the song (finer than a 4K screen's pixel); redrawing every frame cost 26 % CPU instead of 12 %.
- 2027-01-02: The JVM keeps its default collector (G1): `-XX:+UseSerialGC -Xmx512m` raised the prototype's private memory from about 245 to 430 MB.
- 2027-01-02: Android's WebView is driven through raw DevTools (tools/measure/android.py, CdpPage): Playwright's connect_over_cdp refuses a WebView.
- 2027-01-02: The desktop keeps PyTorch for separation, in a process started for a job and closed after it, until an ONNX export is at least as fast: ONNX Runtime ran htdemucs 25 % and hdemucs_mmi 14 % slower than PyTorch on this PC. Idle memory is what the user sees most, and a closed process holds none.
- 2027-01-02: Compose Multiplatform 1.9.3, not 1.13: 1.13's Android libraries need Android Gradle plugin 9.1 and compileSdk 37, and AGP 9 no longer builds a Kotlin Multiplatform module as an Android app; the phones' build stays on AGP 8.13 until that move is made for both.
- 2027-01-02: app/native is one Kotlin Multiplatform module: the interface in `src/ui` and the phones' Kotlin core, read by the desktop and Android (through the `jniMain` source set, with the JNI binding) and by iOS (`iosMain`, with app/ios's stand-ins for java.* and the audio core through cinterop), a small entry point for each; iPhone and iPad run it in an Xcode app, app/native/ios. The preview installs as com.einspila.preview next to the current app; the finished Android app keeps com.einspila.app and its key so it updates the installed one.
- 2027-01-02: The desktop's backend moves into the app in Kotlin (LocalApi's JSON API over the desktop's own layout, `~/Einspila/Music` and `audio_stems.db`) instead of the native window talking to the Python API: importing the Python API alone takes 277 MB and the worker 261 MB before torch, so a Python backend would eat the native window's gain. Only separation stays in Python (PyTorch), in a process started for a job; the Python runtime stays in the desktop install for it.
- 2027-01-02: The desktop's queue is the phones' Worker (downloads first, then one separation at a time, cancel, recovery) with one hook: `external` separates in `python -m audio_stems.separator`-style calls (`separator.main`: «progress» lines, then the stems and the input level as JSON), and storage divides that level back out as `storage.save_stems` does. Cancelling kills the process and its Demucs child. Until the desktop store reads `~/Einspila` (version 36) the native window runs over a phones'-layout folder (`--home`).
- 2027-01-02: The Android emulator's 95 % CPU while playing was its RenderThread on the software GPU (169 % system time), not the audio: the playheads now redraw only when they move a whole pixel. A new package on the user's phone needs a tap on the phone (MIUI's «Install via USB»), so phone numbers wait for the user.
