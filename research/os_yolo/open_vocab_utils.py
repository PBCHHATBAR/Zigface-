from __future__ import annotations

import json
import math
import re
from pathlib import Path
from typing import Iterable, Sequence


def normalize_prompts(prompts: Iterable[str], max_classes: int = 80) -> list[str]:
    """Normalize one natural-language detector prompt per target class."""
    result: list[str] = []
    seen: set[str] = set()
    for raw in prompts:
        prompt = re.sub(r"\s+", " ", str(raw)).strip()
        if not prompt:
            continue
        if len(prompt) > 240:
            raise ValueError("Each detector prompt must be 240 characters or fewer.")
        key = prompt.casefold()
        if key not in seen:
            result.append(prompt)
            seen.add(key)
    if not result:
        raise ValueError("Provide at least one non-empty --prompt.")
    if len(result) > max_classes:
        raise ValueError(f"At most {max_classes} prompts are supported in one run.")
    return result


def xyxy_to_yolo(box: Sequence[float], image_width: int, image_height: int,
                 class_id: int) -> str | None:
    """Convert pixel xyxy coordinates to a clipped normalized YOLO label row."""
    if image_width <= 0 or image_height <= 0:
        raise ValueError("Image dimensions must be positive.")
    if class_id < 0:
        raise ValueError("class_id must be non-negative.")
    if len(box) != 4:
        raise ValueError("A box must contain x1, y1, x2, y2.")
    values = [float(value) for value in box]
    if not all(math.isfinite(value) for value in values):
        return None
    x1, y1, x2, y2 = values
    x1 = min(max(x1, 0.0), float(image_width))
    x2 = min(max(x2, 0.0), float(image_width))
    y1 = min(max(y1, 0.0), float(image_height))
    y2 = min(max(y2, 0.0), float(image_height))
    if x2 <= x1 or y2 <= y1:
        return None
    cx = ((x1 + x2) / 2.0) / image_width
    cy = ((y1 + y2) / 2.0) / image_height
    width = (x2 - x1) / image_width
    height = (y2 - y1) / image_height
    return f"{class_id} {cx:.6f} {cy:.6f} {width:.6f} {height:.6f}"


def data_yaml_text(dataset_root: str | Path, classes: Sequence[str]) -> str:
    """Return a valid Ultralytics dataset YAML using JSON-compatible YAML scalars."""
    root = str(Path(dataset_root).resolve())
    names = json.dumps(list(classes), ensure_ascii=False)
    return (
        f"path: {json.dumps(root, ensure_ascii=False)}\n"
        "train: images/train\n"
        "val: images/val\n"
        f"names: {names}\n"
    )
