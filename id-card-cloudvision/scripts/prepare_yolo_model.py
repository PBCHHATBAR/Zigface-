#!/usr/bin/env python3
"""Export a pinned, custom-trained YOLO nano ID-card detector to Android TFLite."""

from __future__ import annotations

import hashlib
import json
import re
import urllib.request
from pathlib import Path

from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[1]
APP_ASSETS = PROJECT / "app" / "src" / "main" / "assets" / "models"

# Custom one-class ID-card boundary detector (MIDV-500-derived project).
SOURCE_REPOSITORY = "Sakshi-0613/ID_Card_Boundary_Detection"
SOURCE_COMMIT = "54580c8885a620526a75412748583068680b0e67"
SOURCE_FILE = "models/best.pt"
WEIGHTS_URL = (
    "https://raw.githubusercontent.com/"
    f"{SOURCE_REPOSITORY}/{SOURCE_COMMIT}/{SOURCE_FILE}"
)
INPUT_SIZE = 640
MAX_NANO_PARAMETERS = 5_000_000


def normalize_names(raw_names) -> list[str]:
    if isinstance(raw_names, dict):
        keys = sorted(raw_names, key=lambda item: int(item))
        return [str(raw_names[key]) for key in keys]
    return [str(value) for value in raw_names]


def main() -> None:
    APP_ASSETS.mkdir(parents=True, exist_ok=True)
    weights_path = APP_ASSETS / "id_card_yolov8n_source.pt"
    if not weights_path.exists() or weights_path.stat().st_size < 500_000:
        print("Downloading pinned ID-card detector:", WEIGHTS_URL)
        urllib.request.urlretrieve(WEIGHTS_URL, weights_path)

    if weights_path.stat().st_size < 500_000:
        raise RuntimeError("Downloaded ID-card detector checkpoint is incomplete.")

    digest = hashlib.sha256(weights_path.read_bytes()).hexdigest()
    model = YOLO(str(weights_path))
    raw_names = model.names
    names = normalize_names(raw_names)
    parameter_count = sum(parameter.numel() for parameter in model.model.parameters())

    print("Detector source:", SOURCE_REPOSITORY, SOURCE_COMMIT)
    print("Checkpoint bytes:", weights_path.stat().st_size)
    print("Checkpoint SHA-256:", digest)
    print("YOLO class names:", names)
    print("YOLO parameter count:", parameter_count)

    if parameter_count > MAX_NANO_PARAMETERS:
        raise RuntimeError(
            f"Checkpoint is not nano-sized: {parameter_count:,} parameters "
            f"(limit {MAX_NANO_PARAMETERS:,})."
        )
    if not names:
        raise RuntimeError("The detector exposes no class labels.")

    card_class_ids = [
        index for index, name in enumerate(names)
        if "card" in re.sub(r"[^a-z0-9]+", "", name.lower())
    ]
    if len(names) != 1 or card_class_ids != [0]:
        raise RuntimeError(
            "Expected a single id-card boundary class at class 0; "
            f"received {names!r} with candidate class IDs {card_class_ids!r}."
        )

    exported = model.export(
        format="tflite",
        imgsz=INPUT_SIZE,
        int8=False,
        half=False,
        nms=False,
        batch=1,
        device="cpu",
    )
    exported_path = Path(exported)
    if not exported_path.is_file():
        candidates = list(exported_path.parent.rglob("*.tflite")) if exported_path.exists() else []
        if not candidates:
            raise RuntimeError(f"TFLite export returned no model file: {exported}")
        exported_path = candidates[0]

    model_destination = APP_ASSETS / "id_card_yolo.tflite"
    if exported_path.resolve() != model_destination.resolve():
        exported_path.replace(model_destination)

    try:
        import numpy as np
        import tensorflow as tf

        interpreter = tf.lite.Interpreter(model_path=str(model_destination))
        interpreter.allocate_tensors()
        input_details = interpreter.get_input_details()
        output_details = interpreter.get_output_details()
        input_shape = [int(value) for value in input_details[0]["shape"]]
        output_shape = [int(value) for value in output_details[0]["shape"]]
        # TensorFlow returns NumPy scalar classes (for example
        # <class 'numpy.float32'>), not the literal string "float32".
        # Normalize both values as NumPy dtypes before validating them.
        input_dtype = np.dtype(input_details[0]["dtype"])
        output_dtype = np.dtype(output_details[0]["dtype"])

        print("TFLite input:", input_shape, input_dtype.name)
        print("TFLite output:", output_shape, output_dtype.name)

        if input_shape != [1, INPUT_SIZE, INPUT_SIZE, 3]:
            raise RuntimeError(f"Unexpected TFLite input dimensions: {input_shape}")
        if input_dtype != np.dtype("float32") or output_dtype != np.dtype("float32"):
            raise RuntimeError(
                "Android detector expects float32 input and output; "
                f"received input={input_dtype.name}, output={output_dtype.name}."
            )
        if len(output_shape) != 3 or output_shape[0] != 1:
            raise RuntimeError(f"Unexpected YOLO output tensor shape: {output_shape}")
        if output_shape[1] != 4 + len(names) and output_shape[2] != 4 + len(names):
            raise RuntimeError(
                "TFLite detector output does not contain 4 box values plus "
                f"{len(names)} class scores: {output_shape}"
            )
    except ImportError as error:
        raise RuntimeError("TensorFlow is required to inspect the exported TFLite model.") from error

    metadata_destination = APP_ASSETS / "card_labels.json"
    metadata_destination.write_text(
        json.dumps(
            {
                "names": names,
                "card_class_ids": card_class_ids,
                "source_repository": SOURCE_REPOSITORY,
                "source_commit": SOURCE_COMMIT,
                "source_sha256": digest,
                "parameter_count": parameter_count,
                "input_size": INPUT_SIZE,
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )

    print("Bundled detector:", model_destination, model_destination.stat().st_size, "bytes")
    print("Bundled detector metadata:", metadata_destination)


if __name__ == "__main__":
    main()
