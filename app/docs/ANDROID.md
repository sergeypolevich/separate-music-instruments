# Audio Stems for Android — requirements and plan

A separate app with its own releases (`android-vN`), in this repository. It runs entirely on the phone: no server, no
account, no internet after the model download. Agreed with the user on 2026-12-14; iOS follows the same design later.

## Functional requirements

Version 1:

1. **Own files only.** Open audio or video (the sound is taken) from the file picker or through «Share» from another
   app; the desktop formats, up to 500 MB. No YouTube or search: Google Play does not accept YouTube downloaders.
2. **Separation on the phone** into 4 stems (vocals, drums, bass, other), offline; the model is downloaded once, with
   its SHA-256 checked.
3. **Queue** of several songs with progress, a time estimate and cancel; it keeps running with the app in the
   background (a foreground service with a notification).
4. Low memory or disk space stops a job with a clear message; finished work is never lost.
5. **Projects** as on the desktop: tabs, list, rename, order, delete, size on disk.
6. **Player** as on the desktop: synchronised stems, volume, S/M, master volume, seek, waveforms, loop, speed without
   a pitch change (the app's page is a secure context, so AudioWorklet works, unlike Safari over Wi-Fi).
7. **Metronome, count-in and beat grid** when beat analysis fits on the phone (stage 3), else in version 2.
8. Playback goes on with the screen locked; headset and lock-screen controls.
9. **Share** the stems (FLAC) and «Save as FLAC» for the mix.
10. The 25 languages, both themes, no accounts, no ads.

Later: the other plugins (chords, EQ, trim, zoom, tuner) in version 2; Practice with recording in version 3;
BS-RoFormer on phones with 8 GB of memory (step 8). Not planned: YouTube, cloud, accounts, sync.

## Technical requirements

| | Target |
|---|---|
| Android | 10 (API 29) or later; 4 GB RAM or more (less: a warning) |
| Test phones | the user's POCO C81 Pro (Unisoc T7250, 4 GB, the floor); a Pixel 10a class phone is the target |
| Peak memory while separating | ≤ 1.5 GB on the floor phone |
| Separation time | ≤ 2× the song's length on the target phone; measured and shown on the floor phone |
| App size with the model | ≤ 300 MB |
| A 4-minute song on disk | ≤ 50 MB (4 FLAC stems, 16 bit, as on the desktop) |
| Playback memory | ≤ 0.6 GB for a 4-minute song |
| Heat | a job pauses when the phone reports severe thermal status, it does not crash |

## Architecture: what is shared with the desktop

```
app/web (the same page, plugins and translations)
        │ fetch('/api/v1/...')
        ▼
app/android — Kotlin
  WebView + WebViewAssetLoader (https://appassets.androidplatform.net, a secure context)
  a local API: shouldInterceptRequest answers the subset of /api/v1 the page uses
        ├── projects, queue: SQLite
        ├── storage: the app's files folder, FLAC stems
        ├── separation: ONNX Runtime, chunks of ~8 s, stems written as they come
        └── a foreground service for the queue
app/tools/android_models — Python scripts that export and verify the models (run on the desktop)
```

- **Shared as is:** the page, its plugins and the 24 translations (`app/web`); the API contract the page uses (about
  20 routes); the page's tests. The Gradle project reads `app/web` as its assets, nothing is copied.
- **Rewritten in Kotlin:** what the Python server does for the page: the page in the user's language (`i18n.page`),
  projects, queue, storage, peaks, separation. Not ported: YouTube, updates, reports, the launcher.
- **Analysis in Kotlin:** chords (`chords.py` as `api/Chords.kt`), beats (`beats.py` as `api/Beats.kt`, beat_this
  as `engine/BeatThis.kt`) and song sections (`sections.py` as `engine/AllInOne.kt`, two of the eight models), run in the background by `api/Analyses.kt`, each tested against the desktop's answers.
- **No framework:** a plain WebView whose requests the app answers itself does what Capacitor would, without Node tooling.
- **Licenses:** Demucs code is MIT; its author writes that the weights' license is not clear (MusDB holds
  research-only data; `THIRD_PARTY.md`). So the project does not redistribute them: the APK carries only the
  htdemucs network's structure (`htdemucs_graph.onnx`, 6.6 MB, made by `tools/android_models/split_weights.py`), and
  the phone fetches the author's own `955717e8.safetensors` from Hugging Face (84 MB, pinned revision and SHA-256)
  and builds the network's constants from it, as the desktop fetches its weights. A model whose weights carry a
  clear license would remove the question for the store. GPL code (Stemo, demucs-android) is not copied.
  beat_this's code and weights are MIT, so the APK carries the whole network: `beat_this.onnx` (41 MB, float16
  weights), made into `app/src/main/assets/` by `tools/android_models/export_beat_this.py` before a build (`*.onnx` is
  not in git; without it the beats fail with the desktop's message). The same holds for the Song sections models
  (MIT): `sections_4.onnx` and `sections_6.onnx` (5 MB each) are made by `tools/android_models/export_sections.py`;
  the phone runs two of the desktop's eight, the pair closest to all eight (docs/SONG_SECTIONS.md).

## Plan

| Stage | Work | Done when |
|---|---|---|
| 0. Model test (done: htdemucs, 4.7× the song's length and 0.73 GB on the POCO, stems equal Demucs) | Export Demucs (hdemucs_mmi and htdemucs/htdemucs_ft) to ONNX, check it against PyTorch on the desktop, run it in a test app on the POCO | time, peak memory and heat on the phone are known, and the stems match PyTorch |
| 1. Shell and player | The WebView app with the page; the local API for projects and stems; stems copied from the desktop | a project opens and plays on the phone, speed works |
| 2. Separation | Import, queue, progress, cancel, foreground service, memory and disk errors | a song is separated on the phone from start to end |
| 3. Beats and plugins | beat_this on the phone, metronome, grid, chords in JS, the other plugins | all desktop features but Practice |
| 4. Release | Store texts in 25 languages, PRIVACY and THIRD_PARTY, signed APK on GitHub, then Google Play | a public version |

## Everything the desktop has (agreed on 2026-12-15)

The user asked for every desktop feature on the phone, YouTube included; YouTube is taken out before the store
release. Steps, one commit each with its tests:

1. «Separate» again for a cancelled or failed project (`POST /projects/{id}/separate`). Done.
2. Two picked files with one name; a warning under 4 GB of RAM. Done.
3. The notification in the app's language with the time left; a pause on severe thermal status. Done.
4. «Save as FLAC» for the mix; «Share» for the stems. Done: two buttons by the project's size, on the phone only; the
   mix goes to Music/Audio Stems (MediaStore) under the desktop's export names.
5. Lock-screen and headset controls (a media session). Done: the page reports to the browser's Media Session and to
   the app, whose media-playback service shows it and keeps playing with the screen off.
6. YouTube search and links in Kotlin, in a module a build flag leaves out. Done: `android/youtube` (the desktop's
   rules and pytubefix's clients, with its visitorData), the download phase before any separation, 3 tries;
   `./gradlew -Pyoutube=false` builds without it.
7. Plugins: their store and routes, chords, beat_this on the phone, metronome and grid. Store, settings and
   project data done; EQ, trim, zoom and tuner offered (MainActivity.PLUGINS); the others join with their analysis.
   Chords done: chords.py ported to Kotlin (api/Chords.kt, the same answers as the desktop's on a test signal), run
   by api/Analyses.kt; on the POCO a 136 s song takes 17 s, 14 of them reading the two FLAC stems, decoded in
   parallel (Android's own FLAC decoding is about 6 of the 10 s each stem takes; a non-debuggable build is only 10% faster).
   Beats done (metronome, count-in, beat grid): the same 136 s song takes 100 s on the POCO (34 s decoding and
   resampling the source, 64 s beat_this) and 620 MB above the app's own; the desktop takes about 30 s.
8. «Improve quality» (BS-RoFormer SW) done, for phones with 8 GB or more: the page's button asks the local API, which
   answers a smaller phone at once ("This phone has 4 GB of memory; improving the quality needs 8 GB") before
   anything is queued or downloaded (checked on the POCO). Otherwise the service fetches the author's float32
   checkpoint (700 MB, SHA-256 checked) once, builds the constants into a 700 MB cache (`Weights.fromCheckpoint`), runs
   the network without weights from the assets (`bs_roformer_graph.onnx`, 3.3 MB, time attention in groups of 8
   bands) through `engine/Roformer.kt` (the desktop's windows, Tukey join and input level), and replaces the four
   stems by six. Measured on the desktop's CPU (`export_bs_roformer.py`): one 9.3 s window peaks at 4.1 GB in ONNX
   Runtime (6.2 GB without the band groups), and the Kotlin path takes 245 s for 20 s of audio; its stems match the
   exported model's. Not yet run on a phone with 8 GB: the time estimate (40 s per audio second) is a guess.
9. Reports, storage clean-up, the model choice in Settings. Storage done: files no project lists, folders without a
   project.json (untouched for a minute: an upload writes its file first), work folders, partial files and the app's
   cache are counted and cleaned on confirmation, never while a separation or an analysis runs. Reports done on the
   phone (the install question, «Send report», the desktop's cleaning of the error text, platform `android`); the
   receiver accepts `android`, deployed on 2026-12-15. The model choice needs a second model
   (step 8), so Settings shows the one.
8a. Step 8 estimate (2026-12-15), from the desktop's measurements: BS-RoFormer SW peaked at 4.4 GB for a 4.4-minute
   song and ran 8.4x the song's length on the laptop; its float32 weights alone are 0.7 GB, and the POCO has about
   1.4 GB free and runs htdemucs 5x slower than its length. Hence the 8 GB threshold of step 8.
10. Release: signing, PRIVACY, THIRD_PARTY, store texts. PRIVACY and THIRD_PARTY done (what the phone keeps, fetches
   and carries); the release build signs with the author's key from `keystore.properties` and the
   store texts in the 26 languages are written: both in `docs/ANDROID_STORE.md`. The key itself and the Play Console
   wait for the author.
11. Practice (recording a take), last: the plugin's files routes (takes in <project>/plugins/practice/, within its
   storage_mb, removed with the plugin) and the microphone (RECORD_AUDIO, asked when recording starts, then given to
   the page's getUserMedia). Checked on the POCO: takes recorded while the song plays are
   stored, and «Save» puts the mix and the raw take into Music/Audio Stems, which the plugin's message now names.
