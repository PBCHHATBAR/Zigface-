# YOLOE Standalone Object Detector + PaddleOCR (Android)

This is a separate ARM64 Android app. It does not integrate with or package the previous ZigFace face-recognition or barcode/QR scanner.

## Detection and OCR flow

1. CameraX supplies a live frame to the YOLOE/NCNN detector.
2. The app draws the detected object / ID-card bounding boxes.
3. Tap **Extract text from detected region**. The app captures one camera frame, crops the highest-confidence detected region (prioritizing card, ID-card, Aadhaar/Aadhar, PAN, passport, voter-ID, document, and licence labels), and rotates it to match the camera orientation. If no YOLOE box is present, OCR falls back to the full frame.
4. PaddleOCR runs locally on the crop using PP-OCRv6 tiny ONNX text-detection and text-recognition models.
5. Detected text lines appear in an editable text box. Correct any OCR mistakes, tap **Copy text for form**, then open the target form and paste the clipboard text into its fields.

OCR is on-device and does not upload captured images. Live YOLOE analysis continues separately; OCR runs only after the capture button is pressed, avoiding OCR work on every video frame.

## Model and runtime

- YOLOE object detector: NCNN + Zig runtime.
- OCR: PaddleOCR Android SDK + ONNX Runtime Android 1.21.1 + OpenCV 4.5.3.
- OCR models: PP-OCRv6 tiny text detection and recognition ONNX.
- Supported ABI: arm64-v8a.
- Minimum Android API: 26 (Android 8.0). Android 12 devices are supported by the minimum API requirement.

The GitHub Actions workflow downloads the PaddleOCR Android SDK source at the pinned upstream commit `5cf92330404ea5860077b488557bdce2268e980e` and the tiny OCR model assets during the build. The model files are not checked into Git. The SDK is integrated as a separate Gradle library module at `paddle-ocr-sdk/`; CI verifies the expected SDK entry points before compiling the app.

**Language scope:** PP-OCRv6 tiny currently supports English and its published Latin-script language set. Its recognition dictionary does not cover Hindi/Devanagari or Gujarati. Hindi or Gujarati ID-card text may therefore be missed or misread; add a script-specific recognition model before relying on those fields.

## Build

Run the **Build YOLOE Standalone Android APK** workflow on branch `feature/yoloe-standalone-object-detector`. It downloads the YOLOE model artifact, PaddleOCR SDK source and PP-OCRv6 tiny model files, builds NCNN and the Zig native runtime, then assembles and verifies the APK.

## Separation

The standalone APK includes only the YOLOE detector and OCR dependencies. It does not package face recognition, barcode/QR scanning, the previous app's SQLite store, or TensorFlow Lite.

## Device verification

CI checks compilation, model assets and native libraries. Camera-crop alignment, OCR accuracy on real ID cards, device latency and clipboard paste behavior still require validation on a physical phone. OCR output should be reviewed before using it in an official form.
