# YOLOE Open-Vocabulary / NCNN / Zig Android layer

This workstream adds the YOLOE detector to the existing ZigFace Android app. The runtime consists of an NCNN C++ backend, a reusable Zig runtime and decoder, a stride-aware YUV_420_888 converter, a C ABI, and a JNI adapter for the app's CameraX frame buffers.

The Android app project is kept in the root archive `ZigFaceBarcodeApp-Offline.zip`. `patch_android_app.py` extracts/overlays the Kotlin CameraX adapter and adds an ID-card scan mode at APK build time; the archive itself is not rewritten.

## Prompt profile behavior

YOLOE prompt embeddings are baked into static exports. An exported model cannot accept arbitrary new text prompts at runtime. Use named profiles (Aadhaar-only, Indian IDs, generic ID); changing labels requires a new model export. See https://docs.ultralytics.com/models/yoloe.

## Export a detection-only nano model

Use Ultralytics 8.4.0 or newer for YOLOE-26. Text-prompt setup downloads the MobileCLIP2 text encoder on first use (about 254 MB in the current YOLOE documentation); perform export while online, then the exported prompt profile no longer needs that encoder at inference time. The manual workflow `.github/workflows/yoloe-ncnn-export.yml` creates a validated NCNN bundle artifact. The end-to-end APK workflow below runs the same export as part of packaging.

Use a YOLOE-capable Ultralytics environment:

```bash
pip install "ultralytics>=8.4.0"
python aadhaar-vision/android-ncnn/export_yoloe_ncnn.py --profile aadhaar --output build/yoloe-aadhaar-ncnn
```

The script loads the documented detection-only YOLOE nano architecture from the matching nano segmentation checkpoint, sets the prompt classes, and requests Ultralytics' NCNN/PNNX exporter. It inspects the NCNN param graph and refuses packaging unless the bridge's expected `in0` and `out0` blobs exist. YOLOE-to-NCNN compatibility still depends on the Ultralytics version and graph operators; if export fails, do not ship a partial bundle.

The bundle contains `model.ncnn.param`, `model.ncnn.bin`, and `manifest.json`. The manifest stores the baked labels and input size. It does not yet prove the tensor's class/box layout or confidence semantics; those must be validated against the source model before enabling production card cropping.

## Camera frame and JNI path

The archived face/barcode Zig runtime is patched at build time for Zig 0.13 and the Android NDK ABI include path. Its SQLite usage imports a narrow `sqlite3_zig.h` C declaration shim instead of all of `sqlite3.h`: this avoids Zig 0.13 translate-c rejecting SQLite's `SQLITE_TRANSIENT` function-pointer sentinel. The actual `sqlite3.c` implementation remains the official amalgamation and is compiled into the app library; the shim only declares the subset of functions used by `face_db.zig` and preserves the pointer-sized sentinel at the Android ABI boundary.

The archived app already uses CameraX `ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888`. `android/YoloeNcnn.kt` accepts an `ImageProxy`, slices the plane buffers without copying them into Kotlin byte arrays, and calls JNI in `native/yoloe_jni.cpp`. JNI forwards the Y/U/V pointers, lengths, row strides and pixel strides to the Zig C ABI. Zig converts the planes into packed RGB888, then NCNN runs the detector.

The app overlay script adds a fourth scan mode, **ID CARD**, and routes camera frames through the YOLOE detector. It also adds bottom **Training** and **Testing** tabs. Training stores text prompts and local visual reference images; text prompts can immediately select a class only when the exact label is already baked into the APK model. Testing exposes the live camera and uses the existing overlay to draw detected boxes and confidence labels. Custom text labels need a new profile export and APK build. Visual references are saved locally, but visual-prompt embedding/inference is not yet implemented in this NCNN mobile bridge. The existing full-screen `FaceOverlayView` now draws cyan card rectangles and class/confidence captions alongside the current face/barcode overlays. It maps the detector's normalized boxes through the `ImageProxy` rotation and the preview's explicit `FILL_CENTER` crop, and mirrors the horizontal axis for the front camera. The overlay transform still needs real-device calibration against the CameraX preview, especially for sensor crop regions and OEM camera behavior. Camera lifecycle and preview remain managed by the existing CameraX/Kotlin app; this is not a pure-NDK camera lifecycle.

The YUV adapter handles independent Y/U/V row and pixel strides, including interleaved chroma planes, and currently applies BT.601 limited-range conversion. Validate color handling on target camera devices. NCNN applies 640x640 letterboxing and normalizes RGB to [0,1].

## Build the native arm64 library

Requirements: Zig 0.13.0, Android NDK 27.0+, CMake 3.22+, and a network connection to clone NCNN.

```bash
git clone --depth 1 https://github.com/Tencent/ncnn.git
cmake -S ncnn -B build/ncnn-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_VULKAN=OFF -DNCNN_BUILD_TOOLS=OFF -DNCNN_BUILD_EXAMPLES=OFF \
  -DCMAKE_INSTALL_PREFIX=$PWD/build/ncnn-install
cmake --build build/ncnn-android --config Release
cmake --install build/ncnn-android

cmake -S aadhaar-vision/android-ncnn -B build/yoloe-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_DIR=$PWD/build/ncnn-install/lib/cmake/ncnn
cmake --build build/yoloe-android --config Release
```

CMake invokes Zig to compile `zig/yoloe_exports.zig` for `aarch64-linux-android`, then force-links the Zig C ABI together with the NCNN backend and JNI wrapper into `libyoloe_ncnn.so`. The current CPU build keeps output tensors scalar FP32/unpacked for the Zig channels-first decoder. Vulkan is disabled in CI and must be built and benchmarked separately on target devices.

## Build the complete ARM64 APK

The workflow `.github/workflows/yoloe-android-apk.yml` is the end-to-end build entry point. Run it from GitHub Actions with a prompt profile (or custom comma-separated prompts) and input size. It:
1. Extracts the existing offline app project and patches in the YOLOE CameraX adapter.
2. Exports and graph-validates the prompt-specific YOLOE NCNN model.
3. Downloads the existing app's SQLite and TensorFlow Lite build dependencies and face models.
4. Builds the existing ZigFace runtime, NCNN and the YOLOE Zig/JNI shared library for arm64.
5. Packages the model files and native libraries in an ARM64 debug APK.
6. Uploads `ZigFace-YOLOE-ARM64-Debug-APK` as a 14-day workflow artifact.

The APK workflow has been added but has not yet been run to completion. The native bridge CI and Python/Zig checks are separate from the full model-export/APK workflow; a successful native bridge build is not proof that the APK or model export succeeds.

## Zig C ABI

The C-facing functions are declared in `native/yoloe_zig.h` and implemented in `zig/yoloe_exports.zig`:
- `zig_yoloe_create` / `zig_yoloe_destroy` manage the detector instance.
- `zig_yoloe_infer_rgb` accepts packed RGB888.
- `zig_yoloe_infer_yuv420` accepts Y, U and V plane pointers, lengths, row strides and pixel strides.
- `zig_yoloe_decode` decodes channels-first `[cx, cy, w, h, class scores...]` tensors into normalized `[x1, y1, x2, y2, confidence, class_id]` rows.

The JNI adapter currently expects `class_count + 4` tensor channels and derives the anchor count from the raw tensor size. This assumption is explicitly provisional until a real exported YOLOE model is executed and its output is compared with PyTorch.

## Zig tests

```bash
zig test aadhaar-vision/zig/vision_pipeline.zig
zig test aadhaar-vision/android-ncnn/zig/camera_yuv.zig
zig test --dep vision_pipeline --dep camera_yuv \
  -Mroot=aadhaar-vision/android-ncnn/zig/yoloe_runtime.zig \
  -Mvision_pipeline=aadhaar-vision/zig/vision_pipeline.zig \
  -Mcamera_yuv=aadhaar-vision/android-ncnn/zig/camera_yuv.zig
```

## Remaining release gates

- Run the end-to-end APK workflow and confirm the APK packages all three native libraries and the NCNN model assets.
- Validate the actual NCNN output tensor shape, class order, coordinate semantics and confidence scores with the exported checkpoint.
- Compare source PyTorch and NCNN outputs on at least 100 synthetic or otherwise authorized test images.
- Calibrate the current rotation/FILL_CENTER box mapping on target devices and verify the card rectangles track the live preview before using them for card cropping.
- Measure accuracy, false positives, memory use and latency on a real arm64 phone. No such benchmark has been recorded yet.
- Do not place real Aadhaar images in public Colab notebooks, CI logs or public model artifacts.
- Keep inference offline; do not transmit images or extracted identity fields.
- Review Ultralytics licensing before distribution: https://www.ultralytics.com/license.

No verified release APK, measured accuracy or on-device performance claim is made until those gates pass.
