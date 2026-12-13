# Face Anonymizer

**Face Anonymizer** je Android aplikace, která anonymizuje **obličeje**, **oči** (jeden cenzurní pruh přes obě oči) a **registrační značky (SPZ)** v živé kameře, na fotkách i ve videu. Veškeré zpracování probíhá **přímo v zařízení**.

## Ve zkratce (verze 2.1.1)

- **Co dělá:** detekuje obličeje, oči a SPZ a zakryje je zvoleným režimem (rozostření, pixelace, barva, černá, pruh přes oči, smajlík, maska, glitch…) – v náhledu kamery, při focení, při nahrávání videa i při zpracování fotek a videí z galerie.
- **Cíle anonymizace:**
  - **Obličej** – zakryje celý obličej.
  - **Oči** – nakreslí **jeden pruh přes obě oči**, natočený podle linie očí.
  - **Obě** – zakryje obličej a navíc nakreslí pruh přes oči.
- **Paleta barev:** černá (první v paletě), modrá (výchozí), červená, zelená, žlutá, růžová, bílá, šedá. Zvolená barva se ukládá.
- **Stack:** Kotlin, CameraX, MediaPipe (Face Landmarker, detektory), ML Kit Text Recognition (jen varianta `standard`), AndroidX / Material, view binding (XML layouty).
- **Sestavení:**
  ```bash
  export JAVA_HOME=/cesta/k/jdk-17
  ./gradlew assembleDebug
  ```
  Nástroje: AGP 8.7.3, Kotlin 2.0.21, Gradle 8.10.2 (wrapper), JDK 17. `local.properties` s cestou k SDK (`sdk.dir`) si Android Studio vytvoří samo, v repozitáři není.
- **Soukromí:** aplikace zpracovává obraz jen v telefonu a **nic neodesílá ze zařízení**. Fotky a videa se ukládají lokálně; metadata (GPS, model telefonu, čas) se dají odstranit. Varianta `strict` navíc nemá oprávnění k internetu.

Podrobný popis funkcí následuje níže.

---

Android aplikace (Kotlin + CameraX + MediaPipe Face Landmarker), která v reálném čase detekuje obličeje a oči v kameře, vizuálně je anonymizuje a umí nahrát **video s anonymizací zapečenou přímo v souboru**.

Verze **2.1.1** (versionCode 17): cíl „Oči“ kreslí jeden cenzurní pruh přes obě oči; v paletě je černá. Předtím 2.1.0: report jistoty detekce, HDR/10bit → SDR, sledování vyřazené tváře a sestavení **strict**. Změny viz [CHANGELOG.md](CHANGELOG.md).

## Požadavky

- Android Studio Ladybug / novější (AGP 8.7.3, Kotlin 2.0.21, JDK 17)
- Android SDK 35, minSdk 24
- Zařízení nebo emulátor s kamerou (API 24+)

## Otevření projektu

1. V Android Studiu zvolte **File → Open** a vyberte složku `FaceAnonymizer`.
2. Počkejte na synchronizaci Gradle. SDK cesta se bere z `local.properties` (`sdk.dir`). Pokud soubor nemáte, Studio ho vytvoří samo.
3. Spusťte konfiguraci **app** (debug). Aplikace požádá o oprávnění k fotoaparátu.

Kontrola z příkazové řádky (bez sestavení APK):

```bash
export JAVA_HOME=/cesta/k/jdk-17
./gradlew :app:compileStandardDebugKotlin :app:testStandardDebugUnitTest :app:lintStandardDebug
# varianta bez sítě: :app:compileStrictDebugKotlin :app:testStrictDebugUnitTest
```

APK se bez výslovného schválení nesestavuje.

## Model Face Landmarker

Aplikace očekává soubor:

```
app/src/main/assets/face_landmarker.task
```

Oficiální balíček (float16) stáhnete z:

```
https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
```

```bash
mkdir -p app/src/main/assets
curl -L -o app/src/main/assets/face_landmarker.task \
  "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"
```

V tomto zdroji je model už přiložený – od 1.7 **bez** `face_blendshapes.tflite` (aplikace blendshapes nepoužívá), tedy 2 803 152 B místo 3 758 596 B. Všechny modely znovu stáhne (a landmarker stejně ořízne) skript `python3 tools/models/fetch_models.py`. Pokud soubor v assets chybí, aplikace při startu ukáže chybovou hlášku s příkazem `curl`. Přípona `.task` je v Gradle nastavená jako `noCompress`.

## Model doplňkového detektoru (od 1.5)

Pro obličeje z boku (profil) aplikace vedle Face Landmarkeru používá **MediaPipe Face Detector, model BlazeFace short-range**:

```
app/src/main/assets/blaze_face_short_range.tflite      (229 746 B)
```

```bash
curl -L -o app/src/main/assets/blaze_face_short_range.tflite \
  "https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite"
```

Je už přiložený. Přípona `.tflite` je v Gradle `noCompress`. Detektor je součástí stejné knihovny `tasks-vision` (žádná nová závislost, funguje offline). Pokud soubor chybí nebo se nenačte, aplikace ohlásí hlášku a jede dál jen na landmarkeru (profil pak může zůstat odkrytý). Úplný model `blaze_face_full_range.tflite` (≈ 1,1 MB; `…/face_detector/blaze_face_full_range/float16/1/…`) se neosvědčil lépe (viz měření níž), proto není použit.

## Model pro „Celá postava“ (od 1.7)

```
app/src/main/assets/efficientdet_lite0_int8.bin        (4 602 795 B)
https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite
```

EfficientDet-Lite0 int8 (COCO), z výsledků se bere jen třída `person` (`ObjectDetector`, tasks-vision – žádná nová závislost). Přípona `.bin` záměrně: na rozdíl od `.tflite` není v `noCompress`, takže ho AGP v APK zkomprimuje (≈ 3,39 MB); aplikace model čte do bufferu (`setModelAssetBuffer`), komprese tedy nevadí. Vybráno po porovnání v MediaPipe (Python) na fotkách ulic: `selfie_multiclass` (16 MB) a `pose_landmarker_lite` (5,8 MB) jsou velké, `selfie_segmenter` funguje jen zblízka, float16 EfficientDet má 7,3 MB. Odhad arm64 debug APK s modelem: **≈ 24,4–24,7 MB** (spočítáno z 1.6 APK a velikostí komprimovaných položek; APK nebylo sestaveno).

## Celá postava (od 1.7)

Přepínač **Celá postava** v Nastavení (výchozí vypnuto) zakryje celou postavu obdélníkem (+6 % okraj) stejným režimem jako text (rozostření / pixelace / barva). Funguje v náhledu, záznamu, fotce i videu z galerie.

- Detektor běží každý 3. snímek (Vysoká citlivost: každý 2., nižší práh 0,30 místo 0,45); mezi tím se drží poslední boxy. `PersonTracker`: párování podle IoU / vzdálenosti, okamžité zvětšení a pomalé zmenšení boxu, podržení 500 ms a pak zmizení během 250 ms.
- Postava s **vyřazenou tváří** („Jen já“, klepnutí) se nezakryje – pokud v jejím boxu není i jiná, nevyřazená tvář.
- Tváře se kreslí i tak (pod postavou), takže vypnutí detektoru (chyba modelu) neodkryje obličej.
- Omezení: obdélník, ne obrys; částečně zakryté nebo velmi malé postavy se nemusí najít; přidává zátěž CPU. Na telefonu neověřeno.

## Novinky 2.0

### Odstranění metadat (výchozí zapnuto)
Nastavení → **Soubory a soukromí → Odstranit metadata**. Uložené fotky a videa (kamera, galerie, sdílení, dávka) neobsahují polohu GPS, značku/model telefonu ani původní čas pořízení:
- fotky: nový JPEG s vypáleným otočením, `JpegMetadata.strip` (pryč EXIF, XMP, IPTC, komentáře, segmenty výrobců; zůstává JFIF, ICC profil, Adobe APP14). Při vypnuté volbě se u fotky z galerie přenese EXIF originálu s orientací 1 a bez náhledu;
- videa: žádné `setLocation`, po uložení `Mp4Metadata.sanitize` (boxy `udta`/`meta` → `free`, časy `mvhd`/`tkhd`/`mdhd` = 0); MediaStore dostane jen název, typ a složku; název `FaceAnonymizer_<čas>`.

### Model SPZ
Jen ve variantě **`debugMinified`** (a release): skutečný detektor SPZ (SSD MobileNetV2, fp16, 5,56 MB, `app/src/plateModel/assets/plate_detector.bin`) přes MediaPipe ObjectDetector. Natrénován lokálně přes MediaPipe Model Maker na datasetu *keremberke/license-plate-object-detection* (CC BY 4.0, snímky Open Images CC BY 2.0), bez Ultralytics/AGPL – podrobnosti a atribuce v `app/src/plateModel/README.md`. Na 58 fotkách aut z Wikimedia Commons našel ≈ 40 SPZ (heuristika 1.9: 5 ze 45) při ≈ 11 falešných boxech; malé vzdálené značky často mine. Ve variantě `debug` (bez modelu, kvůli limitu 25 MB) a při chybě modelu běží heuristika `PlateHeuristic` z 1.9.

Zálohy: aplikace se od 2.0 nezálohuje (`allowBackup=false`), historie ani nastavení neopustí telefon.

### Sdílení do aplikace
Z galerie nebo jiné aplikace **Sdílet → Anonymizovat** (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `image/*`, `video/*`). Obrazovka ukáže, co přišlo, a souhrn nastavení; **Zpracovat** (u jednoho videa i **Ručně doladit**). Po dokončení se rovnou nabídne sdílení výsledků dál. `ACTION_VIEW` záměrně není.

### Dávka
Tlačítko galerie vybere až **30 fotek a videí**. Zpracují se postupně ve službě v popředí; notifikace ukazuje **n/N** a má **Zrušit**. Souhrn po položkách, **Sdílet vše**, odkaz do historie. Fotky z galerie zpracuje `GalleryPhotoProcessor` (důkladná detekce tváří jako kontrola fotky, postavy, SPZ + OCR), max. 4096 px a 80 MB.

### Změna hlasu ve videu
Nastavení → **Změna hlasu ve videu**: Beze změny / Nižší / Hluboký / Vyšší. Posun výšky tónu (`PitchShifter`) na PCM před kódováním AAC, při nahrávání i u videa z galerie; délka a synchronizace zůstávají. **Není to bezpečná anonymizace hlasu** – posun jde zčásti vrátit a slova, přízvuk i tempo zůstávají.

### Porovnání před/po
- Fotka z kamery: volba **Porovnat fotku před uložením** → posuvník Originál / Anonymizováno, **Uložit** nebo **Zahodit** (vše jen v paměti).
- Editor videa z galerie: **Porovnat** ukáže aktuální snímek s tvářemi (bez odebraných) a ručními oblastmi.

### Historie a nový export
Nastavení → **Historie zpracování**. Ukládá se jen datum, odkaz na výstup, odkaz na zdroj (jen při trvalém přístupu), původ a použité nastavení – **žádné náhledy ani kopie originálů** (`files/history.tsv`, max. 300). Akce: Otevřít, Sdílet, Znovu exportovat jiným režimem, Smazat soubor, Odebrat z historie; **Vymazat** celou historii. Nový export potřebuje originál – u záznamů z kamery originál neexistuje a sdílené soubory obvykle trvalý přístup nedovolí; aplikace to vysvětlí.

## Předvolby jedním klepnutím (od 1.9)

Čip v horní liště (ikona posuvníků) a sekce **Předvolby** nahoře v Nastavení:

| Předvolba | Co nastaví |
| --- | --- |
| **Sociální sítě** | rozmazání celé tváře, síla 85, SPZ (Veškerý text zůstane, pokud byl zapnutý), vysoká citlivost, 1080p, střední datový tok, kontrola fotky ano / videa ne, bez celé postavy |
| **Rychlé** | 720p, nízký datový tok, normální citlivost (doplňkový detektor jen na každém 2. snímku → plynulejší náhled), bez textu, bez kontroly, bez celé postavy; režim anonymizace zůstává (u „Žádný“ se přepne na rozmazání) |
| **Maximální soukromí** | celá postava, vysoká citlivost, veškerý text, rozmazání celé tváře na plnou sílu, kontrola fotky i videa |
| **Vlastní** | vrátí nastavení, které jste měli před prvním výběrem předvolby |

Předvolba nemění kameru, zvuk, režim spouště, masku ani barvu. Která předvolba je aktivní, se pozná z nastavení (`Presets.detect`) – jakákoli ruční změna přepne čip na „Vlastní“. Vlastní nastavení se ukládá spolu s ostatními (klíče `custom.*`). Pozn.: záznam má vždy konstantních 30 FPS – „Rychlé“ zrychluje detekci a náhled, ne snímkovou frekvenci souboru.

## Ruční doladění videa z galerie (od 1.9)

Po výběru videa z galerie se nabídne **Zpracovat hned** nebo **Ručně doladit…**. Editor (`VideoEditActivity`):

- **Posuvník času** a náhled snímku (`MediaMetadataRetriever`, při tažení nejbližší klíčový snímek, po puštění přesný snímek).
- **Přidat oblast:** tahem nakreslíte obdélník (klepnutím malý čtverec). Oblast platí **od zobrazeného okamžiku** a při zpracování se **sleduje automaticky** (`ManualRegionTracker`: porovnání šablony 16×16 vzorků jasu na snímku zmenšeném na 320 px, hrubé + jemné hledání posunu, odolné vůči změně jasu; střed se přitahuje k automaticky nalezené tváři, která oblast překrývá). Když se šablona ztratí, oblast zůstane na posledním místě a pomalu se zvětší až na 1,6× (soukromí má přednost). Podržením položky v seznamu nastavíte **konec** oblasti v aktuálním okamžiku.
- **Odebrat tvář:** na snímku proběhne stejná důkladná detekce jako u kontroly fotky; klepnutím na oranžovou tvář ji odeberete z anonymizace (zelená = odebraná). Při zpracování se značka naváže na stopu trackeru, která je v tu chvíli na místě klepnutí (`ExclusionBinder`, okno 0,7 s); stopa pak zůstane odkrytá, dokud ji tracker drží (i přes krátké zakrytí díky znovurozpoznání z 1.7). Nenajde-li se v okně, značka propadne a tvář se anonymizuje. Postava s odebranou tváří se při „Celé postavě“ nezakryje.
- **Seznam úprav** (čipy): klepnutí = skok na začátek, × = smazat. **Zpracovat** spustí běžné offline zpracování s úpravami (předávají se službě jako text, stav editoru přežije otočení displeje).
- Omezení: oblast se sleduje jen **dopředu** od okamžiku přidání (začněte v prvním snímku, kde je objekt vidět); šablona nezvládá změnu velikosti (přiblížení) ani otočení objektu; rychlý pohyb víc než ~0,6× velikosti oblasti za snímek ji ztratí. Ruční úpravy jsou jen pro video z galerie (ne pro živé nahrávání).

## Okraje snímku (od 1.9)

Tvář, která do záběru teprve vchází, je useknutá – detektor ji vidí později, s nižším skóre a užší. Proto (`EdgePolicy`):
- Brána doplňkového detektoru u boxů do 2 % od okraje povolí poměr stran 0,25–2,6 a pustí je **hned** od skóre 0,60 (jinde 0,80 nebo potvrzení ve 2 ze 3 běhů). Minimální skóre podle citlivosti a strop velikosti (65 % kratší strany) platí dál – obří falešné boxy z 1.7.0 neprojdou.
- Tvář blíž než 6 % k okraji dostane navíc **obdélník od své oblasti až k okraji** (kreslí se pod masku; u cíle „Oči“ ne).
- Dlaždice kontroly před uložením (1.8) pokrývají okraje i u fotky a u videa s kontrolou.

## Kontrola před uložením (od 1.8)

- **Fotka** (výchozí zapnuto): před uložením důkladná detekce na čistém snímku – landmarker IMAGE + BlazeFace na celém snímku a v zrcadle, BlazeFace i ve 4 dlaždicích 2×2. Nové tváře (landmarker, nebo ≥ 2 pohledy, nebo skóre ≥ 0,80; boxy přes bránu z 1.7.1) se dokreslí; už zakryté se nezdvojí, vyřazené se nikdy nezakryjí. Lišta s průběhem a **Zrušit** (fotka se pak neuloží).
- **Video** (přepínač „Kontrola i u videa“, výchozí vypnuto): video z galerie – detektor i v zrcadle a dlaždicích, potvrzení 2 ze 3 sousedních snímků. Nahrané video – po uložení offline průchod a nahrazení původního souboru (čisté snímky se neukládají ani dočasně, protože by šlo o neanonymizovaný záznam na disku). Vynechá se, když byla během záznamu vidět vyřazená tvář.
- Kompromisy: kontrola nahraného videa znamená druhé překódování (mírná ztráta kvality) a minuty čekání; tvář, kterou živě zakryla maska, už nejde „překreslit“ – kontrola jen doplní přehlédnuté.

## Menší APK: varianta debugMinified (od 1.8)

`debugMinified` = debug + R8 (minify, shrinkResources), podepsaná debug klíčem. Odhad arm64 APK ≈ 18,4 MB místo 24,5 MB (dex ≈ −5,4 MB, zdroje ≈ −0,7 MB; jazyky omezené na cs + en). Keep pravidla jsou v `app/proguard-rules.pro`. Na zařízení zatím neověřeno – při problému použijte `debug`.

## Brána proti falešným obličejům (od 1.7.1)

Boxy doplňkového detektoru (jen z něj, bez potvrzení landmarkerem) procházejí `SecondaryFaceGate`: skóre ≥ 0,35 (Vysoká) / 0,50 (Normální), strana ≤ 65 % kratšího rozměru snímku, poměr stran 0,45–1,9 a potvrzení ve 2 ze 3 běhů detektoru (skóre ≥ 0,80 hned). Velikost oblasti tváře omezuje `RegionLimits` (≤ 2,4× naměřený box, ≤ 1,15× snímek) a tracker nepřiřadí stopu k boxu s poměrem velikostí > 2,5. Počítadlo vlevo nahoře ukazuje kreslené oblasti (tváře včetně podržených; při Celé postavě „N + M os.“). Omezení: slabé profilové tváře se skóre pod prahem se samy nezakryjí.

## Obličej z boku a citlivost detekce (od 1.5)

**Problém:** Face Landmarker při velkém natočení hlavy (yaw přes ~60° a profil) často selže a tvář zůstane odkrytá.

**Řešení – sloučení dvou detektorů** (`FaceFusion`, `PseudoFace`, `HeadPose`):

1. Landmarker dál dává 478 bodů. Doplňkový detektor (BlazeFace) dává jen boxy (a klíčové body očí).
2. Boxy detektoru, které se nepřekrývají s tváří landmarkeru (IoU < 0,3 **a** méně než 60 % plochy boxu uvnitř tváře landmarkeru), se stávají **dalšími tvářemi**. Překrývající se boxy detektoru se předtím sloučí do sjednocení (v profilu detektor často vrací dva částečné boxy jedné hlavy).
3. Takové tváře jdou do `FaceTracker`u jako „pseudo-landmarky“ (4 rohy boxu, případně + 2 ověřené oči), takže mají stejné vyhlazování, podržení 300 ms, předpověď i vyřazení klepnutím.
4. Tvary pro tvář jen z detektoru: **Obličej** = box rozšířený o 22 % do stran, 30 % nahoru, 12 % dolů (detektor v profilu box podhodnocuje); **Oči** = boxy kolem klíčových bodů očí, jen když dávají smysl (rozestup, poloha v horní části boxu, malý sklon), jinak **horních ≈ 62 % rozšířeného boxu** (bezpečná výchozí varianta – kryje oči při každém natočení); **Pruh přes oči** = pruh podle klíčových bodů, jinak odhad linie očí (40 % výšky boxu); Ovál / Smajlík / Maska = elipsa / kruh / maska přes rozšířený box.
5. **Rozšíření podle natočení:** u tváře z landmarkeru se z geometrie (poloha špičky nosu vůči okrajům obličeje 234 a 454 podél linie očí) odhadne yaw (0 = přímo, ±1 = profil). Nad ~30 % se oblast (obdélník, ovál, kruh, maska) hladce rozšíří na **odvrácené straně** až o 50 % šířky (ucho, vlasy), protože ovál se v profilu zužuje na viditelnou polovinu.

**Citlivost detekce** (přepínač Normální / Vysoká, ukládá se; výchozí **Vysoká** kvůli soukromí):

| | Normální | Vysoká |
|---|---|---|
| Landmarker: detekce / přítomnost / sledování | 0,5 / 0,5 / 0,5 | 0,3 / 0,3 / 0,4 |
| Doplňkový detektor: práh | 0,4 | 0,2 |
| Doplňkový detektor: frekvence | každý 2. snímek (výsledek se přenáší 200 ms) | každý snímek |

Změna se projeví hned (modely se vytvoří znovu bez ztráty sledování a výjimek). Platí v náhledu, záznamu, fotce i při zpracování videa z galerie (tam detektor běží v režimu VIDEO; citlivost se předává službě).

**Měření (Python MediaPipe 1.2.3 na 16 fotkách lidí z boku/natočených z Wikimedia Commons a 6 snímcích bez obličeje; malý vzorek, jen orientační):**

| Detektor | tváře nalezeny | snímky bez obličeje s falešným poplachem |
|---|---|---|
| Face Landmarker (práh 0,5; i 0,3) | 3/16 | – |
| BlazeFace short-range @0,5 / @0,3 / @0,2 | 9 / 13 / **16** z 16 | 1 / 1 / 2 z 6 |
| BlazeFace full-range @0,5 / @0,3 / @0,2 | 8 / 12 / 14 z 16 | 1 / 3 / 3 z 6 |
| short + full dohromady @0,2 | 16 z 16 | 3 z 6 |

Short-range je tedy stejně dobrý nebo lepší než 4,7× větší full-range a dává méně falešných poplachů. **ML Kit Face Detection nebyl použit ani změřen:** vyžaduje novou závislost (`play-services-mlkit-face-detection`), stažení modelu přes Play services a asynchronní volání, a na tomto stroji ho nelze ověřit; MediaPipe detektor profil zvládá bez toho.

**Cena:** Vysoká citlivost přináší falešné poplachy (kousek zakrytého pozadí, které se krátce podrží); pro soukromí je to záměrně přijato. Normální citlivost v měření nachází jen asi 9–13 z 16 profilů (práh 0,4 leží mezi řádky 0,5 a 0,3).

## Uživatelské rozhraní (od 1.6)

Aplikace je celoobrazovková kamera (edge-to-edge) a ovládání leží nad obrazem na průhledných „skleněných“ površích (poloprůhledná tmavá plocha, rohy 24 dp, tenký obrys). Overlay zůstává tmavý ve světlém i tmavém motivu (téma `ThemeOverlay.FaceAnonymizer.Camera`); jen dialog Nastavení se řídí motivem systému.

- **Horní lišta:** stavový „pill“ (počet tváří · FPS; při nahrávání červená tečka a čas), přepnutí kamery (při nahrávání skryté), rychlý čip textového režimu (klepnutím Vyp → SPZ → Vše) a ozubené kolo (Nastavení).
- **Dole:** karta rychlých voleb, karusel režimů (ikona + krátký název, vybraný zvýrazněn), přepínač **Fotka / Video**, velká spoušť a po stranách tlačítko videa z galerie (vlevo) a „Jen já“ / reset vyřazení (vpravo).
- **Spoušť** je jedna: v režimu Fotka bílá (vyfotí), ve Videu červená (spustí nahrávání) a při nahrávání se změní na červený zaoblený čtverec (zastaví). Volba Fotka/Video se pamatuje. Spoušť dává haptickou odezvu.
- **Rychlé volby** (`QuickControls`, čistě JVM, testované) ukazují jen to, co vybraný režim používá: Cíl (Oči / Obličej / Obě), Síla, Barva (kolečka místo cyklického tlačítka), Maska (emoji / obrázek z galerie). Režimy bez voleb (Pruh přes oči, Smajlík, Žádný) kartu schovají.
- **Nastavení (BottomSheet):** kvalita 720p / 1080p, datový tok, zvuk, vyhlazování, citlivost detekce, text (Vyp / SPZ / Vše) – po sekcích s nadpisy a popisy.
- **Zpracování videa z galerie:** karta s náhledem (první snímek), ukazatelem průběhu, odhadem zbývajícího času a tlačítkem Zrušit.
- **Na šířku** je ovládání (přepínač, spoušť, tlačítka) v boční svislé liště (`layout-land`). Otočení vytvoří aktivitu znovu (`configChanges` je jen `uiMode`), takže se kamera restartuje; během nahrávání je orientace zamčená.
- Dostupnost: popisky pro čtečku, cíle dotyku ≥ 48 dp, mřížka 8 dp. Ikony (16 vektorů) generuje jediný zdroj `tools/ui/icons.py` (`python3 tools/ui/icons.py` přepíše `res/drawable/ic_*.xml`); ikona aplikace má i monochromatickou vrstvu.
- Rozložení `activity_main.xml` má 59 prvků (karusel a barvy se vytvářejí v kódu), proto je lint `TooManyViews` čistý a potlačení bylo odstraněno.

## Režimy anonymizace

Režimy se vybírají posuvnou řadou čipů (Chip). Cíl (Oči / Obličej / Obě) se u režimů s pevným cílem vypne.

| Režim | Popis | Cíl | Síla | Barva |
|---|---|---|---|---|
| Žádný | bez úpravy | – | – | – |
| Rozostření | zmenšení na mřížku buněk a bilineární zvětšení | volitelný | ano | – |
| Pixelace | mřížka buněk zvětšená bez filtru (ostré bloky) | volitelný | ano | – |
| Černá | zaoblený černý obdélník | volitelný | – | – |
| **Pruh přes oči** | černý cenzurní pruh přes obě oči, natočený podle linie očí (koutky 33 a 263), sleduje náklon hlavy | vždy oči | – | – |
| **Barva** | plná barevná plocha, barva se přepíná tlačítkem Barva | volitelný | – | ano |
| **Oválné rozostření** | rozostření oříznuté do oválu obličeje (ne obdélník) | vždy obličej | ano | – |
| **Smajlík** | smajlík přes celý obličej, natočený podle sklonu hlavy (kreslený z primitiv, žádné externí soubory) | vždy obličej | – | – |
| **Maska** (od 1.4) | maska přes celý obličej: vestavěné emoji 😀😎🤡👽🐱 (vykreslené písmem zařízení) nebo vlastní obrázek z galerie; natočená podle sklonu hlavy, přiléhá na ovál obličeje | vždy obličej | – | – |
| **Glitch** | hrubá mozaika s posunutými pruhy a azurovým/purpurovým nádechem | volitelný | ano | – |

**Síla** (posuvník 0–100) určuje, na kolik buněk se oblast zmenší **napříč její šířkou** (rozostření 14→4, pixelace 24→6, glitch 20→8). Výsledek tedy nezávisí na rozlišení ani na velikosti tváře: vyšší síla = méně buněk = silnější anonymizace. Výchozí hodnota je 50.

Když se pro tvář nepodaří spočítat speciální tvar (pruh, kruh, ovál), zakryje se celý obličej obdélníkem – nenechá se odkrytý.

## Maska: emoji nebo vlastní obrázek (od 1.4)

Režim **Maska** přidá řádek 😀 😎 🤡 👽 🐱 🖼. Emoji se kreslí jako text písmem zařízení do bitmapy oříznuté na viditelný obsah (když zařízení emoji písmo nemá, použije se žlutý kruh). Tlačítko 🖼 otevře **Photo Picker** (`PickVisualMedia.ImageOnly`, bez oprávnění ke galerii). Od 1.6.1 se nejdřív **zkopírují všechny byty URI** do interního souboru a teprve z něj se dekóduje (`ImageDecoder` na API 28+, jinak `BitmapFactory` s `inSampleSize`; EXIF otočení, max. 1024 px, uloží se jako `files/mask/mask_<čas>.png`, starší maska se smaže). Tím pádem obrázek funguje i po zániku oprávnění k původnímu URI a nespoléhá se na `mark`/`reset` u proudu z galerie. (V 1.4–1.6.0 import padal u každého obrázku: výsledek `decodeStream` při pouhém čtení mezí je vždy `null` a kód to bral jako chybu.) Obrázek si lze kdykoli změnit dalším klepnutím na 🖼. Průhledné PNG se vykreslí s průhledností.

Geometrie (`MaskGeometry`, čistě JVM, testovaná): body oválu obličeje se promítnou do soustavy natočené o úhel linie očí, z toho vznikne těsný natočený obal; maska se zvětší o 12 % a **pokryje** ho se zachováním poměru stran obrázku (bez deformace, přesah se nechá). Maska se kreslí do natočeného obdélníku (`RegionShape.Bar`) v náhledu, záznamu, fotce i při zpracování videa z galerie. Maska je sdílená bitmapa (`MaskProvider`), proto offline zpracování nerecykluje bitmapu regionů s `ownsBitmap = false`.

## Nahrávání videa

Tlačítko **Nahrávat** (při nahrávání červené, s časovačem) uloží MP4 do `Movies/FaceAnonymizer` (např. `Movies/FaceAnonymizer/FaceAnonymizer_20261202_194500.mp4`). Po uložení se zobrazí hláška s umístěním.

### Jak to funguje

Neukládá se obraz z kamery. Každý snímek, který MediaPipe zpracuje, se vykreslí do vstupního `Surface` H.264 kodéru (`MediaCodec`) **spolu s anonymizovanými oblastmi z téhož snímku** (stejný kód jako náhled, `RegionPainter`) a zapíše se přes `MediaMuxer` do MP4. Video proto obsahuje jen už anonymizované snímky. Snímek a landmarky jsou ze stejného okamžiku, takže anonymizace nezaostává za obrazem.

- Snímky, které MediaPipe zahodí (je zaneprázdněný), se **nenahrají vůbec** – nikdy se nezapíše „surový“ snímek bez výsledku detekce.
- **Kvalita (od 1.4):** přepínač **720p / 1080p**. Rozlišení analýzy kamery (`ImageAnalysis`) i záznamu se řídí volbou, poměr stran 16:9. Když kamera 1080p nemá, CameraX vybere nejbližší nižší; velikost souboru se pak ještě upraví podle kodéru (násobek 16, případně se zmenší na největší podporovanou). Po spuštění záznamu se v hlášce zobrazí **skutečné** rozlišení, FPS, datový tok a typ kodéru a při nižším rozlišení než požadovaném i upozornění. Kvalita jde měnit jen mimo záznam (změna znovu naváže kameru).
- **Datový tok:** předvolby Nízký / Střední / Vysoký = 0,08 / 0,15 / 0,25 bitu na pixel a snímek při 30 FPS (720p: ≈ 2,2 / 4,1 / 6,9 Mb/s, 1080p: ≈ 5 / 9,4 / 15,7 Mb/s), omezeno na 1–25 Mb/s a na rozsah podporovaný kodérem.
- **Výběr kodéru (`MediaCodecInfo`):** projdou se všechny kodéry H.264, ponechají se ty se vstupem přes Surface, podporou rozměru (`isSizeSupported`) a rozměru při 30 FPS (`areSizeAndRateSupported`); hardwarové jdou před softwarovými, první, který půjde nakonfigurovat, vyhraje (záložně systémová volba jako v 1.3).
- Klíčový snímek každou sekundu.
- Přední kamera se ukládá zrcadlově (stejně jako náhled).
- Při nahrávání je otočení displeje zamčené a nelze přepnout kameru (tlačítko je neaktivní).
- Nahrávání se bezpečně ukončí v `onPause` i `onDestroy` (soubor se dokončí na pozadí).

### Konstantní 30 FPS (od 1.4)

Do 1.3 měl soubor proměnnou snímkovou frekvenci podle rychlosti detekce, což na přehrávačích působilo trhaně. Od 1.4 se zpracované snímky zapisují na **pevnou časovou osu po 1/30 s** (`CfrTimeline`, `FrameRing`):

- Každý snímek nese čas pořízení. Pro tick osy *k* (obsahový čas = začátek + *k*/30 s) se vybere **nejbližší snímek podle času pořízení**: když nový chybí, předchozí se **zdvojí**; když jich přišlo víc, přebývající se **zahodí**.
- Tick se zpracuje s prodlevou ≈ 150 ms za svým obsahovým časem, aby k němu stihl dorazit asynchronní výsledek detekce. Po zaseknutí se doženou nejvýš 6 ticků, další se přeskočí (v ose vznikne mezera, nezačne se „dohánět“).
- PTS každého snímku v MP4 je přesně *k*·33 333 µs. Čas, který kodér přidělí snímku (vložení do Surface), se přes `PtsMapper` spáruje s cílovým PTS; zahozené snímky kodéru se přeskočí a při neshodě hodin se páruje podle pořadí.
- Pořád platí, že se nahrají jen snímky s výsledkem detekce; zdvojení opakuje už anonymizovaný snímek.

### Synchronizace zvuku a videa (od 1.4)

Video i zvuk se časují na **stejných hodinách `System.nanoTime` v okamžiku pořízení**:

- Čas snímku z kamery (`ImageProxy.imageInfo.timestamp`) je buď na hodinách `nanoTime`, nebo `elapsedRealtimeNanos`; `ClockMapper` pozná které podle věrohodného zpoždění (−5 ms až 2 s) a převede ho. Když nesedí žádné, použije se čas doručení.
- Čas zvuku: `AudioRecord.getTimestamp(…, TIMEBASE_MONOTONIC)` dá dvojici (pozice, čas), z ní se spočítá čas prvního vzorku (`AudioSync.t0FromTimestamp`); vzorek *n* má čas t0 + *n*/44100. Bez časové značky z mikrofonu se po ≈ 20 čteních použije odhad podle příchodu dat.
- Začátek videa (čas prvního snímku) je společný nulový bod. **Zvuk před prvním snímkem videa se zahodí** (včetně části bloku), ostatní vzorky dostanou PTS = čas vzorku − začátek.
- Zakódované vzorky čekající na rozjetí muxeru se drží v paměti (strop ≈ 16 MB), kodéry tedy nečekají na druhou stopu.

**Zvuk zůstává ve výchozím stavu vypnutý.** Synchronizaci jsem nemohl ověřit na zařízení (žádný telefon k dispozici), takže nechci zvuk zapínat automaticky. Logika je pokrytá jednotkovými testy (převod hodin, t0, ořez, společný nulový bod), ale předpoklady o zařízení (že časová razítka snímků jsou na nanoTime/boottime, že kodér dá snímku z Canvasu čas vložení a že `getTimestamp` je dostupné) jsou neověřené. Odhad zbytkového posunu: desítky ms (latence mikrofonu mimo `getTimestamp`).

### Podržení při výpadku detekce (ochrana proti úniku obličeje)

Když MediaPipe tvář na pár snímků ztratí (rychlý pohyb, rozmazání), použijí se **naposledy známé landmarky ještě 300 ms** (`FaceTracker`). Tváře se sledují jako stopy (párování podle překryvu IoU, záložně podle vzdálenosti středů), takže se podrží i jedna ze dvou tváří, která zmizela. Platí to pro náhled, záznam i zpracování videa z galerie.

Omezení: podržená oblast je na poslední známé pozici (neposouvá se s tváří). Rychle se pohybující tvář tak může na okraji uniknout. Je to ochrana proti výpadkům, ne záruka.

### Znovurozpoznání a plynulé mizení (od 1.7)

- Po 300 ms podržení oblast **plynule zmizí během 250 ms** (průhlednost, `TrackFade`). Objevení je vždy **okamžité a v plné síle** – nová ani znovu nalezená tvář se nikdy nezobrazí poloprůhledně a dokud je tvář vidět, nemizí.
- Ztracená stopa se pamatuje **2 s**: když se tvář vrátí (krátké zakrytí, otočení), dostane **stejné id**, pokud sedí poloha (tolerance roste s dobou ztráty), velikost (max. 1,8×) a **barevný podpis vzhledu** (`AppearanceSignature`: histogram odstínu × sytosti 8×4 + 4 jasové koše uvnitř tváře, podobnost Bhattacharyya ≥ 0,80). Po znovurozpoznání se filtry vynulují, aby oblast nezaostávala.
- Stopa **vyřazená** z anonymizace se znovu napojí jen s podpisem a přísnějším prahem 0,90; jinak dostane nové id a anonymizuje se. Vyřazení se pamatuje 2,5 s, přenos na *novou* stopu na stejném místě ale zůstává 1 s.
- Okraj podle rychlosti (`PadSmoother`) roste okamžitě a zmenšuje se plynule (250 ms) – oblast už „nepulzuje“.
- Podpis není biometrie (jen barvy oblečení/pleti/vlasů v oblasti tváře); dvě podobné osoby si ho mohou vyměnit. Na zařízení neověřeno.

## Vyhlazování a předpověď polohy (od 1.2)

Přepínač **Vyhlazování** (ve výchozím stavu zapnutý) zlepšuje sledování tváře:

- **Filtr One Euro** (`OneEuroFilter`) se použije na každý landmark zvlášť. V klidu silně potlačí chvění (minCutoff 1,5 Hz), při rychlém pohybu se mezní frekvence zvedá úměrně rychlosti (beta 30), takže oblast skoro nezaostává.
- **Odhad rychlosti** středu tváře (vyhlazený) – pod prahem 0,03 šířky snímku za sekundu se tvář bere jako stojící.
- **Rozšíření oblasti úměrné rychlosti** (až +25 %), aby rychlý pohyb neodkryl okraj.
- **Lineární předpověď polohy** jen pro **živý náhled**: výsledek detekce je o 1–3 snímky pozadu, proto se hotová oblast posune o `rychlost × (stáří výsledku + 16 ms)`, max. 100 ms dopředu a max. 12 % rozměru snímku.
- Do **nahrávaného souboru** se předpověď nepoužívá: snímek i jeho landmarky jsou ze stejného okamžiku, posun by oblast naopak odsunul od tváře. Vyhlazení a rozšíření podle rychlosti platí i tam.
- Při **zpracování videa z galerie** (režim VIDEO) se vyhlazuje stejně, ale bez předpovědi (snímky se zpracovávají offline v pořadí).

Vypnutím přepínače se landmarky použijí tak, jak je vrátí MediaPipe (zůstává přiřazení tváří a podržení 300 ms).

## Výběr tváří: koho anonymizovat (od 1.3)

- **Klepnutím na tvář v náhledu** ji vyřadíte z anonymizace: tvář se pak zobrazí bez zakrytí a má tenký zelený obrys se štítkem **„Vyřazeno“**. Dalším klepnutím ji znovu anonymizujete. Klepnutí toleruje nepřesný dotyk (24 dp kolem tváře).
- **Jen já** vyřadí jedinou, největší (= nejbližší kameře) tvář; ostatní se anonymizují. **Obnovit vše** zruší všechna vyřazení.
- Vyřazení se váže na **id stopy** z `FaceTracker` (od 1.7 přežije krátké zakrytí díky znovurozpoznání, viz výše). Když stopa zmizí na déle než **1 s** (od 1.7 živě 2,5 s), vyřazení se **zapomene** (bezpečné výchozí chování = anonymizovat). Pokud se do 1 s objeví nová stopa na stejném místě (tracker po delším výpadku přidělí nové id), vyřazení se na ni přenese.
- Vyřazení platí pro **náhled, živý záznam i fotku**. Hlídá se to ve společné cestě (`FaceAnonymizerHelper`), proto se nelze „rozejít“ mezi náhledem a souborem.
- **Zpracování videa z galerie vždy anonymizuje všechny tváře.** Výběr jednotlivých tváří v offline videu zatím není (mimo rozsah 1.3).
- Pozor: vyřazená tvář zůstane v souboru nezakrytá. Použijte jen u lidí, kteří s tím souhlasí.

## Text a SPZ (od 1.3)

Přepínač **Text: vyp / SPZ / Veškerý text** zakrývá text ve snímku pomocí **ML Kit Text Recognition (latinka)** a od 1.9 i **vestavěným offline detektorem SPZ**:

- **Offline SPZ (od 1.9, `PlateHeuristic`)** – bez modelu, bez Play services a bez internetu; běží v obou režimech textu (SPZ i Veškerý text) vedle OCR, takže SPZ se zakrývají i tam, kde ML Kit model chybí. Klasické počítačové vidění na snímku zmenšeném na 640 px: svislé hrany → vodorovné slití do pruhů → souvislé oblasti s poměrem stran 2–8 → ověření (řádky s mnoha přechody, kontrast, světlé pozadí 38–88 %, 5–14 mezer mezi znaky, nízká sytost barev) a buď **modrý EU pruh** vlevo, nebo světlý klidný rámeček nad/pod znaky. Živě ~5× za sekundu, u videa z galerie každý N-tý snímek (≈ 5× za sekundu videa), u kontroly fotky ve 1280 px. Výsledky se drží 500 ms jako OCR.
  - **Měření** (na 65 fotkách aut z Wikimedia Commons pod CC BY / CC BY-SA / FAL / GFDL / PD, zmenšených na 640 px; na stejné sadě se heuristika ladila, takže je výsledek spíš optimistický): zakryto **15 z 29** dobře viditelných SPZ (≈ 52 %); chyběly hlavně malé, šikmé, staré a černé/žluté značky. **~46 falešných poplachů** na 65 fotek (≈ 0,7 na snímek) – okna fasád, cedule a nápisy (rozmaže se zbytečně kus fasády). ~4–5 ms na snímek 640 px na PC (JVM); na telefonu odhadem 10–30 ms.
  - Proč ne model: otevřeně licencovaný detektor SPZ, který by se vešel, jsme nenašli – `autolane/yolox-s-alpr` (Apache-2.0, US značky) má int8 TFLite 8,9 MB (debug APK by přesáhl 25 MB) a potřebuje vlastní runtime TFLite (MediaPipe ObjectDetector bere jen modely s metadaty); menší YOLOv8 varianty jsou často pod AGPL nebo bez jasné licence/velikosti.

- **SPZ** – ze všech rozpoznaných řádků se vyberou jen ty, které vypadají jako registrační značka: po odstranění mezer a pomlček 5–8 znaků A–Z/0–9 s alespoň 1 písmenem a 2 číslicemi (přesný vzor české SPZ `1AB 2345`; předpona státu z modrého pruhu, např. `CZ`, se ignoruje) a poměr stran rámečku řádku 1,8–9. Heuristika není neomylná: může minout značku (OCR ji nepřečte, dvouřádková SPZ, úhel) i zakrýt jiný řetězec podobného tvaru.
- **Veškerý text** – zakryje všechny rozpoznané řádky (kromě drobných šumových rámečků).
- OCR běží **~5× za sekundu** (nejvýš jedno rozpoznávání naráz, na vlastním vlákně), oblasti se podrží **500 ms** mezi běhy a nové výsledky je jen obnoví. Kolem textu je rezerva (30 % výšky řádku do stran, 20 % nahoru a dolů).
- Použije se **aktuální režim anonymizace** (rozostření, pixelace, černá, barva, glitch). Režimy bez smyslu pro text – **Pruh přes oči, Smajlík a Oválné rozostření – se pro text nahradí pixelací**. Při režimu **Žádný** se nezakrývá nic (ani text).
- Platí v náhledu, záznamu, fotce i **při zpracování videa z galerie** (OCR každý N-tý snímek ≈ 5× za sekundu videa, podržení 500 ms).
- **Nebalená varianta ML Kit** (`play-services-mlkit-text-recognition`): model OCR stahují **Google Play services** (aplikace při instalaci požádá přes `com.google.mlkit.vision.DEPENDENCIES`, a po zapnutí režimu Text znovu přes `ModuleInstall`). Rozpoznávání pak probíhá **na zařízení**, snímky se nikam neposílají; online je potřeba jen na jednorázové stažení modelu. Bez Play services nebo bez stažení modelu režim Text nefunguje (aplikace to ohlásí; obličeje fungují dál).
  - Proč ne balená varianta (`com.google.mlkit:text-recognition`): přidává ~11 MB nativní knihovny na architekturu (po kompresi ~4,4 MB) a arm64 debug APK by přesáhl 25 MB (20,8 MB → odhadem ~25,6 MB+). Nebalená varianta přidá jen ~0,7 MB.
- Omezení: OCR je asynchronní a o stovky ms pozadu; při rychlém pohybu kamery se text může na okamžik odkrýt na okraji. U nahrávání je text zakrytý z posledního výsledku OCR (stáří do ~0,5–0,7 s). Pro bezpečné zakrytí textu držte kameru v klidu.

## Fotka (od 1.3)

Tlačítko **Foto** uloží **anonymizovanou fotku** (JPEG, kvalita 92) do `Pictures/FaceAnonymizer` přes MediaStore (Android 10+ bez oprávnění; Android 7–9 přes `WRITE_EXTERNAL_STORAGE`). Do fotky se vypálí totéž, co vidíte: tváře (bez vyřazených) i text/SPZ podle zvoleného režimu.

- Je to **celý analyzovaný snímek** (cílově 1280×720, ne plné rozlišení senzoru), správně otočený podle displeje a u **přední kamery zrcadlený jako náhled** (čistá matematika v `FrameOrientation`, testovaná na JVM).
- Fotka se bere z posledního snímku, ke kterému existuje výsledek detekce (nikdy nezapíše nezpracovaný snímek bez landmarků). Při režimu **Žádný** je fotka bez anonymizace.
- Po uložení se zobrazí lišta s akcí **Sdílet**; klepnutím na text se fotka **otevře**. Totéž se zobrazí po dokončení **nahrávání videa**. Po zpracování videa z galerie byl dialog Sdílet / Otevřít už v 1.2.

## Anonymizace videa z galerie (od 1.2)

Tlačítko **Video z galerie** otevře systémový výběr (Photo Picker, jen videa; na starších Androidech systémový výběr souborů). Vybrané video se zpracuje offline s **aktuálně zvoleným režimem, cílem, silou, barvou a vyhlazováním** a uloží do `Movies/FaceAnonymizer/<název>_anon.mp4`.

### Jak to funguje

1. Služba v popředí (`VideoAnonymizeService`, typ `dataSync`) drží zpracování naživu i po opuštění aplikace; v oznámení je průběh a tlačítko Zrušit. Kamera se po dobu zpracování vypne (šetří CPU a paměť).
2. `MediaExtractor` + `MediaCodec` dekódují video na `ByteBuffer`/`Image` (YUV 4:2:0); `YuvToArgb` převede snímek na ARGB s ohledem na barevný standard (BT.601/709/2020), rozsah (limited/full), ořez, stride a **rotaci z metadat** a rovnou ho zmenší na výstupní velikost.
3. Samostatná instance **FaceLandmarker v režimu VIDEO** (CPU, `detectForVideo`, časová razítka ze zdroje) najde tváře; `FaceTracker` je vyhladí; `RegionBuilder` + `RegionPainter` (stejný kód jako náhled a záznam) vykreslí anonymizaci do bitmapy.
4. `ArgbToYuv` snímek vrátí do YUV a **H.264 kodér** ho zakóduje s **původním časovým razítkem** (zachová se i proměnná snímková frekvence). Výstup: původní rozlišení, **nejvýše 1080p** (delší strana ≤ 1920, kratší ≤ 1080, poměr stran zachován, sudé rozměry), snímková frekvence zdroje, svisle i vodorovně správně otočený obraz (bez příznaku rotace).
5. **Zvuk** se kopíruje **beze změny** (bez překódování) přímo z původní stopy do MP4 a prokládá se podle časových razítek. Když MP4 formát zvuku neumí (např. neobvyklý kodek), zpracování doběhne **bez zvuku** a výsledek to uvede v upozornění.
6. Po dokončení se zobrazí dialog s volbami Sdílet / Otevřít a (při povoleném oznámení) i oznámení. Zrušení nebo chyba smaže nedokončený soubor.

Průběh se zobrazuje v procentech podle délky videa s odhadem zbývajícího času (ETA).

### Chyby, které se hlásí srozumitelně

- video je **HDR** (HDR10 / HLG) nebo **10bitové** – offline cesta zvládá jen 8bitové SDR (jinak by barvy byly špatně); zpracování se odmítne s vysvětlením,
- zařízení **neumí dekódovat** kodek videa (např. AV1 na starším telefonu) nebo nemá kodér H.264 / nepodporuje rozměr,
- dekodér nevrací YUV 4:2:0 snímky, soubor nelze otevřít, chybí oprávnění ke čtení, málo paměti.

### Oprávnění přidaná v 1.2

- `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` – služba v popředí pro zpracování (Android 14 vyžaduje typ),
- `POST_NOTIFICATIONS` (Android 13+, volitelné) – oznámení o průběhu; zpracování běží i při odmítnutí,
- `WAKE_LOCK` – drží CPU vzhůru při vypnuté obrazovce (s časovým limitem 4 h).

Výběr videa přes Photo Picker **nevyžaduje oprávnění ke čtení médií**.

### Výkon a omezení zpracování videa

- Zpracování je **procesorové** (převod barev + FaceLandmarker na CPU) a běží na jednom vlákně. Zdaleka ne v reálném čase: odhadem jednotky snímků za sekundu u 1080p, tedy **minuty až desítky minut** u delších klipů. Skutečná rychlost závisí na zařízení a není změřená.
- Delší zpracování zahřívá telefon; ponechte ho připojený k nabíječce.
- Na Androidu 15 má typ `dataSync` systémový časový limit (cca 6 h za 24 h) – pro běžná videa nepodstatné.
- Barevný standard výstupu se značí podle zdroje; nestandardně označená videa mohou mít mírně posunuté odstíny.
- Zvuk: AAC / AMR (a Opus od Androidu 10) se kopíruje beze změny. **Od 1.7** se jiné formáty (MP3, Vorbis, FLAC, PCM, AC-3…, Opus pod Androidem 10) **překódují offline do AAC-LC** (dekodér → PCM 16 bit → max. stereo → převzorkování na podporovanou frekvenci → kodér AAC 64/128 kb/s) do dočasného souboru a pak se smíchají s videem. Totéž, když muxer stopu odmítne. Video bez zvuku vznikne jen tehdy, když zařízení nemá dekodér nebo převod selže – hláška pak uvádí formát. Hlas se nemění a může osobu prozradit.
- Nedetekovaná tvář (profil, brýle, špatné světlo) zůstane viditelná – zkontrolujte výsledek před sdílením.


### Zvuk (volitelný, ve výchozím stavu vypnutý)

Přepínač **Zvuk** přidá do MP4 stopu AAC (mono, 44,1 kHz, 64 kb/s) přes `AudioRecord`. Oprávnění `RECORD_AUDIO` se vyžádá až při zapnutí přepínače a nahrávání. Když ho uživatel odmítne nebo mikrofon selže, nahrává se bez zvuku (s upozorněním). Od 1.7 se zkouší víc nastavení mikrofonu (zdroj MIC / CAMCORDER / výchozí × 44,1 / 48 / 16 kHz, `AudioCapturePlan`), než se zvuk vzdá; při startu nahrávání s vypnutým zvukem se jednou ukáže upozornění s odkazem do Nastavení (nejčastější důvod videa bez zvuku). Zvuk je ve výchozím stavu vypnutý záměrně: synchronizace (viz výše) je od 1.4 přesnější, ale na reálném zařízení ji nikdo neověřoval. Zapnutí se pamatuje.

### Oprávnění

- `CAMERA` – náhled a detekce
- `RECORD_AUDIO` – jen pro volitelný zvuk
- `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`) – jen Android 7–9; od Androidu 10 se ukládá přes MediaStore bez oprávnění
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `WAKE_LOCK` – zpracování videa z galerie (viz výše)
- Od 1.4 **žádné nové oprávnění ani závislost** (Photo Picker pro obrázek nepotřebuje oprávnění; nastavení v `SharedPreferences`).
- Od 1.3 **žádné nové oprávnění**. Fotka používá stejné úložiště jako video (MediaStore / `WRITE_EXTERNAL_STORAGE` do API 28); OCR využívá `INTERNET` (již tranzitivně přítomné) jen pro stažení modelu přes Play services.
- Nová závislost: `com.google.android.gms:play-services-mlkit-text-recognition:19.0.1`
- Tranzitivně z MediaPipe: `INTERNET`, `ACCESS_NETWORK_STATE` (aplikace sama nic neposílá)

### Úvahy a kompromisy (proč vlastní vykreslování)

Alternativou je CameraX `VideoCapture` s efektem (`OverlayEffect`). Ten ale vyžaduje, aby anonymizační výsledek byl k dispozici synchronně v rámci snímku; detekce MediaPipe je asynchronní a o 1–3 snímky pozadu. Při nahrávání přes efekt by se anonymizace kreslila na starší polohu tváře. Vlastní pipeline (snímek + jeho vlastní landmarky → kodér) je v tomhle ohledu jistější a kompiluje se bez experimentálních API. Cenou je nižší a proměnná snímková frekvence (viz omezení) a že snímky bez výsledku detekce se zahazují.

## Nastavení se pamatují (od 1.4)

Všechna nastavení se ukládají hned po změně a při spuštění se obnoví: režim, cíl, síla, barva, vyhlazování, text/SPZ, zvuk, kvalita, datový tok, přední/zadní kamera a maska (druh, emoji, cesta ke zkopírovanému obrázku). Úložiště je `SharedPreferences` (`SettingsStore`), nikoli DataStore: nepřidává závislost ani coroutines. Převod nastavení na mapu a zpět (`SettingsCodec`, čistě JVM, testovaný) ověřuje hodnoty – neznámý výčet nebo špatný typ se nahradí výchozím, síla se omezí na 0–100, emoji musí patřit do sady, chybějící soubor masky vrátí masku na emoji.

## Tmavý motiv a jazyk (od 1.4)

- Motiv je `Theme.Material3.DayNight` s vlastními barvami pro den (`values/themes.xml`: světlé povrchy dialogů a lišt) i noc (`values-night/themes.xml`: tmavé povrchy, světlá primární, upravené kontejnery a chybová barva). Ovládací panel nad kamerou je tmavý v obou motivech záměrně (leží přes obraz).
- Výchozí jazyk je čeština (`values/strings.xml`), angličtina je v `values-en/strings.xml`. Přeloženy jsou i chybové hlášky záznamu a zpracování videa (dřív pevně v kódu česky); lint `MissingTranslation` je čistý. Technické zprávy výjimek (`IOException` z MediaStore apod.) jsou anglicky.

## Omezení

- **Chování na skutečném zařízení tady není ověřené.** Nahrávání, kodér, zvuk, mapování souřadnic ani rychlost se na telefonu nezkoušely; kód prošel jen kompilací, lintem a jednotkovými testy geometrie.
- **FPS videa:** od 1.4 konstantních 30 FPS. Při pomalé detekci (typicky 1080p na slabším zařízení) se ale snímky **opakují** (zdvojení), takže pohyb nebude plynulejší než detekce – jen se přestane měnit tempo přehrávání. Časování CFR a mapování PTS kodéru se na zařízení nezkoušelo.
- **1080p:** zdvojnásobí práci s bitmapou a detekcí (RGBA snímek ≈ 8 MB, kruhová paměť ≈ 8 snímků ≈ 66 MB); na slabším zařízení klesne FPS detekce. Emoji masky závisí na emoji písmu zařízení.
- **Výkon:** snímek 1280×720 se každý kopíruje do bitmapy (RGBA) a kreslí do kodéru; na slabších zařízeních může klesnout FPS a vzrůst zahřívání/spotřeba.
- **Synchronizace zvuku** je od 1.4 postavená na společných hodinách, ale neověřená na zařízení (viz výše); proto je zvuk ve výchozím stavu vypnutý.
- Text/SPZ: OCR je heuristické a asynchronní, model dodávají Play services; offline detektor SPZ nenajde všechny značky (viz Model SPZ).
- 2.0 (sdílení, dávka, historie, změna hlasu, metadata, porovnání) není vyzkoušené na zařízení. Vynulovaný čas ve videu (1904) může v některých galeriích změnit řazení.
- Offline zpracování videa: viz sekce výše (HDR/10 bit se odmítá, rychlost je nízká, bez ověření na zařízení).
- Anonymizace náhledu je překryv nad `PreviewView`. Samotný náhled pod ním zůstává původní – **záznam obrazovky systému proto není anonymizovaný**. Anonymizovaný je jen soubor nahraný tlačítkem Nahrávat.
- Režim **Žádný** nahrává surový obraz.
- Detekce závisí na osvětlení, úhlu a kvalitě kamery. Brýle, roušky nebo profil mohou výsledek zhoršit. Anonymizace není záruka, že se tvář nedá identifikovat.
- **Profil (od 1.5):** řeší ho doplňkový detektor, ale **zadní strana hlavy, extrémní úhly (pohled shora / zdola), silné zakrytí (ruka, helma, šála) a velmi malé nebo rozmazané tváře** se nemusí najít. Box detektoru v profilu bývá nepřesný (proto velký okraj); jedna hlava může dostat dvě oblasti. Vysoká citlivost dává falešné poplachy (od 1.7.1 je omezuje brána výše). Na reálném zařízení ani na videu to ověřeno nebylo; měřeno bylo jen na 16 fotkách.
- U zvuku se mikrofon nahrává bez úprav, pokud nezapnete změnu hlasu (2.0); i se změnou může hlas osobu prozradit.
- Při jiném scale typu než `FILL_CENTER` by se overlay v náhledu rozjel (záznam není dotčen).

## Struktura

```
FaceAnonymizer/
  app/src/main/java/com/example/faceanonymizer/
    MainActivity.kt           UI, oprávnění, kamera, nahrávání, výběr a průběh zpracování videa
    QuickControls.kt, ModeCarousel.kt, ColorSwatches.kt, ShutterController.kt   rychlé volby podle režimu, karusel, barvy, spoušť Fotka/Video (od 1.6)
    FaceAnonymizerHelper.kt   FaceLandmarker (LIVE_STREAM), výsledky, sledování, předpověď náhledu
    VideoRecorder.kt          kodér H.264 (výběr podle MediaCodecInfo), CFR ticker, AAC se sdílenými hodinami, MediaMuxer
    CfrTimeline.kt            pevná časová osa, kruhová paměť snímků, PtsMapper (čistě JVM)
    AvSync.kt                 ClockMapper (hodiny kamery → nanoTime), AudioSync (t0, ořez zvuku)
    RecordingQuality.kt, EncoderPlanner.kt   720p/1080p, datový tok, volba rozměru a pořadí kodérů
    MaskGeometry.kt, MaskProvider.kt, MaskStore.kt, MaskSet.kt   maska přes obličej (geometrie, bitmapa, import obrázku)
    PersistedSettings.kt, SettingsStore.kt   uložená nastavení (codec čistě JVM + SharedPreferences)
    RegionPainter.kt          kreslení oblastí (sdílené náhledem i záznamem)
    OverlayView.kt            překryv nad náhledem
    Anonymizer.kt             rozostření / pixelace / glitch výřezů
    LandmarkRegionCalculator.kt  obdélníky, pruh přes oči, ovál, kruh
    SecondaryFaceDetector.kt  MediaPipe Face Detector (BlazeFace) – obličeje z boku (IMAGE živě, VIDEO offline)
    DetectorFace.kt           DetectorFace, DetectionSensitivity (prahy), DetectorScheduler (každý n-tý snímek + přenos)
    FaceFusion.kt             IoU, sloučení boxů, boxy detektoru bez tváře landmarkeru → další tváře (čistě JVM)
    PseudoFace.kt             tváře jen z detektoru: pseudo-landmarky, tvary podle režimu a cíle, záloha pro oči
    HeadPose.kt               odhad yaw z landmarků a rozšíření oblasti na odvrácené straně
    FaceTracker.kt            přiřazení tváří, vyhlazení, rychlost, podržení, znovurozpoznání, mizení (čistě JVM)
    AppearanceSignature.kt    barevný podpis, TrackFade, PadSmoother (čistě JVM); AppearanceSampler.kt vzorkování z bitmapy
    VerificationMerge.kt, FrameVerifier.kt   kontrola před uložením: pohledy (zrcadlo, dlaždice), sloučení s živou detekcí (od 1.8)
    SecondaryFaceGate.kt, RegionLimits.kt   brána falešných boxů doplňkového detektoru a strop velikosti oblasti (od 1.7.1, čistě JVM)
    PersonDetector.kt, PersonTracker.kt   „Celá postava“: ObjectDetector (person), sledování boxů, PersonRegions (od 1.7)
    AudioPlan.kt, AudioTrackSource.kt   volba passthrough/překódování, PCM, převzorkování, AudioTranscoder, AudioCapturePlan
    OneEuroFilter.kt, MotionPrediction.kt   filtr One Euro, předpověď a rozšíření podle rychlosti
    RegionBuilder.kt          tváře → anonymizované oblasti (náhled, záznam, offline)
    OfflineVideoProcessor.kt  dekodér → landmarker (VIDEO) → kodér H.264 + zvuk (kopie nebo AAC)
    ExclusionStore.kt, FaceHitTester.kt   vyřazení tváří klepnutím (platnost 1 s, hit-test FILL_CENTER)
    VideoEditActivity.kt, EditFrameView.kt   editor ručních úprav videa z galerie (od 1.9)
    VideoEdits.kt, ManualRegionTracker.kt   ruční oblasti a odebrání (kódování, ExclusionBinder, FrameUpright), sledování šablonou (čistě JVM)
    PlateHeuristic.kt, PlateScanner.kt   offline detektor SPZ: model (2.0, když je v assets) nebo heuristika z 1.9
    EdgePolicy.kt             tváře na okraji snímku: mírnější brána, prodloužení oblasti k okraji (od 1.9)
    Presets.kt                předvolby Sociální sítě / Rychlé / Maximální soukromí / Vlastní (od 1.9, čistě JVM)
    TextRecognizerClient.kt, PlateFilter.kt, TextRegionPlanner.kt, TextRegionHold.kt   OCR, heuristika SPZ, podržení
    PhotoSaver.kt, FrameOrientation.kt   fotka do Pictures/FaceAnonymizer, matice otočení/zrcadlení
    OfflineConfig.kt, ColorConversion.kt   rotace, rozměry, bitrate, YUV↔ARGB (čistě JVM)
    VideoAnonymizeService.kt, OfflineJob.kt   služba v popředí, fronta dávky, stav zpracování, sdílení výsledků (2.0)
    MediaMetadata.kt          odstranění metadat JPEG (EXIF/XMP/IPTC) a MP4 (udta/meta, časy) – čistě JVM (2.0)
    VoiceChanger.kt           změna hlasu (PitchShifter) – čistě JVM (2.0)
    GalleryPhotoProcessor.kt  anonymizace fotky z galerie / sdílení (2.0)
    ShareActivity.kt, SettingsSummary.kt   cíl sdílení (2.0)
    History.kt, AppHistory.kt, HistoryActivity.kt   historie a nový export (2.0)
    CompareView.kt, CompareDialog.kt   porovnání před/po (2.0)
    OutputStore.kt            MediaStore / soubor v Movies/FaceAnonymizer
    RegionShapes.kt, Geometry.kt, IntensityScale.kt, …
  tools/ui/icons.py           zdroj vektorových ikon (od 1.6)
  app/src/test/…              jednotkové testy geometrie, sledování a filtrů, konfigurace offline zpracování, převodu barev
  app/src/main/assets/face_landmarker.task, blaze_face_short_range.tflite, efficientdet_lite0_int8.bin
  tools/models/fetch_models.py   stažení modelů (landmarker bez blendshapes)
  docs/PLAN-1.8.md               plán dalších bodů (whitelist, SPZ offline, HDR, UX, drobnosti)
```

Indexové sady landmarků (oficiální MediaPipe): ovál obličeje 36 bodů, každé oko 16 bodů + 10 bodů obočí. Úhel linie očí se počítá z vnějších koutků očí (33 a 263).

## Varianty sestavení (od 2.1)

| Varianta | OCR veškerého textu | SPZ | Oprávnění INTERNET |
|---|---|---|---|
| `standard` | ano (ML Kit přes Google Play services) | ano (offline detektor) | ano (z knihoven Google) |
| `strict` | ne | ano (offline detektor) | **ne** (odstraněno v `src/strict/AndroidManifest.xml`) |

Rozdíl je jen ve zdrojích `app/src/standard` a `app/src/strict` (`TextRecognizerClient`, manifest). Ve `strict` se volba „Veškerý text“ nenabízí. Sestavení APK: např. `:app:assembleStrictDebugMinified`.

## Nové v 2.1

- **Report jistoty:** po zpracování videa z galerie dialog ukáže počet nalezených tváří a úseky k ověření (podržená tvář, tvář zmizelá uprostřed záběru, slabý nález profilu, tvář odkrytá podle podobnosti). „Zkontrolovat“ otevře ruční editor na prvním úseku, „Další pochybné místo“ prochází ostatní. Není to záruka – jen seznam míst, kde si automatika nebyla jistá. Logika: `ProcessingReport.kt`.
- **HDR / 10bit:** HDR (PQ, HLG) se tone-mapuje na SDR BT.709 (`HdrToneMapper.kt`), výstup je 8bitový H.264. 10bitové SDR se zpracuje jako 8bitové. Dekodér dává 8bitové YUV, na hladkých přechodech může být vidět pruhování.
- **Sledovat vyřazené tváře** (Nastavení, výchozí vypnuto): vyřazená tvář se po návratu do záběru pozná podle barevného podpisu (není to biometrie). Přísná pravidla v `ExclusionBinder`: jen nová stopa po odchodu vyřazené osoby, jednoznačná shoda ≥ 0,93 po ≥ 5 snímcích a 0,3 s; do potvrzení se anonymizuje; report takové úseky označí jako vysoké riziko.
