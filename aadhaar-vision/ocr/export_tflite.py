#!/usr/bin/env python3
"""Export a trained OCR model to strict full-integer INT8 TFLite."""
from __future__ import annotations

import argparse
import csv
import json
from pathlib import Path

import numpy as np
import tensorflow as tf
from PIL import Image, ImageOps

from model import IMAGE_HEIGHT, IMAGE_WIDTH


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--csv", type=Path, required=True)
    parser.add_argument("--data-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--calibration-split", choices=("train", "val"), default="train")
    parser.add_argument("--calibration-samples", type=int, default=200)
    return parser.parse_args()


def load_image(path: Path) -> np.ndarray:
    with Image.open(path) as source:
        image = source.convert("L")
        image = ImageOps.pad(
            image,
            (IMAGE_WIDTH, IMAGE_HEIGHT),
            method=Image.Resampling.BILINEAR,
            color=255,
            centering=(0.5, 0.5),
        )
        array = np.asarray(image, dtype=np.float32)
    return (array / 127.5 - 1.0)[None, :, :, None]


def main() -> None:
    args = parse_args()
    data_root = args.data_root.resolve(strict=True)
    model = tf.keras.models.load_model(args.model, compile=False)
    vocab_path = args.model.with_suffix(".vocab.json")
    if not vocab_path.is_file():
        raise SystemExit(f"Vocabulary metadata is missing: {vocab_path}")
    vocabulary = json.loads(vocab_path.read_text(encoding="utf-8"))

    samples: list[Path] = []
    with args.csv.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle)
        if not {"image_path", "text", "split"}.issubset(reader.fieldnames or []):
            raise SystemExit("CSV header must contain image_path,text,split.")
        for row in reader:
            if row["split"].strip().lower() != args.calibration_split:
                continue
            candidate = (data_root / row["image_path"]).resolve(strict=True)
            if not candidate.is_relative_to(data_root):
                raise SystemExit("Calibration image path escapes the private data root.")
            samples.append(candidate)
            if len(samples) >= args.calibration_samples:
                break
    if not samples:
        raise SystemExit("No calibration images found for the selected split.")

    def representative_dataset():
        for path in samples:
            yield [load_image(path)]

    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    converter.representative_dataset = representative_dataset
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
    converter.inference_input_type = tf.int8
    converter.inference_output_type = tf.int8
    tflite_model = converter.convert()

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(tflite_model)
    metadata = {
        "format": "TFLite",
        "quantization": "full_integer_int8",
        "profile": vocabulary["profile"],
        "charset": vocabulary["charset"],
        "blank_index": vocabulary["blank_index"],
        "input_shape": [1, IMAGE_HEIGHT, IMAGE_WIDTH, 1],
        "input_normalization": "pixel / 127.5 - 1.0; white padding; centered aspect-preserving resize",
        "output": "raw CTC logits; dequantize using tensor quantization metadata",
        "calibration_split": args.calibration_split,
        "calibration_samples": len(samples),
        "size_bytes": len(tflite_model),
    }
    args.output.with_suffix(".metadata.json").write_text(
        json.dumps(metadata, indent=2),
        encoding="utf-8",
    )
    print(f"INT8 TFLite model: {args.output} ({len(tflite_model)} bytes)")
    print(f"Calibration images used: {len(samples)}")


if __name__ == "__main__":
    main()
