from __future__ import annotations

import argparse
from pathlib import Path

from open_vocab_utils import normalize_prompts


def parse_args():
    parser = argparse.ArgumentParser(
        description="Zero-shot open-vocabulary detection with natural-language prompts."
    )
    parser.add_argument("--image", required=True, help="Input image path.")
    parser.add_argument(
        "--prompt", action="append", required=True,
        help='Target description. Repeat for multiple classes, e.g. --prompt "person wearing a helmet".'
    )
    parser.add_argument("--model", default="yolov8s-worldv2.pt",
                        help="Pretrained YOLO-World v2 weights (downloaded automatically if absent).")
    parser.add_argument("--out", default="prompt_detection.jpg")
    parser.add_argument("--confidence", type=float, default=0.25)
    parser.add_argument("--iou", type=float, default=0.50)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--device", default=None, help='Optional device such as "cpu", "0", or "0,1".')
    return parser.parse_args()


def main():
    args = parse_args()
    prompts = normalize_prompts(args.prompt)
    image_path = Path(args.image)
    if not image_path.is_file():
        raise FileNotFoundError(f"Input image not found: {image_path}")
    if not 0.0 < args.confidence < 1.0 or not 0.0 < args.iou < 1.0:
        raise ValueError("--confidence and --iou must be between 0 and 1.")
    if args.imgsz < 32:
        raise ValueError("--imgsz must be at least 32.")

    try:
        from ultralytics import YOLOWorld
    except ImportError as exc:
        raise SystemExit("Install the optional dependency with: pip install -e '.[open-vocab]'") from exc

    model = YOLOWorld(args.model)
    model.set_classes(prompts)
    predict_args = {
        "source": str(image_path),
        "conf": args.confidence,
        "iou": args.iou,
        "imgsz": args.imgsz,
        "verbose": False,
    }
    if args.device is not None:
        predict_args["device"] = args.device
    results = model.predict(**predict_args)
    if not results:
        raise RuntimeError("The detector returned no image result.")
    result = results[0]

    output_path = Path(args.out)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    result.save(filename=str(output_path))

    boxes = result.boxes
    count = 0 if boxes is None else len(boxes)
    print(f"Saved {count} detection(s) to {output_path}")
    if boxes is not None:
        xyxy = boxes.xyxy.detach().cpu().tolist()
        conf = boxes.conf.detach().cpu().tolist()
        cls = boxes.cls.detach().cpu().tolist()
        for coords, score, class_index in zip(xyxy, conf, cls):
            label = prompts[int(class_index)] if 0 <= int(class_index) < len(prompts) else str(int(class_index))
            print(f"{label}\tconfidence={score:.3f}\tbox={[round(v, 1) for v in coords]}")


if __name__ == "__main__":
    main()
