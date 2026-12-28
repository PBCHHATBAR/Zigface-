from __future__ import annotations

import argparse
from pathlib import Path


def parse_args():
    parser = argparse.ArgumentParser(
        description="Fine-tune a pretrained open-vocabulary YOLO-World model on a reviewed prompt-labelled dataset."
    )
    parser.add_argument("--data", required=True, help="data.yaml produced by prompt_autolabel.py.")
    parser.add_argument("--model", default="yolov8s-worldv2.pt")
    parser.add_argument("--epochs", type=int, default=50)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--batch", type=int, default=8)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--project", default="runs/prompt_finetune")
    parser.add_argument("--name", default="prompt_model")
    parser.add_argument("--device", default=None)
    parser.add_argument("--patience", type=int, default=20)
    return parser.parse_args()


def _ordered_names(names):
    if isinstance(names, list):
        return [str(item) for item in names]
    if isinstance(names, dict):
        return [str(names[index] if index in names else names[str(index)])
                for index in range(len(names))]
    raise ValueError("data.yaml must contain a list or integer-keyed mapping named 'names'.")


def main():
    args = parse_args()
    data_path = Path(args.data).resolve()
    if not data_path.is_file():
        raise FileNotFoundError(f"Dataset YAML not found: {data_path}")
    if args.epochs < 1 or args.imgsz < 32 or args.batch < 1 or args.workers < 0:
        raise ValueError("epochs, batch and image size must be positive; workers cannot be negative.")

    try:
        import yaml
        from ultralytics import YOLOWorld
    except ImportError as exc:
        raise SystemExit("Install the optional dependency with: pip install -e '.[open-vocab]'") from exc

    config = yaml.safe_load(data_path.read_text(encoding="utf-8"))
    if not isinstance(config, dict):
        raise ValueError("Invalid dataset YAML.")
    classes = _ordered_names(config.get("names"))
    if not classes:
        raise ValueError("Dataset must contain at least one class.")
    if config.get("train") is None or config.get("val") is None:
        raise ValueError("Dataset YAML must define both train and val splits.")

    model = YOLOWorld(args.model)
    model.set_classes(classes)
    train_args = {
        "data": str(data_path),
        "epochs": args.epochs,
        "imgsz": args.imgsz,
        "batch": args.batch,
        "workers": args.workers,
        "project": args.project,
        "name": args.name,
        "patience": args.patience,
        "exist_ok": True,
    }
    if args.device is not None:
        train_args["device"] = args.device
    model.train(**train_args)

    save_dir = Path(args.project) / args.name
    print(f"Fine-tuning finished. Checkpoint directory: {save_dir / 'weights'}")
    print("Validate the fine-tuned weights on a separate, manually labelled test set before deployment.")


if __name__ == "__main__":
    main()
