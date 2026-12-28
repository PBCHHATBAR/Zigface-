from __future__ import annotations

import random
from pathlib import Path

import torch
from PIL import Image, ImageEnhance
from torch.utils.data import Dataset
from torchvision import transforms


class YoloEpisodeDataset(Dataset):
    """N-way one-shot episodes from a standard YOLO-format detection split."""

    def __init__(self, image_dir, label_dir, image_size=320, episodes_per_epoch=4000,
                 n_way=3, horizontal_flip=True, color_jitter=0.15):
        self.image_dir = Path(image_dir)
        self.label_dir = Path(label_dir)
        self.image_size = int(image_size)
        self.episodes_per_epoch = int(episodes_per_epoch)
        self.n_way = int(n_way)
        self.horizontal_flip = bool(horizontal_flip)
        self.color_jitter = float(color_jitter)
        if self.n_way < 2:
            raise ValueError("n_way must be at least 2 for meaningful N-way classification")
        if not self.image_dir.is_dir() or not self.label_dir.is_dir():
            raise FileNotFoundError("Image and label directories must both exist.")
        self.images = sorted(p for p in self.image_dir.rglob("*") if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".bmp", ".webp"})
        if not self.images:
            raise RuntimeError(f"No images found in {self.image_dir}")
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
                    cls = int(parts[0])
                    cx, cy, bw, bh = map(float, parts[1:])
                    if cls < 0 or not (0 <= cx <= 1 and 0 <= cy <= 1 and 0 < bw <= 1 and 0 < bh <= 1):
                        raise ValueError(f"{label_file}:{line_number}: invalid normalized YOLO box")
                    rows.append((cls, cx, cy, bw, bh))
            self.targets[image] = rows
            for cls in {row[0] for row in rows}:
                self.class_images.setdefault(cls, []).append(image)
        self.classes = [cls for cls, paths in self.class_images.items() if len(set(paths)) >= 2]
        if len(self.classes) < self.n_way:
            raise RuntimeError(f"N-way training needs at least {self.n_way} eligible classes; found {len(self.classes)}")
        self.to_tensor = transforms.Compose([transforms.Resize((self.image_size, self.image_size)), transforms.ToTensor()])

    def __len__(self):
        return self.episodes_per_epoch

    @staticmethod
    def _crop_support(image, row):
        _, cx, cy, bw, bh = row
        iw, ih = image.size
        x1 = max(0, int((cx - bw / 2) * iw))
        y1 = max(0, int((cy - bh / 2) * ih))
        x2 = min(iw, max(x1 + 1, int((cx + bw / 2) * iw)))
        y2 = min(ih, max(y1 + 1, int((cy + bh / 2) * ih)))
        pad_x, pad_y = int((x2 - x1) * 0.12), int((y2 - y1) * 0.12)
        return image.crop((max(0, x1-pad_x), max(0, y1-pad_y), min(iw, x2+pad_x), min(ih, y2+pad_y)))

    def _augment(self, image):
        if self.color_jitter > 0:
            amount = self.color_jitter
            image = ImageEnhance.Brightness(image).enhance(random.uniform(1-amount, 1+amount))
            image = ImageEnhance.Contrast(image).enhance(random.uniform(1-amount, 1+amount))
            image = ImageEnhance.Color(image).enhance(random.uniform(1-amount, 1+amount))
        return image

    def __getitem__(self, _):
        selected = random.sample(self.classes, self.n_way)
        supports, queries, all_targets = [], [], []
        for cls in selected:
            candidates = list(set(self.class_images[cls]))
            support_path, query_path = random.sample(candidates, 2)
            support_image = Image.open(support_path).convert("RGB")
            query_image = Image.open(query_path).convert("RGB")
            support_row = random.choice([row for row in self.targets[support_path] if row[0] == cls])
            support_crop = self._augment(self._crop_support(support_image, support_row))
            if random.random() < 0.5:
                support_crop = support_crop.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
            supports.append(self.to_tensor(support_crop))

            query_image = self._augment(query_image)
            query_rows = list(self.targets[query_path])
            if self.horizontal_flip and random.random() < 0.5:
                query_image = query_image.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
                query_rows = [(c, 1.0-cx, cy, bw, bh) for c, cx, cy, bw, bh in query_rows]
            queries.append(self.to_tensor(query_image))
            target = torch.tensor(query_rows, dtype=torch.float32) if query_rows else torch.zeros((0, 5), dtype=torch.float32)
            all_targets.append(target)

        return {
            "support": torch.stack(supports),
            "query": torch.stack(queries),
            "targets": all_targets,
            "episode_classes": torch.tensor(selected, dtype=torch.long),
        }


def collate_episodes(batch):
    return {
        "support": torch.stack([item["support"] for item in batch]),
        "query": torch.stack([item["query"] for item in batch]),
        "targets": [item["targets"] for item in batch],
        "episode_classes": torch.stack([item["episode_classes"] for item in batch]),
    }
