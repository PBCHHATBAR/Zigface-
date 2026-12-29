# AadhaarVision-Zig

A privacy-first, offline-first Aadhaar document detection and OCR workstream for ZigFace. Aadhaar is the first supported document type; the class/schema design is intended to be reusable for other Indian IDs later.

## What is implemented in this branch

- A YOLO nano fine-tuning script for card-side and field-region detection.
- A compact CNN-CTC OCR model with separate numeric-only and general-English vocabularies.
- Strict full-integer INT8 TFLite export for the OCR model.
- Pure Zig Aadhaar format/checksum validation, YOLO output decoding, class-aware NMS, 160x32 line-crop preprocessing and greedy CTC decoding.
- A synthetic-data generator that creates clearly fictional, watermarked mock documents for annotation/training-pipeline smoke tests.
- A phone-friendly, browser-local dataset annotation interface with YOLO ZIP export, a generated Colab fine-tuning notebook and a separate YOLOE visual-prompt notebook.
- GitHub Actions tests for Zig logic, Python syntax and generated YOLO labels.

**This is model-development scaffolding, not a finished Aadhaar scanner.** No trained detector/OCR weights are included. Synthetic mockups must not be used to claim accuracy on real Aadhaar documents. Camera UI/JNI inference integration and measured Android performance are still pending.

## Pipeline

```text
Camera frame
  -> Aadhaar front/back + semantic field detector (YOLO INT8 TFLite)
  -> card perspective correction and high-resolution crops
  -> field-specific OCR (numeric CRNN / general CRNN, INT8 TFLite)
  -> local Zig format/checksum and consistency checks
  -> user reviews the fields before form filling
```

Raw document images, OCR labels and checkpoints must stay on the device or in a private, access-controlled training workspace. Do not commit them to Git or upload them to public CI artifacts.

## Phone-based trainer

Open [trainer/index.html](trainer/index.html) in a modern mobile browser (or publish the folder using the manual GitHub Pages workflow). The page lets you select images, draw the nine detector classes, assign train/validation/test splits, and export a YOLO dataset ZIP locally. It generates a Colab notebook for GPU fine-tuning from pretrained YOLO nano weights. A separate YOLOE-26n notebook can use the annotated regions as visual prompts to propose boxes; those predictions are suggestions and must be reviewed. See [trainer/README.md](trainer/README.md) for the workflow.

The annotation page does not upload images automatically. Uploading its ZIP to Colab transfers those images to a Google-hosted runtime, so use fictional, masked or properly authorized data only.

## Detector

The detector's nine classes and dataset defaults are in [detector/dataset.yaml](detector/dataset.yaml). See [detector/label-guide.md](detector/label-guide.md).

For the annotation format and privacy rules, see [dataset/README.md](dataset/README.md).

Train with a lawful, consented, source-disjoint dataset:

```bash
python -m venv .venv
# Activate the virtual environment first.
pip install -r aadhaar-vision/requirements-train.txt

python aadhaar-vision/dataset/generate_synthetic.py \
  --output datasets/aadhaar_synthetic_smoke \
  --train 800 --val 120 --test 120

# IMPORTANT: The synthetic mock set is only for pipeline testing. Do not
# use it to evaluate or claim real Aadhaar detection performance.
# Point --data to your private dataset YAML, not the synthetic data:
python aadhaar-vision/detector/train.py \
  --data /private/aadhaar-detector/dataset.yaml \
  --epochs 100 --imgsz 640 --batch 16 --export-litert
```

The YOLO training script uses Ultralytics YOLO11n by default. Ultralytics distributes its software/model under AGPL-3.0 or an Enterprise license; resolve the applicable licensing before redistributing a closed-source or commercial product. An exported model does not automatically remove licensing obligations.

## OCR

OCR uses grayscale text-line crops with input size 160x32 and 40 CTC time steps. Train two variants:

```bash
python aadhaar-vision/ocr/train.py \
  --csv /private/aadhaar-ocr/numeric.csv \
  --data-root /private/aadhaar-ocr \
  --profile numeric \
  --output /private/aadhaar-ocr/aadhaar_numeric.keras

python aadhaar-vision/ocr/export_tflite.py \
  --model /private/aadhaar-ocr/aadhaar_numeric.keras \
  --csv /private/aadhaar-ocr/numeric.csv \
  --data-root /private/aadhaar-ocr \
  --output /private/aadhaar-ocr/aadhaar_numeric_int8.tflite
```

For name and address line crops, use `--profile general`. The first general vocabulary supports English letters, digits and basic punctuation only. Indic scripts are not included in this first model; unsupported scripts must be surfaced for review rather than silently transliterated. Dataset details are in [ocr/dataset-format.md](ocr/dataset-format.md).

The OCR exporter requires strict full-INT8 conversion. If an operator cannot be quantized, it fails rather than silently exporting a larger float model. Final size and speed must be measured from the exported artifact and Android target device.

## Zig tests

Use Zig 0.13.0:

```bash
zig test aadhaar-vision/zig/aadhaar_validator.zig
zig test aadhaar-vision/zig/vision_pipeline.zig
```

The Aadhaar validator checks a 12-digit structure, first-digit rule and Verhoeff checksum. It does **not** prove that a number was issued, that a document is genuine or that the person presenting it is the cardholder. Official verification requires an authorized UIDAI verification flow.

## Privacy and security

- Prefer synthetic line-crop pretraining and fictional mock data. Use real ID material only with informed consent, a lawful basis, strict access controls and retention limits.
- Do not put raw images, full Aadhaar numbers, names, addresses, dates of birth or decoded secure QR payloads in Git, CI logs, analytics, crash reports or issue comments.
- Do all OCR, number checks and QR parsing locally. Never send full Aadhaar numbers, identity fields, images or QR payloads to a general-purpose online model.
- Treat masked Aadhaar as masked; never infer concealed digits.
- Clear temporary image/text buffers after use, minimize local retention and require the user to review extracted fields.
- OCR confidence, format checks and a passing checksum are not identity authentication.

## Current limitations

- No detector or OCR weights have been trained or packaged yet.
- Real-card dataset coverage and accuracy have not been measured.
- Camera frame preprocessing, perspective correction and Android JNI/TFLite inference have not yet been wired into the app UI.
- APK size, latency, memory and thermal behavior have not yet been measured on a phone.
