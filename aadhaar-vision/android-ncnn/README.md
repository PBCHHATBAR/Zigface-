# YOLOE Open-Vocabulary / NCNN / Zig Android layer

This is the native deployment layer for the Aadhaar Vision workstream. It includes an NCNN C++ inference bridge, a Zig FFI wrapper, and a stride-aware Android YUV_420_888 to RGB888 adapter. The workstream still has no Android application Activity/module, so this layer does not yet produce a complete installable APK.

## Prompt profile behavior

YOLOE prompt embeddings are baked into static exports. An exported model cannot accept arbitrary new text prompts at runtime. Use named profiles (Aadhaar-only, Indian IDs, generic ID); changing labels requires a new model export. See https://docs.ultralytics.com/models/yoloe

## Export a detection-only nano model

Use a YOLOE-capable Ultralytics environment:

```bash
pip install ultralytics
python aadhaar-vision/android-ncnn/export_yoloe_ncnn.py --profile aadhaar --output build/yoloe-aadhaar-ncnn
```

The script loads the documented detection-only YOLOE nano architecture from the matching nano segmentation checkpoint, sets the prompt classes, and requests Ultralytics' NCNN/PNNX exporter. YOLOE-to-NCNN compatibility depends on the selected Ultralytics version and graph operators; if export fails, do not ship a partial bundle.

The output directory contains `model.ncnn.param`, `model.ncnn.bin`, and `manifest.json`. Inspect the param file: the bridge currently expects input/output blob names `in0` and `out0`. Verify actual output rank, width, height, channel count, class order and score semantics before enabling the decoder. The Zig decoder currently accepts raw `[cx, cy, w, h, class scores...]` output only.

## Camera frame path

`zig/camera_yuv.zig` converts Android Camera2/Camera NDK-style YUV_420_888 planes to tightly packed RGB888. It respects independent Y/U/V row strides and pixel strides, including interleaved chroma planes, and applies BT.601 limited-range conversion. It validates plane lengths before reading. Use `Detector.inferYuv420` to convert and invoke the NCNN detector in one call.

The NCNN bridge expects tightly packed RGB888 (three bytes per pixel, no row padding). Both Zig and C++ check dimensions, use checked size arithmetic, and reject frames above 8192 pixels on either side or 64 MiB of RGB data. The native bridge resizes/letterboxes to 640x640 and scales RGB channels to [0,1]. If your camera source reports a different YUV color standard/range, adapt the conversion coefficients before release.

## Build NCNN for Android arm64

Install Android NDK and build NCNN:

```bash
cmake -S ncnn -B build/ncnn-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_VULKAN=OFF -DNCNN_BUILD_TOOLS=OFF -DNCNN_BUILD_EXAMPLES=OFF \
  -DCMAKE_INSTALL_PREFIX=$PWD/build/ncnn-install
cmake --build build/ncnn-android --config Release
cmake --install build/ncnn-android
```

Then compile the bridge:

```bash
cmake -S aadhaar-vision/android-ncnn -B build/yoloe-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_DIR=$PWD/build/ncnn-install/lib/cmake/ncnn
cmake --build build/yoloe-android --config Release
```

The CI currently builds CPU NCNN for compile validation. Vulkan must be built and benchmarked separately on target devices; keep a CPU fallback because Vulkan is not always faster.

## Zig integration and tests

`zig/yoloe_runtime.zig` wraps the C ABI, validates RGB888 input, exposes inference tensor dimensions, and now provides `inferYuv420` for direct camera-plane adaptation.

```bash
zig test aadhaar-vision/zig/vision_pipeline.zig
zig test aadhaar-vision/android-ncnn/zig/camera_yuv.zig
zig test --dep vision_pipeline --dep camera_yuv \
  -Mroot=aadhaar-vision/android-ncnn/zig/yoloe_runtime.zig \
  -Mvision_pipeline=aadhaar-vision/zig/vision_pipeline.zig \
  -Mcamera_yuv=aadhaar-vision/android-ncnn/zig/camera_yuv.zig
```

## Release gates

- Connect Android NDK camera acquisition and lifecycle to the YUV frame interface.
- Confirm model blob names and tensor layout from a real exported YOLOE NCNN bundle.
- Compare source PyTorch and NCNN outputs on at least 100 synthetic, masked or otherwise authorized test images.
- Verify box coordinates, class order, confidence values and false-positive rates before enabling card cropping.
- Do not place real Aadhaar images in public Colab notebooks, CI logs or public model artifacts.
- Keep inference offline; do not transmit images or extracted identity fields.
- Review Ultralytics licensing before distribution: https://www.ultralytics.com/license
- No APK, measured accuracy, phone latency, or Vulkan-performance claim is made until built and tested on target hardware.
