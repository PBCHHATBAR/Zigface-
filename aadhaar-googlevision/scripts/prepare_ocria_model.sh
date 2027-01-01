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
  "rec_latin.onnx"
  "rec_latin.charset.json"
)

for name in "${FILES[@]}"; do
  echo "Downloading pinned OCRia-nano-1 file: $name"
  curl --fail --location --retry 3 --retry-delay 2 \
    "$BASE_URL/$name" --output "$OUTPUT_DIR/$name"
  test -s "$OUTPUT_DIR/$name"
done

# Reject HTML/error bodies and incomplete downloads using conservative size floors.
declare -A MIN_BYTES=(
  ["det.onnx"]=200000
  ["rec_latin.onnx"]=500000
)
for model in "${!MIN_BYTES[@]}"; do
  actual="$(wc -c < "$OUTPUT_DIR/$model")"
  if (( actual < MIN_BYTES[$model] )); then
    echo "Unexpectedly small OCRia model file: $model ($actual bytes)" >&2
    exit 1
  fi
done

echo "OCRia-nano-1 model assets prepared:"
du -h "$OUTPUT_DIR"/*
