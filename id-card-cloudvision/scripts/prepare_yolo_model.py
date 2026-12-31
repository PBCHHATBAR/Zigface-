#!/usr/bin/env python3
"""Export a pinned nano ID-card detector to a float32 Android TFLite model."""

from __future__ import annotations

import json
import re
import shutil
from pathlib import Path

from huggingface_hub import hf_hub_download
from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[1]
APP_ASSETS = PROJECT / "app" / "src" / "main" / "assets" / "models"
REPO_ID = "MiguelEscamilla/id-card-yolo"
REVISION = "cc3fe6872897f9904d3298ad43477e9185f9f9d7"
WEIGHTS_NAME = "best.pt"
INPUT_SIZE = 640
MAX_NANO_PARAMETERS = 5_000_000


def main() -> None:
    APP_ASSETS.mkdir(parents=True, exist_ok=True)
    weights_path = hf_hub_download(
        repo_id=REPO_ID,
        filename=WEIGHTS_NAME,
        revision=REVISION,
    )
    model = YOLO(weights_path)
    raw_names = model.names
    names = [str(raw_names[index]) for index in range(len(raw_names))]
    parameter_count = sum(parameter.numel() for parameter in model.model.parameters())

    if parameter_count > MAX_NANO_PARAMETERS:
        raise RuntimeError(
            f"Model is not nano-sized: {parameter_count:,} parameters "
            f"(limit {MAX_NANO_PARAMETERS:,})."
        )
    if not names:
        raise RuntimeError("The detector exposes no class labels.")

    card_class_ids = []
    for index, name in enumerate(names):
        compact = re.sub(r"[^a-z0-9]+", "", name.lower())
        words = re.findall(r"[a-z0-9]+", name.lower())
        if (
            "card" in compact
            or "document" in compact
            or "identity" in compact
            or "idcard" in compact
            or "id" in words
        ):
            card_class_ids.append(index)

    # The model repository is an ID-card detector. A one-class model therefore
    # has an unambiguous foreground class even if its label is named "object".
    if not card_class_ids and len(names) == 1:
        card_class_ids = [0]
    if not card_class_ids:
        raise RuntimeError(
            "Could not identify an ID-card/document class in model labels: "
            + repr(names)
        )

    print("Detector:", REPO_ID, REVISION)
    print("Parameters:", parameter_count)
    print("Class labels:", names)
    print("ID-card class IDs:", card_class_ids)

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
        candidates = list(Path(weights_path).parent.rglob("*.tflite"))
        if not candidates and exported_path.exists():
            candidates = list(exported_path.rglob("*.tflite"))
        if not candidates:
            raise RuntimeError(f"TFLite export returned no model file: {exported}")
        exported_path = candidates[0]

    model_destination = APP_ASSETS / "id_card_yolo.tflite"
    shutil.copy2(exported_path, model_destination)
    metadata_destination = APP_ASSETS / "card_labels.json"
    metadata_destination.write_text(
        json.dumps(
            {"names": names, "card_class_ids": card_class_ids},
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )

    try:
        import tensorflow as tf

        interpreter = tf.lite.Interpreter(model_path=str(model_destination))
        interpreter.allocate_tensors()
        input_details = interpreter.get_input_details()
        output_details = interpreter.get_output_details()
        print("TFLite input:", input_details[0]["shape"], input_details[0]["dtype"])
        print("TFLite output:", output_details[0]["shape"], output_details[0]["dtype"])
        if list(input_details[0]["shape"]) != [1, INPUT_SIZE, INPUT_SIZE, 3]:
            raise RuntimeError("Unexpected TFLite input dimensions.")
        if input_details[0]["dtype"] != "float32":
            raise RuntimeError("Android detector expects float32 input.")
        if len(output_details[0]["shape"]) != 3:
            raise RuntimeError("Android detector expects a rank-3 YOLO output tensor.")
        if output_details[0]["dtype"] != "float32":
            raise RuntimeError("Android detector expects float32 output.")
    except ImportError as error:
        raise RuntimeError("TensorFlow is required to inspect the exported model.") from error

    print("Packaged TFLite detector:", model_destination, model_destination.stat().st_size, "bytes")
    print("Packaged detector metadata:", metadata_destination)


if __name__ == "__main__":
    main()
