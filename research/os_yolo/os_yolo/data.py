import random
from pathlib import Path

import torch
from PIL import Image
from torch.utils.data import Dataset
from torchvision import transforms


class YoloEpisodeDataset(Dataset):
    """Samples a labelled support crop and a different query image of that class."""

    def __init__(self, image_dir, label_dir, image_size=320, episodes_per_epoch=4000):
        self.image_dir = Path(image_dir)
        self.label_dir = Path(label_dir)
        self.image_size = image_size
        self.episodes_per_epoch = episodes_per_epoch
        if not self.image_dir.is_dir() or not self.label_dir.is_dir():
            raise FileNotFoundError("Image and label directories must both exist.")
        self.images = sorted(p for p in self.image_dir.rglob("*") if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".bmp", ".webp"})
        self.targets = {}
        self.class_images = {}
        for image in self.images:
            rel = image.relative_to(self.image_dir).with_suffix(".txt")
            label_file = self.label_dir / rel
            rows = []
            if label_file.exists():
                for line_number, line in enumerate(label_file.read_text(encoding="utf-8").splitlines(), 1):
                    parts = line.split()
                    if not parts:
                        continue
                    if len(parts) != 5:
                        raise ValueError(f"{label_file}:{line_number}: expected class cx cy w h")
                    cls, cx, cy, bw, bh = int(parts[0]), *map(float, parts[1:])
                    if cls < 0 or min(cx, cy, bw, bh) < 0 or max(cx, cy, bw, bh) > 1 or min(bw, bh) <= 0:
                        raise ValueError(f"{label_file}:{line_number}: invalid normalized box")
                    rows.append((cls, cx, cy, bw, bh))
            self.targets[image] = rows
            for cls in {r[0] for r in rows}:
                self.class_images.setdefault(cls, []).append(image)
        self.classes = [c for c, paths in self.class_images.items() if len(set(paths)) >= 2]
        if not self.classes:
            raise RuntimeError("Every usable episodic class must appear in at least two different images.")
        self.transform = transforms.Compose([transforms.Resize((image_size, image_size)), transforms.ToTensor()])

    def __len__(self):
        return self.episodes_per_epoch

    def __getitem__(self, _):
        cls = random.choice(self.classes)
        support_path, query_path = random.sample(list(set(self.class_images[cls])), 2)
        support = Image.open(support_path).convert("RGB")
        query = Image.open(query_path).convert("RGB")
        row = random.choice([r for r in self.targets[support_path] if r[0] == cls])
        _, cx, cy, bw, bh = row
        iw, ih = support.size
        x1, y1 = max(0, int((cx - bw / 2) * iw)), max(0, int((cy - bh / 2) * ih))
        x2, y2 = min(iw, int((cx + bw / 2) * iw)), min(ih, int((cy + bh / 2) * ih))
        if x2 <= x1 or y2 <= y1:
            raise RuntimeError("Encountered a degenerate support box.")
        pad_x, pad_y = int((x2 - x1) * 0.12), int((y2 - y1) * 0.12)
        crop = support.crop((max(0, x1-pad_x), max(0, y1-pad_y), min(iw, x2+pad_x), min(ih, y2+pad_y)))
        rows = self.targets[query_path]
        target = torch.tensor(rows, dtype=torch.float32) if rows else torch.zeros((0, 5), dtype=torch.float32)
        return {"support": self.transform(crop), "query": self.transform(query), "targets": target, "episode_class": cls}


def collate_episodes(batch):
    return {
        "support": torch.stack([x["support"] for x in batch]),
        "query": torch.stack([x["query"] for x in batch]),
        "targets": [x["targets"] for x in batch],
        "episode_class": torch.tensor([x["episode_class"] for x in batch], dtype=torch.long),
    }
