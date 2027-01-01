# Distribution: Google Play, the App Store, a Mac app and a Windows installer

Planned on 2026-12-22. What each channel needs, who does what, and in which order. The author registers the accounts and pays; everything that can be prepared without an account is in the repository. Store requirements were checked on that day (sources at the end); check them again before each submission. The step-by-step list to tick off is `docs/PUBLISHING_CHECKLIST.md`.

## The channels

| Channel | Package | Signed by | Cost | YouTube |
|---|---|---|---|---|
| Google Play | AAB, `./gradlew :app:bundleRelease -Pyoutube=false` | the author's upload key; Google re-signs (Play App Signing) | $25 once | left out |
| App Store (iPhone, iPad) | IPA archived and uploaded by `.github/workflows/ios.yml` | Apple, in the cloud, through the author's App Store Connect API key | $99 a year | left out |
| Mac app (outside the Mac App Store) | `Einspila.dmg` with `Einspila.app`, from `release.yml` | Developer ID Application certificate, notarized by Apple | in the $99 above | kept |
| Windows installer (GitHub) | `Einspila-Setup.exe` (Inno Setup), from `release.yml` | unsigned, later SignPath Foundation (free for open source) | free | kept |
| `winget install Einspila` | the same installer, a manifest in microsoft/winget-pkgs | — | free | kept |
| Microsoft Store (later) | MSIX with the runtime inside | Microsoft signs it | free for individuals since 2025 | left out |
| GitHub zip archives | as now, `Einspila-Windows.zip`, `Einspila-macOS.zip` | — | free | kept |
| Android APK on GitHub (`android-vN`) | `assembleRelease -Pyoutube=false` | the author's key | free | left out |

Why YouTube is left out of the stores: Google Play's policy and the App Store's guidelines (5.2.3) forbid saving audio from third-party services, and YouTube's terms forbid downloading. The desktop on GitHub keeps it as now.

## Windows without a paid certificate

An unsigned installer works; Windows shows «Windows protected your PC» once, and the user clicks «More info» → «Run anyway». That is the state of the zip today. Free ways to make it go away, in order:

1. **SignPath Foundation** signs open-source projects for free: an OSI license (MIT here), a public repository, the binary built by CI from the tagged source, MFA on GitHub and SignPath, no proprietary code in the package, and a «Code signing policy» page in the repository. The certificate names «SignPath Foundation» as the publisher, and the release must say «Free code signing provided by SignPath.io, certificate by SignPath Foundation». The author applies at signpath.org; the policy page is `docs/CODE_SIGNING.md` (prepared).
2. **winget**: `winget install Einspila` downloads the installer without the browser's «mark of the web», so SmartScreen does not stop it. A pull request to microsoft/winget-pkgs per version (manifest prepared in `app/packaging/winget/`).
3. **Microsoft Store**: free registration for individuals since September 2025 (companies too since May 2026); an MSIX submitted there is signed by Microsoft. The Store forbids downloading code after installation (policy 10.2.2), so this package must carry Python and every library inside (2–3 GB with PyTorch) instead of installing them on the first start, and leave YouTube out. A separate step after the others.

Paid ways not taken: an OV/EV certificate (about $200–400 a year), Azure Artifact Signing (about $10 a month).

## Who does what

### The author (accounts, money, secrets)

1. **Google Play Console**: a personal account ($25, ID check). A personal account created after 13 November 2023 must run a **closed test with at least 12 testers opted in for 14 days in a row** before it may apply for production; an organization account (needs a free D-U-N-S number, up to 30 days) does not. Gather 12 people with Android phones and Google accounts now.
2. **Upload key**: `keytool` as in `docs/ANDROID_STORE.md`, kept outside the repository with a backup; enroll in Play App Signing (Google keeps the app signing key).
3. **Apple Developer Program** ($99 a year, as an individual: the seller name is the author's name). In App Store Connect: the app record (bundle ID `com.einspila.app`), the **trader status** for the EU (a free app without earnings can declare «not a trader»; a trader's address and phone are shown publicly in the EU), the agreements, and the **Increased Memory Limit** capability on the App ID.
4. **Certificates for CI** (GitHub → Settings → Secrets → Actions), listed in «CI secrets» below.
5. **Android developer verification**: from 2027 every certified Android phone installs only apps of verified developers, also outside Play. The Play Console account covers it; the GitHub APK must be registered there too.
6. **SignPath Foundation**: the application, once version 32's installer is on GitHub.
7. **Microsoft Partner Center**: an individual account (free), when the Store step starts.
8. Testers: the 12 Play testers (above); TestFlight testers if wanted (no minimum).

### Prepared in the repository (this plan's steps)

| Step | What | Where |
|---|---|---|
| 1 | This plan | `docs/DISTRIBUTION.md` |
| 2 | Store screenshots, the Play feature graphic and icons, made by a script from the real page with a demo song | `tools/store_assets.py` → `store/` |
| 3 | Google Play: the listing in 26 languages updated to version 31 (sets, sections, sharing), the Data safety, content rating and permissions answers, the closed-test guide, `versionCode` from the version | `docs/ANDROID_STORE.md`, `android/app/build.gradle.kts` |
| 4 | App Store: the listing in the App Store's languages, App Privacy answers, age rating, review notes, `PrivacyInfo.xcprivacy`, the store build without YouTube, an archive and TestFlight upload job that waits for the secrets | `docs/IOS_STORE.md`, `ios/`, `.github/workflows/ios.yml` |
| 5 | The Mac app: `Einspila.app` in a DMG, signed and notarized when the secrets exist, unsigned otherwise | `packaging/macos/`, `release.yml` |
| 6 | The Windows installer: Inno Setup, per user, no administrator rights, Start menu and desktop shortcuts, uninstaller that keeps the user's songs; winget manifest; SignPath policy page | `packaging/windows/`, `packaging/winget/`, `docs/CODE_SIGNING.md`, `release.yml` |
| 7 | README in three languages: download links for the installer, the DMG and the stores; PRIVACY and THIRD_PARTY checked for the stores | root |
| 8 | Microsoft Store MSIX with everything inside (after the rest) | later |

### Then, with the accounts

1. Play: upload the AAB to the closed test, invite the 12 testers, wait 14 days, apply for production; then fill the listing from `docs/ANDROID_STORE.md` and upload `store/android/`.
2. App Store: set the secrets, run the iOS workflow with **testflight** ticked (archive → TestFlight), test on the author's iPhone through TestFlight, fill the listing from `docs/IOS_STORE.md`, upload `store/ios/`, submit for review. Before that, deploy the receiver (`receiver/`, `npx wrangler deploy`): the deployed one predates the platform `ios` and refuses iPhone reports.
3. Mac: set the Developer ID secrets; the next release attaches a notarized DMG.
4. Windows: the next release attaches the installer; apply to SignPath; submit the winget manifest.

## How the desktop apps are built

Both keep the desktop as it is: the launcher installs Python and the locked libraries on the first start (with uv, 2–3 GB, a few minutes), then opens the page in the browser; updates come from GitHub Releases: since version 34 from the downloads repository `sergeypolevich/einspila` (a copy of this repository's releases, made by its workflow **Mirror releases**), before it from this repository. The code lives in a folder the user can write to, so the in-app updater keeps working:

- **Windows**: the installer copies the release's files to `%LOCALAPPDATA%\Programs\Einspila` (no administrator rights), adds «Einspila» to the Start menu (and the desktop if chosen) and an uninstaller. The shortcut runs `Start Windows.bat` in its window, which shows the first start's progress. Uninstalling removes the program and its Python environment, never `~/Einspila` (the songs, the database, the logs).
- **macOS**: `Einspila.app` carries the release's files; its small launcher copies them to `~/Library/Application Support/Einspila` when that copy is missing or older than the app, then opens `Start MacOS.command` there in Terminal (the first start's progress). The signed bundle itself never changes, so its signature stays valid; the in-app updater updates the copy.

## CI secrets

| Secret | For | How to get it |
|---|---|---|
| `MACOS_CERTIFICATE_P12`, `MACOS_CERTIFICATE_PASSWORD` | the Mac app | Developer ID Application certificate exported from Keychain as .p12, base64 |
| `APPLE_ID`, `APPLE_TEAM_ID`, `APPLE_APP_PASSWORD` | notarizing the Mac app | the Apple ID, the team ID (10 characters), an app-specific password from account.apple.com |
| `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8` | signing (in the cloud: no certificate or profile to export) and uploading the App Store build | App Store Connect → Users and Access → Integrations → App Store Connect API → Team Keys, a key with the **Admin** role; the .p8 file's text |

The Android upload key stays on the author's computer (`keystore.properties`); the AAB is built there.

## Store requirements checked on 2026-12-22

- Google Play: target API 36 (Android 16) for new apps and updates since 31 August 2026 (the app targets 36); the 12-tester closed test for new personal accounts; Data safety form; foreground service declarations; content rating questionnaire; privacy policy URL.
- App Store: built with Xcode 26 or later (since 28 April 2026); the new age rating questions (mandatory since September 2026); App Privacy details; a privacy manifest for the APIs that need a reason (UserDefaults, file timestamps, free disk space, system uptime); EU trader status; export compliance (HTTPS only: exempt, already in Info.plist).
- Android developer verification: four countries since 30 September 2026, every country in 2027.
- Windows: Microsoft Store registration free; Store-signed MSIX; SignPath Foundation's conditions.

Sources: Google Play help «App testing requirements for new personal developer accounts» (answer 14151465), «Target API level requirements» (answer 11926878); Android Developers Blog «Android developer verification: rolling out to all developers» (March 2026); Apple «Upcoming requirements» and «Updated age ratings in App Store Connect»; Windows Developer Blog «Free developer registration for individual developers on Microsoft Store» (10 September 2025); Microsoft Learn «Code signing options»; signpath.org/terms.
