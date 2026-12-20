# Third-party software and models

Audio Stems itself is MIT-licensed ([LICENSE](LICENSE)). This repository contains only its own code and one
vendored file. Everything else below is downloaded on the user's computer, from its official source, the first
time it is needed; none of it is redistributed here.

## In this repository

| Component | Author | License | File |
|---|---|---|---|
| Signalsmith Stretch Web 1.3.2 (playback speed) | Geraint Luff / Signalsmith Audio Ltd. | MIT | `app/web/vendor/signalsmith-stretch-1.3.2.mjs`, license text next to it |
| Icons in the style of Lucide (speaker, snail (made filled), sparkles, help, settings and others; drawn inline) | Lucide contributors | ISC | `app/web/app.js`, `app/web/index.html` |
| Stem icons: Piano keys (cut to four keys), Trumpet ([game-icons.net](https://game-icons.net)) | Delapouite | CC BY 3.0 | `app/web/app.js` |
| Stem icons: microphone, bass and guitar headstocks, snare drum; the speed's hare | Sergey Polevich (the author of this project) | the project's license | `app/web/app.js` |

## Models (downloaded on first use)

| Model | Used for | Author | Source | License |
|---|---|---|---|---|
| Demucs `hdemucs_mmi` | fast separation, 4 stems | Alexandre Défossez (Meta AI) | [huggingface.co/adefossez/Demucs-hdemucs_mmi](https://huggingface.co/adefossez/Demucs-hdemucs_mmi) | Demucs code: MIT; the model card names no license for the weights |
| Demucs `htdemucs_6s` | re-separating projects made before version 13 | Alexandre Défossez (Meta AI) | [huggingface.co/adefossez/HTDemucs-6s](https://huggingface.co/adefossez/HTDemucs-6s) | as above |
| Demucs `htdemucs` (the Android app, which keeps only the network's structure, `app/android/app/src/main/assets/htdemucs_graph.onnx`, and builds it with these weights on the phone) | separation on the phone, 4 stems | Alexandre Défossez (Meta AI) | [huggingface.co/adefossez/HTDemucs](https://huggingface.co/adefossez/HTDemucs), `955717e8.safetensors` at a pinned revision | as above; the author writes that the weights' license is not clear |
| BS-RoFormer SW (the Android app too, on a phone with the memory: it fetches `BS-Roformer-SW.ckpt`, SHA-256 checked, and builds the network from it) | Improve quality, 6 stems | jarredou | GitHub releases used by [audio-separator](https://github.com/nomadkaraoke/python-audio-separator) | no license published |
| beat_this `final0` | beats for the metronome | CPJKU, Johannes Kepler University Linz | [github.com/CPJKU/beat_this](https://github.com/CPJKU/beat_this), weights from cloud.cp.jku.at | MIT (code and published weights) |
| All-In-One `harmonix-fold0`…`fold7` (eight models, 11 MB in all; the network is ported into `app/audio_stems/sections.py`, the `allin1` package is not installed) | the Song sections plugin | Taejun Kim and Juhan Nam | [github.com/mir-aidj/all-in-one](https://github.com/mir-aidj/all-in-one), weights from [huggingface.co/taejunkim/allinone](https://huggingface.co/taejunkim/allinone), SHA-256 checked | MIT (code); the weights are published with it |

## In the Android app

The Android app (`app/android`, not yet released) carries in its APK, besides the page and the two files above:

| Component | Author | License | Note |
|---|---|---|---|
| ONNX Runtime for Android 1.32.0 (`com.microsoft.onnxruntime:onnxruntime-android`) | Microsoft | MIT | runs the networks |
| beat_this `final0` as ONNX (`beat_this.onnx`, float16 weights) | CPJKU, Johannes Kepler University Linz | MIT | made by `app/tools/android_models/export_beat_this.py` |
| All-In-One `harmonix-fold4` and `fold6` as ONNX (`sections_4.onnx`, `sections_6.onnx`) | Taejun Kim and Juhan Nam | MIT (code); the weights are published with it | made by `app/tools/android_models/export_sections.py` |
| the htdemucs network's structure, without weights (`htdemucs_graph.onnx`) | Alexandre Défossez (Meta AI) | MIT (code) | the phone fetches the weights, as in the table above |
| the BS-RoFormer network's structure, without weights (`bs_roformer_graph.onnx`) | Phil Wang (lucidrains, `BS-RoFormer`), as packaged by audio-separator | MIT (code) | the phone fetches the weights, as in the table above |

## In the iPhone app

The iPhone app (`app/ios`, not yet released) carries the same networks and ONNX Runtime 1.32.0 for iOS (Microsoft, MIT;
the framework in the NuGet package `Microsoft.ML.OnnxRuntime`, SHA-256 checked by `app/ios/prepare.sh`).

Some of these models were trained on MUSDB18 and other datasets whose terms allow research and non-commercial
use. Every weights file is checked against a pinned SHA-256 before it runs (`app/audio_stems/separator.py`,
`app/audio_stems/analysis.py`, `app/android/app/src/main/kotlin/audiostems/app/SeparationService.kt`).

## Python packages (installed from PyPI by the launcher)

The exact versions and hashes are in `app/requirements-windows.lock` and `app/requirements-macos.lock`. The direct
dependencies are pytubefix, demucs, audio-separator, beat-this (MIT), fastapi, uvicorn, numpy, soundfile, librosa,
onnxruntime (BSD, MIT, ISC) and imageio-ffmpeg (BSD-2-Clause). Almost all other packages are under MIT, BSD,
Apache-2.0, ISC or PSF licenses. The exceptions:

| Package | License | Note |
|---|---|---|
| diffq-fixed | CC BY-NC 4.0 | non-commercial; a dependency of demucs and audio-separator |
| lameenc | LGPL-3.0-or-later | |
| soxr | LGPL-2.1-or-later | |
| certifi, tqdm | MPL-2.0 | |
| ffmpeg 7.1 inside imageio-ffmpeg | GPL-3.0 (built with `--enable-gpl --enable-version3`) | run as a separate program |
| sphn | Apache-2.0 | license file only, no metadata |

## Installed by the launchers

- Python 3.12 from [python.org](https://www.python.org/) (Windows), PSF License.
- [uv](https://github.com/astral-sh/uv) from its GitHub releases (macOS), MIT or Apache-2.0; it installs its own
  Python build.
