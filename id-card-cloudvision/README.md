# ZigFace Offline ID Scanner

An offline-first Android identity-card OCR app. The Android camera bridge is Kotlin/CameraX; the field-rule parser remains a small native Zig library.

## OCR pipeline

1. CameraX captures a high-quality JPEG. The image is decoded upright and downscaled only when its longest edge exceeds 2500 pixels.
2. Bundled Google ML Kit Text Recognition runs locally for Latin and Devanagari scripts (English and Hindi).
3. Gujarati Tesseract 5.5.1 runs as a fallback when the first pass has not isolated key fields. Its `guj.traineddata` model is bundled in the APK and copied once into the app-private files directory.
4. Kotlin regex/rule extraction isolates PAN, Aadhaar, Voter ID and Driving Licence number formats, holder name, date of birth and gender. The Zig parser remains as a secondary field parser/fallback.
5. Extracted values are prefilled into editable fields; the user must review and correct them.

## Offline and privacy properties

- The app manifest requests camera permission only; it has no Internet permission.
- Bundled ML Kit models and the Gujarati Tesseract model are included at build time. OCR does not require a server or first-run model download.
- Captured image files are temporary and deleted after OCR. OCR is performed on-device.
- ID values are never automatically submitted or saved by this scanner.

## Speed and accuracy choices

- ML Kit runs first because it is fast on most Android devices.
- Tesseract is initialized lazily and retained for reuse; its heavier OCR pass only runs when key fields are missing.
- Tesseract uses the `tessdata_fast` Gujarati model for a smaller, faster fallback model.
- Images are capped at 2500 pixels on the longest edge while retaining the original capture quality for normal ID-card text.
- Regex rules require exact ID formats and isolate gender as a complete labelled/standalone value (so `FEMALE` is not mistaken for `MALE`).
- Unknown or ambiguous values remain editable. No OCR system can guarantee a correct identity field from a blurred, reflective or partially cropped card.

## Build

GitHub Actions on `feature/cloud-vision-idcard`:
1. Downloads the official Gujarati model from `tesseract-ocr/tessdata_fast`.
2. Tests the Zig parser and Kotlin extraction rules.
3. Builds the ARM64 Zig/JNI library.
4. Builds and verifies the offline APK, including the Gujarati model and absence of the Internet permission.

Workflow: `.github/workflows/build-cloud-vision-idcard.yml`.

## Supported first-pass formats

- Aadhaar: 12-digit number when an Aadhaar/UIDAI label is present.
- PAN: 5 letters + 4 digits + 1 letter.
- Voter ID: 3 letters + 7 digits.
- Driving Licence: common 2-letter state + 2-digit RTO + year + serial pattern.
- Name rules avoid common document headings and explicit father/mother/spouse-name lines.
- Gender recognizes complete English, Hindi and Gujarati labels/values.

This is a field-prefill assistant, not an official identity verification service. Always verify extracted details against the original card. The legacy `backend/` directory is not used by this offline Android app.
