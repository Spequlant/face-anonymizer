#!/usr/bin/env python3
"""Stáhne modely MediaPipe do app/src/main/assets (od 1.7).

- face_landmarker.task: oficiální balík BEZ face_blendshapes.tflite (aplikace blendshapes nepoužívá,
  setOutputFaceBlendshapes(false)); ušetří ~0,95 MB v APK. Ověřeno v MediaPipe (Python) na stejném
  grafu: detekce funguje i bez tohoto souboru.
- blaze_face_short_range.tflite: doplňkový detektor obličejů z boku (od 1.5).
- efficientdet_lite0_int8.bin: EfficientDet-Lite0 int8 (COCO) pro režim „Celá postava“. Přípona .bin
  (ne .tflite), aby ho AGP v APK komprimoval; aplikace ho čte do bufferu (setModelAssetBuffer).

Použití: python3 tools/models/fetch_models.py
"""
import io
import os
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
BASE = "https://storage.googleapis.com/mediapipe-models/"
MODELS = {
    "face_landmarker.task": "face_landmarker/face_landmarker/float16/1/face_landmarker.task",
    "blaze_face_short_range.tflite": "face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite",
    "efficientdet_lite0_int8.bin": "object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite",
}


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(url) as r:
        return r.read()


def strip_blendshapes(task: bytes) -> bytes:
    out = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(task)) as zi, zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as zo:
        for info in zi.infolist():
            if info.filename == "face_blendshapes.tflite":
                continue
            zo.writestr(info, zi.read(info.filename), compress_type=zipfile.ZIP_STORED)
    return out.getvalue()


def main() -> None:
    os.makedirs(ASSETS, exist_ok=True)
    for name, path in MODELS.items():
        data = fetch(BASE + path)
        if name == "face_landmarker.task":
            data = strip_blendshapes(data)
        with open(os.path.join(ASSETS, name), "wb") as f:
            f.write(data)
        print(f"{name}: {len(data)} B")


if __name__ == "__main__":
    main()
