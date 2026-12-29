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
    parser.add_argument("--model", default="yolo11n.pt", help="Nano checkpoint or compatible model YAML")
    parser.add_argument("--epochs", type=int, default=100)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--batch", type=int, default=16)
    parser.add_argument("--freeze", type=int, default=10, help="Freeze the first N layers for transfer learning; use 0 to unfreeze all")
    parser.add_argument("--patience", type=int, default=20, help="Early-stopping patience")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--device", default=None, help="0, cpu, or another Ultralytics device selector")
    parser.add_argument("--project", type=Path, default=Path("aadhaar-vision/runs/detect"))
    parser.add_argument("--name", default="aadhaar-yolo11n")
    parser.add_argument("--export-litert", action="store_true", help="Export calibrated INT8 LiteRT/TFLite after training")
    return parser.parse_args()


def resolve_dataset(data_file: Path, resolved_file: Path) -> tuple[dict, Path]:
    data_file = data_file.resolve(strict=True)
    with data_file.open("r", encoding="utf-8") as handle:
        data = yaml.safe_load(handle)

    if not isinstance(data, dict) or not all(key in data for key in ("path", "train", "val", "names")):
        raise SystemExit("Dataset YAML must define path, train, val and names.")
    if not isinstance(data["names"], (dict, list)) or len(data["names"]) != 9:
        raise SystemExit("Expected exactly 9 detector classes; keep IDs aligned with dataset.yaml.")

    base = Path(data["path"])
    if not base.is_absolute():
        base = (data_file.parent / base).resolve()
    else:
        base = base.resolve()

    resolved = dict(data)
    resolved["path"] = str(base)
    for split in ("train", "val", "test"):
        configured = data.get(split)
        if not configured:
            if split in ("train", "val"):
                raise SystemExit(f"Dataset YAML is missing required {split} split.")
            resolved.pop(split, None)
            continue

        split_path = Path(configured)
        if not split_path.is_absolute():
            split_path = base / split_path
        split_path = split_path.resolve()
        if not split_path.is_dir():
            if split == "test":
                resolved.pop("test", None)
                continue
            raise SystemExit(f"Missing {split} split directory: {split_path}")
        resolved[split] = str(split_path)

    resolved_file.parent.mkdir(parents=True, exist_ok=True)
    resolved_file.write_text(yaml.safe_dump(resolved, sort_keys=False), encoding="utf-8")
    return resolved, resolved_file


def main() -> None:
    args = parse_args()
    args.project.mkdir(parents=True, exist_ok=True)
    resolved_data, resolved_yaml = resolve_dataset(
        args.data,
        args.project / f"{args.name}-resolved-dataset.yaml",
    )

    model = YOLO(args.model)
    train_kwargs = {
        "data": str(resolved_yaml),
        "epochs": args.epochs,
        "imgsz": args.imgsz,
        "batch": args.batch,
        "freeze": args.freeze,
        "workers": args.workers,
        "project": str(args.project.resolve()),
        "name": args.name,
        "seed": 42,
        "deterministic": True,
        "cache": False,
        "plots": True,
        "patience": args.patience,
    }
    if args.device is not None:
        train_kwargs["device"] = args.device

    result = model.train(**train_kwargs)
    best = Path(result.save_dir) / "weights" / "best.pt"
    if not best.is_file():
        raise SystemExit(f"Training completed but best checkpoint is missing: {best}")

    trained = YOLO(str(best))
    evaluation_split = "test" if resolved_data.get("test") else "val"
    metrics = trained.val(data=str(resolved_yaml), split=evaluation_split, imgsz=args.imgsz)
    print(f"Best checkpoint: {best}")
    print(f"Evaluation split: {evaluation_split}")
    print(f"mAP50-95: {metrics.box.map:.4f}; mAP50: {metrics.box.map50:.4f}")

    if args.export_litert:
        exported = trained.export(
            format="litert",
            imgsz=args.imgsz,
            batch=1,
            quantize=8,
            data=str(resolved_yaml),
        )
        exported_path = Path(exported)
        if not exported_path.is_file() or exported_path.stat().st_size == 0:
            raise SystemExit("LiteRT export did not produce a non-empty model.")
        print(f"INT8 LiteRT/TFLite model: {exported_path} ({exported_path.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
