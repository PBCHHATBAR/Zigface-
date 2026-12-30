# YOLOE Standalone Object Detector (Android)

This directory is an independent Android application. It does **not** extract, link, package, or call the existing ZigFace face-recognition or barcode/QR scanner app.

## App separation

- Separate Gradle root: `yoloe-object-detector/`
- Separate Android application ID: `com.example.yoloe.objectdetector`
- Separate CameraX activity and native library: `libyoloe_ncnn.so`
- YOLOE + NCNN inference and Zig decoder only
- No face models, face database, barcode decoder, SQLite, or TensorFlow Lite dependencies

## Tabs

- **Training:** save text prompt profiles and visual reference images locally.
- **Testing:** open the live camera and display YOLOE labels, confidence and bounding boxes.

The current NCNN export uses a static prompt profile: text labels must already be embedded in the bundled model. Saving a new text prompt does not train weights on-device. Visual reference images are stored locally; visual-embedding matching is not implemented in this build.

## Build

GitHub Actions workflow: `.github/workflows/yoloe-standalone-apk.yml`.

It downloads the validated YOLOE Aadhaar NCNN model artifact, builds NCNN for Android arm64, compiles the Zig decoder/runtime, links the standalone CameraX app, and uploads an ARM64 debug APK. It does not build or package any face/barcode code.

## Verification still required

The CI build verifies compilation and APK contents. Camera preview, inference quality, latency and overlay alignment must still be tested on a physical Android device.
