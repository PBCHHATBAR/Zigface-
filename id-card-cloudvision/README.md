# Zig ID Card Scanner — YOLO + ML Kit + Google Cloud Vision

Android ARM64 app for Indian identity cards. CameraX captures the scene, a bundled YOLO nano detector finds and crops the card, then the selected OCR mode processes only that crop.

## Processing flow

1. CameraX captures a photo.
2. YOLO nano detects the ID-card/document boundary. If no card is detected, OCR does not run.
3. The detected card crop is produced with a small margin.
4. The user-selected OCR mode processes the crop:
   - **Offline:** bundled ML Kit Text Recognition for Latin and Devanagari.
   - **Online:** the app uploads only the detected card crop to the configured Cloud Run gateway, which calls Google Cloud Vision DOCUMENT_TEXT_DETECTION.
5. Kotlin rules extract PAN, Aadhaar, Voter ID, Driving Licence, name, date of birth, gender and backside address.

## Offline and Online

### Offline
- ML Kit OCR runs locally on the phone.
- No image is uploaded during an offline scan. The app includes INTERNET permission only so the explicitly selected Online mode can call the Cloud Vision gateway.
- This app enables ML Kit Latin and Devanagari recognizers (English/Hindi).
- ML Kit Text Recognition v2 does not provide a Gujarati script recognizer. Gujarati-script OCR should use Online mode.

### Online
- Uses the existing Cloud Run gateway in the backend folder.
- Requires internet, a deployed HTTPS gateway URL and the gateway bearer token.
- Only the YOLO-detected card crop is sent, not the complete camera frame.
- The app requires an upload-consent checkbox for every Online scan.
- The gateway processes image bytes in memory and returns Google Cloud Vision text. It does not persist image/OCR payloads.
- The gateway token is held only for the current app session and is not stored in preferences. The gateway URL and selected mode are saved locally.

Deploy the gateway using backend/README.md. Enter the Cloud Run base URL (without /v1/ocr) and the generated bearer token in Online settings. The backend uses Cloud Run Application Default Credentials; never put a Google service-account JSON key or Google API key inside the Android APK.

## YOLO nano card detector

CI downloads the pinned custom ID-card boundary checkpoint from the Apache-2.0 repository Sakshi-0613/ID_Card_Boundary_Detection at commit 54580c8885a620526a75412748583068680b0e67. The export script checks that the checkpoint has one id_card class and fewer than 5 million parameters, converts it to float32 TFLite at 640 × 640, then validates the input/output tensor shapes before packaging:
- app/src/main/assets/models/id_card_yolo.tflite
- app/src/main/assets/models/card_labels.json

The model repository describes training on MIDV-500-derived ID-card images. The original MIDV-500 dataset is not bundled and has separate usage terms. The detector uses a letterbox resize, XNNPACK CPU inference and card-box sanity checks; OCR receives only the selected bounding-box crop. This is coarse card localization, not a full quadrilateral/perspective correction stage. The model is a useful baseline, not a benchmarked guarantee on Indian Aadhaar/PAN cards; it should be tested against local front/back card photos before production use.

## Extraction rules and form safety

- Aadhaar: accepts twelve consecutive digits or groups of 4-4-4, including spaces, line breaks or hyphens.
- If OCR misses the Aadhaar heading but reads a standalone 12-digit candidate, the extractor classifies it as Aadhaar. Always verify the value against the physical card.
- Gujarati and Devanagari digits are normalized before matching.
- PAN: five letters + four digits + one letter.
- Voter ID: three letters + seven digits.
- Driving Licence: common state/RTO/year/serial format.
- Name isolation is label-first and filters government headings and relation-name lines such as father/husband/S/O/C/O.
- Gender is matched as a complete labelled or standalone value, preventing FEMALE from being treated as MALE.
- Address extraction starts at an address label and collects following address lines up to a field boundary.
- Front-side scans only fill empty form fields. Existing values and manual edits are not overwritten.
- A backside/address-only scan updates only the address field; document type, name, ID number, date of birth and gender remain untouched.
- Results are editable and must be reviewed. This app does not verify identity or card authenticity.

## Build

GitHub Actions on feature/cloud-vision-idcard:
1. Downloads and exports the pinned YOLO detector to TFLite.
2. Tests the Zig helper and Kotlin regex rules.
3. Builds the ARM64 Zig/JNI library.
4. Builds and verifies the hybrid Offline/Online APK, TFLite detector assets and CAMERA/INTERNET permissions.

Workflow: .github/workflows/build-cloud-vision-idcard.yml.
