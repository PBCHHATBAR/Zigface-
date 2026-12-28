import argparse
import json
from pathlib import Path

import torch
from PIL import Image
from torchvision import transforms

from os_yolo.model import OSYolo, OSYoloConfig


def main():
    p = argparse.ArgumentParser(description="Register a class from one labelled support crop")
    p.add_argument("--weights", required=True)
    p.add_argument("--image", required=True)
    p.add_argument("--box", nargs=4, type=float, required=True, metavar=("X1", "Y1", "X2", "Y2"))
    p.add_argument("--name", required=True)
    p.add_argument("--memory", default="prototypes.json")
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
    tensor = transforms.Compose([transforms.Resize((args.image_size, args.image_size)),
                                 transforms.ToTensor()])(crop).unsqueeze(0).to(device)
    with torch.inference_mode():
        vector = model.encode_support(tensor)[0].cpu()

    memory_path = Path(args.memory)
    memory = json.loads(memory_path.read_text(encoding="utf-8")) if memory_path.exists() else {
        "format": "os-yolo-memory-v1", "classes": {}
    }
    old = memory["classes"].get(args.name)
    if old:
        count = int(old.get("count", 1))
        previous = torch.tensor(old["prototype"], dtype=torch.float32)
        vector = torch.nn.functional.normalize((previous * count + vector) / (count + 1), dim=0)
        count += 1
    else:
        count = 1
    memory["classes"][args.name] = {"prototype": vector.tolist(), "count": count}
    memory_path.parent.mkdir(parents=True, exist_ok=True)
    memory_path.write_text(json.dumps(memory, indent=2), encoding="utf-8")
    print(f"Registered {args.name!r} from {count} support example(s): {memory_path}")


if __name__ == "__main__":
    main()
