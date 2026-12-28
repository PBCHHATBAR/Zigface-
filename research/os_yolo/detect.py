import argparse
import json
import math
from pathlib import Path

import torch
import torch.nn.functional as F
from PIL import Image, ImageDraw
from torchvision import transforms

from os_yolo.model import OSYolo, OSYoloConfig


def nms(boxes, scores, threshold):
    if boxes.numel() == 0:
        return torch.empty((0,), dtype=torch.long, device=boxes.device)
    x1, y1, x2, y2 = boxes.unbind(1)
    areas = (x2 - x1).clamp(min=0) * (y2 - y1).clamp(min=0)
    order = scores.argsort(descending=True)
    keep = []
    while order.numel():
        current = order[0]
        keep.append(current)
        if order.numel() == 1:
            break
        rest = order[1:]
        xx1, yy1 = torch.maximum(x1[current], x1[rest]), torch.maximum(y1[current], y1[rest])
        xx2, yy2 = torch.minimum(x2[current], x2[rest]), torch.minimum(y2[current], y2[rest])
        inter = (xx2 - xx1).clamp(min=0) * (yy2 - yy1).clamp(min=0)
        iou = inter / (areas[current] + areas[rest] - inter + 1e-6)
        order = rest[iou <= threshold]
    return torch.stack(keep)


def main():
    p = argparse.ArgumentParser(description="Detect and name candidates using prototype memory")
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

    checkpoint = torch.load(args.weights, map_location=device, weights_only=False)
    model = OSYolo(OSYoloConfig(**checkpoint.get("config", {"image_size": args.image_size}))).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()
    memory = json.loads(Path(args.memory).read_text(encoding="utf-8"))
    names = list(memory.get("classes", {}))
    if not names:
        raise RuntimeError("Prototype memory is empty; register at least one class first.")
    prototypes = F.normalize(torch.tensor([memory["classes"][n]["prototype"] for n in names],
                                           device=device, dtype=torch.float32), dim=1)
    image = Image.open(args.image).convert("RGB")
    tensor = transforms.Compose([transforms.Resize((args.image_size, args.image_size)),
                                 transforms.ToTensor()])(image).unsqueeze(0).to(device)

    boxes, scores, labels = [], [], []
    with torch.inference_mode():
        for obj, box, emb in model(tensor):
            _, _, height, width = obj.shape
            probs = obj[0, 0].sigmoid().flatten()
            values, indices = torch.topk(probs, min(args.top_k, probs.numel()))
            for object_score, index in zip(values, indices):
                if float(object_score) < args.object_threshold:
                    continue
                iy, ix = int(index // width), int(index % width)
                raw = box[0, :, iy, ix]
                cx = (ix + float(raw[0].sigmoid())) / width
                cy = (iy + float(raw[1].sigmoid())) / height
                bw = math.exp(float(raw[2].clamp(-8, 8))) / width
                bh = math.exp(float(raw[3].clamp(-8, 8))) / height
                x1, y1 = max(0., (cx - bw / 2) * image.width), max(0., (cy - bh / 2) * image.height)
                x2, y2 = min(float(image.width), (cx + bw / 2) * image.width), min(float(image.height), (cy + bh / 2) * image.height)
                if x2 <= x1 or y2 <= y1:
                    continue
                vector = F.normalize(emb[0, :, iy, ix], dim=0)
                similarities = torch.mv(prototypes, vector)
                best, best_index = similarities.max(dim=0)
                label = names[int(best_index)] if float(best) >= args.similarity_threshold else "unknown"
                boxes.append([x1, y1, x2, y2])
                scores.append(object_score * best.clamp(min=0))
                labels.append(label)

    keep = nms(torch.tensor(boxes, device=device), torch.stack(scores), args.iou_threshold) if boxes else []
    drawer = ImageDraw.Draw(image)
    for index in keep.tolist() if isinstance(keep, torch.Tensor) else []:
        x1, y1, x2, y2 = boxes[index]
        drawer.rectangle((x1, y1, x2, y2), outline="lime", width=3)
        drawer.text((x1 + 3, max(0, y1 - 16)), f"{labels[index]} {float(scores[index]):.2f}", fill="lime")
    image.save(args.out)
    print(f"Saved {len(keep)} detections to {args.out}")


if __name__ == "__main__":
    main()
