# Aadhaar Offline Scanner — OCRia-nano-1

This is the offline Aadhaar scanner variant in `aadhaar-googlevision/`. The directory name is retained to avoid disturbing the repository layout; this branch no longer calls Google Cloud Vision.

## Processing flow

1. CameraX captures the card image.
2. CameraX ImageAnalysis continuously runs the YOLO Nano card detector and draws a live green `CARD DETECTED` bounding box over the preview. The capture path reuses the same detector to isolate/crop the card.
3. OCRia-nano-1 runs locally on the YOLO crop through the Rust/OAR OCR JNI bridge and ONNX Runtime CPU backend.
4. English OCR text is passed into `parseOcrText` and the Zig parser extracts the Aadhaar number, unlabelled or labelled name, date of birth, gender and backside address. Zig retains Gujarati/Hindi label and address parsing support.
5. Front-side scans update front-side fields; backside scans update only the address field.
6. Records and photos continue to use the existing AES-GCM / Android Keystore encrypted local store.

## OCR engine and model files

The app uses the OCRia-nano-1 OCR stack, pinned to Hugging Face revision:

`llamaindex/OCRia-nano-1@53d45fe6803a568deedb081550c2fdb97cc99f97`

It is a multi-model OCR pipeline rather than one ONNX file. The app packages the line detector and the Latin/English recognizer only. The script router and CJK, RTL and world recognizers are excluded. The OCR engine therefore recognizes English/Latin text only. The Zig parser still understands Gujarati/Hindi labels and address strings when they are supplied as OCR text, but this English-only OCR model will not read Gujarati/Hindi-only characters from the card image. The optional LayoutNet table/layout model is not packaged because Aadhaar front/back fields do not require document table extraction.

The CI script `scripts/prepare_ocria_model.sh` downloads the pinned files and the original model `LICENSE` into `app/src/main/assets/ocria-nano-1/`. We do not commit model weights to Git.

## Native Android integration

- `ocria-native/` builds `libocria.so` for `arm64-v8a`.
- The Rust bridge uses OAR OCR pinned to commit `e3089d05edf0161237f8d6d70e41f622b11e8488`.
- ONNX Runtime Android AAR version 1.24.3 supplies `libonnxruntime.so`; the bridge loads it dynamically.
- Model files are copied from APK assets into the app-private files directory before the OCR engine initializes.
- Inference uses ONNX Runtime's CPU path. No cloud endpoint or Internet permission is needed.
- The existing Zig library `libaadhaarfields.so`, Zig source, YOLO model, field parser and encrypted record code are retained.

## Privacy

The scanner performs card isolation, OCR and Aadhaar field validation on-device. It does not upload card images or OCR text. The Android manifest requests camera permission only. Scans and OCR text are not written to application logs.

Use Aadhaar data only with the card holder's informed consent, minimize retention, and follow applicable UIDAI and Indian privacy requirements. The encrypted record store remains local to the app.

## Model licensing notice

OCRia-nano-1 weights are distributed under the LlamaIndex OCRia-nano-1 Model License, not the Apache license used by the OAR OCR runtime. The license permits research and personal use, and has revenue/funding limits for commercial use; it also restricts use in competing document-parsing/OCR/extraction products or services. Redistribution requires attribution, inclusion of the license and downstream notice / enforceable restrictions. Review the complete `app/src/main/assets/ocria-nano-1/LICENSE` and obtain a separate license from LlamaIndex when your intended distribution or use falls outside the grant. [Model card and license](https://huggingface.co/llamaindex/OCRia-nano-1).

## Build

GitHub Actions workflow:

`.github/workflows/build-aadhaar-googlevision.yml`

The workflow:

- Tests the unchanged Zig Aadhaar parser.
- Compiles the Zig validator JNI library for ARM64.
- Cross-compiles the Rust OCRia JNI library for ARM64.
- Downloads the pinned OCRia-nano-1 weights and license.
- Exports the existing YOLO Nano detector to float32 TFLite.
- Verifies the app uses ONNX Runtime but has no cloud OCR / ML Kit dependency and requests no Internet permission.
- Builds only `app-debug.apk`, which is signed with the standard Android debug key, verifies the model/runtime/native libraries and offline permissions, and uploads that single installable debug APK. No unsigned release APK is built.

Manual prerequisites: JDK 17, Gradle 8.10.2, Android SDK 35, NDK 27.0.12077973, Zig 0.13.0, stable Rust with `aarch64-linux-android` target, `cargo-ndk`, and Python 3.11 for the existing YOLO export step.

The debug APK is intended for testing. A separate release build and your own signing key are required before production distribution. Review the OCRia-nano-1 model license before distributing an APK containing its weights.
