# AadhaarVision-Zig (Phase 1)

A privacy-first, offline Aadhaar document pipeline for the ZigFace Android app. This directory is an isolated training and validation module; it does not replace the current barcode/face features or modify the archived Android source bundle.

## Scope of this milestone

1. A YOLO-Nano detector trained for Aadhaar document sides and semantic field regions.
2. A compact CNN-CTC line recognizer for English letters, digits and common punctuation.
3. A pure-Zig offline Aadhaar-number syntax/checksum validator.
4. TFLite/LiteRT export scripts and repeatable checks.

**No trained model is committed yet.** Training requires a lawful, consented and annotated dataset. A model file and accuracy/speed claims will be added only after training and device benchmarks.

## Data flow

```text
Camera frame
  -> document detector (front/back + field boxes)
  -> perspective normalization and field crops (Zig image pipeline)
  -> line OCR (TFLite INT8)
  -> local Zig validation and confidence checks
  -> user review / form prefill
```

Raw document images, OCR labels, and model checkpoints stay local to the training machine or in a private, access-controlled dataset store. They must not be committed to this public repository, attached to public issues, printed in CI logs, or sent to a general-purpose cloud LLM.

## Detector

The detector class IDs are defined in [detector/dataset.yaml](detector/dataset.yaml). Dataset layout:

```text
datasets/aadhaar_detector/
  images/{train,val,test}/
  labels/{train,val,test}/
```

Each YOLO label row is:

```text
class_id x_center y_center width height
```

Coordinates are normalized to 0..1. Include a card-side box and any visible field boxes that can be annotated reliably. Do not infer hidden/cropped fields. Keep train/validation/test splits person- and source-disjoint to reduce leakage.

Train:

```bash
python -m venv .venv
# activate the environment, then:
pip install -r aadhaar-vision/requirements-train.txt
python aadhaar-vision/detector/train.py \
  --data aadhaar-vision/detector/dataset.yaml \
  --epochs 100 --imgsz 640 --batch 16
```

For a fully integer-quantized LiteRT/TFLite export, add `--export-litert`. Export uses calibration images from the declared dataset. Keep the original `.pt` checkpoint for reproducibility.

### Model licensing

The training script uses Ultralytics YOLO11n by default. Ultralytics documents YOLO11 as AGPL-3.0 or Enterprise licensed. Before redistributing a closed-source or commercial app with this model/tooling, resolve the applicable license; do not assume that an exported model removes the licensing obligation. See the [YOLO11 model documentation](https://docs.ultralytics.com/models/yolo11).

## OCR

OCR training uses *line crops*, not whole card images. Expected private dataset CSV:

```csv
image_path,text,split
lines/000001.png,EXAMPLE,train
lines/000002.png,123456789012,val
```

- `image_path` is relative to `--data-root`.
- `text` is the exact transcription of that crop.
- `split` is `train` or `val`.
- Keep every real name, address, DOB and Aadhaar number out of this repository.
- The first vocabulary is English letters, digits, spaces and common punctuation. Indic-script OCR is a later separate vocabulary/model; unsupported scripts must be marked for review, not silently transliterated.
- Each line is resized with aspect ratio preserved into a 160x32 grayscale input. Long lines should be split into sensible line crops, not truncated.

Train and export:

```bash
python aadhaar-vision/ocr/train.py \
  --csv /private/aadhaar-ocr/labels.csv \
  --data-root /private/aadhaar-ocr \
  --output /private/aadhaar-ocr/aadhaar_line_ocr.keras
python aadhaar-vision/ocr/export_tflite.py \
  --model /private/aadhaar-ocr/aadhaar_line_ocr.keras \
  --csv /private/aadhaar-ocr/labels.csv \
  --data-root /private/aadhaar-ocr \
  --output /private/aadhaar-ocr/aadhaar_line_ocr_int8.tflite
```

The export script intentionally fails if full INT8 TFLite conversion is unsupported; it does not silently fall back to a larger float model.

## Zig number check

`zig/aadhaar_validator.zig` accepts a 12-digit number (spaces and hyphens are ignored), checks the common first-digit rule and Verhoeff checksum, and distinguishes masked values. It does **not** establish that a number was issued, that a card is genuine, or that the cardholder is the presenter. Use an authorized UIDAI verification flow for official verification.

Run the standalone tests with Zig 0.13.0:

```bash
zig test aadhaar-vision/zig/aadhaar_validator.zig
```

## Privacy and safety rules

- Use only documents collected with informed consent and a documented lawful purpose.
- Prefer synthetic *text-line crops* for OCR pretraining; do not generate counterfeit-looking Aadhaar card artwork.
- Keep raw ID photos and transcriptions outside Git, CI artifacts, crash reports and analytics.
- Do all OCR, number checks and QR parsing on-device. Never send full Aadhaar numbers, QR payloads, images, names, DOBs or addresses to an online model.
- Show uncertain fields for human confirmation. OCR confidence is not proof of identity.
- Do not log recognized values. Log aggregate timing and error categories only.
- Treat masked Aadhaar as masked; do not try to reconstruct hidden digits.

## Current limitations

This milestone supplies reproducible training scaffolding and a tested checksum component. It does not yet contain annotated data, trained weights, app camera integration, card perspective correction, QR decoding changes, or measured APK/performance results.
