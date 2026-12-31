#!/usr/bin/env python3
"""Export the pinned one-class mini ID-card YOLO detector to float32 TFLite."""
from __future__ import annotations
import hashlib
import json
import re
import urllib.request
from pathlib import Path
from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[1]
ASSETS = PROJECT / "app" / "src" / "main" / "assets" / "models"
REPO = "Sakshi-0613/ID_Card_Boundary_Detection"
COMMIT = "54580c8885a620526a75412748583068680b0e67"
URL = f"https://raw.githubusercontent.com/{REPO}/{COMMIT}/models/best.pt"
MAX_PARAMETERS = 5_000_000

def main() -> None:
    ASSETS.mkdir(parents=True, exist_ok=True)
    weights = ASSETS / "id_card_yolo_source.pt"
    if not weights.exists() or weights.stat().st_size < 500_000:
        urllib.request.urlretrieve(URL, weights)
    digest = hashlib.sha256(weights.read_bytes()).hexdigest()
    model = YOLO(str(weights))
    names = list(model.names.values()) if isinstance(model.names, dict) else list(model.names)
    parameters = sum(p.numel() for p in model.model.parameters())
    print("YOLO class names:", names, "parameters:", parameters, "sha256:", digest)
    if parameters > MAX_PARAMETERS:
        raise RuntimeError(f"Detector exceeds mini size limit: {parameters:,}")
    ids = [i for i, name in enumerate(names) if "card" in re.sub(r"[^a-z0-9]", "", str(name).lower())]
    if len(names) != 1 or ids != [0]:
        raise RuntimeError(f"Expected one ID-card class, got {names!r}")
    exported = Path(model.export(format="tflite", imgsz=640, int8=False, half=False,
                                 nms=False, batch=1, device="cpu"))
    destination = ASSETS / "id_card_yolo.tflite"
    if exported.resolve() != destination.resolve():
        exported.replace(destination)
    import numpy as np
    import tensorflow as tf
    interpreter = tf.lite.Interpreter(model_path=str(destination))
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]
    out = interpreter.get_output_details()[0]
    if list(inp["shape"]) != [1, 640, 640, 3] or np.dtype(inp["dtype"]) != np.dtype("float32"):
        raise RuntimeError("Unexpected YOLO input tensor.")
    if len(out["shape"]) != 3 or np.dtype(out["dtype"]) != np.dtype("float32"):
        raise RuntimeError("Unexpected YOLO output tensor.")
    shape = [int(x) for x in out["shape"]]
    if shape[1] != 5 and shape[2] != 5:
        raise RuntimeError(f"Expected one-class xywh+score output, got {shape}")
    (ASSETS / "card_labels.json").write_text(json.dumps({
        "names": names, "card_class_ids": ids, "source": f"{REPO}@{COMMIT}",
        "sha256": digest, "parameters": parameters, "input_size": 640
    }, indent=2), encoding="utf-8")
    print("TFLite model bytes:", destination.stat().st_size)

if __name__ == "__main__":
    main()
