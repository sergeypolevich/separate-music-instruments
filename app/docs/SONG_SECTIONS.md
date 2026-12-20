# Song sections plugin — plan

Planned on 2026-12-17; stage 0 has run and waits for the user's verdict. The plugin finds the parts of a song (Intro, Verse 1, Chorus, Verse 2, Bridge, Outro)
and shows them as coloured blocks in a row over the tracks.

## Method

Default: the **All-In-One** music structure analyzer (Taejun Kim, Juhan Nam, 2023; code and published weights MIT,
<https://github.com/mir-aidj/all-in-one>).

- It reads the spectrograms of four stems (bass, drums, other, vocals), which every project already has; in a six-stem
  project guitar, piano and other are summed.
- One model is 1.4 MB, the default ensemble is eight of them.
- It gives boundaries and labels: intro, verse, chorus, bridge, break, instrumental, solo, outro.
- Its packages `natten` (must be compiled on Windows) and `madmom` are not added. The attention and the spectrogram are
  written on torch and numpy, and compared with the original's numbers once.

Considered and not chosen:

- **SongFormer** (2025, more accurate by its paper): its MuQ encoder's weights are for non-commercial use only, and the
  download is gigabytes.
- **A self-similarity matrix alone** (repetition, harmony, timbre): finds boundaries and repeats (A B A B C) but not which
  part is the chorus. It is the fallback if All-In-One fails the first stage.

## What the user sees

- **Find sections** in the plugins' row, with progress, like **Find chords**; found once per song, kept with the project.
- A row over the tracks: one colour per type, the name in the block, repeated verses numbered.
- A click on a section jumps to its start; a double click renames it. Renames are kept with the project.
- Boundaries sit on the nearest bar when the beats are known.

Not in the first version: looping a section, moving boundaries by hand, one's own colours.

## Stages

| # | Work | Done when |
|---|---|---|
| 0 | A trial outside the app: the model on about 8 of the user's songs, a picture of the sections for each | The user listens and agrees the result is useful; time and memory measured. "Complicated" is also compared with its published sections (Harmonix Set), using the fold that was not trained on it |
| 1 | `sections` as a third background analysis beside beats and chords: model download with a checksum, API route, migration if needed | Unit tests on a fake model, one live test |
| 2 | The plugin: the row, colours in both themes, jump, rename, phone layout | Browser tests, screenshots from 320 to 1365 px |
| 3 | Android and iPhone: the model as ONNX, the same result as the desktop | Tests against the desktop's numbers, a run on the POCO |
| 4 | Texts in every language, the plugin's README, `THIRD_PARTY.md`, `PRIVACY.md` (a new download), `FUNCTIONALITY.md` | The full suite, the live tests and macOS |

Stage 0 decides: if the sections are not useful, the plugin stops there or goes on with the fallback.

## Stage 0, measured on 2026-12-17

The model ran on ten of the user's songs (their six-stem projects, desktop CPU), rewritten on plain torch and numpy.

- "Complicated", with the fold that by the training code's split had not seen it: all 11 published boundaries within
  0.5 s, 3 extra ones. The eight models together: 10 of 11, 2 extra. The recordings differ by a constant 0.28 s.
- Labels are weaker than boundaries: in "Complicated" the second pre-chorus came out as a chorus, the bridge as a chorus
  and the verse after it as a bridge. The model has no label for a pre-chorus.
- A song of 4 minutes takes 80-100 s and 1.2 GB with eight models, one of 6.5 minutes 175 s and 1.8 GB.
- One model instead of eight takes an eighth of the model's time; 87 % of its boundaries and 88 % of its labels agree
  with the eight; two models 92 % and 93 %, four 95 % and 96 %. This matters for phones (stage 3).
- Boundaries put on the nearest bar of the app's own beats: 102 of 109 were already there within a tenth of a beat, the
  other 7 moved by one or two beats, none onto another. Outside the bar grid a boundary stays where the model put it.

## Risks

- The model was trained on Western pop; Russian rock, live recordings and instrumental music may come out worse.
- It was trained on another separator's stems; ours may shift the result.
- Verse and chorus can be swapped, so renaming by hand belongs to the first version.

## Stage 3, the phones, 2026-12-20

- The rewritten network exports to ONNX with a free frame count (`torch.onnx.export(dynamo=True)`); the padding of
  the deep layers follows the length as in PyTorch. ONNX Runtime against PyTorch: largest logit difference 3e-6, for
  a song shorter and one longer than the deepest layer's window.
- A phone runs two models. Ranked on the stored outputs of the ten trial songs, folds 4 and 6 agree best with the
  eight (93 % of boundaries within 0.5 s, 96 % of the time the same label); fold 4 alone 89 % and 92 %.
- `engine/AllInOne.kt` computes the spectrogram (largest difference to numpy 1e-5) and the boundaries and labels
  (the same sections on a test signal and on made-up probabilities), tested against `export_sections.py`'s reference.
- A 4-minute song takes 24 s per model in ONNX Runtime on the desktop CPU; on a phone expect a few minutes.
