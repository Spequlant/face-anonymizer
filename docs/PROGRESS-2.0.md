# Face Anonymizer 2.0.0 – průběh práce

Cíl: 7 funkcí nad 1.9.0 (metadata, model SPZ, share target, dávkové zpracování, změna hlasu, porovnání před/po, historie).
Nikdy nespouštět assemble* (APK jen po schválení uživatelem).

## Milníky
- [x] (a) compileDebugKotlin – prošlo bez chyb (02:30)
- [x] (b) audit 7 funkcí – vše zapojené (manifest, vstupy v UI, řetězce cs+en kompletní). Doplněno: allowBackup=false + data_extraction_rules (historie s URI se nezálohuje).
- [x] (c) testDebugUnitTest 421/0 chyb (po přidání testu pojistky SPZ), lint 0 chyb (varování: GradleDependency 36, AGP 3, OldTargetApi 1; DataExtractionRules vyřešeno backup_rules.xml)
- [x] (d) odhad: debug arm64 ≈ 23,97 MB (bez modelu), debugMinified ≈ 23,51 MB (s modelem SPZ fp16 4,74 MB komprimovaně) (skript /tmp/fa20_est.py, základ = APK 1.9)
- [x] (e) CHANGELOG 2.0.0 + README doplněny
- [x] (f) zip /workspace/FaceAnonymizer-2.0-src.zip

## Poznámky
- Model SPZ: předchozí worker trénuje SSD MobileNetV2 (MediaPipe Model Maker, Apache-2.0) v /workspace/plate-train
  na datasetu keremberke/license-plate-object-detection (Roboflow, Open Images, CC BY 4.0), 6176 train / 600 val, 12 epoch.
  Výstup: /workspace/plate-train/out_full? (viz full.log). Hodnocení: eval_model.py na 65 fotkách z Commons (eval/img, GT v eval/gt_notes.md).
  Aplikace čeká asset app/src/plateModel/assets/plate_detector.bin (jen debugMinified + release), jinak PlateHeuristic.
- Návrh changelogu 2.0 je v /workspace/plate-train/changelog-2.0.md (placeholdery @@MODEL@@, @@TESTS@@, @@SIZE@@).
- 02:45 trénink dokončen: out_full/fp16.tflite (5 556 034 B, val AP50 0,93), int8 3,44 MB. Zvolen fp16 → app/src/plateModel/assets/plate_detector.bin
  (sha256 22c4d357…). Eval Commons 58 fotek: po pojistce 59 boxů, ≈40 TP / ≈11 FP (vizuálně). Přidán PlateBoxes.plausible + test.

## 2.0.1 – oprava pádu při výběru/anonymizaci videa (hlášení: „Aplikace spadne když chci vybrat video a anonymizovat“, debugMinified, bez logcatu)
- [x] 1 audit cesty picker → služba → procesor. Výsledek: PŘÍČINU NELZE URČIT bez logu. Cesta je ve 2.0 proti 1.9 změněná v: PickMultipleVisualMedia(30) místo PickVisualMedia, ClipData/EXTRA_URIS v intentu služby, PlateScanner(context)+model SPZ (jen když textMode≠OFF), MetadataCleaner po muxer.stop, neutrální název, zápis do historie. Zpracování ve vlákně služby chytá Throwable po položce → pád musí být mimo něj: (a) hlavní vlákno (OfflineJob listener, onStartCommand/startForeground, dialogy), (b) NATIVNÍ pád (model SPZ / MediaPipe / MediaCodec) nebo zabití pro paměť – to try/catch nezachytí. Plán: diagnostika (last_crash.txt, ApplicationExitInfo, stopa pipeline) + ochrana modelu SPZ (příznak ‚pending‘ → po nativním pádu se vypne) + zabalení hlavního vlákna a služby.
- [x] 2 R8: pravidla beze změny proti 1.9; usage.txt odstranil jen BuildConfig/R$; missing_rules.txt žádný; keep pravidla pro mediapipe/protobuf/flatbuffers/flogger/enumy sedí. Důkaz o R8 pádu tedy není. Nový soubor `app/proguard-debug-minified.pro` (`-dontobfuscate`, `-keepattributes SourceFile,LineNumberTable`) jen pro debugMinified → stacktrace v „Poslední chyba“ jsou čitelné bez mapping.txt (dex +34 KB nekomprimovaně, APK ≈ +15 KB).
- [x] 3 Ošetření a diagnostika:
  - `CrashReporter` + `FaceAnonymizerApp` (v manifestu): `Thread.setDefaultUncaughtExceptionHandler` → `filesDir/last_crash.txt`; ošetřené chyby → `last_error.txt`.
  - Stopa zpracování `pipeline_trace.txt` (krok po kroku v OfflineVideoProcessor + služba); při dalším startu se z ní pozná, kde proces zemřel (nativní pád / zabití pro paměť).
  - `ApplicationExitInfo` (API 30+): posledních 5 ukončení procesu včetně textu z tombstonu u nativních pádů – může obsahovat i pád verze 2.0.0.
  - `PlateGuard`: pád při načtení/prvním použití modelu SPZ → model se sám vypne (heuristika 1.9), v dialogu jde znovu povolit.
  - Souběh: `helper.close()` mohl zavřít nativní ObjectDetector uprostřed skenu → zámek `plateLock`/`plateClosed` + zámek v `PlateModel`.
  - MainActivity: `onMediaPicked/onVideoPicked/beginOfflineAfterPermissions/beginBatchAfterPermissions/onState` v try/catch → Toast „Něco se nepovedlo…“; `pickMedia.launch` s náhradním výběrem jedné položky (`PickVisualMedia`), kdyby výběr více souborů vyhodil výjimku; `VideoAnonymizeService.onStartCommand` a `OfflineJob.publish` taky.
  - UI: Nastavení → **Poslední chyba** (kopírovat / sdílet / smazat / znovu povolit model SPZ); po pádu při dalším startu jednorázový dialog.
- [x] 4 `compileDebugKotlin`, `compileDebugMinifiedKotlin`, `testDebugUnitTest` 430/0 chyb (nový CrashReporterTest, 9 testů), `lintDebug` 0 chyb / 40 varování (jako dřív), `minifyDebugMinifiedWithR8`, `shrinkDebugMinifiedRes`, `convertShrunkResourcesToBinaryDebugMinified`, `mergeProjectDexDebug` OK. assemble* NESPUŠTĚN (uživatel 2.0.1 neschválil). Odhad debugMinified arm64 ≈ 23,55 MB (< 25 MB), debug arm64 ≈ 23,98 MB.
- [x] 5 CHANGELOG 2.0.1 + README + zip /workspace/FaceAnonymizer-2.0.1-src.zip

### Postup, když pád trvá i ve 2.0.1
1. Spustit appku → pokud je dialog „minule se neočekávaně ukončila“, dát Zobrazit → Sdílet/Kopírovat a poslat text.
2. Jinak po pádu appku znovu otevřít a jít do Nastavení → Poslední chyba (sekce: poslední pád, ošetřená chyba, nedokončené zpracování = krok, kde proces zemřel, důvody ukončení procesu).
3. Z kroku v „nedokončeném zpracování“ se dá cílit další oprava (např. „první běh detektoru SPZ“ → model; „spuštění kodéru/dekodéru“ → MediaCodec; „zpracování snímků (N ms videa)“ → paměť/frame).

## 2.0.2 – nativní SIGSEGV při zpracování videa (Xiaomi 2412DPC0AG, Android 17, MediaTek mt6899 + Mali)
Vstup: výpis „Poslední chyba“ z 2.0.1: stopa „video 1/1 – zpracování snímků (0 ms videa)“ NEDOKONČENO; 4× ApplicationExitInfo (3× nativní SIGSEGV: poslední Java rámec setupAudio / chooseEncoderSize / loadOfflineThumbnail; v tombstonu libmedia_jni, libGLES_mali a libmediapipe_tasks_jni nativeCreateRgbaImage z živého analyzéru).
- [x] 1 audit: setupAudio / chooseEncoderSize / loadOfflineThumbnail / živá kamera. Závěr (PRAVDĚPODOBNÉ, ne jisté): živý náhled (CameraX ImageAnalysis + FaceLandmarker LIVE_STREAM s **GPU delegátem**) běžel dál, zatímco se startovala služba; `enterOfflineMode()` (po stavu Running) volal `cameraProvider.unbindAll()` a `helper.close()` – ten zavírá GPU landmarker, sekundární detektory i model SPZ **bez čekání na rozpracovaný snímek** (`detectLiveStream` nebyl se zavřením nijak synchronizovaný). Souběh: analyzér v `detectAsync` (nativeCreateRgbaImage) × `close()` (a GL kontext na Mali) × start MediaExtractor/MediaCodec ve službě. Kód je shodný s 1.9 – závada je citlivá na zařízení/Android 17.
  - Dílčí nálezy: dvojitý `extractor.release()` v setupAudio (TRANSCODE větev + catch); miniatura (MediaMetadataRetriever) běžela na UI-ioExecutoru souběžně s otevíráním zdroje ve službě; dotazy na kodeky bez ošetření null capabilities / jiného než Exception; žádný fallback kodeků.
- [x] 2 oprava (a): `FaceAnonymizerHelper.liveLock` – celý snímek analyzéru i `close()/setup()/applySensitivity()` pod jedním zámkem (po close() se detectAsync nevolá); `MainActivity.stopLiveCameraForOffline()` před startem služby: clearAnalyzer → unbindAll → počkat na cameraExecutor (max 1,5 s) → helper.close(); při neúspěšném startu se kamera vrátí.
- [x] 3 oprava (b): `ReleaseOnce` (idempotentní release) pro MediaExtractor/Codec, `MediaNativeLock` (jeden zámek na startovní nativní volání: miniatura × otevření zdroje × vytvoření kodeků), `VideoThumbnails` (ContentResolver.loadThumbnail na API 29+, záloha jedna instance retrieveru), ExtractorAudioSource nečte po release.
- [x] 4 oprava (c, d): `EncoderSizing` (požadovaná → 16 → zmenšená se stejným poměrem → 1280×720 → 640×360, výjimky = nepodporováno), `CodecFactory.open` (výchozí kodek → c2.android.avc.encoder / OMX.google.h264.encoder; AAC c2.android.aac.encoder / OMX.google.aac.encoder; dekodér → software), setupAudio přepsané (ReleaseOnce, bez zvuku při chybě + zápis do last_error, trasa v trace).
- [x] 5 diagnostika (e): jemnější kroky (miniatura v thumb_trace.txt, otevření extraktoru, chooseEncoderSize, vytvoření/configure/start kodeku s názvem kodeku, setupAudio start/trasa/hotovo, první snímek, první běh SPZ); `TombstoneParser` čte protobuf tombstonu z ApplicationExitInfo a vypíše signál + backtrace PADLÉHO vlákna (tid) a zajímavá další vlákna (libmedia, Mali, MediaPipe) místo výběru řetězců.
- [x] 6 pojistky (f): `SafeMode` – po úmrtí procesu uprostřed zpracování videa se vypne GPU delegát živého náhledu (CPU), po 2 po sobě jdoucích úmrtích v kroku kodeku se použijí softwarové kodeky; úspěch vynuluje počítadlo; `PlateGuard("gpu_landmarker")` pro pád při načtení GPU. Tlačítko „Znovu povolit model SPZ, GPU a hardwarové kodeky“ v dialogu Poslední chyba. Při prvním startu 2.0.2 po pádu 2.0.1 se GPU vypne automaticky (stopa z mrtvého procesu).
- [x] 7 testy: NativeSafetyTest (ReleaseOnce, zámek, pořadí kodeků, velikosti, SafeMode, ThumbMath), TombstoneParserTest (syntetický protobuf). Test našel chybu v parseru (`pos += length()` čte pos před posunem).
- [x] 8 build: compileDebugKotlin, compileDebugMinifiedKotlin, testDebugUnitTest 455/0, lintDebug 0 chyb / 40 varování, minifyDebugMinifiedWithR8, shrinkDebugMinifiedRes, convertShrunkResourcesToBinaryDebugMinified, mergeProjectDexDebug. assemble* NESPUŠTĚN (2.0.2 neschválena).
- [x] 9 CHANGELOG 2.0.2, README, zip /workspace/FaceAnonymizer-2.0.2-src.zip

### Co když pád trvá
V Poslední chybě hledat sekci „Tombstone (backtrace padlého vlákna)“ – řádek `PADLÉ VLÁKNO` a nejvyšší rámce (libmedia_jni / libGLES_mali / libmediapipe / com.example…) určí místo; poslední krok ve stopě („kodér video/avc: configure/start c2.mtk…“, „první snímek…“) určí fázi.
