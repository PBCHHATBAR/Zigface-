# RustFace — minimal Android face detector

A standalone ARM64 Android face-detection app stored beside the existing ZigFace sources. The original barcode app and Zig build workflow are not modified.

## Architecture

- Android: small Kotlin Activity + CameraX camera/preview/permission glue.
- Core: Rust cdylib exposed through JNI.
- Inference: RTen 0.28 ONNX runtime, built for ARM64 with ARM NEON SIMD.
- Model: MediaPipe BlazeFace short-range ONNX conversion, 128x128 RGB input, 896 anchors, 6 landmark outputs (only boxes/scores are rendered).
- Pipeline: YUV_420_888 camera planes are read as direct ByteBuffers; Rust performs rotation-aware sampling, letterboxing, RGB conversion, inference, decode, and weighted NMS.
- Camera analysis uses KEEP_ONLY_LATEST to avoid frame queues.

## Performance target

The app exposes both model inference time and Rust pipeline time on-screen. The <3 ms target refers to the model-forward pass only, not camera capture, frame conversion, NMS, JNI, or screen drawing. It is a target, not a claimed result. Measure on the actual handset in release mode. Google publishes a 2.94 ms CPU reference for BlazeFace short-range on Pixel 6; this Rust/RTen implementation and other phones will differ.

## Build

GitHub Actions workflow: .github/workflows/rust-face-android.yml.

It downloads the pinned 418 KB Apache-2.0 ONNX model, verifies SHA-256, builds the ARM64 Rust library, builds the debug APK, and uploads it as RustFace-ARM64-Debug-APK.

Manual local build requirements: JDK 17, Android SDK platform 35, Android NDK 27.2.12479018, Rust stable, and cargo-ndk 3.5.4.

## Model

Source: https://huggingface.co/fernandotonon/QtMeshEditor-blazeface-onnx

The ONNX model card documents input [1,128,128,3] RGB normalized to [-1,1], outputs regressors [1,896,16] and classificators [1,896,1], and Apache-2.0 licensing. Model SHA-256 is checked in the workflow.

## Limits

- ARM64 only to keep the APK small.
- Short-range detector is optimized for selfie-like / near-camera faces; distant small faces can be missed.
- No face identity matching, face embeddings, or database.
- No device benchmark is claimed until the APK is installed and measured on the target device.
