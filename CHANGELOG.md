# Changelog

## 2.1.1 (versionCode 17)

- Cíl **Oči** (režimy Barva, Rozostření, Pixelace, Černá, Glitch) kreslí jeden souvislý pruh přes obě oči (natočený podle linie očí), ne dva samostatné obdélníky. Cíl **Obě** = box obličeje + pruh. Stejná geometrie v náhledu, fotografii i videu.
- Paleta barev začíná **černou**; uložená volba (hodnota barvy) se zachová.
- Flavor `strict` jde zkompilovat: přímá závislost `androidx.exifinterface` (dřív ji přinášelo jen ML Kit).

## 2.1.0

- Nové: report jistoty detekce u videa z galerie + tlačítko „Zkontrolovat“ (editor skočí na pochybná místa).
- Nové: HDR (PQ/HLG) a 10bit videa se zpracují (tone-mapping na SDR 8 bit) místo odmítnutí.
- Nové: volitelné „Sledovat vyřazené tváře“ (přísné, s potvrzením a značením v reportu).
- Nové: varianta sestavení `strict` bez Google Play services, ML Kit, Firebase a oprávnění INTERNET (bez OCR veškerého textu).
- Testy: `HdrToneMapperTest`, `ProcessingReportTest`, `FollowExcludedTest`.
- Poznámka: kód a UI nebyly v tomto kroku sestaveny v Android Studiu (jen JVM testy čisté logiky).

## 2.0.2 (versionCode 15)

Oprava nativního pádu (SIGSEGV) při výběru a anonymizaci videa, zachyceného diagnostikou 2.0.1 (Xiaomi 2412DPC0AG, Android 17, MediaTek + Mali).

### Opraveno
- **Živý náhled se před offline zpracováním zastaví bezpečně:** analyzér se odpojí, počká se na rozpracovaný snímek a až potom se zavřou živé detektory (GPU FaceLandmarker, doplňkové detektory, model SPZ). Zavření i detekce jsou pod společným zámkem – už nelze zavřít nativní detektor uprostřed `detectAsync`. Dřív se zavíral souběžně se startem kodeků ve službě.
- **Nativní media API nejsou volaná souběžně:** miniatura videa, otevření zdroje, dotazy na kodeky a start kodeků jdou přes jeden zámek. Miniatura používá `ContentResolver.loadThumbnail` (Android 10+), záloha je jedna instance `MediaMetadataRetriever` s jedním release.
- Zdroje (`MediaExtractor`, `MediaCodec`) se uvolňují přesně jednou (`ReleaseOnce`); odstraněn dvojitý `release()` v přípravě zvuku a čtení po release.
- **Kodeky:** výběr rozměru výstupu bez výjimek (požadovaný → 16 → zmenšený → 1280×720 → 640×360); při selhání výchozího (hardwarového) kodeku se zkusí `c2.android.avc.encoder` / `OMX.google.h264.encoder` (video), `c2.android.aac.encoder` / `OMX.google.aac.encoder` (zvuk) a softwarový dekodér.
- Příprava zvuku: při chybě pokračuje bez zvuku a chyba se zapíše do Poslední chyby.

### Přidáno
- **Automatické pojistky:** po smrti procesu uprostřed zpracování videa se vypne GPU delegát živého náhledu (CPU); po dvou po sobě jdoucích úmrtích v kroku kodeku se použijí softwarové kodeky. Úspěšné zpracování počítadlo vynuluje; v Nastavení → Poslední chyba jde vše znovu povolit.
- **Přesnější diagnostika:** jemnější kroky ve stopě (miniatura, extraktor, výběr velikosti, vytvoření/spuštění kodeku s názvem, zvuk, první snímek) a čtení tombstonu z `ApplicationExitInfo` – signál a backtrace padlého vlákna místo výběru řetězců.

### Poznámky
- Příčina je PRAVDĚPODOBNÁ (souběh zavření živého GPU detektoru s analyzérem a startem kodeků), ne prokázaná; backtrace z příštího pádu (pokud nastane) ji potvrdí.

## 2.0.1 (versionCode 14)

Oprava / diagnostika pádu při výběru a anonymizaci videa (hlášeno u 2.0.0, varianta debugMinified; bez logu).

### Opraveno
- **Souběh u modelu SPZ:** zavření nativního detektoru (`helper.close()` při přepnutí do offline režimu) mohlo proběhnout uprostřed skenu → přístup k uvolněné nativní paměti. Detekce i zavření jsou teď pod zámkem a po zavření se model už nevytvoří znovu.
- Chyby na hlavním vlákně při výběru videa, po návratu z výběru, při spuštění služby a při zobrazení stavu zpracování se už nepromítnou do pádu: uživatel dostane zprávu a chyba se zapíše.
- Výběr z galerie: když systém odmítne výběr více souborů, otevře se výběr jedné položky.
- Zpracování videa: celé vlákno služby i `onStartCommand` jsou ošetřené (stav „Selhalo“ místo pádu).

### Přidáno
- **Nastavení → Poslední chyba:** poslední pád (stacktrace), poslední ošetřená chyba, krok, ve kterém zpracování skončilo nedokončené (poznáno z průběžně zapisované stopy – i po nativním pádu nebo zabití pro paměť) a důvody ukončení procesu ze systému (`ApplicationExitInfo`, u nativních pádů i text z tombstonu). Kopírovat / sdílet / smazat. Po pádu se při příštím spuštění jednorázově nabídne zobrazení.
- **Pojistka modelu SPZ:** pokud proces zemře při načítání nebo prvním použití modelu, model se sám vypne a použije se heuristika z 1.9 (v dialogu jde znovu povolit).
- Varianta `debugMinified` se nově nepřejmenovává (`-dontobfuscate`, čísla řádků zachována), takže stacktrace jsou čitelné bez mapping.txt.

### Poznámky
- Příčinu pádu u 2.0.0 nelze bez logu prokázat; verze 2.0.1 ji ošetřuje defenzivně a při opakování pádu zachytí přesné místo.

## 2.0.0 (versionCode 13)

Soukromí souborů (metadata), skutečný model SPZ, sdílení do aplikace, dávkové zpracování, změna hlasu, porovnání před/po a historie.

### Přidáno – Odstranění metadat (výchozí zapnuto)
- Nastavení → **Soubory a soukromí → Odstranit metadata** (`stripMetadata`, výchozí **ano**; Maximální soukromí ho vyžaduje).
- **Fotky** (kamera i galerie/sdílení) se ukládají jako nový JPEG s vypáleným otočením; `JpegMetadata.strip` navíc odstraní APP1 (EXIF, XMP), APP13 (IPTC), komentáře a segmenty výrobců APP3–15. Ponechá se jen JFIF, barevný profil ICC a Adobe APP14. Při vypnuté volbě se u fotek z galerie EXIF originálu přenese, ale s orientací 1 a bez náhledu (miniatura by ukázala neanonymizovaný originál).
- **Videa** (záznam i offline): žádné `setLocation`, po `muxer.stop()` `Mp4Metadata.sanitize` přejmenuje boxy `udta`/`meta` na `free` (přehrávače je přeskočí, velikost souboru se nemění) a vynuluje časy v `mvhd`/`tkhd`/`mdhd`. Do MediaStore se nezapisuje poloha ani DATE_TAKEN; název je neutrální `FaceAnonymizer_<čas>`.
- Fotky z galerie se dekódují vlastním čtením EXIF orientace (bez `android.media.ExifInterface`).

### Přidáno – Model SPZ
- **Skutečný detektor SPZ – jen ve zmenšené variantě `debugMinified` (a release).** SSD MobileNetV2 320×320, fp16 TFLite 5,56 MB (`app/src/plateModel/assets/plate_detector.bin`, varianta má vlastní složku assetů), běží přes MediaPipe ObjectDetector – žádná nová knihovna. Natrénováno lokálně přes MediaPipe Model Maker (Apache-2.0) na datasetu *keremberke/license-plate-object-detection* (Roboflow, CC BY 4.0, snímky z Open Images CC BY 2.0); **žádný kód ani váhy Ultralytics/YOLO (AGPL)**. Atribuce v `app/src/plateModel/README.md`.
- Živě běží na celém snímku (~5×/s), u kontroly fotky a fotek z galerie i na dlaždicích 2×2. Tvarová pojistka `PlateBoxes.plausible` (poměr stran 1,3–6,5, max. 4 % plochy) vyřadí obří boxy přes fasády a cedule. Když model chybí nebo selže, použije se heuristika `PlateHeuristic` z 1.9 (nezmenšený `debug` model nemá – přesáhl by 25 MB).
- **Měření:** validace (600 snímků ze stejného datasetu) AP50 0,93, AP 0,52, malé objekty AP 0,20. Na 58 fotkách aut z Wikimedia Commons (Praha, Brno, Německo) po pojistce 59 boxů, z toho podle ruční kontroly ≈ 40 skutečných SPZ a ≈ 11 falešných (cedule, nápisy na dveřích, výlohy); heuristika 1.9 na stejných fotkách zakryla jen 5 ze 45 čitelných SPZ při 48 falešných boxech. Malé vzdálené značky model často mine. Počty jsou z vizuální kontroly, ne přesné.

### Přidáno – Sdílení do aplikace
- `ShareActivity`: cíl pro `ACTION_SEND` a `ACTION_SEND_MULTIPLE` s `image/*` a `video/*` (v nabídce „Anonymizovat“). Ukáže, co přišlo (např. „2 fotky, 1 video“), souhrn uloženého nastavení a **Zpracovat**; u jediného videa i **Ručně doladit**. Zpracování běží ve službě (obrazovku jde skrýt). Po dokončení se rovnou otevře systémový výběr **Sdílet anonymizované** (všechny úspěšné výsledky najednou, MIME podle `ShareMime`). `ACTION_VIEW` záměrně není (aplikace by se nabízela jako prohlížeč všech fotek).

### Přidáno – Dávkové zpracování
- Tlačítko galerie vybírá **fotky i videa, až 30 najednou** (PhotoPicker `PickMultipleVisualMedia`). Jedno video = dosavadní volba Zpracovat / Ručně doladit; jinak dávka.
- Fronta ve službě v popředí běží **postupně** (video → `OfflineVideoProcessor`, fotka → nový `GalleryPhotoProcessor` se stejnou důkladnou detekcí jako kontrola fotky + postavy + SPZ/OCR). Notifikace ukazuje **n/N** a průběh položky, akce **Zrušit** (zruší zbytek, hotové zůstanou). Na konci souhrn po položkách (hotovo / chyby / vynecháno, chybové hlášky), **Sdílet vše** a odkaz do historie.

### Přidáno – Změna hlasu ve videu
- Nastavení → **Změna hlasu ve videu**: Beze změny / Nižší (×0,80) / Hluboký (×0,67) / Vyšší (×1,26). `PitchShifter` (zpožďovací linka se dvěma hlavami a prolínáním sin²/cos², okno 40 ms) mění výšku tónu PCM **před kódováním AAC**, délka a synchronizace zůstávají. Platí při nahrávání (`VideoRecorder.audioLoop`) i offline (`AudioTranscoder`); se změnou hlasu se zvuk nikdy nekopíruje beze změny (`AudioPlan.decide(needsPcm)`), a když dekodér chybí, video je raději bez zvuku (hláška).

### Přidáno – Porovnání před/po
- `CompareView` (posuvná dělicí čára, popisky Originál/Anonymizováno) v `CompareDialog`.
- **Fotka z kamery:** volba „Porovnat fotku před uložením“ (výchozí vypnuto) – po kontrole před uložením se ukáže porovnání, **Uložit** / **Zahodit**. Originál i náhled jsou jen v paměti.
- **Editor videa z galerie:** tlačítko **Porovnat** ukáže aktuální snímek tak, jak ho zpracování anonymizuje (nalezené tváře mimo odebrané + ruční oblasti aktivní v tom čase). Nic se neukládá.

### Přidáno – Historie a nový export
- `HistoryStore` (TSV v soukromé složce, nejvýš 300 položek, atomický zápis): datum, výstupní URI, zdrojové URI (jen pokud má aplikace trvalý přístup – `takePersistableUriPermission`), původ (kamera/galerie/sdílení) a použité nastavení (`SettingsLine`). **Žádné náhledy ani kopie originálů**; seznam ukazuje miniatury jen z anonymizovaných výstupů a jen v paměti.
- `HistoryActivity` (Nastavení → Historie zpracování): **Otevřít, Sdílet, Znovu exportovat** jiným režimem, **Smazat soubor** (u cizího souboru systémový dotaz `createDeleteRequest` / `RecoverableSecurityException`), **Odebrat z historie**, **Vymazat** celou historii (uvolní i trvalá oprávnění). Když originál není dostupný (kamera, sdílení bez trvalého přístupu, smazaný soubor), aplikace vysvětlí proč.

### Soukromí aplikace
- `allowBackup=false` + `dataExtractionRules`/`fullBackupContent` vylučují vše: historie (URI souborů) ani nastavení se nezálohují do cloudu ani nepřenášejí na nový telefon.

### Testy a kontrola
- Nové: `PitchShifterTest` (sinus 440/330 Hz → posun frekvence ±3 %, délka beze změny, hlasitost, zpracování po blocích = celé, stereo, bajty), `MediaMetadataTest` (syntetický JPEG s EXIF GPS/Make/Model/DateTimeOriginal, XMP, IPTC, komentářem → po odstranění nic; ponechání EXIF s orientací 1 a bez náhledu; syntetické MP4 s udta/meta a časy), `HistoryAndBatchTest` (kodek historie, úložiště, limit, id, `SettingsLine`, průběh dávky, souhrn, MIME sdílení), `PlateBoxesAndOrientationTest` (dlaždice, NMS, okraj, IoU, tvarová pojistka, EXIF matice, `AudioPlan` se změnou hlasu).
- Celkem 421 testů, 0 chyb. Lint 0 chyb (zbývají jen varování o novějších verzích knihoven a targetSdk).

### Velikost (APK nebylo sestaveno)
- `debug` arm64 **≈ 23,97 MB** (1.9: 23,89 MB; dex +≈ 71 KB komprimovaně, zdroje +≈ 7 KB; bez modelu SPZ).
- `debugMinified` arm64 **≈ 23,51 MB** (1.9: 18,70 MB; R8 `minifyDebugMinifiedWithR8` bez chyb, dex +≈ 62 KB, zdroje +≈ 7 KB, **model SPZ +4,74 MB** komprimovaně).
- Odhad = skutečné APK 1.9 + rozdíl komprimovaných dex/zdrojů/assetů; obě varianty pod 25 MB.

### Omezení
- Nic z 2.0 není vyzkoušené na zařízení (sdílení z jiných aplikací, PhotoPicker s více položkami, notifikace dávky, mazání přes MediaStore, změna hlasu na skutečném mikrofonu).
- Změna hlasu je jednoduchý posun výšky – ztěžuje poznání hlasu, ale **není bezpečná anonymizace** (jde zčásti vrátit opačným posunem; slova, přízvuk a tempo zůstávají). Lehké „chvění“ u tónů.
- Časy ve videu jsou vynulované (rok 1904); některé galerie pak řadí podle data souboru.
- Sdílené soubory obvykle nedovolí trvalý přístup → u nich nový export z historie většinou nejde (aplikace to vysvětlí). Fotky z kamery nemají originál vůbec.
- Porovnání: u fotky z kamery jen se zapnutou volbou; u sdílených fotek a dávky není; v editoru videa ukazuje jen tváře a ruční oblasti (ne postavy a SPZ).

## 1.9.0 (versionCode 12)

Ruční doladění videa z galerie, offline SPZ bez Play services, tváře na okraji snímku a předvolby jedním klepnutím.

### Přidáno – Ruční doladění videa z galerie
- Po výběru videa volba **Zpracovat hned / Ručně doladit…**. Editor `VideoEditActivity`: posuvník času s náhledem snímku, režim **Přidat oblast** (tah = obdélník, klepnutí = čtverec) a **Odebrat tvář** (klepnutí na tvář nalezenou důkladnou detekcí z 1.8), seznam úprav jako čipy (klepnutí = skok, podržení = konec oblasti, × = smazat), **Zpracovat**. Stav přežije otočení; úpravy jdou službě jako text (`VideoEdits.encode`).
- Ruční oblasti se při zpracování sledují `ManualRegionTracker` (šablona 16×16 jasu na snímku 320 px, hrubé + jemné hledání, odečtení průměru jasu, pomalá aktualizace šablony, přitažení k překrývající se detekované tváři; při ztrátě zůstane a zvětší se max. na 1,6×). Kreslí se aktuálním režimem (obdélníkové režimy; maska/smajlík/pruh → pixelace).
- Odebrané tváře: `ExclusionBinder` naváže klepnutí na id stopy trackeru v okně 0,7 s od okamžiku klepnutí; stopa zůstane odkrytá po dobu, co ji tracker drží. Postava s odebranou tváří se nezakryje.
- `FrameUpright`: náhled z `MediaMetadataRetriever` se podle poměru stran dotočí, pokud ho systém nevrátil vzpřímený.

### Přidáno – Offline SPZ (bez Play services a internetu)
- `PlateHeuristic` (čistě JVM) + `PlateScanner`: klasická CV heuristika (svislé hrany, slití, souvislé oblasti s poměrem stran EU značky, ověření znaků, kontrastu, světlého pozadí a sytosti, bonus za modrý EU pruh / světlý rámeček). Běží v režimech SPZ i Veškerý text vedle ML Kit OCR (OCR cesta beze změny): živě ~5×/s, u videa z galerie ≈ 5× za sekundu videa, u kontroly fotky v 1280 px.
- **Bez modelu – nulový přírůstek assetů.** Zvažovaný `autolane/yolox-s-alpr` (Apache-2.0) má int8 TFLite 8,9 MB a vyžaduje runtime TFLite → debug APK > 25 MB; nevybrán.
- **Měření** na 65 otevřeně licencovaných fotkách z Wikimedia Commons (CC BY/BY-SA, FAL, GFDL, PD; ladilo se na stejné sadě): zakryto 15 z 29 dobře viditelných SPZ (≈ 52 %), ≈ 46 falešných poplachů (≈ 0,7/snímek, hlavně okna fasád a nápisy), ~4–5 ms/snímek na PC. Volitelné opakování měření: `./gradlew testDebugUnitTest -PplateSamples=<složka s *.argb>` (`PlateSampleEval`).

### Přidáno – Okraje snímku
- `EdgePolicy`: boxy doplňkového detektoru u okraje (≤ 2 %) mají povolený poměr stran 0,25–2,6 a projdou bez potvrzení od skóre 0,60; minimální skóre podle citlivosti a strop velikosti z 1.7.1 zůstávají.
- Tvář do 6 % od okraje dostane navíc obdélník od své oblasti k okraji (pod maskou; ne pro cíl Oči).

### Přidáno – Předvolby jedním klepnutím
- `Presets`: **Sociální sítě**, **Rychlé**, **Maximální soukromí**, **Vlastní** (vrátí uložené vlastní nastavení; `PersistedSettings.custom`, klíče `custom.*`). Čip v horní liště (nabídka) a sekce v Nastavení; aktivní předvolba se odvozuje z nastavení. Detektory, citlivost a rozlišení kamery se po změně přenastaví.

### Testy
- Nové: `ManualRegionTrackerTest` (sledování pohybu, začátek/konec, ztráta + zvětšení, přitažení), `VideoEditsTest` (kódování, poškozený vstup, ExclusionBinder, FrameUpright), `PlateHeuristicTest` (syntetická EU značka, bez pruhu, prázdná scéna, mřížka, NMS), `EdgePolicyTest` (okraj, prodloužení, brána u okraje vs. uprostřed, obří/slabé boxy), `PresetsTest` (mapování, detekce, Vlastní, codec). Celkem 388 testů, 0 chyb. Lint 0 chyb.

### Velikost (APK nebylo sestaveno)
- Žádná nová závislost ani model. Dex projektu +≈ 60 KB komprimovaně, zdroje +≈ 11 KB. **Odhad arm64 `debug` ≈ 24,0 MB** (1.8: ≈ 23,9 MB), **`debugMinified` ≈ 18,5 MB** (R8 `minifyDebugMinifiedWithR8` proběhl bez chyb: dex 7,95 → 8,05 MB, komprimovaně 3,07 → 3,11 MB; zdroje 1,02 → 1,03 MB).

### Omezení
- Nic z 1.9 není vyzkoušené na zařízení (editor, MediaMetadataRetriever, rychlost heuristiky SPZ na telefonu, chování na okrajích).
- Ruční oblast se sleduje jen dopředu, nezvládá přiblížení ani otočení objektu a při ztrátě zůstává na místě (do konce, pokud jí nenastavíte konec).
- Offline SPZ: zhruba polovina značek, falešné poplachy na fasádách a nápisech.

## 1.8.0 (versionCode 11)

„Dvojí kontrola“ před uložením a menší APK přes R8.

### Přidáno – Kontrola před uložením
- **Fotka** (Nastavení → „Kontrola před uložením (fotka)“, výchozí **zapnuto**): fotka se ukládá z **čistého** snímku analýzy (anonymizace se kreslí až při uložení – tak to bylo i dřív, nic dalšího se neukládá). Před uložením proběhne důkladná detekce (`FrameVerifier`): Face Landmarker v režimu IMAGE (až 10 tváří) + BlazeFace na celém snímku a na vodorovném zrcadle, BlazeFace navíc na 4 překrývajících se dlaždicích 2×2 (malé a okrajové tváře). Nálezy se sloučí s živou detekcí (`VerificationMerge`) a nové tváře se dokreslí stejným režimem. Průběh se ukazuje v liště s **Zrušit** (zrušení = fotka se neuloží). Hláška po uložení řekne, kolik tváří kontrola přidala.
- **Pravidla sloučení:** shluk nálezů se přidá, jen když obsahuje tvář z landmarkeru, nebo ho vidí ≥ 2 různé pohledy, nebo má skóre ≥ 0,80; boxy detektoru musí projít statickou bránou z 1.7.1 (skóre, velikost ≤ 65 % kratší strany, poměr stran). Tvář, kterou už kryje živá oblast, se nepřidá dvakrát. Tvář **vyřazená** („Jen já“, klepnutí) se nikdy nezakryje.
- **Video z galerie** (přepínač „Kontrola i u videa“, výchozí **vypnuto**): BlazeFace běží na každém snímku i na zrcadle a dlaždicích; nálezy jednoho snímku se spojí (shoda ≥ 2 pohledů mírně zvedne skóre) a pak je potvrzuje brána v čase z 1.7.1 (2 ze 3 sousedních snímků). Landmarker běží jako dosud. Zpracování je zhruba o 6 běhů detektoru na snímek pomalejší.
- **Nahrané video** (stejný přepínač): záznam má anonymizaci vypálenou a **čisté snímky se kvůli soukromí nikam neukládají** (ani dočasně). Přehlédnutá tvář ale v souboru zůstane vidět – proto se záznam po uložení ještě jednou zpracuje offline (karta průběhu s Zrušit) a po úspěchu se **původní soubor smaže** (patří aplikaci). Po zrušení nebo chybě zůstane původní záznam. Kontrola se **vynechá**, když byla během záznamu vidět vyřazená tvář (offline průchod by ji zakryl), nebo když už běží jiné zpracování.

### Změněno – velikost APK
- Nový build type **`debugMinified`** (R8 minify + shrinkResources), podepsaný standardním **debug** klíčem – žádný release ani vlastní keystore. `debug` zůstává beze změny (pro vývoj).
- `resourceConfigurations` = cs + en (překlady knihoven do ~80 jazyků se do APK nedávají) – platí pro všechny varianty.
- Keep pravidla: MediaPipe, protobuf, flatbuffers (už byla), nově Flogger (načítá backend reflexí), pole `GeneratedMessageLite`, výčty aplikace. CameraX, ML Kit, Material a Play services mají vlastní pravidla v AAR.
- PNG v projektu nejsou (vše vektorové) – převod na WebP není potřeba; žádná nepoužitá závislost.

### Ověření
- Kompilace, 360 jednotkových testů (15 nových: geometrie pohledů, sloučení, vyřazené tváře, spojení pohledů, nastavení), lint 0 chyb / 1 známé varování.
- R8 (`:app:minifyDebugMinifiedWithR8`, bez sestavení APK) proběhl bez chyb: dex 21,5 MB → 7,9 MB nekomprimovaně (≈ 8,45 MB → ≈ 3,08 MB komprimovaně v APK), zdroje ≈ 1,61 → 0,89 MB. **Odhad arm64 `debugMinified` APK ≈ 18,4 MB** (1.7.1: 24,46 MB). Odhad, ne měření – APK nebylo sestaveno. Varianta je *debuggable*, takže R8 jen odstraňuje nepoužitý kód (bez optimalizací a přejmenování).
- **Riziko:** minifikovaný build není vyzkoušený na zařízení. Chybějící keep pravidlo se projeví až za běhu (pád při startu MediaPipe, OCR nebo kamery). Proto se `debug` nemění a `debugMinified` doporučuji jako doručovanou variantu až po prvním testu na telefonu.
- Kontrola na zařízení neověřena (čas kontroly fotky odhadem 0,5–2 s na CPU, přesnost na reálných scénách).

## 1.7.1 (versionCode 10)

Oprava hlášení „Dělá chybu“ (nahrávka obrazovky s 1.7.0): maska mimo obličeje, někdy přes celou obrazovku, a číslo „0“ u viditelné masky.

### Příčiny (potvrzeno z kódu a reprodukcí na snímcích z nahrávky)
- **Doplňkový detektor (BlazeFace) bral každý box bez kontroly.** Model běží s prahem 0,2 (výchozí citlivost „Vysoká“) a `FaceFusion.fuse` z každého boxu, který nepřekrýval tvář landmarkeru, udělal tvář (`PseudoFace`) – bez ohledu na skóre, velikost i opakování (`DetectorFace.score` se nikde nepoužilo). V rozmazané místnosti bez obličejů dal detektor na 51 z 62 snímků nahrávky aspoň jeden box (83 boxů, skóre 0,2–0,69), několik široké téměř jako celý snímek. Maska se pro pseudo-tvář počítá z boxu zvětšeného o okraj, elipsu ×1,15 a čtvercovou „cover“ masku ×1,12, takže box široký jako snímek dal masku přes celou obrazovku (0:00 a 0:05). To je i důvod masky na prázdných místech (police, podlaha).
- **Číslo „0“ u viditelné masky:** čítač ukazoval jen čerstvě detekované tváře (`detectedCount`), ale oblast se po ztrátě ještě 300 ms drží a 250 ms plynule mizí (`held`) – a falešný jednosnímkový box tak zanechal ~0,5 s „ducha“ s nulou.
- **Stopa mohla pohltit jinou velikost:** přiřazení stopy používalo střed a IoU bez kontroly velikosti, obří falešný box mohl přetáhnout stopu malé tváře (a naopak).
- **Oblast nebyla nijak omezená** vůči naměřenému boxu tváře.
- **Zelené záporné číslo vlevo dole není z aplikace.** V kódu ani v layoutu není žádný text, který by kreslil takové číslo (`OverlayView` kreslí jen štítek „Vyřazeno“, `status_chip` ukazuje „počet · FPS“ vlevo nahoře). Je to systémový nebo jiný překryv zařízení (např. vývojářské volby / nástroj třetí strany); v nahrávce je vidět nad celou aplikací a mění se s pohybem telefonu. Aplikace ho skrýt nemůže; ověřte, zda je vidět i v jiné aplikaci.
- **Noha bez masky:** správně – v režimu Maska se kryjí jen obličeje. Noha (bez hlavy) není obličej a „Celá postava“ (výchozí vypnuto) potřebuje detekci osoby; detektor samotnou nohu typicky nepozná. Postavy mimochodem nikdy nepoužívají masku obličeje: `PersonRegions.renderMode` mění Maska/Smajlík/Pruh/Ovál na pixelaci (test to hlídá).

### Změněno
- **`SecondaryFaceGate`:** box doplňkového detektoru se bere jen při skóre ≥ 0,35 (Vysoká) / 0,50 (Normální), velikosti strany ≤ 65 % kratšího rozměru snímku, poměru stran 0,45–1,9 a **potvrzení ve 2 ze 3 spuštění detektoru** (IoU ≥ 0,3); skóre ≥ 0,80 projde hned (jistá tvář). Tváře potvrzené landmarkerem bránou neprocházejí. Platí v náhledu, záznamu, fotce i ve videu z galerie. Na nahrávce z hlášení klesl počet propuštěných boxů z 83 (51 snímků) na 5 (Vysoká) / 2 (Normální), obří žádný.
- **`RegionLimits`:** oblast tváře nejvýš 2,4× naměřený box tváře a 1,15× rozměr snímku; běžné masky (≈ 1,6–2,1×) se nemění.
- **`FaceTracker`:** stopa se nepřiřadí k boxu s poměrem velikostí > 2,5 (`MAX_MATCH_SCALE`).
- **Počítadlo** (vlevo nahoře) ukazuje oblasti, které se kreslí: tváře včetně podržených; při „Celé postavě“ „N + M os. · FPS“.

### Omezení (poctivě)
- Slabé profilové tváře se skóre < 0,35 (Vysoká) už detektor nezakryje samostatně; na 22 fotkách z měření 1.5 by to odhadem zasáhlo 2–3 slabé profily (skóre 0,27–0,33). Cena za odstranění falešných masek – skóre samo falešné boxy od profilu neodliší.
- Zbylých pár falešných boxů ve střední velikosti se stabilním skóre brána nezachytí. Fixture (`blazeface_room_false_positives.csv`) je z nahrávky obrazovky (včetně prvků rozhraní), ne ze surových snímků kamery.
- Nic nebylo ověřeno na zařízení.

### Testy
- `FalsePositiveGuardTest` (19 testů): brána (skóre, velikost, tvar, potvrzení, reset, regrese na nahrávce místnosti), strop oblasti, velikostní brána trackeru, postavy bez masky obličeje. Celkem 345 testů, lint viz níže. APK nebylo sestaveno.

## 1.7.0 (versionCode 9)

Body 1–3 z externí analýzy APK 1.6.0: sledování a časové vyhlazení, spolehlivý zvuk, anonymizace celé postavy. Body 4–8 jsou rozplánované v [docs/PLAN-1.8.md](docs/PLAN-1.8.md).

### Audit analýzy proti kódu 1.6.1
- *Chybí stabilní track ID / ztráta vyřazení* – **částečně**: stopy s id (IoU + vzdálenost), One Euro, podržení 300 ms a vyřazení vázané na id už byly; chybělo znovurozpoznání po delším zakrytí, podpis vzhledu, mizení a vyhlazení okraje.
- *„Video will have no sound“ / zvuk padá* – text je pevná hláška `off_warn_audio_read` (analýza ji zjevně vyčetla z řetězců). Skutečné příčiny v kódu: živě je zvuk ve výchozím stavu **vypnutý**, živě jen jedno nastavení mikrofonu (MIC 44,1 kHz), offline jen kopie AAC/AMR/Opus → MP3, Vorbis, FLAC, PCM, AC-3 skončily bez zvuku.
- *Anonymizace postavy* – **chyběla**.
- Ostatní (pro plán): OCR stahují Play services (pravda), HDR/10 bit se offline odmítá (pravda), offline zachovává časování zdroje (původní FPS – už je), průběh + zrušení offline (už je od 1.2/1.6), oddělená velikost mozaiky a síla rozostření (chybí), offline režim a release build (chybí; release potřebuje klíč uživatele).

### Přidáno
- **Znovurozpoznání stop** (`FaceTracker.live`): ztracená tvář si do 2 s ponechá id, pokud sedí poloha (tolerance roste s časem), velikost a barevný podpis (`AppearanceSignature`, `AppearanceSampler`); vyřazené stopy jen s podpisem a prahem 0,90. Vyřazení se živě pamatuje 2,5 s, přenos na novou stopu zůstává 1 s.
- **Plynulé mizení** po podržení (250 ms, `TrackFade`, vrstva s průhledností v `RegionPainter`). Objevení je okamžité v plné síle, viditelná tvář nemizí.
- **Vyhlazení okraje podle rychlosti** (`PadSmoother`: okamžitý růst, plynulé zmenšení).
- **Celá postava** (Nastavení, výchozí vypnuto): MediaPipe `ObjectDetector` s EfficientDet-Lite0 int8 (třída person), `PersonTracker` (podržení, mizení, okamžité zvětšení), postava s vyřazenou tváří se nezakryje. Náhled, záznam, fotka i video z galerie. Nový asset `efficientdet_lite0_int8.bin` (4 602 795 B, v APK komprimovaně ≈ 3,39 MB).
- **Překódování zvuku do AAC** u offline videa (`AudioPlan`, `AudioTranscoder`: dekodér → PCM → max. stereo → převzorkování → AAC-LC) pro formáty, které MP4 muxer neumí, i když muxer stopu odmítne.
- **Záložní nastavení mikrofonu** při nahrávání (`AudioCapturePlan`: MIC/CAMCORDER/výchozí × 44,1/48/16 kHz).
- Upozornění při startu nahrávání s vypnutým zvukem (jednou, s odkazem do Nastavení).
- `tools/models/fetch_models.py` (stažení všech modelů), `docs/PLAN-1.8.md`.

### Změněno
- `face_landmarker.task` bez `face_blendshapes.tflite` (nepoužívá se): 3 758 596 → 2 803 152 B.
- Hlášky o zvuku: místo obecného „bez zvuku“ se offline hlásí jen skutečně nepřevoditelný formát (`off_warn_audio_transcode`), živě selhání všech nastavení mikrofonu (`rec_warn_audio_unavailable`).
- Nastavení `whole_body` v `PersistedSettings`.

### Ověření
- Jednotkové testy: **326** (51 nových: znovurozpoznání, podpis, mizení, PadSmoother, PersonTracker/PersonRegions, AudioPlan, PCM, převzorkování, AudioCapturePlan, ExclusionStore, SettingsCodec) – vše prošlo. Lint: 0 chyb, 1 varování (OldTargetApi, známé).
- **Na zařízení nic neověřeno** (znovurozpoznání, výkon vrstev s průhledností, rychlost detektoru postav na CPU telefonu, překódování skutečných souborů, záložní mikrofony).
- Odhad arm64 debug APK ≈ 24,4–24,7 MB (< 25 MB), spočítaný z APK 1.6.0; **APK nebylo sestaveno**.

## 1.6.1 (versionCode 8)

Oprava vlastní masky z galerie: výběr obrázku v 1.4–1.6.0 vždy selhal s hláškou „Obrázek masky se nepodařilo načíst.“

### Opraveno
- **Import vlastní masky** v `MaskStore.importImage`: po zjištění rozměrů (`BitmapFactory` s `inJustDecodeBounds`) vrací `decodeStream` vždy `null`. Elvis `?: return null` pak import ukončil dřív, než se obrázek vůbec dekódoval — platilo to i pro běžné JPEG. Potvrzeno z kódu; na zařízení to sedí s hlášením, že selhaly všechny vyzkoušené obrázky.
- Obrázek se teď nejdřív celý zkopíruje do interního úložiště a dekóduje se ze souboru (`ImageDecoder` na API 28+ s EXIF otočením, jinak `BitmapFactory` s `inSampleSize` a EXIF ručně). Výjimky se zapisují do logu (`Log.e`, značka `FaceAnonymizer.Mask`) a uživatel vidí konkrétnější hlášku (zkopírování / dekódování / uložení / paměť), česky i anglicky.
- Jednotkové testy (275 celkem; 9 nových): `sampleSize`, cílové rozměry, platnost mezí, kopírování proudu a mapování chyb na texty.

### Změněno
- Návratový typ `MaskStore.importImage` je `MaskImportResult` místo `String?`.

Bez nové závislosti a bez nového oprávnění. APK nebylo sestaveno.

## 1.6.0 (versionCode 7)

Přepracované uživatelské rozhraní: hezčí a přehlednější, všechny funkce z 1.5 zůstávají dostupné.

### Přidáno
- **Celoobrazovkový náhled (edge-to-edge)** s ošetřením okrajů (`WindowInsets`, výřez displeje); poloprůhledné „skleněné“ povrchy (24 dp, obrys) nad obrazem, overlay zůstává tmavý ve světlém i tmavém motivu.
- **Horní lišta:** stavový pill (tváře, FPS, při nahrávání červená pulzující tečka a čas), přepnutí kamery, rychlý čip textového režimu (Vyp → SPZ → Vše) a Nastavení.
- **Karusel režimů** (vektorová ikona + krátký název, vybraný zvýrazněn) místo seznamu tlačítek.
- **Jedna velká spoušť + přepínač Fotka / Video:** bílá = fotka, červená = video, při nahrávání červený zaoblený čtverec; animace, haptická odezva, volba se ukládá (`capture` v `PersistedSettings`). Vlevo video z galerie, vpravo „Jen já“ / reset.
- **Kontextové rychlé volby** (`QuickControls`): Cíl, Síla, Barva (kolečka), Maska – jen to, co vybraný režim používá.
- **Nastavení v BottomSheet** po sekcích (kvalita, datový tok, zvuk, vyhlazování, citlivost, text) s nadpisy a popisy.
- **Karta zpracování videa z galerie:** náhled prvního snímku, ukazatel, odhad zbývajícího času, Zrušit.
- **Rozložení na šířku** (`layout-land`) s boční lištou ovládání.
- **Nové ikony** (16 vektorů z jednoho generátoru `tools/ui/icons.py`) a nová ikona aplikace (přechod, tvář + mozaika, monochromatická vrstva).
- Česky i anglicky (`values-en`); popisky pro čtečku obrazovky, cíle dotyku ≥ 48 dp.
- Jednotkové testy (266 celkem; 21 nových): viditelnost rychlých voleb pro každý režim a pořadí karuselu, akce / stav / vzhled spouště, formát času, uložení `capture` (výchozí Fotka, neplatná hodnota).
- **Bez nové závislosti a bez nového oprávnění.** APK nebylo sestaveno.

### Změněno
- `activity_main.xml` přepsáno (59 prvků místo 84); **potlačení lintu `TooManyViews` odstraněno**; karusel a barvy se vytvářejí v kódu.
- Okna: průhledné stavové / navigační lišty, `configChanges` zúženo na `uiMode`, aby se při otočení načetlo rozložení na šířku.
- Odstraněny nepoužité texty a barvy; lint: 0 chyb, 1 varování (`OldTargetApi`, stejné jako dřív).

### Známá omezení
- **Nic z rozhraní nebylo ověřeno na zařízení** (rozložení, okraje, animace, haptika, BottomSheet); jen kompilace, jednotkové testy a lint. Maketa `FaceAnonymizer-1.6-ui.png` je kresba, ne skutečný snímek obrazovky.
- „Rozmazání“ pozadí panelů je jen průhlednost (skutečný blur není ve View systému levný).
- Otočení zařízení restartuje kameru (aktivita se vytváří znovu); během nahrávání je orientace zamčená. Náhled v kartě zpracování se po znovuvytvoření aktivity ztratí (ukazatel zůstává).
- Otáčení ikon při přechodu na šířku (volitelné) nebylo implementováno.

## 1.5.0 (versionCode 6)

### Přidáno
- **Anonymizace obličeje z boku (profil):** vedle Face Landmarkeru běží **MediaPipe Face Detector (BlazeFace short-range, 230 kB)**. Boxy detektoru, které se nepřekrývají s tváří landmarkeru (IoU < 0,3 a < 60 % plochy uvnitř), se stávají dalšími tvářemi; překrývající se boxy jedné hlavy se slučují. Tváře z detektoru jdou do `FaceTracker`u jako pseudo-landmarky (vyhlazení, podržení 300 ms, předpověď, vyřazení klepnutím fungují).
- **Tvary pro tváře jen z detektoru:** Obličej = rozšířený box; Oči = boxy kolem ověřených klíčových bodů očí, jinak horních ≈ 62 % boxu hlavy (bezpečná záloha); Pruh přes oči = podle klíčových bodů, jinak odhad linie očí; Ovál / Smajlík / Maska přes rozšířený box.
- **Rozšíření podle natočení hlavy:** z geometrie landmarků (nos vs. okraje obličeje podél linie očí) se odhadne yaw; při natočení se oblast (obdélník, ovál, kruh, maska) rozšíří na odvrácené straně až o 50 % šířky (ucho, vlasy).
- **Nastavení „Citlivost detekce“ (Normální / Vysoká), výchozí Vysoká, ukládá se:** Vysoká = nižší prahy landmarkeru (0,3 / 0,3 / 0,4) i detektoru (0,2) a detektor na každém snímku; Normální = prahy 0,5 / 0,5 / 0,5, detektor 0,4 na každém 2. snímku s přenosem 200 ms. Změna se projeví hned, bez ztráty sledování.
- Platí v náhledu, živém záznamu, fotce i offline zpracování videa z galerie (detektor v režimu VIDEO, citlivost se předává službě).
- Čeština i angličtina (`values-en`) pro nové texty. Model `blaze_face_short_range.tflite` v assets (`noCompress`), URL v README.
- Jednotkové testy (245 celkem; 56 nových): IoU a dedupe (hranice 0,3 / 0,6), slučování boxů, rozšíření podle yaw (obě strany, ořez, ovál / kruh / maska, osa při náklonu), záloha pro oči a všechny režimy u tváře jen z detektoru, plánovač detektoru, integrace s trackerem (přechod landmarker ↔ detektor, podržení, vyřazení, předpověď) a uložení citlivosti.
- **Bez nové závislosti a bez nového oprávnění.** Odhad velikosti arm64 debug APK ≈ 21,9 MB (+ ~0,23 MB model; 1.4 měla 21,65 MB). APK nebylo sestaveno.

### Změněno
- Prahy landmarkeru se odvozují od citlivosti (dřív pevně 0,5 / 0,5 / 0,5); výchozí Vysoká je tedy citlivější než 1.4.
- `MainActivity` nastavuje `settings` pomocníkovi před `setup()` (kvůli prahům).
- `activity_main.xml`: nový řádek citlivosti, lint `TooManyViews` na kořeni potlačen (rozložení má 84 prvků).

### Známá omezení
- **Nic z toho nebylo ověřeno na reálném zařízení ani na videu.** Detektor byl změřen jen v Pythonu (MediaPipe 1.2.3) na 16 fotkách profilů: landmarker našel 3/16, BlazeFace short-range při prahu 0,2 16/16 (při 0,3 13/16, při 0,5 9/16).
- **Nenalezne se:** zadní strana hlavy, extrémní úhly (shora / zdola), silné zakrytí, velmi malé nebo rozmazané tváře. Box detektoru v profilu je nepřesný (velký okraj; jedna hlava může dostat dvě oblasti).
- **Falešné poplachy:** při Vysoké citlivosti detektor občas označí předmět (v měření 2 ze 6 snímků bez obličeje); zakrytá oblast se podrží ~300 ms.
- **ML Kit Face Detection nebyl použit ani změřen** (nová závislost, stažení modelu, nelze ověřit na tomto stroji).
- Detektor navíc zatěžuje CPU (CPU delegát, každý snímek při Vysoké); na slabším zařízení může klesnout FPS detekce – pak lze zvolit Normální.

## 1.4.0 (versionCode 5)

### Přidáno
- **Kvalita záznamu 720p / 1080p:** rozlišení analýzy i souboru se řídí volbou. Když kamera nebo kodér 1080p nezvládá, použije se nejbližší nižší (násobek 16, případně zmenšení) a po startu se v hlášce ukáže **skutečné** rozlišení, FPS, datový tok a typ kodéru (u nižšího rozlišení než požadovaného i upozornění).
- **Předvolby datového toku** Nízký / Střední / Vysoký (0,08 / 0,15 / 0,25 bit/px/snímek, 1–25 Mb/s, omezeno schopnostmi kodéru). Střední 720p = 4,1 Mb/s jako v 1.3.
- **Výběr kodéru podle `MediaCodecInfo`:** Surface vstup, velikost, velikost při 30 FPS; hardware před softwarem, postupné zkoušení, záložně systémová volba.
- **Konstantní 30 FPS při živém záznamu:** pevná časová osa 1/30 s (`CfrTimeline`), výběr nejbližšího snímku podle času pořízení z kruhové paměti (`FrameRing`), zdvojení / zahození snímků, PTS přesně *k*/30 s, mapování PTS kodéru (`PtsMapper`).
- **Synchronizace A/V na společných hodinách `System.nanoTime`:** časové razítko snímku z kamery se převádí (`ClockMapper`, nanoTime vs. elapsedRealtime), zvuk se časuje z `AudioRecord.getTimestamp` (`AudioSync`), zvuk před prvním snímkem videa se zahodí. Zakódované vzorky čekající na muxer se drží v paměti, takže kodéry neblokují.
- **Režim Maska:** emoji 😀😎🤡👽🐱 (vykreslené písmem zařízení) nebo vlastní obrázek z galerie (Photo Picker, kopie do `files/mask/`, max. 1024 px, EXIF otočení). Maska pokrývá ovál obličeje, je natočená podle sklonu hlavy (`MaskGeometry`). Funguje v náhledu, záznamu, fotce i při zpracování videa z galerie.
- **Pamatování všech nastavení** (režim, cíl, síla, barva, vyhlazování, text, zvuk, kvalita, datový tok, kamera, maska) v `SharedPreferences` s validací (`SettingsCodec`).
- **Tmavý motiv:** Material 3 DayNight s vlastními barvami pro den i noc (povrchy, kontejnery, outline, chyba).
- **Angličtina** (`values-en/strings.xml`), včetně dřív pevně zapsaných českých chybových hlášek záznamu a zpracování videa. Výchozí je čeština.
- Jednotkové testy (189 celkem; 44 nových, 1 starý nahrazen): CFR (zdvojení, zahození, jitter, mezera, kruhová paměť, PtsMapper), převod hodin, t0 a ořez zvuku, společný nulový bod A/V, plánování rozměru a pořadí kodérů, datový tok, geometrie masky, round-trip a validace nastavení.
- Bez nové závislosti a bez nového oprávnění.

### Změněno
- `VideoRecorder`: `start(...)` bere kvalitu a předvolbu, callback `onRecordingStarted(summary)`; kreslení běží ve vlastním vlákně tickeru; snímky nesou `captureUs`.
- `AnonymizedRegion.ownsBitmap` (sdílená bitmapa masky se nerecykluje); `VideoAnonymizeService` předává i nastavení masky.
- Odstraněny `VideoRecorder.align16` a `videoBitrate` (nahrazeny `EncoderPlanner` a `RecordingConfig`).

### Známá omezení
- **Nic z toho nebylo ověřeno na reálném zařízení** (CFR časování, mapování PTS kodéru, synchronizace A/V, 1080p výkon, emoji písmo, layout v tmavém motivu).
- **Zvuk zůstává ve výchozím stavu vypnutý:** bez ověření na zařízení ho nelze zapnout automaticky; synchronizace stojí na předpokladech o časových razítkách kamery, kodéru a mikrofonu.
- 1080p zvyšuje paměť (kruhová paměť ≈ 66 MB) a zpomaluje detekci; při pomalé detekci se snímky opakují.
- Emoji maska závisí na emoji písmu zařízení (bez něj žlutý kruh).
- Tmavý motiv mění dialogy a lišty; ovládací panel nad kamerou je tmavý vždy.

## 1.3.0 (versionCode 4)

### Přidáno
- **Výběr, koho anonymizovat:** klepnutím na tvář v náhledu se vyřadí z anonymizace (tenký zelený obrys + štítek „Vyřazeno“), dalším klepnutím se vrátí. Tlačítka **Jen já** (vyřadí největší/nejbližší tvář) a **Obnovit vše**. Vyřazení se váže na id stopy `FaceTracker`; po ztrátě stopy na déle než 1 s se zapomene (bezpečné výchozí chování = anonymizovat), do 1 s se přenese na novou stopu na stejném místě. Platí pro náhled, živý záznam i fotku. Zpracování videa z galerie anonymizuje vždy všechny tváře.
- **Anonymizace textu a SPZ** (ML Kit Text Recognition, latinka): přepínač **Text: vyp / SPZ / Veškerý text**. OCR ~5× za sekundu, podržení oblastí 500 ms, heuristika SPZ (5–8 alfanumerických znaků, český vzor `1AB 2345`, poměr stran rámečku). Použije aktuální režim (Pruh přes oči / Smajlík / Oválné rozostření → pixelace). Platí v náhledu, záznamu, fotce i při zpracování videa z galerie (OCR každý N-tý snímek).
- **Fotka:** tlačítko **Foto** uloží anonymizovaný JPEG (celý analyzovaný snímek, správná rotace, zrcadlení u přední kamery) do `Pictures/FaceAnonymizer` přes MediaStore. Lišta s akcí **Sdílet** (klepnutím na text se fotka otevře); stejná lišta po dokončení nahrávání videa.
- Nová závislost: `play-services-mlkit-text-recognition:19.0.1` (nebalená varianta; model dodávají Google Play services). Odhad dopadu na arm64 debug APK ≈ +0,7 MB (balená varianta by přidala ≈ +4,8 MB a překročila 25 MB).
- Jednotkové testy: vyřazení (přepínání, platnost 1 s, přenos na novou stopu), hit-test klepnutí (FILL_CENTER, ořez, zrcadlení přední kamery, tolerance), heuristika SPZ, plánování a podržení oblastí textu, matice otočení/zrcadlení snímku.
- Ovládací panel je ve ScrollView s omezenou výškou, aby přibylé prvky nezmenšily náhled.

### Změněno
- Matematika otočení/zrcadlení snímku z kamery přesunuta do `FrameOrientation` (čistě JVM, testovaná); `VideoRecorder` předává do callbacku i URI uloženého souboru (kvůli sdílení).
- `OutputStore` umí kromě videa i fotky (Pictures).

### Známá omezení
- Nic z toho nebylo ověřeno na reálném zařízení (OCR, výkon, dotyk, layout).
- OCR potřebuje Google Play services a jednorázové stažení modelu; je asynchronní (text se může při rychlém pohybu na okamžik odkrýt). Heuristika SPZ není neomylná.
- Fotka má rozlišení analyzovaného snímku (cílově 1280×720), ne plné rozlišení senzoru.
- V offline videu nelze vybírat jednotlivé tváře.

## 1.2.0 (versionCode 3)

### Přidáno
- **Anonymizace existujícího videa z galerie** (tlačítko „Video z galerie“, Photo Picker `PickVisualMedia.VideoOnly`). Offline zpracování: `MediaExtractor` + `MediaCodec` (dekodér) → FaceLandmarker v režimu **VIDEO** (samostatná instance) → stejné vykreslení jako v náhledu → H.264 kodér → `MediaMuxer`. Ukládá se do `Movies/FaceAnonymizer/<název>_anon.mp4` přes MediaStore.
- Výstup v původním rozlišení (max. 1080p), se snímkovou frekvencí a časovými razítky zdroje (proměnné FPS zůstává), se správnou rotací z metadat.
- **Zvuk se kopíruje beze změny** (passthrough, bez překódování), prokládaně podle časových razítek; nepodporovaný formát v MP4 → výsledek bez zvuku + upozornění.
- Služba v popředí `VideoAnonymizeService` (`dataSync`) s oznámením o průběhu (%, odhad zbývajícího času, tlačítko Zrušit), parciální wake lock; průběh a Zrušit i přímo v aplikaci; po dokončení dialog Sdílet / Otevřít. Zrušení / chyba smaže nedokončený soubor.
- Srozumitelné chyby: HDR (HDR10/HLG) a 10bitová videa se odmítnou, nepodporovaný kodek / rozměr kodéru, nečitelný soubor, málo paměti.
- **Vyhlazování sledování tváře** (přepínač „Vyhlazování“, výchozí zapnuto): filtr One Euro nad landmarky, odhad rychlosti, rozšíření oblasti úměrné rychlosti, lineární předpověď polohy v živém náhledu (kompenzace zpoždění detekce o 1–3 snímky), stabilní přiřazení stop (IoU + vzdálenost středů).
- Oprávnění: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` (volitelné), `WAKE_LOCK`.
- Jednotkové testy: One Euro filtr, předpověď a rozšíření podle rychlosti, přiřazení stop a podržení, posun/zvětšení tvarů, konfigurace offline zpracování (rotace, rozměry, bitrate, HDR, názvy), převod YUV↔ARGB (rotace, ořez, stride, barevné standardy).

### Změněno
- `LandmarkHold` nahrazen třídou `FaceTracker` (podržení 300 ms zůstává, přibylo párování podle IoU, vyhlazení a rychlost).
- Tvorba oblastí přesunuta z `FaceAnonymizerHelper` do `RegionBuilder` (sdílí ji náhled, záznam i offline zpracování).
- Při záznamu se nepoužívá předpověď polohy (snímek a landmarky jsou ze stejného okamžiku); předpověď se týká jen překryvu v náhledu.

### Známá omezení
- Nic z toho nebylo ověřeno na reálném zařízení (dekodéry/kodéry, barvy, rychlost, zvuk).
- Zpracování videa je CPU a pomalé (řádově minuty na klip); HDR / 10bit se odmítá; zvuk jen v MP4 kompatibilních formátech; během zpracování je kamera vypnutá.

## 1.1.0 (versionCode 2)

### Přidáno
- **Nahrávání videa s anonymizací zapečenou v souboru** (MP4, H.264, `MediaCodec` + `MediaMuxer`). Do souboru se kreslí snímek spolu s jeho anonymizovanými oblastmi; snímky bez výsledku detekce se zahazují, takže se nikdy nezapíše surový obraz.
- Ukládání do `Movies/FaceAnonymizer` přes MediaStore (Android 10+, bez oprávnění k úložišti); Android 7–9 přes `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`).
- Tlačítko Nahrávat (červené při záznamu) + časovač, hláška o umístění souboru. Záznam se bezpečně ukončí v `onPause` / `onDestroy`; při nahrávání je zamčená orientace a nelze přepnout kameru.
- **Volitelný zvuk** (AAC, `AudioRecord`, `RECORD_AUDIO`), ve výchozím stavu vypnutý; při odmítnutí oprávnění se nahrává bez zvuku.
- **Podržení tváří 300 ms** při výpadku detekce (`LandmarkHold`, sledování stop, platí i pro více tváří).
- Nové režimy: **Pruh přes oči** (natočený podle linie očí), **Barva** (volitelná barva), **Oválné rozostření**, **Smajlík**, **Glitch**.
- Posuvník **Síla** (blur / pixelace / glitch) – relativní k velikosti oblasti.
- Výběr režimu přes posuvné čipy; cíl (Oči / Obličej / Obě) se vypíná u režimů s pevným cílem.
- Rozlišení analýzy cílí na 1280×720 (16:9, stejný poměr jako náhled).
- Jednotkové testy: geometrie pruhu přes oči (úhel, rozměry, hranice), ovál a kruh, podržení tváří, vložení snímku do kodéru, mapování síly.
- README a CHANGELOG v češtině.

### Změněno
- Anonymizace se počítá jako malá mřížka buněk (průměrování po půlkách), kterou Canvas natáhne – rychlejší a nezávislá na rozlišení.
- Při změně rotace displeje se aktualizuje `targetRotation` analýzy.
- Barvy a styly prvků (čipy, tlačítka) čitelné na tmavém panelu v obou tématech.
- Tvar, který nejde spočítat (pruh, kruh, ovál), se nahradí obdélníkem přes obličej.

### Známá omezení
- Chování na reálném zařízení (kodér, zvuk, výkon, FPS) nebylo ověřeno.
- FPS videa je dané rychlostí detekce, proměnná frekvence snímků, synchronizace zvuku přibližná.

## 1.0.0 (versionCode 1)

- Náhled CameraX, MediaPipe Face Landmarker v režimu LIVE_STREAM, režimy NONE / BLUR / PIXELATE / BLACKOUT, cíl EYES / FACE / BOTH, přepínání kamery, FPS/inference štítek, až 4 tváře.
