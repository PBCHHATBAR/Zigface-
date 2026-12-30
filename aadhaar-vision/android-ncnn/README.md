# YOLOE Open-Vocabulary / NCNN / Zig Android layer

This is an initial native deployment layer for Aadhaar Vision. The current repository branch has the trainer and Zig validation pipeline, but not the Android camera Activity/module source; therefore this commit does not claim to wire a complete APK or live camera screen.

## Prompt model behavior
YOLOE prompt embeddings are baked into a static export. A phone cannot change arbitrary text prompts at runtime against that same model. This module uses profiles (Aadhaar-only, Indian IDs, generic ID); changing the prompt list requires a new export and model bundle. See https://docs.ultralytics.com/models/yoloe

## Export
Use a YOLOE-capable Ultralytics environment and install ONNX plus pnnx:
\`\`\`bash
pip install ultralytics onnx onnxsim
python aadhaar-vision/android-ncnn/export_yoloe_ncnn.py --profile aadhaar --output build/yoloe-aadhaar-ncnn
\`\`\`
The script exports a static 640x640 ONNX model, converts it using pnnx, and writes NCNN param/bin plus a JSON manifest. Conversion fails closed if files are missing. YOLOE-to-pnnx operator compatibility is not assumed: verify the converter succeeds for the chosen checkpoint and versions. Inspect generated blob names; the bridge currently expects in0/out0.

## Build NCNN for Android
Build NCNN for arm64-v8a with Vulkan enabled, then build this bridge:
\`\`\`bash
cmake -S ncnn -B build/ncnn-android -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DNCNN_VULKAN=ON -DNCNN_BUILD_TOOLS=OFF -DNCNN_BUILD_EXAMPLES=OFF -DCMAKE_INSTALL_PREFIX=$PWD/build/ncnn-install
cmake --build build/ncnn-android --config Release
cmake --install build/ncnn-android
cmake -S aadhaar-vision/android-ncnn -B build/yoloe-android -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DNCNN_DIR=$PWD/build/ncnn-install/lib/cmake/ncnn
cmake --build build/yoloe-android --config Release
\`\`\`
Package libyoloe_ncnn.so, required NCNN shared libraries and the selected model bundle into the Android app. Keep CPU fallback: Vulkan is not guaranteed to be faster on every phone.

## Zig
zig/yoloe_runtime.zig is the FFI wrapper. It passes RGB888 frames to the native bridge and returns raw float output. Existing aadhaar-vision/zig/vision_pipeline.zig provides letterbox-aware box decoding and class-aware NMS. The decoder assumes [cx,cy,w,h,class scores...]; verify the exported YOLOE output shape/layout/score semantics before using it. Add PyTorch-vs-NCNN parity fixtures before release.

## Release gates
- Do not use real Aadhaar images in public Colab, CI, logs or public artifacts; use synthetic, masked or authorized data.
- Keep inference offline; do not transmit images or extracted identity fields.
- Review Ultralytics licensing before distribution: https://www.ultralytics.com/license
- No APK, accuracy, latency, or Vulkan-performance claim is made until built and measured on the target phone.
