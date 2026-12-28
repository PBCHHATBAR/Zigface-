from __future__ import annotations

import argparse

import torch
from PIL import Image
from torchvision import transforms

from os_yolo.memory import add_exemplar, load_memory, save_memory
from os_yolo.model import OSYolo, OSYoloConfig


def main():
    p = argparse.ArgumentParser(description="Register a class from one labelled crop; add views to improve robustness")
    p.add_argument("--weights", required=True)
    p.add_argument("--image", required=True)
    p.add_argument("--box", nargs=4, type=float, required=True, metavar=("X1", "Y1", "X2", "Y2"))
    p.add_argument("--name", required=True)
    p.add_argument("--memory", default="prototypes.json")
    p.add_argument("--max-exemplars", type=int, default=12)
    p.add_argument("--image-size", type=int, default=320)
    p.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    args = p.parse_args()

    device = torch.device(args.device)
    checkpoint = torch.load(args.weights, map_location=device, weights_only=False)
    config = OSYoloConfig(**checkpoint.get("config", {"image_size": args.image_size}))
    model = OSYolo(config).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()

    image = Image.open(args.image).convert("RGB")
    x1, y1, x2, y2 = args.box
    x1, y1 = max(0, int(x1)), max(0, int(y1))
    x2, y2 = min(image.width, int(x2)), min(image.height, int(y2))
    if x2 <= x1 or y2 <= y1:
        raise ValueError("The support box must have positive width and height inside the image.")
    crop = image.crop((x1, y1, x2, y2))
    tensor = transforms.Compose([transforms.Resize((config.image_size, config.image_size)),
                                 transforms.ToTensor()])(crop).unsqueeze(0).to(device)
    with torch.inference_mode():
        vectors = model.encode_support(tensor)[0].cpu()

    memory = load_memory(args.memory)
    add_exemplar(memory, args.name, vectors, max_exemplars=args.max_exemplars)
    save_memory(memory, args.memory)
    count = memory["classes"][args.name]["count"]
    print(f"Registered {args.name!r}; {count} exemplar(s), 3 feature scales: {args.memory}")


if __name__ == "__main__":
    main()
