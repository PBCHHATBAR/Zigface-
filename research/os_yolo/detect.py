from __future__ import annotations

import argparse

import torch
import torch.nn.functional as F
from PIL import Image, ImageDraw
from torchvision import transforms

from os_yolo.memory import get_exemplars, load_memory
from os_yolo.model import OSYolo, OSYoloConfig


def nms(boxes: torch.Tensor, scores: torch.Tensor, iou_threshold: float) -> torch.Tensor:
    if boxes.numel() == 0:
        return torch.empty((0,), dtype=torch.long, device=boxes.device)
    x1, y1, x2, y2 = boxes.unbind(1)
    areas = (x2 - x1).clamp(min=0) * (y2 - y1).clamp(min=0)
    order = scores.argsort(descending=True)
    keep = []
    while order.numel() > 0:
        current = order[0]
        keep.append(current)
        if order.numel() == 1:
            break
        rest = order[1:]
        xx1, yy1 = torch.maximum(x1[current], x1[rest]), torch.maximum(y1[current], y1[rest])
        xx2, yy2 = torch.minimum(x2[current], x2[rest]), torch.minimum(y2[current], y2[rest])
        inter = (xx2 - xx1).clamp(min=0) * (yy2 - yy1).clamp(min=0)
        iou = inter / (areas[current] + areas[rest] - inter + 1e-6)
        order = rest[iou <= iou_threshold]
    return torch.stack(keep) if keep else torch.empty((0,), dtype=torch.long, device=boxes.device)


def _load_model(weights, device, fallback_image_size):
    checkpoint = torch.load(weights, map_location=device, weights_only=False)
    config = OSYoloConfig(**checkpoint.get("config", {"image_size": fallback_image_size}))
    model = OSYolo(config).to(device)
    model.load_state_dict(checkpoint["model"])
    return model.eval(), config


def main():
    p = argparse.ArgumentParser(description="Detect using class-agnostic heads and multi-view prototype memory")
    p.add_argument("--weights", required=True)
    p.add_argument("--memory", required=True)
    p.add_argument("--image", required=True)
    p.add_argument("--out", default="prediction.jpg")
    p.add_argument("--object-threshold", type=float, default=0.25)
    p.add_argument("--similarity-threshold", type=float, default=0.45)
    p.add_argument("--iou-threshold", type=float, default=0.50)
    p.add_argument("--top-k", type=int, default=300)
    p.add_argument("--image-size", type=int, default=320)
    p.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    args = p.parse_args()
    device = torch.device(args.device)

    model, config = _load_model(args.weights, device, args.image_size)
    memory = load_memory(args.memory)
    names = list(memory.get("classes", {}))
    if not names:
        raise RuntimeError("Prototype memory is empty; register at least one class first.")
    prototypes = {name: get_exemplars(memory["classes"][name]).to(device) for name in names}

    image = Image.open(args.image).convert("RGB")
    tensor = transforms.Compose([transforms.Resize((config.image_size, config.image_size)),
                                 transforms.ToTensor()])(image).unsqueeze(0).to(device)
    all_boxes, all_scores, all_labels = [], [], []
    unknown_id = len(names)

    with torch.inference_mode():
        for level, (obj, box, emb) in enumerate(model(tensor)):
            _, _, height, width = obj.shape
            probs = obj[0, 0].sigmoid().flatten()
            values, indices = torch.topk(probs, min(args.top_k, probs.numel()))
            valid = values >= args.object_threshold
            values, indices = values[valid], indices[valid]
            if indices.numel() == 0:
                continue

            iy, ix = torch.div(indices, width, rounding_mode="floor"), indices.remainder(width)
            raw = box[0, :, iy, ix].transpose(0, 1)
            cx = (ix.to(raw.dtype) + raw[:, 0].sigmoid()) / width
            cy = (iy.to(raw.dtype) + raw[:, 1].sigmoid()) / height
            bw = raw[:, 2].clamp(-8, 8).exp() / width
            bh = raw[:, 3].clamp(-8, 8).exp() / height
            x1 = ((cx - bw / 2) * image.width).clamp(0, image.width)
            y1 = ((cy - bh / 2) * image.height).clamp(0, image.height)
            x2 = ((cx + bw / 2) * image.width).clamp(0, image.width)
            y2 = ((cy + bh / 2) * image.height).clamp(0, image.height)
            valid_box = (x2 > x1) & (y2 > y1)
            if not valid_box.any():
                continue

            query_vectors = F.normalize(emb[0, :, iy, ix].transpose(0, 1), dim=1, eps=1e-6)
            class_scores = []
            for name in names:
                class_prototypes = prototypes[name][:, level, :]
                similarities = query_vectors @ class_prototypes.transpose(0, 1)
                class_scores.append(similarities.max(dim=1).values)
            scores_by_class = torch.stack(class_scores, dim=1)
            best_similarity, best_class = scores_by_class.max(dim=1)
            is_known = best_similarity >= args.similarity_threshold
            label_ids = torch.where(is_known, best_class, torch.full_like(best_class, unknown_id))
            combined_scores = values * torch.where(is_known, best_similarity.clamp(min=0),
                                                    torch.full_like(best_similarity, 0.5))

            boxes = torch.stack((x1, y1, x2, y2), dim=1)[valid_box]
            all_boxes.append(boxes)
            all_scores.append(combined_scores[valid_box])
            all_labels.append(label_ids[valid_box])

    image_draw = ImageDraw.Draw(image)
    if all_boxes:
        boxes = torch.cat(all_boxes)
        scores = torch.cat(all_scores)
        label_ids = torch.cat(all_labels)
        keep_chunks = []
        for label_id in label_ids.unique():
            idx = torch.where(label_ids == label_id)[0]
            keep_chunks.append(idx[nms(boxes[idx], scores[idx], args.iou_threshold)])
        keep = torch.cat(keep_chunks) if keep_chunks else torch.empty((0,), dtype=torch.long, device=device)
        keep = keep[scores[keep].argsort(descending=True)]
        for idx in keep.tolist():
            x1, y1, x2, y2 = [float(value) for value in boxes[idx]]
            label = names[int(label_ids[idx])] if int(label_ids[idx]) < len(names) else "unknown"
            image_draw.rectangle((x1, y1, x2, y2), outline="lime", width=3)
            image_draw.text((x1 + 3, max(0, y1 - 16)), f"{label} {float(scores[idx]):.2f}", fill="lime")
        print(f"Saved {len(keep)} detections to {args.out}")
    else:
        print("No candidates passed the objectness threshold.")
    image.save(args.out)


if __name__ == "__main__":
    main()
