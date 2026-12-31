#!/usr/bin/env python3
"""Export the pinned nano-size Aadhaar-card detector to float32 TFLite."""

from __future__ import annotations
import hashlib
import json
import re
import urllib.request
from pathlib import Path
from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[1]
ASSETS = PROJECT / "app" / "src" / "main" / "assets" / "models"
SOURCE_REPOSITORY = "Sakshi-0613/ID_Card_Boundary_Detection"
SOURCE_COMMIT = "54580c8885a620526a75412748583068680b0e67"
SOURCE_FILE = "models/best.pt"
WEIGHTS_URL = "https://raw.githubusercontent.com/" + SOURCE_REPOSITORY + "/" + SOURCE_COMMIT + "/" + SOURCE_FILE
INPUT_SIZE = 640
MAX_PARAMETERS = 5_000_000

def normalize_names(raw):
    if isinstance(raw, dict):
        return [str(raw[key]) for key in sorted(raw, key=lambda x: int(x))]
    return [str(value) for value in raw]

def main():
    ASSETS.mkdir(parents=True, exist_ok=True)
    checkpoint = ASSETS / "aadhaar_card_yolo.pt"
    if not checkpoint.exists() or checkpoint.stat().st_size < 500_000:
        print("Downloading pinned YOLO nano card detector:", WEIGHTS_URL)
        urllib.request.urlretrieve(WEIGHTS_URL, checkpoint)
    if checkpoint.stat().st_size < 500_000:
        raise RuntimeError("YOLO checkpoint download is incomplete.")

    digest = hashlib.sha256(checkpoint.read_bytes()).hexdigest()
    model = YOLO(str(checkpoint))
    names = normalize_names(model.names)
    parameters = sum(p.numel() for p in model.model.parameters())
    print("YOLO labels:", names)
    print("YOLO parameters:", parameters)
    print("YOLO SHA-256:", digest)
    if parameters > MAX_PARAMETERS:
        raise RuntimeError("Checkpoint exceeds the 5M-parameter nano limit.")
    card_ids = [i for i, name in enumerate(names) if "card" in re.sub(r"[^a-z0-9]", "", name.lower())]
    if len(names) != 1 or card_ids != [0]:
        raise RuntimeError("Expected one ID-card class at index 0; found " + repr(names))

    exported = Path(model.export(format="tflite", imgsz=INPUT_SIZE, int8=False, half=False, nms=False, batch=1, device="cpu"))
    destination = ASSETS / "aadhaar_card_yolo.tflite"
    if exported.resolve() != destination.resolve():
        exported.replace(destination)

    import numpy as np
    import tensorflow as tf
    interpreter = tf.lite.Interpreter(model_path=str(destination))
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]
    out = interpreter.get_output_details()[0]
    input_shape = [int(v) for v in inp["shape"]]
    output_shape = [int(v) for v in out["shape"]]
    if input_shape != [1, INPUT_SIZE, INPUT_SIZE, 3]:
        raise RuntimeError("Unexpected YOLO input: " + repr(input_shape))
    if np.dtype(inp["dtype"]) != np.dtype("float32") or np.dtype(out["dtype"]) != np.dtype("float32"):
        raise RuntimeError("YOLO TFLite input/output must remain float32.")
    if len(output_shape) != 3 or output_shape[0] != 1:
        raise RuntimeError("Unexpected YOLO output: " + repr(output_shape))
    if output_shape[1] != 4 + len(names) and output_shape[2] != 4 + len(names):
        raise RuntimeError("YOLO output channels do not match the class labels.")

    (ASSETS / "card_labels.json").write_text(json.dumps({
        "names": names, "card_class_ids": card_ids,
        "source_repository": SOURCE_REPOSITORY, "source_commit": SOURCE_COMMIT,
        "source_sha256": digest, "parameter_count": parameters, "input_size": INPUT_SIZE
    }, indent=2), encoding="utf-8")
    print("YOLO TFLite bytes:", destination.stat().st_size)

if __name__ == "__main__":
    main()
