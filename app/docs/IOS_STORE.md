# Einspila for iPhone and iPad — App Store listing and release

What App Store Connect asks and what to answer, then the listing in the 18 App Store languages the app also speaks
(Albanian, Belarusian, Bosnian, Bulgarian, Galician, Lithuanian, Macedonian and Serbian have no App Store
localization; those users see English). The store build leaves YouTube out (`-Pyoutube=false`); the texts describe
that build. The plan around it is `docs/DISTRIBUTION.md`; the Android counterpart is `docs/ANDROID_STORE.md`, whose
descriptions these are, with the queue and the requirements made iOS's.

## Build and upload

1. Once: App Store Connect → **Users and Access → Integrations → App Store Connect API → Team Keys → Generate API
   Key** with the **Admin** role (cloud signing creates the certificate and profile; App Manager cannot). Download
   the `.p8` (only once), note the Key ID and the Issuer ID.
2. GitHub → the repository → **Settings → Secrets and variables → Actions → New repository secret**:
   `APPLE_TEAM_ID` (Membership details), `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8` (the whole file's text).
3. App Store Connect → **Apps → + → New App**: iOS, name «Einspila», primary language English (U.S.), bundle ID
   `com.einspila.app` (register it first under Certificates, Identifiers & Profiles →
   Identifiers if the list lacks it, with the capability **Increased Memory Limit**), SKU `audiostems`.
4. GitHub → **Actions → iOS → Run workflow**, branch `main`, tick **testflight**. The job archives the store build
   with `MARKETING_VERSION` from `app/VERSION` and the run number as the build number, signs it in the cloud and
   uploads it. The build shows in **TestFlight** after Apple's processing (about 15–30 minutes).
5. TestFlight: add yourself under **Internal Testing**, install with the TestFlight app and check a separation, the
   lock screen, the microphone (Practice) and sharing on the iPhone before submitting.

## App Store Connect answers

- **Category:** Music (primary), Education (secondary). **Price:** free (Pricing and Availability → Free).
- **Availability:** all countries except **China mainland**, which needs an ICP filing number for a new app.
- **Content rights:** «No, it does not contain, show, or access third-party content»: the user opens their own files;
  the models download weights, not content.
- **Age rating:** every content question «None»/«No» (violence, sexual content, profanity, drugs, horror, gambling,
  contests, medical); unrestricted web access **No** (the web view shows only the app's own page); user-generated
  content shared with others **No**; messaging or chat **No**; advertising **No**; parental controls and age
  assurance **No**. The result is **4+**.
- **App Privacy → Data collection:** «Yes, we collect data from this app». One type: **Diagnostics → Other
  Diagnostic Data**; purposes **App Functionality** and **Analytics**; **not linked** to the user's identity; **not
  used for tracking**. (The app asks before each send and shows the text: once after installation the version and
  the system, and a failed separation's report; `PrivacyInfo.xcprivacy` says the same.) No other data: audio, the
  microphone's takes and the projects never leave the device.
- **Privacy policy URL:** https://github.com/sergeypolevich/separate-music-instruments/blob/main/PRIVACY.md
- **Support URL:** https://github.com/sergeypolevich/separate-music-instruments/issues
- **Marketing URL:** https://github.com/sergeypolevich/separate-music-instruments
- **Copyright:** 2026 Sergey Polevich
- **Export compliance:** answered in the build (`ITSAppUsesNonExemptEncryption` = false: HTTPS only).
- **Digital Services Act (EU):** a free app without income can be published as a **non-trader**; a trader's address,
  phone and e-mail are shown on the store page.
- **Sign-in required:** No. **Encryption, IDFA, In-App Purchases:** none.

## App Review notes

Paste into **App Review Information → Notes**, and attach a short audio file you own (10–30 s) under **Attachment**:

```
Einspila separates a song the user owns into vocals, drums, bass and other, on the device. No account is needed.

To try it: tap «Add songs», pick the attached audio file in Files (or share an audio file to Einspila from
another app). The first separation downloads the model (84 MB) from Hugging Face once; then the song is separated
on the device and its tracks play in sync with volume,
solo and mute for each.

Background modes: "audio" keeps the tracks playing with the screen locked (lock-screen controls); "processing"
lets a separation the user started finish in the background (BGContinuedProcessingTask, iOS 26).
The microphone is used only by Practice, to record the user playing along; the recording stays on the device.
The increased memory limit entitlement is needed by the separation model on large songs.
The app does not download music from any service.
```

## Screenshots and icon

- iPhone 6.9″: 1320 × 2868 portrait (also accepted for the smaller iPhones), 3 to 10 of them.
- iPad 13″: 2064 × 2752 portrait (required because the app runs on iPad).
- The icon comes from the build (`Assets.xcassets`, 1024 px, no transparency).
- `tools/store_assets.py` makes them from a demo song (`docs/DISTRIBUTION.md`, step 2); the same pictures go to
  every language.

## What's New

Not shown for the first version. For later ones, the release's first lines from the GitHub release notes in each
language.

## Listing

The name is «Einspila» in every language (if the name is taken: «Einspila: Practice»). The subtitle has at most
30 characters, the keywords at most 100 (commas, no spaces after them, without the app's name), the promotional text
at most 170, the description at most 4000.

### English (U.S.)

**Subtitle:** Practice your part in any song

**Keywords:** stems,vocal remover,karaoke,drums,bass,practice,metronome,chords,tuner,backing track,band,rehearsal

**Promotional text:** A practice tool for musicians: mute your instrument in a song you love and play your part with the band, slower or in a loop, with a metronome. Free, no ads, no account.

**Description:**

A free practice tool for musicians, with no ads. Take a song you love, mute your instrument and polish your part with the rest of the band — slower, in a loop, with a metronome. Einspila splits the song into four tracks — vocals, drums, bass and everything else — right on your phone.

• Opens your own audio and video files, from the file picker or through Share in another app.
• Separates on the phone, with no server and no account: your music never leaves it. The model (84 MB) is downloaded once.
• A queue of songs; from iOS 26 the separation goes on in the background.
• Volume, solo and mute for every track, waveforms, a loop, and speed from 25 % to 150 % without changing the pitch.
• A metronome on the song's own beats and a four-beat count-in.
• A beat grid, zoom and a tuner; plugins: chords, song sections (intro, verse, chorus…), an equalizer, trim, and Practice to record yourself over the song.
• Sets of songs for each rehearsal or band, shared as a small file without the audio.
• Save your mix as FLAC and share the tracks.
• Keeps playing with the screen off, with lock-screen and headset controls.
• 26 languages, light and dark themes, no ads.

Separation takes time on a phone or tablet. Needs iOS 16 or later.

### Arabic

**Subtitle:** تمرّن على جزءك في أي أغنية

**Keywords:** ستيمز,إزالة الصوت,كاريوكي,طبول,باس,تمرين,مترونوم,أكوردات,موالف,فرقة,بروفة

**Promotional text:** أداة تدريب للموسيقيين: اكتم آلتك في أغنية تحبها واعزف جزءك مع الفرقة، أبطأ أو في حلقة، مع مترونوم. مجانية، بلا إعلانات ولا حساب.

**Description:**

أداة تدريب مجانية للموسيقيين، بلا إعلانات. اختر أغنية تحبها، واكتم آلتك، وأتقن جزءك مع بقية الفرقة — أبطأ، وفي حلقة، ومع مترونوم. يفصل Einspila الأغنية إلى أربعة مسارات — الغناء والطبول والباص وكل ما تبقى — على هاتفك مباشرة.

• يفتح ملفات الصوت والفيديو الخاصة بك، من منتقي الملفات أو عبر «مشاركة» من تطبيق آخر.
• يفصل على الهاتف، بلا خادم ولا حساب: موسيقاك لا تغادره. يُنزَّل النموذج (84 ميغابايت) مرة واحدة.
• قائمة انتظار للأغاني؛ ومنذ iOS 26 يستمر الفصل في الخلفية.
• مستوى الصوت والعزف المنفرد والكتم لكل مسار، وأشكال الموجات، وتكرار مقطع، وسرعة من 25 % إلى 150 % دون تغيير طبقة الصوت.
• مترونوم على إيقاع الأغنية نفسها وعدّ تمهيدي من أربع ضربات.
• شبكة الإيقاع والتكبير والموالف؛ وإضافات: الأكوردات، وأقسام الأغنية (المقدمة، المقطع، اللازمة…)، ومعادل صوت، وقصّ، و«التمرين» لتسجيل نفسك فوق الأغنية.
• مجموعات أغانٍ لكل بروفة أو فرقة، تشاركها كملف صغير بلا صوت.
• احفظ المزيج بصيغة FLAC وشارك المسارات.
• يواصل التشغيل والشاشة مطفأة، مع أزرار التحكم على شاشة القفل وفي سماعة الرأس.
• 26 لغة، ومظهر فاتح وداكن، بلا إعلانات.

يستغرق الفصل وقتًا على الهاتف أو الجهاز اللوحي. يتطلب iOS 16 أو أحدث.

### Catalan

**Subtitle:** Practica la teva part

**Keywords:** stems,separar veu,karaoke,bateria,baix,practicar,metrònom,acords,afinador,grup,assaig

**Promotional text:** Per a músics: silencia el teu instrument en una cançó que t'agradi i toca la teva part amb la banda, més lent o en bucle, amb metrònom. Gratis, sense anuncis.

**Description:**

Una eina de pràctica gratuïta per a músics, sense anuncis. Tria una cançó que t'agradi, silencia el teu instrument i perfecciona la teva part amb la resta de la banda — més a poc a poc, en bucle, amb metrònom. Einspila separa la cançó en quatre pistes — veu, bateria, baix i tota la resta — directament al teu telèfon.

• Obre els teus propis fitxers d'àudio i de vídeo, des del selector de fitxers o amb Comparteix des d'una altra aplicació.
• Separa al telèfon, sense servidor ni compte: la teva música no en surt mai. El model (84 MB) es baixa una sola vegada.
• Una cua de cançons; des d'iOS 26 la separació continua en segon pla.
• Volum, solo i silenci per a cada pista, formes d'ona, un bucle i velocitat del 25 % al 150 % sense canviar el to.
• Un metrònom sobre els temps de la mateixa cançó i un compte enrere de quatre temps.
• Una graella de temps, zoom i un afinador; connectors: acords, seccions de la cançó (introducció, estrofa, tornada…), un equalitzador, retall i Pràctica per enregistrar-te sobre la cançó.
• Repertoris de cançons per a cada assaig o grup, que comparteixes com un petit fitxer sense àudio.
• Desa la teva mescla en FLAC i comparteix les pistes.
• Continua sonant amb la pantalla apagada, amb controls a la pantalla de bloqueig i als auriculars.
• 26 idiomes, tema clar i fosc, sense anuncis.

La separació triga una estona en un telèfon o una tauleta. Cal iOS 16 o posterior.

### Chinese (Simplified)

**Subtitle:** 在任何歌曲中练习你的声部

**Keywords:** 分轨,人声分离,伴奏,卡拉OK,鼓,贝斯,练习,节拍器,和弦,调音器,乐队,排练

**Promotional text:** 音乐人的练习工具：在喜爱的歌曲里静音你的乐器，跟乐队一起演奏你的声部，可放慢、循环，配合节拍器。免费，无广告，无需账户。

**Description:**

一款免费、无广告的音乐人练习工具。选一首你喜爱的歌，静音你的乐器，和乐队其他成员一起打磨你的声部——放慢、循环、配合节拍器。Einspila 直接在你的手机上把歌曲分离成四个音轨——人声、鼓、贝斯和其余所有声音。

• 打开你自己的音频和视频文件：从文件选择器，或从其他应用“分享”过来。
• 在手机上分离，无需服务器，无需账号：你的音乐不会离开手机。模型（84 MB）只需下载一次。
• 歌曲队列；从 iOS 26 起，分离可在后台继续进行。
• 每条音轨都有音量、独奏和静音，显示波形，可循环一段，速度可在 25% 到 150% 之间调节且不改变音高。
• 按歌曲本身节拍走的节拍器，开始前有四拍预备。
• 节拍网格、缩放和调音器；插件：和弦、歌曲段落（前奏、主歌、副歌…）、均衡器、裁剪，以及可在歌曲上录下自己演奏的“练习”。
• 为每次排练或每个乐队建立歌单，并以不含音频的小文件分享。
• 把混音保存为 FLAC，并分享各条音轨。
• 锁屏后继续播放，可用锁屏界面和耳机控制。
• 26 种语言，浅色和深色主题，无广告。

在手机或平板上分离需要一些时间。需要 iOS 16 或更高版本。

### Croatian

**Subtitle:** Vježbajte dionicu u pjesmi

**Keywords:** stemovi,uklanjanje vokala,karaoke,bubnjevi,bas,vježba,metronom,akordi,ugađač,bend,proba

**Promotional text:** Alat za vježbu za glazbenike: utišajte svoj instrument u omiljenoj pjesmi i svirajte svoju dionicu s bendom, sporije ili u petlji, uz metronom. Besplatno, bez reklama.

**Description:**

Besplatan alat za vježbanje za glazbenike, bez reklama. Uzmite pjesmu koju volite, utišajte svoj instrument i brusite svoju dionicu s ostatkom benda — sporije, u petlji, uz metronom. Einspila dijeli pjesmu na četiri trake — vokal, bubnjeve, bas i sve ostalo — izravno na vašem telefonu.

• Otvara vaše vlastite audio i video datoteke, iz odabira datoteka ili putem Dijeli iz druge aplikacije.
• Razdvaja na telefonu, bez poslužitelja i bez računa: vaša glazba ga ne napušta. Model (84 MB) preuzima se jednom.
• Red pjesama; od iOS-a 26 razdvajanje se nastavlja u pozadini.
• Glasnoća, solo i utišavanje za svaku traku, valni oblici, ponavljanje dijela i brzina od 25 % do 150 % bez promjene visine tona.
• Metronom na udarcima same pjesme i odbrojavanje od četiri udarca prije početka.
• Mreža udaraca, zumiranje i ugađač; dodaci: akordi, dijelovi pjesme (uvod, kitica, refren…), ekvilizator, rezanje i Vježba za snimanje sebe preko pjesme.
• Repertoari pjesama za svaku probu ili bend, koje dijelite kao malu datoteku bez zvuka.
• Spremite miks kao FLAC i dijelite trake.
• Svira i s ugašenim zaslonom, s kontrolama na zaključanom zaslonu i na slušalicama.
• 26 jezika, svijetla i tamna tema, bez oglasa.

Razdvajanje na telefonu ili tabletu traje neko vrijeme. Potreban je iOS 16 ili noviji.

### Czech

**Subtitle:** Cvičte svůj part v písni

**Keywords:** stopy,odstranění vokálů,karaoke,bicí,baskytara,cvičení,metronom,akordy,ladička,kapela,zkouška

**Promotional text:** Nástroj na cvičení pro muzikanty: ztlumte svůj nástroj v oblíbené písni a hrajte svůj part s kapelou, pomaleji nebo ve smyčce, s metronomem. Zdarma, bez reklam a účtu.

**Description:**

Bezplatný nástroj na cvičení pro muzikanty, bez reklam. Vezměte oblíbenou píseň, ztlumte svůj nástroj a vypilujte svůj part se zbytkem kapely — pomaleji, ve smyčce, s metronomem. Einspila rozdělí píseň na čtyři stopy — zpěv, bicí, basu a všechno ostatní — přímo ve vašem telefonu.

• Otevírá vaše vlastní zvukové a video soubory, z výběru souborů nebo přes Sdílet z jiné aplikace.
• Rozděluje v telefonu, bez serveru a bez účtu: vaše hudba ho neopustí. Model (84 MB) se stáhne jednou.
• Fronta skladeb; od iOS 26 dělení pokračuje i na pozadí.
• Hlasitost, sólo a ztlumení pro každou stopu, průběhy vln, smyčka a rychlost od 25 % do 150 % beze změny výšky tónu.
• Metronom podle dob samotné skladby a předtaktí na čtyři doby.
• Mřížka dob, přiblížení a ladička; pluginy: akordy, části skladby (úvod, sloka, refrén…), ekvalizér, oříznutí a Cvičení pro nahrání sebe přes skladbu.
• Setlisty skladeb pro každou zkoušku nebo kapelu, které sdílíte jako malý soubor bez zvuku.
• Uložte svůj mix jako FLAC a sdílejte stopy.
• Hraje i se zhasnutou obrazovkou, s ovládáním na zamčené obrazovce a ze sluchátek.
• 26 jazyků, světlý a tmavý motiv, bez reklam.

Dělení v telefonu nebo tabletu chvíli trvá. Vyžaduje iOS 16 nebo novější.

### Danish

**Subtitle:** Øv din stemme i enhver sang

**Keywords:** stems,fjern vokal,karaoke,trommer,bas,øvning,metronom,akkorder,stemmeapparat,band,prøve

**Promotional text:** Et øveværktøj til musikere: slå dit instrument fra i en sang, du elsker, og spil din stemme med bandet, langsommere eller i loop, med metronom. Gratis, ingen reklamer.

**Description:**

Et gratis øveværktøj til musikere, uden reklamer. Tag en sang, du elsker, slå dit instrument fra, og finpuds din stemme sammen med resten af bandet — langsommere, i loop, med metronom. Einspila deler sangen op i fire spor — vokal, trommer, bas og alt det andet — direkte på din telefon.

• Åbner dine egne lyd- og videofiler, fra filvælgeren eller via Del i en anden app.
• Deler op på telefonen, uden server og uden konto: din musik forlader den aldrig. Modellen (84 MB) hentes én gang.
• En kø af sange; fra iOS 26 fortsætter opdelingen i baggrunden.
• Lydstyrke, solo og mute for hvert spor, bølgeformer, en løkke og hastighed fra 25 % til 150 % uden at ændre tonehøjden.
• En metronom på sangens egne taktslag og en indtælling på fire slag.
• Et taktslagsgitter, zoom og et stemmeapparat; plugins: akkorder, sangens dele (intro, vers, omkvæd…), en equalizer, beskæring og Øvning, så du kan optage dig selv oven på sangen.
• Setlister til hver prøve eller hvert band, som du deler som en lille fil uden lyd.
• Gem dit mix som FLAC, og del sporene.
• Spiller videre med skærmen slukket, med betjening fra låseskærmen og headsettet.
• 26 sprog, lyst og mørkt tema, ingen reklamer.

Opdelingen tager tid på en telefon eller tablet. Kræver iOS 16 eller nyere.

### Dutch

**Subtitle:** Oefen je partij in elk nummer

**Keywords:** stems,zang verwijderen,karaoke,drums,bas,oefenen,metronoom,akkoorden,stemapparaat,band,repetitie

**Promotional text:** Oefentool voor muzikanten: zet je instrument uit in een nummer dat je mooi vindt en speel je partij met de band, langzamer of in een loop. Gratis, geen reclame.

**Description:**

Een gratis oefentool voor muzikanten, zonder reclame. Neem een nummer dat je mooi vindt, zet je instrument uit en schaaf je partij bij met de rest van de band — langzamer, in een loop, met een metronoom. Einspila splitst het nummer in vier sporen — zang, drums, bas en al de rest — rechtstreeks op je telefoon.

• Opent je eigen audio- en videobestanden, via de bestandskiezer of via Delen vanuit een andere app.
• Splitst op de telefoon, zonder server en zonder account: je muziek verlaat hem nooit. Het model (84 MB) wordt één keer gedownload.
• Een wachtrij met nummers; vanaf iOS 26 gaat het splitsen door op de achtergrond.
• Volume, solo en dempen per spoor, golfvormen, een lus en een snelheid van 25 % tot 150 % zonder dat de toonhoogte verandert.
• Een metronoom op de tellen van het nummer zelf en een aftelling van vier tellen.
• Een tellenraster, zoomen en een stemapparaat; plug-ins: akkoorden, delen van het nummer (intro, couplet, refrein…), een equalizer, inkorten en Oefenen om jezelf over het nummer op te nemen.
• Setlijsten voor elke repetitie of band, die je deelt als een klein bestand zonder audio.
• Sla je mix op als FLAC en deel de sporen.
• Speelt door met het scherm uit, met bediening op het vergrendelscherm en via je headset.
• 26 talen, licht en donker thema, geen advertenties.

Splitsen kost tijd op een telefoon of tablet. Vereist iOS 16 of later.

### German

**Subtitle:** Übe deinen Part in jedem Song

**Keywords:** Stems,Gesang entfernen,Karaoke,Schlagzeug,Bass,üben,Metronom,Akkorde,Stimmgerät,Band,Probe

**Promotional text:** Übungstool für Musiker: Schalte dein Instrument im Lieblingssong stumm und spiel deinen Part mit der Band, langsamer oder im Loop, mit Metronom. Gratis, ohne Werbung.

**Description:**

Ein kostenloses Übungstool für Musiker, ohne Werbung. Nimm einen Song, den du liebst, schalte dein Instrument stumm und feile mit dem Rest der Band an deinem Part — langsamer, im Loop, mit Metronom. Einspila zerlegt den Song in vier Spuren — Gesang, Schlagzeug, Bass und alles Übrige — direkt auf deinem Telefon.

• Öffnet deine eigenen Audio- und Videodateien, aus der Dateiauswahl oder über „Teilen“ in einer anderen App.
• Trennt auf dem Handy, ohne Server und ohne Konto: Deine Musik verlässt es nie. Das Modell (84 MB) wird einmal geladen.
• Eine Warteschlange für Songs; ab iOS 26 läuft die Trennung im Hintergrund weiter.
• Lautstärke, Solo und Stumm für jede Spur, Wellenformen, eine Schleife und Tempo von 25 % bis 150 % ohne Änderung der Tonhöhe.
• Ein Metronom auf den Schlägen des Songs selbst und ein Einzählen über vier Schläge.
• Ein Taktraster, Zoom und ein Stimmgerät; Plugins: Akkorde, Songteile (Intro, Strophe, Refrain…), ein Equalizer, Zuschneiden und Üben, um dich selbst über dem Song aufzunehmen.
• Setlisten für jede Probe oder Band, die du als kleine Datei ohne Audio teilst.
• Speichere deinen Mix als FLAC und teile die Spuren.
• Spielt bei ausgeschaltetem Bildschirm weiter, mit Steuerung auf dem Sperrbildschirm und am Headset.
• 26 Sprachen, helles und dunkles Design, keine Werbung.

Die Trennung braucht auf einem Telefon oder Tablet Zeit. Erfordert iOS 16 oder neuer.

### Greek

**Subtitle:** Εξασκηθείτε σε κάθε τραγούδι

**Keywords:** stems,αφαίρεση φωνής,καραόκε,ντραμς,μπάσο,εξάσκηση,μετρονόμος,συγχορδίες,κουρδιστήρι,μπάντα,πρόβα

**Promotional text:** Για μουσικούς: σιγάστε το όργανό σας σε ένα αγαπημένο τραγούδι και παίξτε το μέρος σας με τη μπάντα, πιο αργά ή σε λούπα, με μετρονόμο. Δωρεάν, χωρίς διαφημίσεις.

**Description:**

Ένα δωρεάν εργαλείο εξάσκησης για μουσικούς, χωρίς διαφημίσεις. Πάρτε ένα τραγούδι που αγαπάτε, σιγάστε το όργανό σας και τελειοποιήστε το μέρος σας με την υπόλοιπη μπάντα — πιο αργά, σε λούπα, με μετρονόμο. Το Einspila χωρίζει το τραγούδι σε τέσσερα κανάλια — φωνή, ντραμς, μπάσο και όλα τα υπόλοιπα — απευθείας στο τηλέφωνό σας.

• Ανοίγει τα δικά σας αρχεία ήχου και βίντεο, από την επιλογή αρχείων ή μέσω «Κοινοποίηση» από άλλη εφαρμογή.
• Κάνει τον διαχωρισμό στο τηλέφωνο, χωρίς διακομιστή και χωρίς λογαριασμό: η μουσική σας δεν φεύγει ποτέ από αυτό. Το μοντέλο (84 MB) κατεβαίνει μία φορά.
• Ουρά τραγουδιών· από το iOS 26 ο διαχωρισμός συνεχίζεται στο παρασκήνιο.
• Ένταση, σόλο και σίγαση για κάθε κανάλι, κυματομορφές, επανάληψη τμήματος και ταχύτητα από 25 % έως 150 % χωρίς αλλαγή τονικότητας.
• Ένας μετρονόμος στους χτύπους του ίδιου του τραγουδιού και μέτρημα τεσσάρων χτύπων πριν την αρχή.
• Πλέγμα χτύπων, μεγέθυνση και κουρδιστήρι· πρόσθετα: συγχορδίες, μέρη του τραγουδιού (εισαγωγή, στροφή, ρεφρέν…), ισοσταθμιστής, περικοπή και Εξάσκηση για να ηχογραφήσετε τον εαυτό σας πάνω στο τραγούδι.
• Ρεπερτόρια τραγουδιών για κάθε πρόβα ή συγκρότημα, που τα μοιράζεστε ως μικρό αρχείο χωρίς ήχο.
• Αποθηκεύστε τη μίξη σας ως FLAC και μοιραστείτε τα κανάλια.
• Συνεχίζει να παίζει με σβηστή οθόνη, με χειριστήρια στην οθόνη κλειδώματος και στα ακουστικά.
• 26 γλώσσες, φωτεινό και σκοτεινό θέμα, χωρίς διαφημίσεις.

Ο διαχωρισμός σε τηλέφωνο ή tablet παίρνει χρόνο. Απαιτεί iOS 16 ή νεότερο.

### Hebrew

**Subtitle:** תרגלו את התפקיד שלכם בכל שיר

**Keywords:** סטמים,הסרת שירה,קריוקי,תופים,בס,תרגול,מטרונום,אקורדים,טיונר,להקה,חזרה

**Promotional text:** כלי תרגול למוזיקאים: השתיקו את הכלי שלכם בשיר שאתם אוהבים ונגנו את התפקיד שלכם עם הלהקה, לאט יותר או בלולאה, עם מטרונום. חינם, בלי פרסומות ובלי חשבון.

**Description:**

כלי תרגול חינמי למוזיקאים, בלי פרסומות. בחרו שיר שאתם אוהבים, השתיקו את הכלי שלכם ושפרו את התפקיד שלכם עם שאר הלהקה — לאט יותר, בלולאה, עם מטרונום. Einspila מפריד את השיר לארבעה ערוצים — שירה, תופים, בס וכל השאר — ישירות בטלפון שלכם.

• פותח את קובצי האודיו והווידאו שלכם, מבוחר הקבצים או דרך „שיתוף” מאפליקציה אחרת.
• ההפרדה נעשית בטלפון, בלי שרת ובלי חשבון: המוזיקה שלכם לא יוצאת ממנו. המודל (84 MB) יורד פעם אחת.
• תור שירים; החל מ-iOS 26 ההפרדה ממשיכה ברקע.
• עוצמה, סולו והשתקה לכל ערוץ, צורות גל, לולאה ומהירות מ־25% עד 150% בלי לשנות את גובה הצליל.
• מטרונום על הפעמות של השיר עצמו וספירה של ארבע פעמות לפני ההתחלה.
• רשת פעמות, זום וטיונר; תוספים: אקורדים, חלקי השיר (פתיחה, בית, פזמון…), אקולייזר, חיתוך ו„תרגול” כדי להקליט את עצמכם מעל השיר.
• סטים של שירים לכל חזרה או להקה, שמשתפים כקובץ קטן בלי שמע.
• שמרו את המיקס כ־FLAC ושתפו את הערוצים.
• ממשיך לנגן כשהמסך כבוי, עם שליטה ממסך הנעילה ומהאוזניות.
• 26 שפות, ערכת נושא בהירה וכהה, בלי פרסומות.

ההפרדה בטלפון או בטאבלט לוקחת זמן. נדרש iOS 16 ומעלה.

### Hindi

**Subtitle:** हर गाने में अपना हिस्सा सीखें

**Keywords:** स्टेम्स,वोकल रिमूवर,कराओके,ड्रम,बेस,अभ्यास,मेट्रोनोम,कॉर्ड,ट्यूनर,बैंड,रिहर्सल

**Promotional text:** संगीतकारों के लिए अभ्यास टूल: पसंदीदा गाने में अपना वाद्य म्यूट करें और बैंड के साथ अपना हिस्सा बजाएँ, धीमा या लूप में, मेट्रोनोम के साथ। मुफ़्त, बिना विज्ञापन।

**Description:**

संगीतकारों के लिए एक मुफ़्त अभ्यास टूल, बिना विज्ञापन। अपना पसंदीदा गाना लें, अपना वाद्य म्यूट करें और बाकी बैंड के साथ अपना हिस्सा निखारें — धीमा, लूप में, मेट्रोनोम के साथ। Einspila गाने को सीधे आपके फ़ोन पर चार ट्रैक में अलग करता है — वोकल, ड्रम, बास और बाकी सब।

• आपकी अपनी ऑडियो और वीडियो फ़ाइलें खोलता है, फ़ाइल चुनने वाले से या किसी दूसरे ऐप से «शेयर» करके।
• फ़ोन पर ही अलग करता है, बिना सर्वर और बिना खाते के: आपका संगीत फ़ोन से बाहर नहीं जाता। मॉडल (84 MB) एक बार डाउनलोड होता है।
• गानों की कतार; iOS 26 से अलग करना बैकग्राउंड में भी चलता रहता है।
• हर ट्रैक के लिए वॉल्यूम, सोलो और म्यूट, वेवफ़ॉर्म, लूप और 25 % से 150 % तक की गति, सुर बदले बिना।
• गाने की अपनी बीट पर मेट्रोनोम और शुरू करने से पहले चार बीट की गिनती।
• बीट ग्रिड, ज़ूम और ट्यूनर; प्लगइन: कॉर्ड, गाने के हिस्से (इंट्रो, अंतरा, कोरस…), इक्वलाइज़र, ट्रिम और गाने के ऊपर खुद को रिकॉर्ड करने के लिए «अभ्यास»।
• हर रिहर्सल या बैंड के लिए गानों के सेट, जिन्हें बिना ऑडियो की छोटी फ़ाइल के रूप में साझा करें।
• अपना मिक्स FLAC के रूप में सहेजें और ट्रैक शेयर करें।
• स्क्रीन बंद होने पर भी बजता रहता है, लॉक स्क्रीन और हेडसेट से कंट्रोल के साथ।
• 26 भाषाएँ, हल्की और गहरी थीम, कोई विज्ञापन नहीं।

फ़ोन या टैबलेट पर अलग करने में समय लगता है। iOS 16 या नया ज़रूरी है।

### Norwegian

**Subtitle:** Øv på stemmen din i en sang

**Keywords:** stems,fjern vokal,karaoke,trommer,bass,øving,metronom,akkorder,stemmeapparat,band,øvelse

**Promotional text:** Et øveverktøy for musikere: slå av instrumentet ditt i en sang du elsker og spill stemmen din med bandet, saktere eller i loop, med metronom. Gratis, uten reklame.

**Description:**

Et gratis øveverktøy for musikere, uten reklame. Ta en sang du elsker, slå av instrumentet ditt og finpuss stemmen din sammen med resten av bandet — saktere, i loop, med metronom. Einspila deler sangen i fire spor — vokal, trommer, bass og alt det andre — rett på telefonen din.

• Åpner dine egne lyd- og videofiler, fra filvelgeren eller via Del i en annen app.
• Deler på telefonen, uten server og uten konto: musikken din forlater den aldri. Modellen (84 MB) lastes ned én gang.
• En kø med sanger; fra iOS 26 fortsetter delingen i bakgrunnen.
• Volum, solo og demping for hvert spor, bølgeformer, en løkke og hastighet fra 25 % til 150 % uten å endre tonehøyden.
• En metronom på sangens egne slag og en inntelling på fire slag.
• Et slagrutenett, zoom og et stemmeapparat; programtillegg: akkorder, sangens deler (intro, vers, refreng…), en equalizer, trimming og Øving for å ta opp deg selv over sangen.
• Setlister for hver øving eller hvert band, som du deler som en liten fil uten lyd.
• Lagre miksen som FLAC, og del sporene.
• Spiller videre med skjermen av, med kontroller på låseskjermen og i hodesettet.
• 26 språk, lyst og mørkt tema, ingen reklame.

Delingen tar tid på en telefon eller et nettbrett. Krever iOS 16 eller nyere.

### Russian

**Subtitle:** Ваша партия в любой песне

**Keywords:** стемы,убрать вокал,минусовка,караоке,барабаны,бас,практика,метроном,аккорды,тюнер,группа,репетиция

**Promotional text:** Инструмент для занятий музыкой: выключите свой инструмент в любимой песне и играйте свою партию с группой — медленнее, по кругу, с метрономом. Бесплатно, без рекламы.

**Description:**

Бесплатный инструмент для занятий музыкой, без рекламы. Возьмите любимую песню, выключите свой инструмент и оттачивайте свою партию вместе с остальной группой — медленнее, по кругу, с метрономом. Einspila делит песню на четыре дорожки — вокал, барабаны, бас и всё остальное — прямо на вашем телефоне.

• Открывает ваши собственные аудио- и видеофайлы — из выбора файлов или через «Поделиться» в другом приложении.
• Разделяет на телефоне, без сервера и без аккаунта: ваша музыка не покидает его. Модель (84 МБ) скачивается один раз.
• Очередь песен; начиная с iOS 26 разделение продолжается в фоне.
• Громкость, соло и заглушение для каждой дорожки, волновые формы, повтор фрагмента и скорость от 25 % до 150 % без изменения высоты звука.
• Метроном по долям самой песни и отсчёт на четыре доли перед началом.
• Сетка долей, масштаб и тюнер; плагины: аккорды, части песни (вступление, куплет, припев…), эквалайзер, обрезка и «Практика», чтобы записать себя поверх песни.
• Наборы песен для каждой репетиции или коллектива — делитесь ими небольшим файлом без аудио.
• Сохраняйте микс в FLAC и делитесь дорожками.
• Играет с выключенным экраном, с управлением на экране блокировки и с наушников.
• 26 языков, светлая и тёмная темы, без рекламы.

Разделение на телефоне или планшете занимает время. Нужна iOS 16 или новее.

### Slovak

**Subtitle:** Cvičte svoj part v piesni

**Keywords:** stopy,odstránenie vokálov,karaoke,bicie,basa,cvičenie,metronóm,akordy,ladička,kapela,skúška

**Promotional text:** Nástroj na cvičenie pre muzikantov: stlmte svoj nástroj v obľúbenej piesni a hrajte svoj part s kapelou, pomalšie alebo v slučke, s metronómom. Zadarmo, bez reklám.

**Description:**

Bezplatný nástroj na cvičenie pre muzikantov, bez reklám. Vezmite obľúbenú pieseň, stlmte svoj nástroj a vybrúste svoj part so zvyškom kapely — pomalšie, v slučke, s metronómom. Einspila rozdelí pieseň na štyri stopy — spev, bicie, basu a všetko ostatné — priamo vo vašom telefóne.

• Otvára vaše vlastné zvukové a video súbory, z výberu súborov alebo cez Zdieľať z inej aplikácie.
• Rozdeľuje v telefóne, bez servera a bez účtu: vaša hudba ho neopustí. Model (84 MB) sa stiahne raz.
• Front skladieb; od iOS 26 delenie pokračuje aj na pozadí.
• Hlasitosť, sólo a stlmenie pre každú stopu, priebehy vĺn, slučka a rýchlosť od 25 % do 150 % bez zmeny výšky tónu.
• Metronóm podľa dôb samotnej skladby a odpočítavanie na štyri doby.
• Mriežka dôb, priblíženie a ladička; doplnky: akordy, časti skladby (úvod, sloha, refrén…), ekvalizér, orezanie a Cvičenie na nahranie seba cez skladbu.
• Setlisty skladieb pre každú skúšku alebo kapelu, ktoré zdieľate ako malý súbor bez zvuku.
• Uložte svoj mix ako FLAC a zdieľajte stopy.
• Hrá aj so zhasnutou obrazovkou, s ovládaním na uzamknutej obrazovke a zo slúchadiel.
• 26 jazykov, svetlý a tmavý motív, bez reklám.

Delenie v telefóne alebo tablete chvíľu trvá. Vyžaduje iOS 16 alebo novší.

### Slovenian

**Subtitle:** Vadite svoj part v skladbi

**Keywords:** stemi,odstranitev vokala,karaoke,bobni,bas,vadba,metronom,akordi,uglaševalec,skupina,vaja

**Promotional text:** Orodje za vadbo za glasbenike: utišajte svoj inštrument v najljubši skladbi in igrajte svoj part z bendom, počasneje ali v zanki, z metronomom. Brezplačno, brez oglasov.

**Description:**

Brezplačno orodje za vadbo za glasbenike, brez oglasov. Vzemite skladbo, ki jo imate radi, utišajte svoj inštrument in izpilite svoj part z ostalim bendom — počasneje, v zanki, z metronomom. Einspila razdeli skladbo na štiri sledi — vokal, bobne, bas in vse ostalo — kar na vašem telefonu.

• Odpre vaše lastne zvočne in video datoteke, iz izbirnika datotek ali prek Deli iz druge aplikacije.
• Razdeli na telefonu, brez strežnika in brez računa: vaša glasba ga ne zapusti. Model (84 MB) se prenese enkrat.
• Vrsta pesmi; od iOS 26 se razdeljevanje nadaljuje v ozadju.
• Glasnost, solo in utišanje za vsako sled, valovne oblike, zanka in hitrost od 25 % do 150 % brez spremembe višine tona.
• Metronom na udarcih same skladbe in odštevanje štirih udarcev pred začetkom.
• Mreža udarcev, povečava in uglaševalec; vtičniki: akordi, deli pesmi (uvod, kitica, refren…), izenačevalnik, obrezovanje in Vadba za snemanje sebe čez skladbo.
• Repertoarji pesmi za vsako vajo ali skupino, ki jih delite kot majhno datoteko brez zvoka.
• Shranite svoj miks kot FLAC in delite sledi.
• Igra tudi z ugasnjenim zaslonom, z upravljanjem na zaklenjenem zaslonu in na slušalkah.
• 26 jezikov, svetla in temna tema, brez oglasov.

Razdeljevanje na telefonu ali tablici traja nekaj časa. Potreben je iOS 16 ali novejši.

### Spanish (Spain), also Spanish (Mexico)

**Subtitle:** Practica tu parte en canciones

**Keywords:** stems,quitar voz,karaoke,batería,bajo,practicar,metrónomo,acordes,afinador,banda,ensayo

**Promotional text:** Para músicos: silencia tu instrumento en una canción que te encanta y toca tu parte con la banda, más lento o en bucle, con metrónomo. Gratis, sin anuncios.

**Description:**

Una herramienta de práctica gratuita para músicos, sin anuncios. Elige una canción que te encante, silencia tu instrumento y perfecciona tu parte con el resto de la banda — más despacio, en bucle, con metrónomo. Einspila separa la canción en cuatro pistas — voz, batería, bajo y todo lo demás — directamente en tu teléfono.

• Abre tus propios archivos de audio y vídeo, desde el selector de archivos o con Compartir desde otra app.
• Separa en el teléfono, sin servidor y sin cuenta: tu música nunca sale de él. El modelo (84 MB) se descarga una sola vez.
• Una cola de canciones; desde iOS 26 la separación sigue en segundo plano.
• Volumen, solo y silencio para cada pista, formas de onda, un bucle y velocidad del 25 % al 150 % sin cambiar el tono.
• Un metrónomo sobre los tiempos de la propia canción y una cuenta previa de cuatro tiempos.
• Una cuadrícula de tiempos, zoom y un afinador; complementos: acordes, secciones de la canción (intro, estrofa, estribillo…), un ecualizador, recorte y Práctica para grabarte sobre la canción.
• Repertorios de canciones para cada ensayo o grupo, que compartes como un pequeño archivo sin audio.
• Guarda tu mezcla en FLAC y comparte las pistas.
• Sigue sonando con la pantalla apagada, con controles en la pantalla de bloqueo y en los auriculares.
• 26 idiomas, tema claro y oscuro, sin anuncios.

La separación lleva tiempo en un teléfono o una tableta. Requiere iOS 16 o posterior.

### Ukrainian

**Subtitle:** Ваша партія в будь-якій пісні

**Keywords:** стеми,прибрати вокал,мінусовка,караоке,барабани,бас,практика,метроном,акорди,тюнер,гурт,репетиція

**Promotional text:** Інструмент для занять музикою: вимкніть свій інструмент в улюбленій пісні й грайте свою партію з гуртом — повільніше, по колу, з метрономом. Безкоштовно, без реклами.

**Description:**

Безкоштовний інструмент для занять музикою, без реклами. Візьміть улюблену пісню, вимкніть свій інструмент і відточуйте свою партію разом з рештою гурту — повільніше, по колу, з метрономом. Einspila ділить пісню на чотири доріжки — вокал, барабани, бас і все інше — просто на вашому телефоні.

• Відкриває ваші власні аудіо- та відеофайли — з вибору файлів або через «Поділитися» в іншому застосунку.
• Розділяє на телефоні, без сервера й без облікового запису: ваша музика не залишає його. Модель (84 МБ) завантажується один раз.
• Черга пісень; починаючи з iOS 26 розділення триває у фоні.
• Гучність, соло й вимкнення звуку для кожної доріжки, хвильові форми, повтор фрагмента та швидкість від 25 % до 150 % без зміни висоти звуку.
• Метроном за долями самої пісні та відлік на чотири долі перед початком.
• Сітка доль, масштаб і тюнер; плагіни: акорди, частини пісні (вступ, куплет, приспів…), еквалайзер, обрізка і «Практика», щоб записати себе поверх пісні.
• Набори пісень для кожної репетиції чи колективу — діліться ними невеликим файлом без аудіо.
• Зберігайте мікс у FLAC і діліться доріжками.
• Грає з вимкненим екраном, з керуванням на екрані блокування та з навушників.
• 26 мов, світла й темна теми, без реклами.

Розділення на телефоні чи планшеті займає час. Потрібна iOS 16 або новіша.
