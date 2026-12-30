# YOLOE Open-Vocabulary / NCNN / Zig Android layer

This is the native deployment milestone for the Aadhaar Vision workstream. It adds an NCNN C++ inference bridge and a Zig FFI wrapper. It does not yet connect to the Android camera Activity or produce a complete installable APK because the current Aadhaar Vision branch does not include that Android application module.

## Prompt profile behavior

YOLOE prompt embeddings are baked into static exports. An exported model cannot accept arbitrary new text prompts at runtime. Use named profiles (Aadhaar-only, Indian IDs, generic ID); changing labels requires a new model export. See https://docs.ultralytics.com/models/yoloe

## Export a detection-only nano model

Use a YOLOE-capable Ultralytics environment:
\`\`\`bash
pip install ultralytics
python aadhaar-vision/android-ncnn/export_yoloe_ncnn.py --profile aadhaar --output build/yoloe-aadhaar-ncnn
\`\`\`
The script loads the documented detection-only YOLOE nano architecture from the matching nano segmentation checkpoint, sets the prompt classes, and requests Ultralytics' NCNN/PNNX exporter. YOLOE-to-NCNN compatibility is dependent on the selected Ultralytics version and graph operators; if export fails, do not ship a partial bundle. Use the export error to decide whether an ONNX-to-PNNX conversion path is feasible.

The output directory contains \`model.ncnn.param\`, \`model.ncnn.bin\`, and \`manifest.json\`. Inspect the param file: the bridge expects input/output blob names \`in0\` and \`out0\`. Verify actual output rank, width, height, channel count, class order and score semantics before enabling the decoder. The current decoder supports raw \`[cx, cy, w, h, class scores...]\` output only.

## Build NCNN for Android arm64

Install Android NDK and build NCNN:
\`\`\`bash
cmake -S ncnn -B build/ncnn-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_VULKAN=OFF -DNCNN_BUILD_TOOLS=OFF -DNCNN_BUILD_EXAMPLES=OFF \
  -DCMAKE_INSTALL_PREFIX=$PWD/build/ncnn-install
cmake --build build/ncnn-android --config Release
cmake --install build/ncnn-android
\`\`\`
Then compile the bridge:
\`\`\`bash
cmake -S aadhaar-vision/android-ncnn -B build/yoloe-android \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DNCNN_DIR=$PWD/build/ncnn-install/lib/cmake/ncnn
cmake --build build/yoloe-android --config Release
\`\`\`
The CI currently builds CPU NCNN for compile validation. Vulkan must be built and benchmarked separately on target devices; keep a CPU fallback because Vulkan is not always faster.

## Zig integration

\`zig/yoloe_runtime.zig\` wraps the C ABI, accepts RGB888 frames and returns both raw float output and NCNN tensor dimensions. It imports the shared decoder through a named Zig module to avoid Zig's cross-module-path restriction. The decoder assumes channel-first \`[4 + class_count, anchors]\` values; only use it after matching dimensions and scores against the source YOLOE model.

Run host checks:
\`\`\`bash
zig test aadhaar-vision/zig/vision_pipeline.zig
zig test --dep vision_pipeline \
  -Mroot=aadhaar-vision/android-ncnn/zig/yoloe_runtime.zig \
  -Mvision_pipeline=aadhaar-vision/zig/vision_pipeline.zig
\`\`\`

## Release gates

- Compare source PyTorch and NCNN outputs on at least 100 synthetic, masked or otherwise authorized test images.
- Verify box coordinates, class order, confidence values and false-positive rates before enabling card cropping.
- Do not place real Aadhaar images in public Colab notebooks, CI logs or public model artifacts.
- Keep inference offline; do not transmit images or extracted identity fields.
- Review Ultralytics licensing before distribution: https://www.ultralytics.com/license
- No APK, measured accuracy, device latency, or Vulkan-performance claim is made until built and tested on target hardware.
