from __future__ import annotations

import base64
import io
import json
import math
import re
import shutil
import uuid
from pathlib import Path
from typing import Any, Sequence

from PIL import Image, ImageDraw, ImageFont


def clamp_box(box: Sequence[float], image_size: tuple[int, int]) -> list[float]:
    """Validate and clip an xyxy box to an image's pixel bounds."""
    if len(box) != 4:
        raise ValueError("Select one rectangular object region.")
    width, height = image_size
    if width <= 0 or height <= 0:
        raise ValueError("Image dimensions must be positive.")
    values = [float(v) for v in box]
    if not all(math.isfinite(v) for v in values):
        raise ValueError("Bounding box contains an invalid coordinate.")
    x1, y1, x2, y2 = values
    x1, x2 = sorted((max(0.0, min(float(width), x1)), max(0.0, min(float(width), x2))))
    y1, y2 = sorted((max(0.0, min(float(height), y1)), max(0.0, min(float(height), y2))))
    if x2 - x1 < 2 or y2 - y1 < 2:
        raise ValueError("The selected box is too small. Draw a larger box around the object.")
    return [round(x1, 2), round(y1, 2), round(x2, 2), round(y2, 2)]


def box_from_canvas(canvas_json: dict[str, Any] | None,
                    original_size: tuple[int, int],
                    canvas_size: tuple[int, int]) -> list[float] | None:
    """Convert the last rectangle drawn on a resized canvas to original-image xyxy."""
    if not isinstance(canvas_json, dict):
        return None
    objects = canvas_json.get("objects") or []
    rectangles = [item for item in objects if isinstance(item, dict) and item.get("type") == "rect"]
    if not rectangles:
        return None
    rect = rectangles[-1]
    try:
        left = float(rect.get("left", 0))
        top = float(rect.get("top", 0))
        width = float(rect.get("width", 0)) * abs(float(rect.get("scaleX", 1)))
        height = float(rect.get("height", 0)) * abs(float(rect.get("scaleY", 1)))
        sx = original_size[0] / canvas_size[0]
        sy = original_size[1] / canvas_size[1]
        return clamp_box([left * sx, top * sy, (left + width) * sx, (top + height) * sy], original_size)
    except (TypeError, ValueError, ZeroDivisionError):
        return None


def _safe_folder_name(value: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9_-]+", "_", value.strip()).strip("_")
    return slug[:48] or "object"


def save_object(registry_dir: str | Path, name: str, description: str,
                reference_image: Image.Image, bbox: Sequence[float],
                ai_spec: dict[str, Any] | None = None) -> dict[str, Any]:
    """Persist a reference image, verified box, label and optional AI visual specification."""
    clean_name = name.strip()
    if not clean_name:
        raise ValueError("Give the object a name before saving it.")
    image = reference_image.convert("RGB")
    box = clamp_box(bbox, image.size)
    root = Path(registry_dir)
    root.mkdir(parents=True, exist_ok=True)
    object_id = f"{_safe_folder_name(clean_name)}-{uuid.uuid4().hex[:8]}"
    folder = root / object_id
    folder.mkdir(parents=False, exist_ok=False)
    image_path = folder / "reference.png"
    image.save(image_path, format="PNG", optimize=True)
    entry: dict[str, Any] = {
        "id": object_id, "name": clean_name, "description": description.strip(),
        "bbox": box, "image_width": image.width, "image_height": image.height,
        "reference_image": "reference.png", "ai_spec": ai_spec or {},
        "format": "os-yolo-visual-prompt-v1",
    }
    (folder / "object.json").write_text(json.dumps(entry, indent=2, ensure_ascii=False) + "\n",
                                         encoding="utf-8")
    entry["folder"] = str(folder.resolve())
    entry["image_path"] = str(image_path.resolve())
    return entry


def load_registry(registry_dir: str | Path) -> list[dict[str, Any]]:
    root = Path(registry_dir)
    if not root.exists():
        return []
    entries: list[dict[str, Any]] = []
    for metadata_path in sorted(root.glob("*/object.json")):
        try:
            entry = json.loads(metadata_path.read_text(encoding="utf-8"))
            image_path = metadata_path.parent / entry.get("reference_image", "reference.png")
            if image_path.is_file():
                entry["folder"] = str(metadata_path.parent.resolve())
                entry["image_path"] = str(image_path.resolve())
                entries.append(entry)
        except (OSError, json.JSONDecodeError, TypeError):
            continue
    return entries


def delete_object(registry_dir: str | Path, object_id: str) -> bool:
    """Delete only a direct child of the configured registry."""
    root = Path(registry_dir).resolve()
    target = (root / object_id).resolve()
    if target.parent != root or not target.is_dir():
        return False
    shutil.rmtree(target)
    return True


def analyse_image_with_chatgpt(image: Image.Image, api_key: str,
                               model_name: str = "gpt-6.3-astra",
                               user_hint: str = "") -> dict[str, Any]:
    """Ask a vision-capable OpenAI model for a grounded, structured object description."""
    if not api_key.strip():
        raise ValueError("Enter an OpenAI API key in the sidebar, or fill in the label manually.")
    try:
        from openai import OpenAI
    except ImportError as exc:
        raise RuntimeError("Install the optional studio dependencies: pip install -e '.[studio]'") from exc

    preview = image.convert("RGB").copy()
    preview.thumbnail((1024, 1024))
    buffer = io.BytesIO()
    preview.save(buffer, format="JPEG", quality=86, optimize=True)
    image_data = base64.b64encode(buffer.getvalue()).decode("ascii")
    schema = {
        "type": "object", "additionalProperties": False,
        "properties": {
            "class_name": {"type": "string"},
            "short_label": {"type": "string"},
            "description": {"type": "string"},
            "visual_features": {"type": "array", "items": {"type": "string"}},
            "possible_confusions": {"type": "array", "items": {"type": "string"}},
            "search_prompt": {"type": "string"},
            "bbox_normalized": {
                "type": "object",
                "additionalProperties": False,
                "properties": {
                    "x1": {"type": "number"},
                    "y1": {"type": "number"},
                    "x2": {"type": "number"},
                    "y2": {"type": "number"},
                },
                "required": ["x1", "y1", "x2", "y2"],
            },
        },
        "required": ["class_name", "short_label", "description", "visual_features",
                     "possible_confusions", "search_prompt", "bbox_normalized"],
    }
    prompt = (
        "Inspect the uploaded reference image for an object the user wants to register in an object detector. "
        "Describe only visible, image-grounded characteristics. Do not invent hidden properties, brand, model, "
        "dimensions, or parts that cannot be seen. If the user hint is supplied, use it as context but do not "
        "state unsupported details as facts. Return a concise class_name, short_label, description, visible "
        "visual_features, possible_confusions (visually similar objects), and a search_prompt for a visual "
        "object detector. Also estimate a tight but complete object bounding box as normalized image coordinates "
        "x1, y1, x2, y2 between 0 and 1 (origin at top-left). The user will review this approximate box. "
        "The user hint is: " + (user_hint.strip() or "No additional hint.")
    )
    from openai import OpenAI
    client = OpenAI(api_key=api_key.strip())
    response = client.responses.create(
        model=model_name.strip() or "gpt-6.3-astra",
        input=[{"role": "user", "content": [
            {"type": "input_text", "text": prompt},
            {"type": "input_image", "image_url": f"data:image/jpeg;base64,{image_data}"},
        ]}],
        text={"format": {"type": "json_schema", "name": "object_visual_spec",
                         "strict": True, "schema": schema}},
    )
    output = getattr(response, "output_text", None)
    if not output:
        raise RuntimeError("The AI returned no structured description. Try again or enter the label manually.")
    try:
        data = json.loads(output)
    except json.JSONDecodeError as exc:
        raise RuntimeError("The AI response was not valid structured JSON. Please retry.") from exc
    for key in ("class_name", "short_label", "description", "search_prompt"):
        if not isinstance(data.get(key), str):
            raise RuntimeError(f"The AI response is missing the {key} field.")
    normalized = data.get("bbox_normalized")
    if isinstance(normalized, dict):
        try:
            coords = [float(normalized[key]) for key in ("x1", "y1", "x2", "y2")]
            if (all(math.isfinite(v) for v in coords)
                    and 0 <= coords[0] < coords[2] <= 1
                    and 0 <= coords[1] < coords[3] <= 1):
                data["bbox_normalized"] = dict(zip(("x1", "y1", "x2", "y2"), coords))
            else:
                data["bbox_normalized"] = None
        except (KeyError, TypeError, ValueError):
            data["bbox_normalized"] = None
    else:
        data["bbox_normalized"] = None
    return data


def run_visual_prompt_detection(model: Any, target_image: Image.Image,
                                 entries: Sequence[dict[str, Any]],
                                 confidence: float = 0.25, image_size: int = 640):
    """Run YOLOE with one saved visual reference and box per registered object."""
    if not entries:
        raise ValueError("Register at least one object before running detection.")
    import numpy as np
    boxes, class_ids, reference_images = [], [], []
    for class_id, entry in enumerate(entries):
        reference_path = Path(entry["image_path"])
        if not reference_path.is_file():
            raise FileNotFoundError(f"Reference image is missing for {entry.get('name', class_id)}.")
        box = clamp_box(entry["bbox"], (int(entry["image_width"]), int(entry["image_height"])))
        reference_images.append(str(reference_path))
        boxes.append(np.asarray([box], dtype=np.float32))
        class_ids.append(np.asarray([class_id], dtype=np.int32))
    results = model.predict(
        source=target_image.convert("RGB"),
        refer_image=reference_images,
        visual_prompts={"bboxes": boxes, "cls": class_ids},
        conf=float(confidence), imgsz=int(image_size), verbose=False,
    )
    if not results:
        raise RuntimeError("The visual detector returned no result.")
    return results[0]


def render_detections(result: Any, source_image: Image.Image,
                      entries: Sequence[dict[str, Any]]) -> Image.Image:
    """Draw detections with user-defined names instead of temporary object0 labels."""
    output = source_image.convert("RGB").copy()
    draw = ImageDraw.Draw(output)
    boxes = getattr(result, "boxes", None)
    if boxes is None or len(boxes) == 0:
        return output
    coords = boxes.xyxy.detach().cpu().tolist()
    classes = boxes.cls.detach().cpu().tolist()
    scores = boxes.conf.detach().cpu().tolist()
    try:
        font = ImageFont.truetype("DejaVuSans.ttf", 15)
    except OSError:
        font = ImageFont.load_default()
    for xyxy, raw_class, score in zip(coords, classes, scores):
        class_id = int(raw_class)
        label = entries[class_id]["name"] if 0 <= class_id < len(entries) else f"object{class_id}"
        x1, y1, x2, y2 = [int(round(value)) for value in xyxy]
        text = f"{label} {float(score):.2f}"
        draw.rectangle((x1, y1, x2, y2), outline=(0, 220, 120), width=max(2, output.width // 320))
        left, top, right, bottom = draw.textbbox((x1, max(0, y1 - 20)), text, font=font)
        draw.rectangle((left - 2, top - 2, right + 2, bottom + 2), fill=(0, 110, 65))
        draw.text((left, top), text, fill=(255, 255, 255), font=font)
    return output
