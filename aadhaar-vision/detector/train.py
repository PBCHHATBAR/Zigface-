#!/usr/bin/env python3
"""Fine-tune a nano YOLO detector for Aadhaar side/field regions.

The dataset must be private, lawfully collected, consented and split by source.
No image or OCR value is printed or uploaded by this script.
"""
from __future__ import annotations

import argparse
from pathlib import Path

import yaml
from ultralytics import YOLO


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=Path(__file__).with_name("dataset.yaml"))
    parser.add_argument("--model", default="yolo11n.pt", help="Nano checkpoint or model YAML")
    parser.add_argument("--epochs", type=int, default=100)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--batch", type=int, default=16)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--device", default=None, help="0, cpu, or another Ultralytics device selector")
    parser.add_argument("--project", type=Path, default=Path("aadhaar-vision/runs/detect"))
    parser.add_argument("--name", default="aadhaar-yolo11n")
    parser.add_argument("--export-litert", action="store_true", help="Export calibrated INT8 LiteRT/TFLite after training")
    return parser.parse_args()


def validate_dataset(data_file: Path) -> dict:
    data_file = data_file.resolve()
    if not data_file.is_file():
        raise SystemExit(f"Dataset YAML not found: {data_file}")
    with data_file.open("r", encoding="utf-8") as handle:
        data = yaml.safe_load(handle)
    if not isinstance(data, dict) or not all(key in data for key in ("path", "train", "val", "names")):
        raise SystemExit("Dataset YAML must define path, train, val and names.")
    base = Path(data["path"])
    if not base.is_absolute():
        base = (data_file.parent / base).resolve()
    for split in ("train", "val"):
        split_path = Path(data[split])
        if not split_path.is_absolute():
            split_path = base / split_path
        if not split_path.exists():
            raise SystemExit(f"Missing {split} split directory: {split_path}")
    names = data["names"]
    if len(names) != 9:
        raise SystemExit("Expected exactly 9 classes; keep IDs aligned with dataset.yaml.")
    return data


def main() -> None:
    args = parse_args()
    data = validate_dataset(args.data)
    args.project.mkdir(parents=True, exist_ok=True)

    model = YOLO(args.model)
    train_kwargs = {
        "data": str(args.data.resolve()),
        "epochs": args.epochs,
        "imgsz": args.imgsz,
        "batch": args.batch,
        "workers": args.workers,
        "project": str(args.project),
        "name": args.name,
        "seed": 42,
        "deterministic": True,
        "cache": False,
        "plots": True,
        "patience": 20,
    }
    if args.device is not None:
        train_kwargs["device"] = args.device

    result = model.train(**train_kwargs)
    best = Path(result.save_dir) / "weights" / "best.pt"
    if not best.is_file():
        raise SystemExit(f"Training completed but best checkpoint is missing: {best}")

    trained = YOLO(str(best))
    test_dir = Path(data.get("test", ""))
    if not test_dir.is_absolute():
        root = Path(data["path"])
        if not root.is_absolute():
            root = (args.data.resolve().parent / root).resolve()
        test_dir = root / test_dir
    split = "test" if test_dir.exists() else "val"
    metrics = trained.val(data=str(args.data.resolve()), split=split, imgsz=args.imgsz)
    print(f"Best checkpoint: {best}")
    print(f"Evaluation split: {split}")
    print(f"mAP50-95: {metrics.box.map:.4f}; mAP50: {metrics.box.map50:.4f}")

    if args.export_litert:
        exported = trained.export(
            format="litert",
            imgsz=args.imgsz,
            batch=1,
            quantize=8,
            data=str(args.data.resolve()),
        )
        exported_path = Path(exported)
        if not exported_path.is_file() or exported_path.stat().st_size == 0:
            raise SystemExit("LiteRT export did not produce a non-empty model.")
        print(f"INT8 LiteRT/TFLite model: {exported_path} ({exported_path.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
