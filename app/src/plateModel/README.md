# Model SPZ (od 2.0) – jen varianty debugMinified a release

`assets/plate_detector.bin` = SSD MobileNetV2 320×320 (fp16 TFLite s metadaty pro MediaPipe ObjectDetector,
1 třída `license_plate`), 5 556 034 B.

- Natrénováno lokálně přes **MediaPipe Model Maker** (Apache-2.0), 12 epoch, z ImageNet předtrénovaného MobileNetV2 (Apache-2.0).
- Data: **keremberke/license-plate-object-detection** (Roboflow Universe, export 2023-01-18), licence **CC BY 4.0**,
  snímky pocházejí z Open Images (CC BY 2.0). 6 176 trénovacích a 600 validačních snímků.
- Žádný kód ani váhy Ultralytics/YOLO (AGPL) nebyly použity.
- Validace (600 snímků, stejná distribuce): AP50 0,93, AP 0,52, AP malé objekty 0,20.
- Nezmenšený `debug` model nemá (APK by přesáhlo 25 MB); bez modelu se použije `PlateHeuristic` z 1.9.

Atribuce dat: „License Plate Object Detection“ dataset, Roboflow Universe / keremberke, CC BY 4.0;
Open Images Dataset V6+ (Google), obrázky CC BY 2.0.
