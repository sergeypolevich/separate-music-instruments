# Einspila for Android — store listing and release

What the Google Play listing says and how a release is built. The store build leaves YouTube out
(`-Pyoutube=false`); the texts below describe that build.

## Release build

1. Make the release key once and keep it outside the repository (it signs every later version; losing it means a new
   app on the store):
   `keytool -genkeypair -keystore <path>/einspila.jks -alias einspila -keyalg RSA -keysize 4096 -validity 10000`
2. Write `app/android/keystore.properties` (ignored by git):
   ```
   storeFile=<path>/einspila.jks
   storePassword=...
   keyAlias=einspila
   keyPassword=...
   ```
3. Export `beat_this.onnx` into `app/src/main/assets/` (`tools/android_models/export_beat_this.py`; the song
   sections' models with `export_sections.py`), then from `app/android` (`versionCode` and `versionName` are the
   number in `app/VERSION`, so each upload needs a new version; Play refuses a code it has seen):
   - Google Play: `./gradlew :app:bundleRelease -Pyoutube=false` → `app/build/outputs/bundle/release/app-release.aab`
     (69 MB on 2026-12-15);
   - GitHub (`android-vN`): `./gradlew :app:assembleRelease -Pyoutube=false` → `app/build/outputs/apk/release/app-release.apk`
     (122 MB: both ABIs).

Without `keystore.properties` the release build is unsigned and the debug build is unchanged.

## Play Console answers

- **Category:** Music & Audio. **Ads:** none. **Price:** free. **Target audience:** 13 and older (not for children).
- **Privacy policy:** https://github.com/sergeypolevich/separate-music-instruments/blob/main/PRIVACY.md
- **Data safety:**
  - Nothing is collected without the user's action. No account, no analytics SDK, no advertising ID.
  - *App info and performance → Crash logs* and *Diagnostics*: optional, sent only when the user presses «Send» on a
    report the page shows in full (the app version, the system `android`, the failed stage and the error message with
    words of three or more letters removed); not linked to the user, not shared, encrypted in transit (HTTPS); the
    receiver keeps no IP addresses. After the installation the same applies to the version and the system.
  - *Audio → Voice or sound recordings*: not collected. Practice records takes with the microphone into the app's own
    folder; they never leave the phone.
  - The only other connection is the model download from Hugging Face, which sends no user data; the plugins ship
    inside the app.
- **Foreground services** (the declaration form):
  - `mediaProcessing` and `dataSync`: separating the queued songs and downloading the model the user started, with a
    notification showing the progress; the user can cancel it.
  - `mediaPlayback`: playing the stems with the screen off, with lock-screen and headset controls.
- **Permissions:** `RECORD_AUDIO` only for Practice, asked when the user starts a recording; `POST_NOTIFICATIONS` for
  the queue's progress.

- **Content rating** (IARC questionnaire): no violence, sexuality, language, controlled substances or gambling; no
  user-to-user communication or shared location; users cannot buy anything. The expected rating is the lowest one
  (Everyone / PEGI 3); the target audience stays 13 and older because the app is not designed for children.
- **App access:** everything works without an account; no login for the reviewers.

## Closed test (a personal account made after 13 November 2023)

Production is locked until a closed test has had **at least 12 testers opted in for 14 days in a row**.

1. Play Console → **Test and release → Testing → Closed testing → Create track**; upload the AAB from step 3 to it.
2. **Testers:** a Google Group or an email list of at least 12 people with Google accounts on Android phones (a
   margin of 15–20 covers those who leave: the 14 days restart for anyone below the count).
3. Send them the **opt-in link** from the Testers tab; each one presses **Become a tester**, then installs from Play.
   They must stay opted in for the 14 days; using the app daily is not required, but feedback helps the next step.
4. After the 14 days: **Dashboard → Apply for production**, answering how the test went (testers, feedback, what
   changed). Review takes about a week; then the same AAB can go to **Production**.

## Listing

The title is «Einspila» in every language. The short description has at most 80 characters, the full one at most
4000.

### English

**Short:** A practice tool for musicians: polish your part in songs you love. Free, no ads

**Full:**

A free practice tool for musicians, with no ads. Take a song you love, mute your instrument and polish your part with the rest of the band — slower, in a loop, with a metronome. Einspila splits the song into four tracks — vocals, drums, bass and everything else — right on your phone.

• Opens your own audio and video files, from the file picker or through Share in another app.
• Separates on the phone, with no server and no account: your music never leaves it. The model (84 MB) is downloaded once.
• A queue of songs that keeps working in the background, with the time left in the notification.
• Volume, solo and mute for every track, waveforms, a loop, and speed from 25 % to 150 % without changing the pitch.
• A metronome on the song's own beats and a four-beat count-in.
• A beat grid, zoom and a tuner; plugins: chords, song sections (intro, verse, chorus…), an equalizer, trim, and Practice to record yourself over the song.
• Sets of songs for each rehearsal or band, shared as a small file without the audio.
• Save your mix as FLAC and share the tracks.
• Keeps playing with the screen off, with lock-screen and headset controls.
• 26 languages, light and dark themes, no ads.

Separation takes time on a phone: on a budget phone about five minutes per minute of music. Needs Android 10 or later; 4 GB of RAM or more is recommended.

### Albanian (sq)

**Short:** Për muzikantë: lustro pjesën tënde në këngët që do. Falas, pa reklama

**Full:**

Një mjet ushtrimi falas për muzikantët, pa reklama. Merr një këngë që të pëlqen, hiq zërin e instrumentit tënd dhe lustro pjesën tënde me pjesën tjetër të grupit — më ngadalë, në përsëritje, me metronom. Einspila e ndan këngën në katër pista — vokalin, baterinë, basin dhe gjithçka tjetër — drejtpërdrejt në telefonin tënd.

• Hap skedarët e tu audio dhe video, nga zgjedhësi i skedarëve ose përmes Ndaj nga një aplikacion tjetër.
• E ndan në telefon, pa server dhe pa llogari: muzika jote nuk largohet prej tij. Modeli (84 MB) shkarkohet një herë.
• Një radhë këngësh që vazhdon të punojë në sfond, me kohën e mbetur te njoftimi.
• Volum, solo dhe heshtje për çdo pistë, forma vale, përsëritje e një pjese dhe shpejtësi nga 25 % deri në 150 % pa ndryshuar lartësinë e zërit.
• Një metronom mbi rrahjet e vetë këngës dhe një numërim prej katër rrahjesh para nisjes.
• Rrjeta e rrahjeve, zmadhimi dhe akorduesi; shtesa: akordet, pjesët e këngës (hyrja, strofa, refreni…), barazues, shkurtim dhe Ushtrimi për ta regjistruar veten mbi këngë.
• Repertorë këngësh për çdo provë ose grup, që i ndan si një skedar të vogël pa audio.
• Ruaje miksin si FLAC dhe ndaji pistat.
• Vazhdon të luajë me ekran të fikur, me kontrolle në ekranin e kyçjes dhe nga kufjet.
• 26 gjuhë, temë e çelët dhe e errët, pa reklama.

Ndarja në telefon kërkon kohë: në një telefon të lirë rreth pesë minuta për çdo minutë muzike. Kërkon Android 10 ose më të ri; rekomandohen 4 GB RAM ose më shumë.

### Arabic (ar)

**Short:** أداة تدريب للموسيقيين: أتقن جزءك في الأغاني التي تحبها. مجانية وبلا إعلانات

**Full:**

أداة تدريب مجانية للموسيقيين، بلا إعلانات. اختر أغنية تحبها، واكتم آلتك، وأتقن جزءك مع بقية الفرقة — أبطأ، وفي حلقة، ومع مترونوم. يفصل Einspila الأغنية إلى أربعة مسارات — الغناء والطبول والباص وكل ما تبقى — على هاتفك مباشرة.

• يفتح ملفات الصوت والفيديو الخاصة بك، من منتقي الملفات أو عبر «مشاركة» من تطبيق آخر.
• يفصل على الهاتف، بلا خادم ولا حساب: موسيقاك لا تغادره. يُنزَّل النموذج (84 ميغابايت) مرة واحدة.
• قائمة انتظار للأغاني تواصل العمل في الخلفية، مع الوقت المتبقي في الإشعار.
• مستوى الصوت والعزف المنفرد والكتم لكل مسار، وأشكال الموجات، وتكرار مقطع، وسرعة من 25 % إلى 150 % دون تغيير طبقة الصوت.
• مترونوم على إيقاع الأغنية نفسها وعدّ تمهيدي من أربع ضربات.
• شبكة الإيقاع والتكبير والموالف؛ وإضافات: الأكوردات، وأقسام الأغنية (المقدمة، المقطع، اللازمة…)، ومعادل صوت، وقصّ، و«التمرين» لتسجيل نفسك فوق الأغنية.
• مجموعات أغانٍ لكل بروفة أو فرقة، تشاركها كملف صغير بلا صوت.
• احفظ المزيج بصيغة FLAC وشارك المسارات.
• يواصل التشغيل والشاشة مطفأة، مع أزرار التحكم على شاشة القفل وفي سماعة الرأس.
• 26 لغة، ومظهر فاتح وداكن، بلا إعلانات.

يستغرق الفصل وقتًا على الهاتف: نحو خمس دقائق لكل دقيقة موسيقى على هاتف اقتصادي. يتطلب Android 10 أو أحدث، ويُنصح بذاكرة RAM سعتها 4 غيغابايت أو أكثر.

### Belarusian (be)

**Short:** Для музыкантаў: адточвайце сваю партыю ў любімых песнях. Бясплатна, без рэкламы

**Full:**

Бясплатны інструмент для заняткаў музыкай, без рэкламы. Вазьміце любімую песню, выключыце свой інструмент і адточвайце сваю партыю разам з астатнім гуртом — павольней, у цыкле, з метраномам. Einspila дзеліць песню на чатыры дарожкі — вакал, барабаны, бас і ўсё астатняе — проста на вашым тэлефоне.

• Адкрывае вашы ўласныя аўдыя- і відэафайлы — з выбару файлаў або праз «Абагуліць» у іншай праграме.
• Раздзяляе на тэлефоне, без сервера і без уліковага запісу: ваша музыка не пакідае яго. Мадэль (84 МБ) спампоўваецца адзін раз.
• Чарга песень працуе ў фоне, а ў апавяшчэнні відаць, колькі часу засталося.
• Гучнасць, сола і заглушэнне для кожнай дарожкі, хвалевыя формы, паўтор фрагмента і хуткасць ад 25 % да 150 % без змены вышыні гуку.
• Метраном па долях самой песні і адлік на чатыры долі перад пачаткам.
• Сетка доляў, маштаб і цюнер; плагіны: акорды, часткі песні (уступ, куплет, прыпеў…), эквалайзер, абрэзка і «Практыка», каб запісаць сябе паверх песні.
• Наборы песень для кожнай рэпетыцыі ці калектыву — дзяліцеся імі невялікім файлам без аўдыя.
• Захоўвайце мікс у FLAC і абагульвайце дарожкі.
• Іграе з выключаным экранам, з кіраваннем на экране блакіроўкі і з навушнікаў.
• 26 моў, светлая і цёмная тэмы, без рэкламы.

На тэлефоне раздзяленне займае час: на бюджэтным тэлефоне каля пяці хвілін на хвіліну музыкі. Патрэбны Android 10 або навейшы; рэкамендуецца 4 ГБ аператыўнай памяці або больш.

### Bosnian (bs)

**Short:** Za muzičare: izbrusite dionicu u omiljenim pjesmama. Besplatno, bez reklama

**Full:**

Besplatan alat za vježbanje za muzičare, bez reklama. Uzmite pjesmu koju volite, utišajte svoj instrument i brusite svoju dionicu s ostatkom benda — sporije, u petlji, uz metronom. Einspila dijeli pjesmu na četiri trake — vokal, bubnjeve, bas i sve ostalo — direktno na vašem telefonu.

• Otvara vaše vlastite audio i video datoteke, iz izbornika datoteka ili preko opcije Dijeli u drugoj aplikaciji.
• Razdvaja na telefonu, bez servera i bez računa: vaša muzika ga ne napušta. Model (84 MB) se preuzima jednom.
• Red pjesama koji nastavlja raditi u pozadini, s preostalim vremenom u obavještenju.
• Jačina, solo i utišavanje za svaku traku, valni oblici, ponavljanje dijela i brzina od 25 % do 150 % bez promjene visine tona.
• Metronom na otkucajima same pjesme i odbrojavanje od četiri otkucaja prije početka.
• Mreža otkucaja, zumiranje i štimer; dodaci: akordi, dijelovi pjesme (uvod, strofa, refren…), ekvilajzer, skraćivanje i Vježba za snimanje sebe preko pjesme.
• Repertoari pjesama za svaku probu ili bend, koje dijelite kao malu datoteku bez zvuka.
• Sačuvajte miks kao FLAC i dijelite trake.
• Svira i s ugašenim ekranom, s kontrolama na zaključanom ekranu i na slušalicama.
• 26 jezika, svijetla i tamna tema, bez reklama.

Razdvajanje na telefonu traje: na jeftinijem telefonu oko pet minuta po minuti muzike. Potreban je Android 10 ili noviji; preporučuje se 4 GB RAM-a ili više.

### Bulgarian (bg)

**Short:** За музиканти: шлифовайте партията си в любими песни. Безплатно, без реклами

**Full:**

Безплатен инструмент за упражнения за музиканти, без реклами. Вземете любима песен, заглушете своя инструмент и шлифовайте партията си с останалата част от групата — по-бавно, в цикъл, с метроном. Einspila разделя песента на четири писти — вокал, барабани, бас и всичко останало — направо на телефона ви.

• Отваря ваши собствени аудио и видео файлове — от избора на файлове или чрез „Споделяне“ от друго приложение.
• Разделя на телефона, без сървър и без профил: музиката ви не го напуска. Моделът (84 MB) се изтегля веднъж.
• Опашка от песни, която продължава да работи на заден план, с оставащото време в известието.
• Сила на звука, соло и заглушаване за всяка писта, вълнови форми, повторение на откъс и скорост от 25 % до 150 % без промяна на височината.
• Метроном по ударите на самата песен и броене от четири удара преди началото.
• Мрежа на ударите, мащаб и тунер; добавки: акорди, части на песента (интро, куплет, припев…), еквалайзер, отрязване и „Упражнение“ за запис на себе си върху песента.
• Сетове от песни за всяка репетиция или група, които споделяте като малък файл без аудио.
• Запазете микса като FLAC и споделяйте пистите.
• Свири и при изключен екран, с управление от заключения екран и от слушалките.
• 26 езика, светла и тъмна тема, без реклами.

Разделянето на телефона отнема време: на бюджетен телефон около пет минути за минута музика. Нужен е Android 10 или по-нов; препоръчват се 4 GB RAM или повече.

### Catalan (ca)

**Short:** Per a músics: perfecciona la teva part en cançons. Gratis, sense anuncis

**Full:**

Una eina de pràctica gratuïta per a músics, sense anuncis. Tria una cançó que t'agradi, silencia el teu instrument i perfecciona la teva part amb la resta de la banda — més a poc a poc, en bucle, amb metrònom. Einspila separa la cançó en quatre pistes — veu, bateria, baix i tota la resta — directament al teu telèfon.

• Obre els teus propis fitxers d'àudio i de vídeo, des del selector de fitxers o amb Comparteix des d'una altra aplicació.
• Separa al telèfon, sense servidor ni compte: la teva música no en surt mai. El model (84 MB) es baixa una sola vegada.
• Una cua de cançons que continua treballant en segon pla, amb el temps restant a la notificació.
• Volum, solo i silenci per a cada pista, formes d'ona, un bucle i velocitat del 25 % al 150 % sense canviar el to.
• Un metrònom sobre els temps de la mateixa cançó i un compte enrere de quatre temps.
• Una graella de temps, zoom i un afinador; connectors: acords, seccions de la cançó (introducció, estrofa, tornada…), un equalitzador, retall i Pràctica per enregistrar-te sobre la cançó.
• Repertoris de cançons per a cada assaig o grup, que comparteixes com un petit fitxer sense àudio.
• Desa la teva mescla en FLAC i comparteix les pistes.
• Continua sonant amb la pantalla apagada, amb controls a la pantalla de bloqueig i als auriculars.
• 26 idiomes, tema clar i fosc, sense anuncis.

Separar triga una estona en un telèfon: en un telèfon econòmic, uns cinc minuts per minut de música. Cal Android 10 o posterior; es recomanen 4 GB de RAM o més.

### Chinese, Simplified (zh)

**Short:** 音乐人的练习工具：在喜爱的歌曲中打磨你的声部。免费，无广告

**Full:**

一款免费、无广告的音乐人练习工具。选一首你喜爱的歌，静音你的乐器，和乐队其他成员一起打磨你的声部——放慢、循环、配合节拍器。Einspila 直接在你的手机上把歌曲分离成四个音轨——人声、鼓、贝斯和其余所有声音。

• 打开你自己的音频和视频文件：从文件选择器，或从其他应用“分享”过来。
• 在手机上分离，无需服务器，无需账号：你的音乐不会离开手机。模型（84 MB）只需下载一次。
• 歌曲队列在后台持续运行，通知中显示剩余时间。
• 每条音轨都有音量、独奏和静音，显示波形，可循环一段，速度可在 25% 到 150% 之间调节且不改变音高。
• 按歌曲本身节拍走的节拍器，开始前有四拍预备。
• 节拍网格、缩放和调音器；插件：和弦、歌曲段落（前奏、主歌、副歌…）、均衡器、裁剪，以及可在歌曲上录下自己演奏的“练习”。
• 为每次排练或每个乐队建立歌单，并以不含音频的小文件分享。
• 把混音保存为 FLAC，并分享各条音轨。
• 锁屏后继续播放，可用锁屏界面和耳机控制。
• 26 种语言，浅色和深色主题，无广告。

在手机上分离需要一些时间：入门级手机上每分钟音乐约需五分钟。需要 Android 10 或更高版本；建议 4 GB 或以上内存。

### Croatian (hr)

**Short:** Za glazbenike: izbrusite dionicu u omiljenim pjesmama. Besplatno, bez reklama

**Full:**

Besplatan alat za vježbanje za glazbenike, bez reklama. Uzmite pjesmu koju volite, utišajte svoj instrument i brusite svoju dionicu s ostatkom benda — sporije, u petlji, uz metronom. Einspila dijeli pjesmu na četiri trake — vokal, bubnjeve, bas i sve ostalo — izravno na vašem telefonu.

• Otvara vaše vlastite audio i video datoteke, iz odabira datoteka ili putem Dijeli iz druge aplikacije.
• Razdvaja na telefonu, bez poslužitelja i bez računa: vaša glazba ga ne napušta. Model (84 MB) preuzima se jednom.
• Red pjesama koji nastavlja raditi u pozadini, s preostalim vremenom u obavijesti.
• Glasnoća, solo i utišavanje za svaku traku, valni oblici, ponavljanje dijela i brzina od 25 % do 150 % bez promjene visine tona.
• Metronom na udarcima same pjesme i odbrojavanje od četiri udarca prije početka.
• Mreža udaraca, zumiranje i ugađač; dodaci: akordi, dijelovi pjesme (uvod, kitica, refren…), ekvilizator, rezanje i Vježba za snimanje sebe preko pjesme.
• Repertoari pjesama za svaku probu ili bend, koje dijelite kao malu datoteku bez zvuka.
• Spremite miks kao FLAC i dijelite trake.
• Svira i s ugašenim zaslonom, s kontrolama na zaključanom zaslonu i na slušalicama.
• 26 jezika, svijetla i tamna tema, bez oglasa.

Razdvajanje na telefonu traje: na pristupačnom telefonu oko pet minuta po minuti glazbe. Potreban je Android 10 ili noviji; preporučuje se 4 GB RAM-a ili više.

### Czech (cs)

**Short:** Pro muzikanty: vypilujte svůj part v oblíbených písních. Zdarma, bez reklam

**Full:**

Bezplatný nástroj na cvičení pro muzikanty, bez reklam. Vezměte oblíbenou píseň, ztlumte svůj nástroj a vypilujte svůj part se zbytkem kapely — pomaleji, ve smyčce, s metronomem. Einspila rozdělí píseň na čtyři stopy — zpěv, bicí, basu a všechno ostatní — přímo ve vašem telefonu.

• Otevírá vaše vlastní zvukové a video soubory, z výběru souborů nebo přes Sdílet z jiné aplikace.
• Rozděluje v telefonu, bez serveru a bez účtu: vaše hudba ho neopustí. Model (84 MB) se stáhne jednou.
• Fronta skladeb, která pracuje i na pozadí, se zbývajícím časem v oznámení.
• Hlasitost, sólo a ztlumení pro každou stopu, průběhy vln, smyčka a rychlost od 25 % do 150 % beze změny výšky tónu.
• Metronom podle dob samotné skladby a předtaktí na čtyři doby.
• Mřížka dob, přiblížení a ladička; pluginy: akordy, části skladby (úvod, sloka, refrén…), ekvalizér, oříznutí a Cvičení pro nahrání sebe přes skladbu.
• Setlisty skladeb pro každou zkoušku nebo kapelu, které sdílíte jako malý soubor bez zvuku.
• Uložte svůj mix jako FLAC a sdílejte stopy.
• Hraje i se zhasnutou obrazovkou, s ovládáním na zamčené obrazovce a ze sluchátek.
• 26 jazyků, světlý a tmavý motiv, bez reklam.

Rozdělení v telefonu chvíli trvá: na levném telefonu asi pět minut na minutu hudby. Vyžaduje Android 10 nebo novější; doporučujeme 4 GB RAM nebo více.

### Danish (da)

**Short:** Øveværktøj til musikere: øv din stemme i yndlingssange. Gratis, ingen reklamer

**Full:**

Et gratis øveværktøj til musikere, uden reklamer. Tag en sang, du elsker, slå dit instrument fra, og finpuds din stemme sammen med resten af bandet — langsommere, i loop, med metronom. Einspila deler sangen op i fire spor — vokal, trommer, bas og alt det andet — direkte på din telefon.

• Åbner dine egne lyd- og videofiler, fra filvælgeren eller via Del i en anden app.
• Deler op på telefonen, uden server og uden konto: din musik forlader den aldrig. Modellen (84 MB) hentes én gang.
• En kø af sange, der arbejder videre i baggrunden, med den resterende tid i notifikationen.
• Lydstyrke, solo og mute for hvert spor, bølgeformer, en løkke og hastighed fra 25 % til 150 % uden at ændre tonehøjden.
• En metronom på sangens egne taktslag og en indtælling på fire slag.
• Et taktslagsgitter, zoom og et stemmeapparat; plugins: akkorder, sangens dele (intro, vers, omkvæd…), en equalizer, beskæring og Øvning, så du kan optage dig selv oven på sangen.
• Setlister til hver prøve eller hvert band, som du deler som en lille fil uden lyd.
• Gem dit mix som FLAC, og del sporene.
• Spiller videre med skærmen slukket, med betjening fra låseskærmen og headsettet.
• 26 sprog, lyst og mørkt tema, ingen reklamer.

Opdelingen tager tid på en telefon: på en billig telefon cirka fem minutter pr. minut musik. Kræver Android 10 eller nyere; 4 GB RAM eller mere anbefales.

### Dutch (nl)

**Short:** Voor muzikanten: schaaf je partij bij in favoriete nummers. Gratis, geen reclame

**Full:**

Een gratis oefentool voor muzikanten, zonder reclame. Neem een nummer dat je mooi vindt, zet je instrument uit en schaaf je partij bij met de rest van de band — langzamer, in een loop, met een metronoom. Einspila splitst het nummer in vier sporen — zang, drums, bas en al de rest — rechtstreeks op je telefoon.

• Opent je eigen audio- en videobestanden, via de bestandskiezer of via Delen vanuit een andere app.
• Splitst op de telefoon, zonder server en zonder account: je muziek verlaat hem nooit. Het model (84 MB) wordt één keer gedownload.
• Een wachtrij van nummers die op de achtergrond doorwerkt, met de resterende tijd in de melding.
• Volume, solo en dempen per spoor, golfvormen, een lus en een snelheid van 25 % tot 150 % zonder dat de toonhoogte verandert.
• Een metronoom op de tellen van het nummer zelf en een aftelling van vier tellen.
• Een tellenraster, zoomen en een stemapparaat; plug-ins: akkoorden, delen van het nummer (intro, couplet, refrein…), een equalizer, inkorten en Oefenen om jezelf over het nummer op te nemen.
• Setlijsten voor elke repetitie of band, die je deelt als een klein bestand zonder audio.
• Sla je mix op als FLAC en deel de sporen.
• Speelt door met het scherm uit, met bediening op het vergrendelscherm en via je headset.
• 26 talen, licht en donker thema, geen advertenties.

Splitsen kost tijd op een telefoon: op een budgettoestel ongeveer vijf minuten per minuut muziek. Vereist Android 10 of nieuwer; 4 GB RAM of meer wordt aanbevolen.

### Galician (gl)

**Short:** Para músicos: perfecciona a túa parte nas túas cancións. De balde, sen anuncios

**Full:**

Unha ferramenta de práctica de balde para músicos, sen anuncios. Escolle unha canción que che guste, silencia o teu instrumento e perfecciona a túa parte co resto da banda — máis amodo, en bucle, con metrónomo. Einspila separa a canción en catro pistas — voz, batería, baixo e todo o demais — directamente no teu teléfono.

• Abre os teus propios ficheiros de audio e vídeo, desde o selector de ficheiros ou con Compartir noutra aplicación.
• Separa no teléfono, sen servidor e sen conta: a túa música nunca sae del. O modelo (84 MB) descárgase unha soa vez.
• Unha cola de cancións que segue traballando en segundo plano, co tempo restante na notificación.
• Volume, solo e silencio para cada pista, formas de onda, un bucle e velocidade do 25 % ao 150 % sen cambiar o ton.
• Un metrónomo sobre os tempos da propia canción e unha conta previa de catro tempos.
• Unha grade de tempos, zoom e un afinador; complementos: acordes, seccións da canción (introdución, estrofa, refrán…), un ecualizador, recorte e Práctica para gravarte sobre a canción.
• Repertorios de cancións para cada ensaio ou grupo, que compartes como un pequeno ficheiro sen audio.
• Garda a túa mestura en FLAC e comparte as pistas.
• Segue soando coa pantalla apagada, con controis na pantalla de bloqueo e nos auriculares.
• 26 idiomas, tema claro e escuro, sen anuncios.

Separar leva tempo nun teléfono: nun teléfono económico, uns cinco minutos por minuto de música. Precisa Android 10 ou posterior; recoméndanse 4 GB de RAM ou máis.

### German (de)

**Short:** Für Musiker: feile an deinem Part in Lieblingssongs. Kostenlos, ohne Werbung

**Full:**

Ein kostenloses Übungstool für Musiker, ohne Werbung. Nimm einen Song, den du liebst, schalte dein Instrument stumm und feile mit dem Rest der Band an deinem Part — langsamer, im Loop, mit Metronom. Einspila zerlegt den Song in vier Spuren — Gesang, Schlagzeug, Bass und alles Übrige — direkt auf deinem Telefon.

• Öffnet deine eigenen Audio- und Videodateien, aus der Dateiauswahl oder über „Teilen“ in einer anderen App.
• Trennt auf dem Handy, ohne Server und ohne Konto: Deine Musik verlässt es nie. Das Modell (84 MB) wird einmal geladen.
• Eine Warteschlange von Songs, die im Hintergrund weiterarbeitet, mit der Restzeit in der Benachrichtigung.
• Lautstärke, Solo und Stumm für jede Spur, Wellenformen, eine Schleife und Tempo von 25 % bis 150 % ohne Änderung der Tonhöhe.
• Ein Metronom auf den Schlägen des Songs selbst und ein Einzählen über vier Schläge.
• Ein Taktraster, Zoom und ein Stimmgerät; Plugins: Akkorde, Songteile (Intro, Strophe, Refrain…), ein Equalizer, Zuschneiden und Üben, um dich selbst über dem Song aufzunehmen.
• Setlisten für jede Probe oder Band, die du als kleine Datei ohne Audio teilst.
• Speichere deinen Mix als FLAC und teile die Spuren.
• Spielt bei ausgeschaltetem Bildschirm weiter, mit Steuerung auf dem Sperrbildschirm und am Headset.
• 26 Sprachen, helles und dunkles Design, keine Werbung.

Die Trennung braucht auf dem Handy Zeit: auf einem günstigen Handy etwa fünf Minuten pro Minute Musik. Benötigt Android 10 oder neuer; 4 GB RAM oder mehr werden empfohlen.

### Greek (el)

**Short:** Εξασκήστε το μέρος σας σε αγαπημένα τραγούδια. Δωρεάν, χωρίς διαφημίσεις

**Full:**

Ένα δωρεάν εργαλείο εξάσκησης για μουσικούς, χωρίς διαφημίσεις. Πάρτε ένα τραγούδι που αγαπάτε, σιγάστε το όργανό σας και τελειοποιήστε το μέρος σας με την υπόλοιπη μπάντα — πιο αργά, σε λούπα, με μετρονόμο. Το Einspila χωρίζει το τραγούδι σε τέσσερα κανάλια — φωνή, ντραμς, μπάσο και όλα τα υπόλοιπα — απευθείας στο τηλέφωνό σας.

• Ανοίγει τα δικά σας αρχεία ήχου και βίντεο, από την επιλογή αρχείων ή μέσω «Κοινοποίηση» από άλλη εφαρμογή.
• Κάνει τον διαχωρισμό στο τηλέφωνο, χωρίς διακομιστή και χωρίς λογαριασμό: η μουσική σας δεν φεύγει ποτέ από αυτό. Το μοντέλο (84 MB) κατεβαίνει μία φορά.
• Μια ουρά τραγουδιών που συνεχίζει να δουλεύει στο παρασκήνιο, με τον χρόνο που απομένει στην ειδοποίηση.
• Ένταση, σόλο και σίγαση για κάθε κανάλι, κυματομορφές, επανάληψη τμήματος και ταχύτητα από 25 % έως 150 % χωρίς αλλαγή τονικότητας.
• Ένας μετρονόμος στους χτύπους του ίδιου του τραγουδιού και μέτρημα τεσσάρων χτύπων πριν την αρχή.
• Πλέγμα χτύπων, μεγέθυνση και κουρδιστήρι· πρόσθετα: συγχορδίες, μέρη του τραγουδιού (εισαγωγή, στροφή, ρεφρέν…), ισοσταθμιστής, περικοπή και Εξάσκηση για να ηχογραφήσετε τον εαυτό σας πάνω στο τραγούδι.
• Ρεπερτόρια τραγουδιών για κάθε πρόβα ή συγκρότημα, που τα μοιράζεστε ως μικρό αρχείο χωρίς ήχο.
• Αποθηκεύστε τη μίξη σας ως FLAC και μοιραστείτε τα κανάλια.
• Συνεχίζει να παίζει με σβηστή οθόνη, με χειριστήρια στην οθόνη κλειδώματος και στα ακουστικά.
• 26 γλώσσες, φωτεινό και σκοτεινό θέμα, χωρίς διαφημίσεις.

Ο διαχωρισμός θέλει χρόνο στο τηλέφωνο: σε οικονομικό τηλέφωνο περίπου πέντε λεπτά ανά λεπτό μουσικής. Απαιτεί Android 10 ή νεότερο· συνιστώνται 4 GB RAM ή περισσότερα.

### Hebrew (he)

**Short:** כלי תרגול למוזיקאים: שפרו את התפקיד שלכם בשירים שאתם אוהבים. חינם, בלי פרסומות

**Full:**

כלי תרגול חינמי למוזיקאים, בלי פרסומות. בחרו שיר שאתם אוהבים, השתיקו את הכלי שלכם ושפרו את התפקיד שלכם עם שאר הלהקה — לאט יותר, בלולאה, עם מטרונום. Einspila מפריד את השיר לארבעה ערוצים — שירה, תופים, בס וכל השאר — ישירות בטלפון שלכם.

• פותח את קובצי האודיו והווידאו שלכם, מבוחר הקבצים או דרך „שיתוף” מאפליקציה אחרת.
• ההפרדה נעשית בטלפון, בלי שרת ובלי חשבון: המוזיקה שלכם לא יוצאת ממנו. המודל (84 MB) יורד פעם אחת.
• תור שירים שממשיך לעבוד ברקע, עם הזמן שנותר בהתראה.
• עוצמה, סולו והשתקה לכל ערוץ, צורות גל, לולאה ומהירות מ־25% עד 150% בלי לשנות את גובה הצליל.
• מטרונום על הפעמות של השיר עצמו וספירה של ארבע פעמות לפני ההתחלה.
• רשת פעמות, זום וטיונר; תוספים: אקורדים, חלקי השיר (פתיחה, בית, פזמון…), אקולייזר, חיתוך ו„תרגול” כדי להקליט את עצמכם מעל השיר.
• סטים של שירים לכל חזרה או להקה, שמשתפים כקובץ קטן בלי שמע.
• שמרו את המיקס כ־FLAC ושתפו את הערוצים.
• ממשיך לנגן כשהמסך כבוי, עם שליטה ממסך הנעילה ומהאוזניות.
• 26 שפות, ערכת נושא בהירה וכהה, בלי פרסומות.

ההפרדה לוקחת זמן בטלפון: בטלפון זול כחמש דקות לכל דקת מוזיקה. נדרש Android 10 ומעלה; מומלץ זיכרון RAM של 4 GB ומעלה.

### Hindi (hi)

**Short:** संगीतकारों के लिए: पसंदीदा गानों में अपना हिस्सा निखारें। मुफ़्त, बिना विज्ञापन

**Full:**

संगीतकारों के लिए एक मुफ़्त अभ्यास टूल, बिना विज्ञापन। अपना पसंदीदा गाना लें, अपना वाद्य म्यूट करें और बाकी बैंड के साथ अपना हिस्सा निखारें — धीमा, लूप में, मेट्रोनोम के साथ। Einspila गाने को सीधे आपके फ़ोन पर चार ट्रैक में अलग करता है — वोकल, ड्रम, बास और बाकी सब।

• आपकी अपनी ऑडियो और वीडियो फ़ाइलें खोलता है, फ़ाइल चुनने वाले से या किसी दूसरे ऐप से «शेयर» करके।
• फ़ोन पर ही अलग करता है, बिना सर्वर और बिना खाते के: आपका संगीत फ़ोन से बाहर नहीं जाता। मॉडल (84 MB) एक बार डाउनलोड होता है।
• गानों की कतार जो बैकग्राउंड में चलती रहती है, सूचना में बचा हुआ समय दिखता है।
• हर ट्रैक के लिए वॉल्यूम, सोलो और म्यूट, वेवफ़ॉर्म, लूप और 25 % से 150 % तक की गति, सुर बदले बिना।
• गाने की अपनी बीट पर मेट्रोनोम और शुरू करने से पहले चार बीट की गिनती।
• बीट ग्रिड, ज़ूम और ट्यूनर; प्लगइन: कॉर्ड, गाने के हिस्से (इंट्रो, अंतरा, कोरस…), इक्वलाइज़र, ट्रिम और गाने के ऊपर खुद को रिकॉर्ड करने के लिए «अभ्यास»।
• हर रिहर्सल या बैंड के लिए गानों के सेट, जिन्हें बिना ऑडियो की छोटी फ़ाइल के रूप में साझा करें।
• अपना मिक्स FLAC के रूप में सहेजें और ट्रैक शेयर करें।
• स्क्रीन बंद होने पर भी बजता रहता है, लॉक स्क्रीन और हेडसेट से कंट्रोल के साथ।
• 26 भाषाएँ, हल्की और गहरी थीम, कोई विज्ञापन नहीं।

फ़ोन पर अलग करने में समय लगता है: सस्ते फ़ोन पर संगीत के हर मिनट के लिए लगभग पाँच मिनट। Android 10 या नया ज़रूरी है; 4 GB या उससे ज़्यादा RAM की सलाह दी जाती है।

### Lithuanian (lt)

**Short:** Muzikantams: tobulinkite savo partiją mėgstamose dainose. Nemokama, be reklamų

**Full:**

Nemokamas pratybų įrankis muzikantams, be reklamų. Paimkite mėgstamą dainą, nutildykite savo instrumentą ir tobulinkite savo partiją su likusia grupe — lėčiau, kartojant, su metronomu. Einspila išskaido dainą į keturis takelius — vokalą, būgnus, bosą ir visa kita — tiesiai jūsų telefone.

• Atidaro jūsų pačių garso ir vaizdo failus — iš failų pasirinkimo arba per „Bendrinti“ kitoje programėlėje.
• Išskaido telefone, be serverio ir be paskyros: jūsų muzika jo nepalieka. Modelis (84 MB) atsisiunčiamas vieną kartą.
• Dainų eilė, kuri dirba fone, o pranešime matosi likęs laikas.
• Kiekvieno takelio garsumas, solo ir nutildymas, bangų formos, ištraukos kartojimas ir greitis nuo 25 % iki 150 % nekeičiant tono aukščio.
• Metronomas pagal pačios dainos dūžius ir keturių dūžių atskaita prieš pradžią.
• Dūžių tinklelis, mastelis ir derintuvas; papildiniai: akordai, dainos dalys (įžanga, posmas, priedainis…), ekvalaizeris, apkarpymas ir „Pratybos“, kad įsirašytumėte save ant dainos.
• Dainų repertuarai kiekvienai repeticijai ar grupei, kuriais dalijatės kaip nedideliu failu be garso.
• Išsaugokite miksą FLAC formatu ir bendrinkite takelius.
• Groja ir išjungus ekraną, su valdymu užrakinimo ekrane ir ausinėse.
• 26 kalbos, šviesi ir tamsi tema, jokių reklamų.

Išskaidymas telefone užtrunka: pigiame telefone apie penkias minutes vienai muzikos minutei. Reikia Android 10 ar naujesnės; rekomenduojama 4 GB RAM ar daugiau.

### Macedonian (mk)

**Short:** За музичари: усовршете ја деоницата во омилени песни. Бесплатно, без реклами

**Full:**

Бесплатна алатка за вежбање за музичари, без реклами. Земете песна што ја сакате, исклучете го вашиот инструмент и усовршувајте ја вашата деоница со остатокот од бендот — побавно, во јамка, со метроном. Einspila ја дели песната на четири траки — вокал, тапани, бас и сè останато — директно на вашиот телефон.

• Ги отвора вашите сопствени аудио и видео датотеки, од изборот на датотеки или преку „Сподели“ од друга апликација.
• Разделува на телефонот, без сервер и без сметка: вашата музика не го напушта. Моделот (84 MB) се презема еднаш.
• Редица песни што продолжува да работи во позадина, со преостанатото време во известувањето.
• Јачина, соло и стишување за секоја трака, бранови форми, повторување дел и брзина од 25 % до 150 % без промена на висината на тонот.
• Метроном на ударите на самата песна и одбројување од четири удари пред почетокот.
• Мрежа на удари, зумирање и штимер; додатоци: акорди, делови на песната (вовед, строфа, рефрен…), еквилајзер, кратење и „Вежбање“ за да се снимите себеси врз песната.
• Репертоари на песни за секоја проба или бенд, што ги споделувате како мала датотека без звук.
• Зачувајте го миксот како FLAC и споделувајте ги траките.
• Свири и со исклучен екран, со контроли на заклучениот екран и на слушалките.
• 26 јазици, светла и темна тема, без реклами.

Разделувањето на телефон трае: на поевтин телефон околу пет минути за минута музика. Потребен е Android 10 или понов; се препорачуваат 4 GB RAM или повеќе.

### Norwegian (nb)

**Short:** For musikere: finpuss stemmen din i sanger du elsker. Gratis, uten reklame

**Full:**

Et gratis øveverktøy for musikere, uten reklame. Ta en sang du elsker, slå av instrumentet ditt og finpuss stemmen din sammen med resten av bandet — saktere, i loop, med metronom. Einspila deler sangen i fire spor — vokal, trommer, bass og alt det andre — rett på telefonen din.

• Åpner dine egne lyd- og videofiler, fra filvelgeren eller via Del i en annen app.
• Deler på telefonen, uten server og uten konto: musikken din forlater den aldri. Modellen (84 MB) lastes ned én gang.
• En kø av sanger som jobber videre i bakgrunnen, med gjenstående tid i varselet.
• Volum, solo og demping for hvert spor, bølgeformer, en løkke og hastighet fra 25 % til 150 % uten å endre tonehøyden.
• En metronom på sangens egne slag og en inntelling på fire slag.
• Et slagrutenett, zoom og et stemmeapparat; programtillegg: akkorder, sangens deler (intro, vers, refreng…), en equalizer, trimming og Øving for å ta opp deg selv over sangen.
• Setlister for hver øving eller hvert band, som du deler som en liten fil uten lyd.
• Lagre miksen som FLAC, og del sporene.
• Spiller videre med skjermen av, med kontroller på låseskjermen og i hodesettet.
• 26 språk, lyst og mørkt tema, ingen reklame.

Delingen tar tid på en telefon: på en rimelig telefon omtrent fem minutter per minutt musikk. Krever Android 10 eller nyere; 4 GB RAM eller mer anbefales.

### Russian (ru)

**Short:** Для музыкантов: оттачивайте свою партию в любимых песнях. Бесплатно, без рекламы

**Full:**

Бесплатный инструмент для занятий музыкой, без рекламы. Возьмите любимую песню, выключите свой инструмент и оттачивайте свою партию вместе с остальной группой — медленнее, по кругу, с метрономом. Einspila делит песню на четыре дорожки — вокал, барабаны, бас и всё остальное — прямо на вашем телефоне.

• Открывает ваши собственные аудио- и видеофайлы — из выбора файлов или через «Поделиться» в другом приложении.
• Разделяет на телефоне, без сервера и без аккаунта: ваша музыка не покидает его. Модель (84 МБ) скачивается один раз.
• Очередь песен работает в фоне, а в уведомлении видно, сколько времени осталось.
• Громкость, соло и заглушение для каждой дорожки, волновые формы, повтор фрагмента и скорость от 25 % до 150 % без изменения высоты звука.
• Метроном по долям самой песни и отсчёт на четыре доли перед началом.
• Сетка долей, масштаб и тюнер; плагины: аккорды, части песни (вступление, куплет, припев…), эквалайзер, обрезка и «Практика», чтобы записать себя поверх песни.
• Наборы песен для каждой репетиции или коллектива — делитесь ими небольшим файлом без аудио.
• Сохраняйте микс в FLAC и делитесь дорожками.
• Играет с выключенным экраном, с управлением на экране блокировки и с наушников.
• 26 языков, светлая и тёмная темы, без рекламы.

На телефоне разделение занимает время: на бюджетном телефоне около пяти минут на минуту музыки. Нужен Android 10 или новее; рекомендуется 4 ГБ оперативной памяти или больше.

### Serbian (sr)

**Short:** За музичаре: усавршите своју деоницу у омиљеним песмама. Бесплатно, без реклама

**Full:**

Бесплатан алат за вежбање за музичаре, без реклама. Узмите песму коју волите, утишајте свој инструмент и усавршавајте своју деоницу са остатком бенда — спорије, у петљи, уз метроном. Einspila дели песму на четири траке — вокал, бубњеве, бас и све остало — директно на вашем телефону.

• Отвара ваше сопствене аудио и видео датотеке, из избора датотека или преко „Дели“ из друге апликације.
• Раздваја на телефону, без сервера и без налога: ваша музика га не напушта. Модел (84 MB) се преузима једном.
• Ред песама који наставља да ради у позадини, са преосталим временом у обавештењу.
• Јачина, соло и утишавање за сваку траку, таласни облици, понављање дела и брзина од 25 % до 150 % без промене висине тона.
• Метроном на ударима саме песме и одбројавање од четири удара пре почетка.
• Мрежа удара, зумирање и штимер; додаци: акорди, делови песме (увод, строфа, рефрен…), еквилајзер, скраћивање и „Вежбање“ да снимите себе преко песме.
• Репертоари песама за сваку пробу или бенд, које делите као малу датотеку без звука.
• Сачувајте микс као FLAC и делите траке.
• Свира и са угашеним екраном, са контролама на закључаном екрану и на слушалицама.
• 26 језика, светла и тамна тема, без реклама.

Раздвајање на телефону траје: на јефтинијем телефону око пет минута по минуту музике. Потребан је Android 10 или новији; препоручује се 4 GB RAM-а или више.

### Slovak (sk)

**Short:** Pre muzikantov: vybrúste svoj part v obľúbených piesňach. Zadarmo, bez reklám

**Full:**

Bezplatný nástroj na cvičenie pre muzikantov, bez reklám. Vezmite obľúbenú pieseň, stlmte svoj nástroj a vybrúste svoj part so zvyškom kapely — pomalšie, v slučke, s metronómom. Einspila rozdelí pieseň na štyri stopy — spev, bicie, basu a všetko ostatné — priamo vo vašom telefóne.

• Otvára vaše vlastné zvukové a video súbory, z výberu súborov alebo cez Zdieľať z inej aplikácie.
• Rozdeľuje v telefóne, bez servera a bez účtu: vaša hudba ho neopustí. Model (84 MB) sa stiahne raz.
• Front skladieb, ktorý pracuje aj na pozadí, so zostávajúcim časom v upozornení.
• Hlasitosť, sólo a stlmenie pre každú stopu, priebehy vĺn, slučka a rýchlosť od 25 % do 150 % bez zmeny výšky tónu.
• Metronóm podľa dôb samotnej skladby a odpočítavanie na štyri doby.
• Mriežka dôb, priblíženie a ladička; doplnky: akordy, časti skladby (úvod, sloha, refrén…), ekvalizér, orezanie a Cvičenie na nahranie seba cez skladbu.
• Setlisty skladieb pre každú skúšku alebo kapelu, ktoré zdieľate ako malý súbor bez zvuku.
• Uložte svoj mix ako FLAC a zdieľajte stopy.
• Hrá aj so zhasnutou obrazovkou, s ovládaním na uzamknutej obrazovke a zo slúchadiel.
• 26 jazykov, svetlý a tmavý motív, bez reklám.

Rozdelenie v telefóne chvíľu trvá: na lacnom telefóne asi päť minút na minútu hudby. Vyžaduje Android 10 alebo novší; odporúča sa 4 GB RAM alebo viac.

### Slovenian (sl)

**Short:** Za glasbenike: izpilite part v najljubših skladbah. Brezplačno, brez oglasov

**Full:**

Brezplačno orodje za vadbo za glasbenike, brez oglasov. Vzemite skladbo, ki jo imate radi, utišajte svoj inštrument in izpilite svoj part z ostalim bendom — počasneje, v zanki, z metronomom. Einspila razdeli skladbo na štiri sledi — vokal, bobne, bas in vse ostalo — kar na vašem telefonu.

• Odpre vaše lastne zvočne in video datoteke, iz izbirnika datotek ali prek Deli iz druge aplikacije.
• Razdeli na telefonu, brez strežnika in brez računa: vaša glasba ga ne zapusti. Model (84 MB) se prenese enkrat.
• Čakalna vrsta skladb, ki dela tudi v ozadju, s preostalim časom v obvestilu.
• Glasnost, solo in utišanje za vsako sled, valovne oblike, zanka in hitrost od 25 % do 150 % brez spremembe višine tona.
• Metronom na udarcih same skladbe in odštevanje štirih udarcev pred začetkom.
• Mreža udarcev, povečava in uglaševalec; vtičniki: akordi, deli pesmi (uvod, kitica, refren…), izenačevalnik, obrezovanje in Vadba za snemanje sebe čez skladbo.
• Repertoarji pesmi za vsako vajo ali skupino, ki jih delite kot majhno datoteko brez zvoka.
• Shranite svoj miks kot FLAC in delite sledi.
• Igra tudi z ugasnjenim zaslonom, z upravljanjem na zaklenjenem zaslonu in na slušalkah.
• 26 jezikov, svetla in temna tema, brez oglasov.

Razdeljevanje na telefonu traja: na cenejšem telefonu približno pet minut za minuto glasbe. Potreben je Android 10 ali novejši; priporočeni so 4 GB RAM-a ali več.

### Spanish (es)

**Short:** Para músicos: perfecciona tu parte en canciones que amas. Gratis, sin anuncios

**Full:**

Una herramienta de práctica gratuita para músicos, sin anuncios. Elige una canción que te encante, silencia tu instrumento y perfecciona tu parte con el resto de la banda — más despacio, en bucle, con metrónomo. Einspila separa la canción en cuatro pistas — voz, batería, bajo y todo lo demás — directamente en tu teléfono.

• Abre tus propios archivos de audio y vídeo, desde el selector de archivos o con Compartir desde otra app.
• Separa en el teléfono, sin servidor y sin cuenta: tu música nunca sale de él. El modelo (84 MB) se descarga una sola vez.
• Una cola de canciones que sigue trabajando en segundo plano, con el tiempo restante en la notificación.
• Volumen, solo y silencio para cada pista, formas de onda, un bucle y velocidad del 25 % al 150 % sin cambiar el tono.
• Un metrónomo sobre los tiempos de la propia canción y una cuenta previa de cuatro tiempos.
• Una cuadrícula de tiempos, zoom y un afinador; complementos: acordes, secciones de la canción (intro, estrofa, estribillo…), un ecualizador, recorte y Práctica para grabarte sobre la canción.
• Repertorios de canciones para cada ensayo o grupo, que compartes como un pequeño archivo sin audio.
• Guarda tu mezcla en FLAC y comparte las pistas.
• Sigue sonando con la pantalla apagada, con controles en la pantalla de bloqueo y en los auriculares.
• 26 idiomas, tema claro y oscuro, sin anuncios.

Separar lleva tiempo en un teléfono: en un teléfono económico, unos cinco minutos por minuto de música. Requiere Android 10 o posterior; se recomiendan 4 GB de RAM o más.

### Ukrainian (uk)

**Short:** Для музикантів: відточуйте партію в улюблених піснях. Безкоштовно, без реклами

**Full:**

Безкоштовний інструмент для занять музикою, без реклами. Візьміть улюблену пісню, вимкніть свій інструмент і відточуйте свою партію разом з рештою гурту — повільніше, по колу, з метрономом. Einspila ділить пісню на чотири доріжки — вокал, барабани, бас і все інше — просто на вашому телефоні.

• Відкриває ваші власні аудіо- та відеофайли — з вибору файлів або через «Поділитися» в іншому застосунку.
• Розділяє на телефоні, без сервера й без облікового запису: ваша музика не залишає його. Модель (84 МБ) завантажується один раз.
• Черга пісень працює у фоні, а в сповіщенні видно, скільки часу лишилося.
• Гучність, соло й вимкнення звуку для кожної доріжки, хвильові форми, повтор фрагмента та швидкість від 25 % до 150 % без зміни висоти звуку.
• Метроном за долями самої пісні та відлік на чотири долі перед початком.
• Сітка доль, масштаб і тюнер; плагіни: акорди, частини пісні (вступ, куплет, приспів…), еквалайзер, обрізка і «Практика», щоб записати себе поверх пісні.
• Набори пісень для кожної репетиції чи колективу — діліться ними невеликим файлом без аудіо.
• Зберігайте мікс у FLAC і діліться доріжками.
• Грає з вимкненим екраном, з керуванням на екрані блокування та з навушників.
• 26 мов, світла й темна теми, без реклами.

На телефоні розділення потребує часу: на бюджетному телефоні близько п'яти хвилин на хвилину музики. Потрібен Android 10 або новіший; рекомендовано 4 ГБ оперативної пам'яті або більше.
