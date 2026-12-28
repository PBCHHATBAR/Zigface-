from __future__ import annotations

import json
from pathlib import Path

import torch
import torch.nn.functional as F

MEMORY_FORMAT = "os-yolo-memory-v2"
DEFAULT_MAX_EXEMPLARS = 12


def empty_memory():
    return {"format": MEMORY_FORMAT, "classes": {}}


def _as_three_scale(value):
    tensor = torch.as_tensor(value, dtype=torch.float32)
    if tensor.ndim == 1:
        tensor = tensor.unsqueeze(0).repeat(3, 1)
    if tensor.ndim != 2 or tensor.shape[0] != 3:
        raise ValueError("Each exemplar must contain 3 scale vectors, or one legacy vector")
    return F.normalize(tensor, dim=-1, eps=1e-6)


def get_exemplars(class_entry):
    """Return [K,3,D] descriptors, upgrading legacy v1 entries in memory."""
    if "exemplars" in class_entry:
        values = class_entry["exemplars"]
        if not values:
            raise ValueError("Class entry has an empty exemplar list")
        tensor = torch.stack([_as_three_scale(value) for value in values])
    elif "prototype" in class_entry:
        tensor = _as_three_scale(class_entry["prototype"]).unsqueeze(0)
    else:
        raise ValueError("Class entry must contain 'exemplars' or legacy 'prototype'")
    return F.normalize(tensor, dim=-1, eps=1e-6)


def add_exemplar(memory, class_name: str, scale_vectors, max_exemplars: int = DEFAULT_MAX_EXEMPLARS):
    if not class_name or not class_name.strip():
        raise ValueError("class_name must not be empty")
    if max_exemplars < 1:
        raise ValueError("max_exemplars must be at least one")
    memory.setdefault("classes", {})
    old = memory["classes"].get(class_name)
    exemplars = []
    count = 0
    if old:
        count = int(old.get("count", 0))
        try:
            exemplars = get_exemplars(old).tolist()
        except ValueError:
            exemplars = []
    new = _as_three_scale(scale_vectors)
    exemplars.append(new.tolist())
    memory["classes"][class_name] = {"exemplars": exemplars[-max_exemplars:], "count": count + 1}
    memory["format"] = MEMORY_FORMAT
    return memory


def load_memory(path: str | Path):
    path = Path(path)
    if not path.exists():
        return empty_memory()
    value = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(value, dict) or not isinstance(value.get("classes", {}), dict):
        raise ValueError(f"Invalid prototype memory file: {path}")
    value.setdefault("format", "os-yolo-memory-v1")
    return value


def save_memory(memory, path: str | Path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(memory, indent=2), encoding="utf-8")
