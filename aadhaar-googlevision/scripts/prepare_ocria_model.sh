#!/usr/bin/env bash
set -euo pipefail

REVISION="53d45fe6803a568deedb081550c2fdb97cc99f97"
REPOSITORY="llamaindex/OCRia-nano-1"
OUTPUT_DIR="${1:-aadhaar-googlevision/app/src/main/assets/ocria-nano-1}"
BASE_URL="https://huggingface.co/${REPOSITORY}/resolve/${REVISION}"

mkdir -p "$OUTPUT_DIR"
FILES=(
  "LICENSE"
  "det.onnx"
  "det.meta.json"
  "router.onnx"
  "rec_latin.onnx"
  "rec_latin.charset.json"
  "rec_cjk.onnx"
  "rec_cjk.charset.json"
  "rec_rtl.onnx"
  "rec_rtl.charset.json"
  "rec_rtl.meta.json"
  "rec_world.onnx"
  "rec_world.charset.json"
)

for name in "${FILES[@]}"; do
  echo "Downloading pinned OCRia-nano-1 file: $name"
  curl --fail --location --retry 3 --retry-delay 2 \
    "$BASE_URL/$name" --output "$OUTPUT_DIR/$name"
  test -s "$OUTPUT_DIR/$name"
done

# Catch truncated/HTML error responses before they enter the APK.
for model in det.onnx router.onnx rec_latin.onnx rec_cjk.onnx rec_rtl.onnx rec_world.onnx; do
  test "$(od -An -N2 -tx1 "$OUTPUT_DIR/$model" | tr -d ' \n')" = "0800" || {
    echo "Unexpected ONNX header in $model" >&2
    exit 1
  }
done

echo "OCRia-nano-1 model assets prepared:"
du -h "$OUTPUT_DIR"/*
