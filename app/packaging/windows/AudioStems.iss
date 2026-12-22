; The Windows installer (Inno Setup 6), built by .github/workflows/release.yml:
;   iscc /DSource=<the release's files> /DAppVersion=<app/VERSION> /O<out> AudioStems.iss
; Installs for the current user only (no administrator rights) into a folder the user can write to, so the in-app
; updater keeps working. The first start installs Python and the libraries, as the zip does. Uninstalling removes
; the program and its Python environment, never ~/Audio Stems (the songs, the database, the logs).

#ifndef Source
  #error Pass /DSource=<folder with the release's files>
#endif
#ifndef AppVersion
  #define AppVersion "0"
#endif

[Setup]
; The AppId stays the same for every version: it is how Windows knows an installed Audio Stems.
AppId={{A587B579-9867-45E3-9C5C-445C2B4D7847}
AppName=Audio Stems
AppVersion={#AppVersion}
AppVerName=Audio Stems {#AppVersion}
AppPublisher=Sergey Polevich
AppPublisherURL=https://github.com/sergeypolevich/separate-music-instruments
AppSupportURL=https://github.com/sergeypolevich/separate-music-instruments/issues
AppUpdatesURL=https://github.com/sergeypolevich/separate-music-instruments/releases
DefaultDirName={localappdata}\Programs\Audio Stems
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputBaseFilename=Audio-Stems-Setup
SetupIconFile={#Source}\app\icons\icon.ico
UninstallDisplayIcon={app}\app\icons\icon.ico
UninstallDisplayName=Audio Stems
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ShowLanguageDialog=auto
CloseApplications=no

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "bg"; MessagesFile: "compiler:Languages\Bulgarian.isl"
Name: "ca"; MessagesFile: "compiler:Languages\Catalan.isl"
Name: "cs"; MessagesFile: "compiler:Languages\Czech.isl"
Name: "da"; MessagesFile: "compiler:Languages\Danish.isl"
Name: "de"; MessagesFile: "compiler:Languages\German.isl"
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"
Name: "he"; MessagesFile: "compiler:Languages\Hebrew.isl"
Name: "nb"; MessagesFile: "compiler:Languages\Norwegian.isl"
Name: "nl"; MessagesFile: "compiler:Languages\Dutch.isl"
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "sk"; MessagesFile: "compiler:Languages\Slovak.isl"
Name: "sl"; MessagesFile: "compiler:Languages\Slovenian.isl"
Name: "uk"; MessagesFile: "compiler:Languages\Ukrainian.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#Source}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{autoprograms}\Audio Stems"; Filename: "{app}\Start Windows.bat"; WorkingDir: "{app}"; IconFilename: "{app}\app\icons\icon.ico"
Name: "{autodesktop}\Audio Stems"; Filename: "{app}\Start Windows.bat"; WorkingDir: "{app}"; IconFilename: "{app}\app\icons\icon.ico"; Tasks: desktopicon

[Run]
Filename: "{app}\Start Windows.bat"; WorkingDir: "{app}"; Description: "{cm:LaunchProgram,Audio Stems}"; Flags: postinstall nowait skipifsilent shellexec

[UninstallDelete]
; The Python environment and anything the updater wrote; the user's songs live in ~/Audio Stems, not here.
Type: filesandordirs; Name: "{app}"
