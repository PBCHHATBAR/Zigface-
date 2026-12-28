from __future__ import annotations

import argparse
import json
import random
import shutil
from pathlib import Path

from PIL import Image

from open_vocab_utils import data_yaml_text, normalize_prompts, xyxy_to_yolo

IMAGE_SUFFIXES = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


def parse_args():
    parser = argparse.ArgumentParser(
        description="Use a text-prompted YOLO-World teacher to create a reviewed YOLO-format dataset."
    )
    parser.add_argument("--images", required=True, help="Folder containing unlabelled source images.")
    parser.add_argument(
        "--prompt", action="append", required=True,
        help='One target class description. Repeat once per distinct target class.'
    )
    parser.add_argument("--out", required=True, help="Output folder; dataset is written to OUT/dataset.")
    parser.add_argument("--model", default="yolov8s-worldv2.pt")
    parser.add_argument("--confidence", type=float, default=0.35)
    parser.add_argument("--iou", type=float, default=0.50)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--val-fraction", type=float, default=0.20)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--max-images", type=int, default=0, help="Optional limit; 0 means all images.")
    parser.add_argument("--device", default=None)
    parser.add_argument("--overwrite", action="store_true", help="Replace OUT/dataset if it already exists.")
    return parser.parse_args()


def main():
    args = parse_args()
    prompts = normalize_prompts(args.prompt)
    source_dir = Path(args.images).resolve()
    output_dir = Path(args.out).resolve()
    dataset_dir = output_dir / "dataset"

    if not source_dir.is_dir():
        raise FileNotFoundError(f"Image folder not found: {source_dir}")
    if not 0.05 <= args.val_fraction <= 0.5:
        raise ValueError("--val-fraction must be between 0.05 and 0.5.")
    if not 0.0 < args.confidence < 1.0 or not 0.0 < args.iou < 1.0:
        raise ValueError("--confidence and --iou must be between 0 and 1.")
    if dataset_dir.exists():
        if not args.overwrite:
            raise FileExistsError(f"{dataset_dir} already exists; use --overwrite to replace it.")
        shutil.rmtree(dataset_dir)

    images = sorted(
        path for path in source_dir.rglob("*")
        if path.is_file() and path.suffix.lower() in IMAGE_SUFFIXES
        and not path.resolve().is_relative_to(output_dir)
    )
    if args.max_images > 0:
        images = images[:args.max_images]
    if len(images) < 2:
        raise RuntimeError("At least two input images are required to create train and validation splits.")

    try:
        from ultralytics import YOLOWorld
    except ImportError as exc:
        raise SystemExit("Install the optional dependency with: pip install -e '.[open-vocab]'") from exc

    rng = random.Random(args.seed)
    shuffled = list(images)
    rng.shuffle(shuffled)
    val_count = max(1, min(len(shuffled) - 1, round(len(shuffled) * args.val_fraction)))
    validation = {path.resolve() for path in shuffled[:val_count]}

    for split in ("train", "val"):
        (dataset_dir / "images" / split).mkdir(parents=True, exist_ok=True)
        (dataset_dir / "labels" / split).mkdir(parents=True, exist_ok=True)

    model = YOLOWorld(args.model)
    model.set_classes(prompts)
    predict_args = {
        "conf": args.confidence,
        "iou": args.iou,
        "imgsz": args.imgsz,
        "verbose": False,
    }
    if args.device is not None:
        predict_args["device"] = args.device

    total_boxes = 0
    per_class = [0 for _ in prompts]
    for index, source in enumerate(images):
        split = "val" if source.resolve() in validation else "train"
        filename = f"{index:08d}{source.suffix.lower()}"
        destination_image = dataset_dir / "images" / split / filename
        destination_label = dataset_dir / "labels" / split / f"{Path(filename).stem}.txt"
        shutil.copy2(source, destination_image)

        with Image.open(source) as image:
            image_width, image_height = image.size
        results = model.predict(source=str(source), **predict_args)
        if not results:
            rows = []
        else:
            boxes = results[0].boxes
            rows = []
            if boxes is not None and len(boxes):
                coordinates = boxes.xyxy.detach().cpu().tolist()
                class_ids = boxes.cls.detach().cpu().tolist()
                for box, raw_class_id in zip(coordinates, class_ids):
                    class_id = int(raw_class_id)
                    if not 0 <= class_id < len(prompts):
                        continue
                    row = xyxy_to_yolo(box, image_width, image_height, class_id)
                    if row is not None:
                        rows.append(row)
                        per_class[class_id] += 1
                        total_boxes += 1
        destination_label.write_text(
            ("\n".join(rows) + "\n") if rows else "",
            encoding="utf-8",
        )
        if (index + 1) % 25 == 0 or index + 1 == len(images):
            print(f"Pseudo-labelled {index + 1}/{len(images)} images; boxes={total_boxes}")

    yaml_path = dataset_dir / "data.yaml"
    yaml_path.write_text(data_yaml_text(dataset_dir, prompts), encoding="utf-8")
    manifest = {
        "format": "os-yolo-open-vocabulary-pseudo-labels-v1",
        "teacher_model": args.model,
        "prompts": prompts,
        "confidence_threshold": args.confidence,
        "iou_threshold": args.iou,
        "image_size": args.imgsz,
        "seed": args.seed,
        "images": len(images),
        "validation_images": val_count,
        "boxes_total": total_boxes,
        "boxes_per_class": dict(zip(prompts, per_class)),
        "review_required": True,
    }
    (dataset_dir / "prompt_manifest.json").write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )

    print(f"Dataset: {dataset_dir}")
    print(f"Dataset YAML: {yaml_path}")
    print(f"Pseudo-label boxes: {total_boxes}")
    if total_boxes == 0:
        print("WARNING: no objects passed the confidence threshold; check prompts and images.")
    print("IMPORTANT: review/correct labels before fine-tuning; pseudo-labels can contain false positives.")


if __name__ == "__main__":
    main()
