# Plán pro 1.8+ (body 4–8 z externí analýzy)

Stav k verzi 1.7.0. U každého bodu: co už aplikace má, co chybí, jak to udělat a co brání.
Limit: debug APK arm64 < 25 MB (1.7 odhad ≈ 24,4–24,7 MB, rezerva jen ~0,3–0,6 MB).

## 4. Perzistentní whitelist („to jsem já“ i po restartu / v jiném videu)

- **Už je:** „Jen já“ (největší tvář), vyřazení klepnutím; od 1.7 vyřazení přežije krátké zakrytí (znovurozpoznání stopy).
- **Chybí:** rozpoznání *konkrétní osoby* napříč sezeními.
- **Jak:** potřeba je model pro identitu obličeje (embedding, např. MobileFaceNet ~1–5 MB tflite). MediaPipe
  tasks-vision žádný face-embedder nemá; obecný `ImageEmbedder` (MobileNet) identitu spolehlivě nerozliší.
  Postup: výřez zarovnaný podle landmarků → embedding → kosinová podobnost s uloženými vzory (práh + víc vzorů
  na osobu) → stopa se vyřadí jen při vysoké shodě; při nejistotě anonymizovat.
- **Překážky:** velikost (s 1.7 se do 25 MB nevejde bez úspor – viz níže), **biometrické údaje** (GDPR čl. 9):
  ukládat jen lokálně, šifrovaně, s výslovným souhlasem a mazáním jedním tlačítkem; nikdy neodesílat.
  Riziko chybné shody = odkrytá cizí tvář → konzervativní práh, výchozí vypnuto.
- **Odhad:** střední až velká práce; nejdřív uvolnit místo (R8 / minify i pro „sdílecí“ build, menší landmarker).

## 5. Text + SPZ offline

- **Už je:** OCR přes ML Kit Text Recognition (unbundled – model stahují Google Play services), heuristika SPZ, podržení.
- **Chybí:** funkce bez Play services / bez sítě; specifická detekce SPZ.
- **Možnosti:**
  - *Bundled ML Kit* (`com.google.mlkit:text-recognition`) přidá ~4 MB na ABI → **překročí 25 MB**. Šlo by jen
    v buildu bez limitu (např. release AAB z obchodu) nebo po úsporách.
  - *Vlastní detektor SPZ* (malý YOLO-nano / EfficientDet trénovaný na EU značkách, 1–3 MB int8, tasks-vision
    `ObjectDetector` s vlastním modelem) – detekuje jen obdélník značky, OCR není potřeba (stačí zakrýt).
    Vyžaduje dataset a trénink (mimo tento stroj ověřitelné jen částečně).
  - Mezikrok: když OCR model chybí, aspoň jasně oznámit „text se nezakrývá“ (už je) a nabídnout stažení.

## 6. HDR / 10 bit a kvalita kódování

- **Už je:** offline HDR10/HLG a 10bit **odmítne se srozumitelnou hláškou**; výstup H.264 8 bit SDR; zachovává
  původní časování snímků (PTS zdroje – tedy i původní FPS, žádná konverze na CFR); živý záznam je CFR 30 FPS.
- **Chybí:** zpracování HDR / 10bit.
- **Jak:** dekódovat do YUV P010 → tone-mapping na SDR (BT.2390/Reinhard) před anonymizací, nebo HEVC Main10
  výstup (zachování HDR, ale overlay ve 10 bit a metadata HDR10 – výrazně složitější, závislé na kodéru).
  Varianta tone-mapping je realistická (pomalá na CPU; GPU přes OpenGL ES by byla rychlejší).
- Další: volba výstupního kodeku (HEVC pro menší soubory), dvouprůchodový odhad datového toku.

## 7. UX

- Dual view (originál | anonymizované): pozor – **originál na obrazovce je únik**, smysl má jen jako dočasná
  kontrola s varováním. Náhled PreviewView pod overlay už teď originál obsahuje.
- Dávkové zpracování více videí: služba v popředí už existuje → fronta úloh (`PickMultipleVisualMedia`),
  zpracování postupně, jedna notifikace s průběhem.
- Presety („Sociální sítě“ = silné rozostření + SPZ + 1080p + střední tok; „Rychlé“; „Max. soukromí“ = celá
  postava + vysoká citlivost): jen nastavení, malá práce.
- Historie zpracovaných videí (MediaStore dotaz na `Movies/FaceAnonymizer`) s rychlým re-exportem z originálu
  (uložit URI originálu + nastavení; oprávnění k URI může vypršet → `takePersistableUriPermission` přes
  OpenDocument).
- „Zrušit bez ztráty“: dnes zrušení soubor zahodí; šlo by uložit dosavadní část (muxer stop + oříznutí).

## 8. Drobnosti

- **Velikost mozaiky a síla rozostření zvlášť:** dnes jeden posuvník síly řídí obojí podle režimu – přidat
  druhý posuvník do rychlých voleb (jen pro Pixelaci / Rozostření). Malá práce.
- **Plynulé mizení:** od 1.7 hotovo (jen zmizení po podržení; objevení je okamžité kvůli soukromí).
- **Explicitní offline režim:** přepínač, který vypne OCR přes Play services (jediné síťové použití) a skryje
  oprávnění INTERNET nejde (přidává ho knihovna ML Kit do sloučeného manifestu) – šlo by `tools:node="remove"`,
  ale pak OCR nefunguje vůbec. Realisticky: režim „bez sítě“ = OCR vypnuto + informace.
- **Release build:** vyžaduje **podpisový klíč uživatele** (keystore). Agent nikdy nežádá hesla do chatu:
  uživatel si klíč vytvoří sám (`keytool`), hesla dá do `~/.gradle/gradle.properties` nebo proměnných
  prostředí na svém stroji, build.gradle.kts je jen přečte. Release s R8 navíc zmenší APK (dex teď ~8 MB
  komprimovaně) → uvolní místo pro body 4 a 5. Před tím otestovat keep pravidla MediaPipe / ML Kit.

## Pořadí (návrh)

1. Release/minify konfigurace + presety + dva posuvníky (malé, uvolní místo).
2. Dávkové zpracování + historie.
3. Detektor SPZ (pokud bude dataset) nebo bundled OCR v buildu bez limitu.
4. Whitelist s embeddingem (až po souhlasu a vyjasnění GDPR).
5. HDR tone-mapping.

## Stav k 1.9.0
- Body 1 (Kontrola před uložením) a 6 (menší APK) hotové v 1.8.0.
- Body 2–5 hotové v 1.9.0: ruční doladění videa z galerie, offline SPZ (heuristika bez modelu – model s otevřenou licencí se do 25 MB nevešel), okraje snímku, předvolby. Podrobnosti a omezení v CHANGELOG.md.
