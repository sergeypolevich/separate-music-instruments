# Audio Stems for iPhone — plan

The Android app's design (`docs/ANDROID.md`: own files, separation on the phone, every desktop feature, YouTube only
in builds that do not go to a store) for iPhone and iPad. Asked for on 2026-12-16.

## What is shared

```
app/web                      the page, plugins and translations, as they are
app/android/{engine,api,youtube}  the logic in Kotlin, the same files: the local API, projects, queue, separation,
                             weights, chords, beats, YouTube; their tests run in an iPhone simulator
app/ios/src/iosMain          the Java classes those files use (java.io, java.nio, java.net, org.json,
                             ai.onnxruntime…), written over POSIX, Foundation and ONNX Runtime's C API
app/ios/app                  Swift: the window with the page (WKWebView), files, AVFoundation, background work
```

- The Kotlin part is a framework (`Shared`, Kotlin/Native). It compiles on Windows (`compileKotlinIosArm64`,
  `compileTestKotlinIosSimulatorArm64`); linking, the tests and the app need a Mac: `.github/workflows/ios.yml`, run by a push
  to the throwaway branch `ios-check`.
- ONNX Runtime 1.32.0, as on Android: the framework in Microsoft's NuGet package, by its SHA-256.
- The desktop page already plays decoded stems on iPhones (version 18.2).

## Steps, a commit each

1. The shared logic and its tests on iOS.
2. The app: the page, the local API, opening files, decoding (AVFoundation), separation, FLAC.
3. A test in the simulator from a file to playing stems, with the real htdemucs network.
4. Sharing, export, lock-screen controls, microphone, heat, memory, work in the background, YouTube.
5. An archive to sign and install on an iPhone; speed and memory measured there.

## Differences from Android

- iOS suspends an app in the background. From iOS 26 a separation the user started goes on there
  (BGContinuedProcessingTask); before it, it waits until the app is opened again.
- AVFoundation does not open WebM, Ogg and Opus files; YouTube songs are fetched as M4A.
- An install needs signing with an Apple ID: a free one lasts 7 days, the App Store and TestFlight need the paid
  developer program.
