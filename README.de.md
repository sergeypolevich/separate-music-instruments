# Einspila

[English](README.md) · [Русский](README.ru.md) · **Deutsch**

Ein kostenloses Übungswerkzeug für Musiker, ohne Werbung: Nehmen Sie einen Song, den Sie lieben, schalten Sie
Ihr Instrument stumm und feilen Sie mit dem Rest der Band an Ihrem Part — langsamer, im Loop, mit Metronom und
Einzähler. Einspila zerlegt den Song direkt auf Ihrem Computer in Spuren. Öffnen Sie Ihre eigene Audiodatei
oder ziehen Sie sie ins Fenster; einen Song können Sie auch auf YouTube finden.

## Was es kann

- **Öffnet Ihre eigene Audiodatei** — MP3, WAV, FLAC, M4A, OGG und andere — per Knopf oder durch Ziehen ins
  Fenster. Einen Song können Sie auch auf YouTube über den Namen finden oder einen YouTube-Link einfügen.
- **Trennt ihn in Spuren.** Das schnelle Modell liefert vier (Gesang, Schlagzeug, Bass und alles Übrige) in etwa
  einer Minute pro Minute Musik; „Qualität verbessern“ trennt einen Song mit einem deutlich besseren, aber
  langsameren Modell noch einmal in sechs Spuren: Gesang, Schlagzeug, Bass, Gitarre, Klavier und alles Übrige.
- **Spielt alle Spuren synchron**, jede mit Lautstärkeregler, Solo und Mute, und mit einer Wellenform, in die
  Sie zum Springen klicken.
- **Zum Üben**:
  - ein Metronom auf den Schlägen des Songs selbst;
  - ein Einzähler über vier Schläge vor dem Start;
  - Tempo von 25 % bis 150 % ohne Änderung der Tonhöhe;
  - die Stille am Anfang wird übersprungen.
- **Bewahrt Ihre Projekte auf**: Songs und Spuren bleiben auf der Festplatte; die Einstellungen zeigen, wie viel
  Platz sie belegen, und haben Knöpfe, um ihn freizugeben.
- **Plugins** aus dem eigenen Store der App, wenn Sie mehr brauchen: Zoom der Wellenformen mit dem Mausrad, ein
  Taktraster, Anfang oder Ende abschneiden, ein Equalizer für jede Spur und die Akkorde des Songs. Sie ändern nur,
  was Sie sehen und hören, nie Ihre Dateien.

Alles läuft auf Ihrem Computer; Ihre Musik verlässt ihn nicht. Die Oberfläche gibt es auf Englisch und in 19 weiteren Sprachen, darunter Deutsch; die Sprache wählen Sie unter Einstellungen → Darstellung → Sprache.

## Voraussetzungen

- **Windows** 10 oder 11 (64 Bit) oder **macOS** auf Apple Silicon (M1 oder neuer) mit Chrome oder Safari 16.4+.
  Macs mit Intel-Prozessor werden noch nicht unterstützt. Smartphones und Tablets werden nicht unterstützt.
- Etwa 3 GB freier Speicher für das Programm und seine Modelle, dazu etwa 20 MB pro Minute Musik.
- Internet für den ersten Start und zum Herunterladen von Songs.

## Herunterladen und starten

**Mit einem Installationsprogramm** (ab Version 32):
- **Windows**: **[Einspila-Setup.exe](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-Setup.exe)** installiert nur für Ihren Benutzer, ohne
  Administratorkennwort, und fügt **Einspila** dem Startmenü hinzu. Es ist noch nicht signiert, daher meldet
  Windows eventuell *„Der Computer wurde durch Windows geschützt“*: **Weitere Informationen → Trotzdem ausführen**.
  Oder im Terminal: `winget install SergeyPolevich.Einspila` (sobald das Paket veröffentlicht ist), ohne Warnung.
- **macOS**: **[Einspila.dmg](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila.dmg)** öffnen und **Einspila** nach **Programme** ziehen. Die App
  öffnet ein Terminal-Fenster, das den Fortschritt des ersten Starts zeigt. Blockiert macOS das erste Öffnen, erlauben
  Sie es unter **Systemeinstellungen → Datenschutz & Sicherheit → Dennoch öffnen**, wie unten beschrieben.

Beim Deinstallieren (Windows: **Einstellungen → Apps → Installierte Apps → Einspila → Deinstallieren**; macOS: die
App in den Papierkorb legen) bleiben Ihre Songs im Ordner `Einspila`.

**Oder aus einem Archiv:**

1. Laden Sie das Archiv für Ihr System herunter — **[Einspila für Windows](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-Windows.zip)** oder
   **[Einspila für macOS](https://github.com/sergeypolevich/separate-music-instruments/releases/latest/download/Einspila-macOS.zip)** — und entpacken Sie es an einen beliebigen Ort, zum Beispiel in Ihren
   Benutzerordner (Windows: Rechtsklick → **Alle extrahieren**).
2. Starten:
   - **Windows**: Doppelklick auf `Start Windows.bat`. Beim ersten Start erscheint auf dem Desktop eine
     Verknüpfung **Einspila**; danach können Sie die App darüber starten.
   - **macOS**: Doppelklick auf `Start MacOS.command`. Beim ersten Mal meldet macOS *„Apple konnte nicht überprüfen,
     ob "Start MacOS.command" frei von Schadsoftware ist“*. Das heißt nicht, dass Schadsoftware gefunden wurde: Die App
     ist nicht mit einem kostenpflichtigen Apple-Entwicklerzertifikat signiert, und macOS meldet das bei jeder
     unsignierten Datei aus dem Internet. Einmal erlauben: **Fertig** klicken, **Systemeinstellungen →
     Datenschutz & Sicherheit** öffnen, unten bei *„"Start MacOS.command" wurde blockiert“* auf **Trotzdem öffnen**
     klicken und mit dem Passwort bestätigen. (Vor macOS 15: Rechtsklick auf `Start MacOS.command` → **Öffnen** →
     **Öffnen**.) Danach genügt ein Doppelklick.
3. Die App öffnet sich im Browser unter `http://127.0.0.1:8000`. Ein Konsolenfenster zeigt, was sie tut;
   schließen Sie dieses Fenster, um die App zu beenden.

**Der erste Start dauert 5–15 Minuten**: Bei Bedarf wird Python installiert (ohne Administratorpasswort) und die
Komponenten werden heruntergeladen (etwa 1,5 GB). Jedes Trennungsmodell lädt seine Gewichte bei der ersten
Verwendung (das schnelle etwa 160 MB, das beste etwa 650 MB, die Schlagerkennung etwa 80 MB). Spätere Starts
dauern wenige Sekunden.

## Aktualisieren

**Einstellungen → Updates → Prüfen** zeigt, was spätere Versionen Neues bringen. **Aktualisieren auf …** lädt die
neueste herunter und startet die App damit neu; die Seite lädt sich selbst neu. Ein Song, der gerade geladen oder
getrennt wird, geht nach dem Neustart weiter (eine Trennung beginnt für diesen Song von vorn). Ihre Songs, Spuren und
Einstellungen bleiben, wie sie sind. Versionen vor 19.3 starten nicht selbst neu: Schließen Sie das
Einspila-Fenster und starten Sie die App erneut.

## Wo Ihre Dateien liegen

Songs, Spuren, die Projektdatenbank und Protokolle liegen im Ordner `Einspila` in Ihrem Benutzerordner,
getrennt vom Programm. Die Spuren sind gewöhnliche FLAC-Dateien: `Einspila/Music/Stems/<Song>/vocals.flac`
usw., Sie können sie also in jedem anderen Programm verwenden.

Vor Version 32 hieß die App Audio Stems und legte alles im Ordner `Audio Stems` ab; der erste Start einer neueren
Version benennt diesen Ordner samt Inhalt in `Einspila` um.

## Womit sich die App verbindet

Alles läuft auf Ihrem Computer. Was Sie in der App tun, wird nur dort gezählt, in `Einspila/analytics.db`;
Daten über Sie oder Ihre Musik werden nur gesendet, wenn Sie bei einem Bericht auf „Senden“ klicken (siehe [PRIVACY.md](PRIVACY.md)).
Verbindungen gibt es nur zu:

- **YouTube** (youtube.com und seine Medienserver): wenn Sie einen Song suchen oder einen Link einfügen;
- **PyPI** (pypi.org) und **python.org** oder **GitHub** (uv, unter macOS): beim ersten Start, um Python und die
  Bibliotheken zu installieren;
- **Hugging Face** (huggingface.co), **GitHub** (die Releases, die audio-separator nutzt) und
  **cloud.cp.jku.at**: einmal, um ein Trennmodell oder das Beat-Modell bei der ersten Nutzung herunterzuladen;
- **GitHub** (api.github.com, github.com, release-assets.githubusercontent.com): um nach einer neuen Version von Einspila zu suchen und sie
  herunterzuladen, wenn Sie sie installieren möchten;
- **audio-stems-reports.sergey-polevich.workers.dev** (Cloudflare, EU): nur wenn Sie bei einem Bericht auf „Senden“
  klicken — einmal nach der Installation, wenn die Einrichtung fehlschlägt, oder bei einem fehlgeschlagenen Projekt.

## Bitte beachten

Verwenden Sie die App nur für Musik, die Sie herunterladen und bearbeiten dürfen. Sie umgeht keine
Zugriffsbeschränkungen.

Einspila ist ein kostenloses Hobbyprojekt und wird ohne jede Gewährleistung bereitgestellt, so wie es ist
(siehe [LICENSE](LICENSE)). Für das, was Sie herunterladen, trennen und weitergeben, sind Sie selbst verantwortlich.

Wie die beiden Modelle ausgewählt wurden (Hörtests, Methodik, Gesamtbericht, auf Russisch): [separate-music-instruments-research](https://github.com/sergeypolevich/separate-music-instruments-research).

Der Code ist frei unter der [MIT-Lizenz](LICENSE). Die Trennmodelle, Python-Pakete und ffmpeg, die die App
herunterlädt, haben eigene Lizenzen, aufgeführt in
[THIRD_PARTY.md](THIRD_PARTY.md).

---

Für Entwickler: manuelle Einrichtung, Tests, API und Worker, Sicherungen und Wartung stehen in
[app/README.md](app/README.md) (auf Englisch).
