# YOLOE Open-Vocabulary / NCNN / Zig Android layer

This is the native inference layer for the Aadhaar Vision workstream. It includes an NCNN C++ inference backend, a reusable Zig runtime, a separate Zig C ABI export module, and a stride-aware Android YUV_420_888 to RGB888 adapter. The intended build combines them into an arm64 Android shared library. The workstream still has no Android camera acquisition Activity/module or APK packaging project.

## Prompt profile behavior

YOLOE prompt embeddings are baked into static exports. An exported model cannot accept arbitrary new text prompts at runtime. Use named profiles (Aadhaar-only, Indian IDs, generic ID); changing labels requires a new model export. See https://docs.ultralytics.com/models/yoloe

## Export a detection-only nano model

Use Ultralytics 8.4.0 or newer for YOLOE-26. Text-prompt setup downloads the MobileCLIP2 text encoder on first use (about 254 MB in the current YOLOE documentation); perform export while online, then the exported prompt profile no longer needs that encoder at inference time. The workflow `.github/workflows/yoloe-ncnn-export.yml` can export a built-in profile or comma-separated custom prompts and upload a 14-day model artifact.

Use a YOLOE-capable Ultralytics environment:

```bash
pip install "ultralytics>=8.4.0"
python aadhaar-vision/android-ncnn/export_yoloe_ncnn.py --profile aadhaar --output build/yoloe-aadhaar-ncnn
```

The script loads the documented detection-only YOLOE nano architecture from the matching nano segmentation checkpoint, sets the prompt classes, and requests Ultralytics' NCNN/PNNX exporter. YOLOE-to-NCNN compatibility depends on the selected Ultralytics version and graph operators; if export fails, do not ship a partial bundle.

The output directory contains `model.ncnn.param`, `model.ncnn.bin`, and `manifest.json`. Inspect the param file: the bridge currently expects input/output blob names `in0` and `out0`. Verify actual output rank, width, height, channel count, class order and score semantics before enabling the decoder. The Zig decoder currently accepts raw `[cx, cy, w, h, class scores...]` output only.

## Camera frame path

`zig/camera_yuv.zig` converts Android Camera2/Camera NDK-style YUV_420_888 planes to tightly packed RGB888. It respects independent Y/U/V row strides and pixel strides, including interleaved chroma planes, and applies BT.601 limited-range conversion. It validates plane lengths before reading. Use the Zig C ABI function `zig_yoloe_infer_yuv420` to pass native camera planes directly to the detector without a Java JNI bridge.

The packed RGB entry point is `zig_yoloe_infer_rgb`. Both paths validate dimensions and byte counts. The NCNN backend applies 640x640 letterboxing and scales RGB channels to [0,1].

## Build arm64 Android shared library

Requirements: Zig 0.13.0, Android NDK 27.2+, CMake 3.22+, and a network connection to clone NCNN.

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

CMake invokes Zig to compile `zig/yoloe_exports.zig` (which imports the reusable `yoloe_runtime` module) for `aarch64-linux-android`, then force-links its C ABI exports together with the NCNN backend into `libyoloe_ncnn.so`. Consumers can include `native/yoloe_zig.h` to call the `zig_yoloe_*` functions. CI uses CPU NCNN for compile validation. Vulkan must be built and benchmarked separately on target devices; keep a CPU fallback.

## Zig C ABI

The C-facing functions are declared in `native/yoloe_zig.h` and implemented in `zig/yoloe_exports.zig`:
- `zig_yoloe_create` / `zig_yoloe_destroy` manage a detector instance.
- `zig_yoloe_infer_rgb` accepts packed RGB888.
- `zig_yoloe_infer_yuv420` accepts Y, U and V plane pointers, lengths, row strides and pixel strides.

The runtime keeps C ABI exports separate from unit-testable Zig algorithms so the shared vision and camera modules can be tested on the host without linking the Android inference backend.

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

- Connect NDK camera acquisition and camera lifecycle (open, stream, stop, close) to `zig_yoloe_infer_yuv420`.
- Confirm model blob names and tensor layout from a real exported YOLOE NCNN bundle.
- Compare source PyTorch and NCNN outputs on at least 100 synthetic, masked or otherwise authorized test images.
- Verify box coordinates, class order, confidence values and false-positive rates before enabling card cropping.
- Do not place real Aadhaar images in public Colab notebooks, CI logs or public model artifacts.
- Keep inference offline; do not transmit images or extracted identity fields.
- Review Ultralytics licensing before distribution: https://www.ultralytics.com/license
- No APK, measured accuracy, phone latency, or Vulkan-performance claim is made until built and tested on target hardware.
