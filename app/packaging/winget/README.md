# winget manifests

Templates for the Windows Package Manager community repository (`microsoft/winget-pkgs`). A winget install has no
«mark of the web», so SmartScreen does not warn even while the installer is unsigned.

For a release `vN` whose `Audio-Stems-Setup.exe` is on GitHub:

1. Replace `{VERSION}` with `N` in the three files, and `{SHA256}` with the installer's hash
   (`winget hash -f Audio-Stems-Setup.exe`, or PowerShell `Get-FileHash Audio-Stems-Setup.exe`).
2. Check them: `winget validate --manifest .` and `winget install --manifest .` (Settings → **System → For
   developers**: allow local manifests with `winget settings --enable LocalManifestFiles` from an administrator shell).
3. Submit with **wingetcreate** (`winget install Microsoft.WingetCreate`): the first time `wingetcreate submit .`
   (it asks for a GitHub sign-in and opens the pull request); for later versions
   `wingetcreate update SergeyPolevich.AudioStems -v N -u <installer URL> --submit`.

The pull request's automatic checks scan the installer; a reviewer merges it, usually within a few days.
