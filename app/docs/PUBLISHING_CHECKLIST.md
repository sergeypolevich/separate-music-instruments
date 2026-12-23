# Publishing checklist

Everything to tick off to publish Einspila: once before the first publication, before every release, the
publication itself per channel, and after it. The reasons and the plan are in `docs/DISTRIBUTION.md`; the store
texts in `docs/ANDROID_STORE.md` and `docs/IOS_STORE.md`. **(A)** marks the author's part (accounts, money, secrets,
devices); everything else the repository or the coding agent does.

Decided on 2026-12-22: a **personal** Play account with the 12-tester closed test; a **separate project e-mail**
as the public contact in both stores; the Mac DMG **signed** (the certificate made on the author's Intel MacBook);
the GitHub APK **without YouTube**, the same build as Play.

Decided on 2026-12-23: the stores are put off; the apps are offered directly, from a public releases repository,
and this source repository becomes private (`DEVELOPMENT_PLAN.md`, item 54). The Play and App Store steps stay
here for when the stores come back.

Which account is which: the **project Google account** (`sergey.interface@gmail.com`) owns Play Console and the
Android Developer Console; a **project Apple ID** owns the Apple Developer membership; the contact shown to users
is the alias `sergey.interface+einspila@gmail.com` (the same mailbox). The personal e-mail is never entered in
any of them. A fee is paid from any card of yours, entered inside the project account; the card is never shown.

## 1. Once, before the first publication

### Accounts
- [X] (A) A project e-mail (for example a new Gmail address) used as the public contact in Play, App Store Connect (App Review contact), SignPath and winget.
- [X] (A) GitHub: two-factor authentication on (SignPath requires it): **made for personal account**
- [ ] (A) Project Google account: two-step verification on, a recovery phone, backup codes saved offline.

#### Google Play Console (only when Play comes back; $25 once)
- [ ] (A) A separate browser profile signed in **only** as the project Google account (so nothing is created under
      the personal one).
- [ ] (A) play.google.com/console/signup → «Yourself» (this is what «personal account» means: the account type for
      a private person, not your personal Gmail; the other type, «An organization», needs a registered company).
- [ ] (A) Developer name, shown publicly: «Sergey Polevich» (or a project name).
- [ ] (A) Payments profile: **create new**, type **Individual**, legal name and home address exactly as on the ID
      document (Google sees them; the store page does not show them while the app earns nothing).
- [ ] (A) Contact name, e-mail and phone for Google only; confirm the codes Google sends to them.
- [ ] (A) Developer e-mail shown on the store page: `sergey.interface+einspila@gmail.com`.
- [ ] (A) The questions about you and your plans (no earnings, no ads).
- [ ] (A) Pay $25 with a card.
- [ ] (A) Identity check: upload the passport or the eAT; wait for Google's e-mail (a few days).
- [ ] (A) Device check: install the **Google Play Console** app on the Android phone and sign in with the project
      account.
- [ ] (A) **Settings → Developer account → Account details**: the **trader status** «not a trader» (EU Digital
      Services Act; a trader's address and phone are shown in the EU).
- [ ] (A) Same page: copy the **developer account ID** (a long number) into your password manager; Google support
      and the Android developer verification ask for it.

#### Android Developer Console (apps installed outside Google Play)
- [ ] (A) When Google opens it for your country: sign up with the **project** Google account, account type for a
      private person; pay the fee if the console asks for one.
- [ ] (A) Identity check with the passport or the eAT.
- [ ] (A) Register the package name `com.einspila.app` and prove you hold its signing key (the Android upload key
      below must exist first); the console says how.
- [ ] (A) If Play Console exists by then, it already covers this: link the same account instead.

#### Apple Developer Program ($99 a year, 99 € in Germany)
- [ ] (A) account.apple.com → **Create Your Apple ID** with the project e-mail; two-factor authentication with your
      phone number. This is a new Apple ID, not the one on your iPhone.
- [ ] (A) Install the **Apple Developer** app on the iPhone or the Mac and sign in there with the new Apple ID (it
      does not touch the iCloud account on the device).
- [ ] (A) In the app: **Enroll Now** → **Individual / Sole Proprietor**; legal name and home address as on the ID
      document (Apple sees them; the public «seller» is only your name).
- [ ] (A) Identity check in the app: a photo of the passport or the eAT.
- [ ] (A) Pay with a card in the app; automatic renewal on.
- [ ] (A) Wait for the «Welcome to the Apple Developer Program» e-mail (up to 2 days).
- [ ] (A) developer.apple.com/account → **Membership details**: copy the **Team ID** (10 characters); it becomes the
      secret `APPLE_TEAM_ID` below.
- [ ] (A) App Store Connect → **Business**: the Free Apps agreement shows **Active** (the paid one is not needed).
- [ ] (A) Only for the App Store: **Business → Digital Services Act** → «not a trader».
- [ ] (A) SignPath Foundation: apply at signpath.org once a release has `Einspila-Setup.exe`. Not possible once the
      source repository is private (SignPath signs only open-source projects).
- [ ] (A) Microsoft Partner Center: later, when the Microsoft Store package exists (section 5).

### Keys and secrets
- [ ] (A) Android upload key: `keytool` as in `docs/ANDROID_STORE.md` → «Release build», then `app/android/keystore.properties`. Keep the `.jks` and its passwords in two places outside the repository (a password manager and an offline copy).
- [ ] (A) Apple API key: App Store Connect → **Users and Access → Integrations → App Store Connect API → Team Keys → Generate API Key**, role **Admin**; download the `.p8` once; note the Key ID and the Issuer ID.
- [ ] (A) GitHub → the repository → **Settings → Secrets and variables → Actions → New repository secret**: `APPLE_TEAM_ID`, `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8`.
- [ ] (A) Mac app signing, on the MacBook (Intel is fine; any macOS that runs Keychain Access):
  1. **Keychain Access → Keychain Access menu → Certificate Assistant → Request a Certificate From a Certificate Authority**: your Apple ID e-mail, your name, **Saved to disk** → `CertificateSigningRequest.certSigningRequest`.
  2. developer.apple.com → **Certificates, Identifiers & Profiles → Certificates → +** → **Developer ID Application** → upload the request → download `developerID_application.cer` and double-click it (it joins the login keychain next to its private key).
  3. Keychain Access → **My Certificates** → «Developer ID Application: …» → right-click → **Export** → `.p12` with a new password. Back it up outside the repository.
  4. Terminal: `base64 -i Certificates.p12 | pbcopy` → secret `MACOS_CERTIFICATE_P12`; the password → `MACOS_CERTIFICATE_PASSWORD`.
  5. account.apple.com → **Sign-In and Security → App-Specific Passwords → +** → secret `APPLE_APP_PASSWORD`; your Apple ID → `APPLE_ID`. (`APPLE_TEAM_ID` is set above.)
  6. The next release's DMG is signed and notarized; open it on the MacBook: no «Open Anyway» should appear.

### App records
- [ ] (A) Apple: developer.apple.com → **Certificates, Identifiers & Profiles → Identifiers → +** → App IDs →
      `com.einspila.app`, capability **Increased Memory Limit** ticked.
- [ ] (A) App Store Connect → **Apps → + → New App**: iOS, «Einspila» (if taken: «Einspila: Practice»),
      English (U.S.), that bundle ID, SKU `audiostems`.
- [ ] (A) Play Console → **Create app**: «Einspila», English (United States), App, Free; accept the declarations.
- [ ] (A) Play Console → **Setup → App integrity**: Play App Signing on (the default for new apps).

### People
- [ ] (A) 12 or more Play testers (15–20 to be safe) with Google accounts on Android phones; their e-mails in a
      list or a Google Group.
- [ ] (A) An iPhone (and, if possible, an iPad) with the TestFlight app for the first store build.

### Repository, once
- [x] Store texts, answers, screenshots, feature graphic, icon (`docs/ANDROID_STORE.md`, `docs/IOS_STORE.md`,
      `store/`).
- [x] The store builds without YouTube (`-Pyoutube=false`), the privacy manifest, the TestFlight job.
- [x] Windows installer, Mac DMG, winget templates, code signing policy page.
- [ ] Deploy the report receiver (`app/receiver`, `npx wrangler deploy`): the deployed one refuses the platform
      `ios`. (A) gives the Cloudflare login.
- [ ] A real check of the Android store build on the POCO and of the iPhone app (TestFlight) before any submission.

## 2. Before every release

### The version
- [ ] Every change of the version merged; the full test suite, the live end-to-end test and macOS CI green.
- [ ] `app/VERSION` raised to the next whole number (it is also the Android `versionCode` and the iOS version:
      a store refuses a number it has seen).
- [ ] `DEVELOPMENT_STATUS.md` updated; GitHub release notes written (English plus the translations, Ukrainian
      always).
- [ ] (A) The author checks the version on the computer and on the phones, then says «yes» to push `main`.

### Store materials, when the app changed
- [ ] Store descriptions: new features in `docs/ANDROID_STORE.md` (26 languages) and `docs/IOS_STORE.md`
      (18 languages); limits 80 / 4000 (Play), 30 / 100 / 170 / 4000 (App Store).
- [ ] Screenshots again if the page looks different: `.venv\Scripts\python.exe -m tools.store_assets` from `app/`.
- [ ] Privacy: if what the app sends or collects changed, update `PRIVACY.md`, the Play **Data safety** form,
      App Store **App Privacy** and `PrivacyInfo.xcprivacy` together.
- [ ] New permissions, background modes or foreground services: their declarations in both stores.

### Builds
- [ ] Desktop: comes from the release (`release.yml`): two zips, `Einspila.dmg`, `Einspila-Setup.exe`.
- [ ] Android: on the author's computer, `beat_this.onnx` and the sections models exported into the assets, then
      `./gradlew :app:bundleRelease -Pyoutube=false` → `app-release.aab`; the APK for GitHub with
      `assembleRelease -Pyoutube=false`.
- [ ] iOS: GitHub → **Actions → iOS → Run workflow**, branch `main`, **testflight** ticked.

## 3. The publication, per channel

### GitHub release (desktop)
- [ ] `gh release create vN --target main --title "Version N"` with the notes; `release.yml` attaches the files.
- [ ] Check the release: four files present; download the installer and the DMG from the README links once.
- [ ] From the first release with a SignPath-signed installer: the line «Free code signing provided by SignPath.io,
      certificate by SignPath Foundation» in the notes.

### winget
- [ ] Fill and validate the manifests (`app/packaging/winget/README.md`); first time `wingetcreate submit`, then
      `wingetcreate update … --submit` for each version; watch the pull request until it is merged.

### Google Play, the first time
- [ ] Play Console → **Policy and programs → App content**: privacy policy URL, ads (none), app access (no login),
      content rating questionnaire, target audience (13+), Data safety, foreground services, news app (no),
      government app (no), financial features (none), health (none) — answers in `docs/ANDROID_STORE.md`.
- [ ] **Grow users → Store presence → Main store listing**: short and full description in English; then
      **Manage translations → Add your own translation text** for the other 25 languages; icon
      `store/android/icon-512.png`, feature graphic, phone screenshots `store/android/`; category Music & Audio;
      contact e-mail.
- [ ] **Test and release → Testing → Closed testing → Create track**: upload the AAB, release notes, countries
      (all), testers (the list), **Review release → Start rollout**; send the opt-in link to the testers.
- [ ] Wait until 12 or more testers have stayed opted in for 14 days in a row (the Dashboard counts them).
- [ ] **Dashboard → Apply for production**: the questions about the test; wait for Google's answer (about 7 days).
- [ ] **Test and release → Production → Create new release**: the same or a newer AAB, notes, countries →
      **Start rollout** (a staged rollout of 20 % first is possible); review takes from hours to several days.

### Google Play, later versions
- [ ] Production → **Create new release** → upload the AAB → notes in the languages → **Start rollout**.

### App Store, the first time
- [ ] Wait for the build in **TestFlight** (15–30 minutes after the job); answer export compliance if asked (no).
- [ ] TestFlight → **Internal Testing** → add yourself → install with the TestFlight app; check a separation, the
      lock screen, Practice with the microphone, Share, the queue in the background.
- [ ] App Store Connect → the app → **App Information**: category Music / Education, content rights, age rating
      questionnaire (all «No» → 4+).
- [ ] **App Privacy**: as in `docs/IOS_STORE.md`; privacy policy URL; **Publish**.
- [ ] **Pricing and Availability**: Free; all countries except China mainland.
- [ ] The version page (**iOS App → 1.0 Prepare for Submission**, the version is the app's number): for each of the
      18 languages subtitle, promotional text, description, keywords; support and marketing URLs; screenshots
      `store/iphone/` (6.9″) and `store/ipad/` (13″); the build; copyright; App Review contact (name, phone, e-mail),
      notes and an attached short audio file; **Manually release this version**.
- [ ] **Add for Review → Submit to App Review**; answer questions in **App Review** messages (usually 1–2 days).
- [ ] After approval: **Release This Version**.

### App Store, later versions
- [ ] **+ Version**, What's New in the languages, the new build, **Submit to App Review**, then release.

### Android APK on GitHub
- [ ] A release `android-vN` with `app-release.apk`: the Play build (`-Pyoutube=false`), signed with the same key;
      in 2027 the app must also be registered for Android developer verification (the Play account covers it).

## 4. After the publication
- [ ] README: the Google Play and App Store links (and the store badges) in the three languages.
- [ ] Watch the reports the receiver gets, Play **Android vitals**, App Store **Crashes** in Xcode Organizer, and the
      reviews in both stores; answer the reviews.
- [ ] Every year: renew the Apple membership; Play's target API rule (each August a newer Android); Apple's minimum
      Xcode (each spring); keep the Play account active (a release or a login at least once a year).

## 5. Later
- [ ] Microsoft Store: an MSIX with Python and the libraries inside, without YouTube; Partner Center account.
- [ ] The Mac App Store is not planned: it forbids installing Python and libraries after installation.
