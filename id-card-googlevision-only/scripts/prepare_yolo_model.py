#!/usr/bin/env python3
"""Export the pinned custom one-class YOLO nano ID-card detector to TFLite."""
from __future__ import annotations

import hashlib
import json
import re
import shutil
import urllib.request
from pathlib import Path

from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[1]
APP_ASSETS = PROJECT / "app" / "src" / "main" / "assets" / "models"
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
    cache_dir = PROJECT / ".cache"
    cache_dir.mkdir(parents=True, exist_ok=True)
    weights_path = cache_dir / "id_card_yolo_source.pt"
    if not weights_path.exists() or weights_path.stat().st_size < 500_000:
        print("Downloading pinned ID-card detector:", WEIGHTS_URL)
        urllib.request.urlretrieve(WEIGHTS_URL, weights_path)
    if weights_path.stat().st_size < 500_000:
        raise RuntimeError("Downloaded ID-card detector checkpoint is incomplete.")

    digest = hashlib.sha256(weights_path.read_bytes()).hexdigest()
    model = YOLO(str(weights_path))
    names = normalize_names(model.names)
    parameter_count = sum(parameter.numel() for parameter in model.model.parameters())
    print("YOLO labels:", names)
    print("YOLO parameter count:", parameter_count)
    print("Checkpoint SHA-256:", digest)

    if parameter_count > MAX_NANO_PARAMETERS:
        raise RuntimeError(
            f"Checkpoint is not nano-sized: {parameter_count:,} parameters "
            f"(limit {MAX_NANO_PARAMETERS:,})."
        )
    card_class_ids = [
        index for index, name in enumerate(names)
        if "card" in re.sub(r"[^a-z0-9]+", "", name.lower())
    ]
    if len(names) != 1 or card_class_ids != [0]:
        raise RuntimeError(f"Expected one card class at class 0; got {names!r}.")

    exported = Path(model.export(
        format="tflite", imgsz=INPUT_SIZE, int8=False, half=False,
        nms=False, batch=1, device="cpu",
    ))
    if exported.is_file():
        exported_path = exported
    else:
        search_root = exported if exported.is_dir() else exported.parent
        candidates = list(search_root.rglob("*.tflite"))
        if not candidates:
            raise RuntimeError(f"TFLite export produced no model file: {exported}")
        exported_path = candidates[0]

    model_destination = APP_ASSETS / "id_card_yolo.tflite"
    if exported_path.resolve() != model_destination.resolve():
        exported_path.replace(model_destination)

    import numpy as np
    import tensorflow as tf
    interpreter = tf.lite.Interpreter(model_path=str(model_destination))
    interpreter.allocate_tensors()
    input_details = interpreter.get_input_details()[0]
    output_details = interpreter.get_output_details()[0]
    input_shape = [int(value) for value in input_details["shape"]]
    output_shape = [int(value) for value in output_details["shape"]]
    input_dtype = np.dtype(input_details["dtype"])
    output_dtype = np.dtype(output_details["dtype"])
    print("TFLite input:", input_shape, input_dtype.name)
    print("TFLite output:", output_shape, output_dtype.name)

    if input_shape != [1, INPUT_SIZE, INPUT_SIZE, 3]:
        raise RuntimeError(f"Unexpected TFLite input shape: {input_shape}")
    if input_dtype != np.dtype("float32") or output_dtype != np.dtype("float32"):
        raise RuntimeError("The Android YOLO runtime requires float32 input and output.")
    if len(output_shape) != 3 or output_shape[0] != 1:
        raise RuntimeError(f"Unexpected YOLO output shape: {output_shape}")
    if output_shape[1] != 4 + len(names) and output_shape[2] != 4 + len(names):
        raise RuntimeError(f"Expected xywh plus one class score, got {output_shape}")

    metadata = {
        "names": names,
        "card_class_ids": card_class_ids,
        "source_repository": SOURCE_REPOSITORY,
        "source_commit": SOURCE_COMMIT,
        "source_sha256": digest,
        "parameter_count": parameter_count,
        "input_size": INPUT_SIZE,
    }
    (APP_ASSETS / "card_labels.json").write_text(
        json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    # Keep build-only checkpoints and SavedModel export directories out of APK assets.
    weights_path.unlink(missing_ok=True)
    if exported.is_dir():
        shutil.rmtree(exported, ignore_errors=True)
    print("Bundled YOLO model bytes:", model_destination.stat().st_size)


if __name__ == "__main__":
    main()
