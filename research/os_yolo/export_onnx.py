import argparse
from pathlib import Path

import torch
from torch import nn

from os_yolo.model import OSYolo, OSYoloConfig


class FlatOutputs(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, images):
        return tuple(value for level in self.model(images) for value in level)


def main():
    p = argparse.ArgumentParser(description="Export detector feature heads to ONNX")
    p.add_argument("--weights", required=True)
    p.add_argument("--out", default="os_yolo.onnx")
    p.add_argument("--image-size", type=int, default=320)
    p.add_argument("--opset", type=int, default=17)
    args = p.parse_args()
    checkpoint = torch.load(args.weights, map_location="cpu", weights_only=False)
    model = OSYolo(OSYoloConfig(**checkpoint.get("config", {"image_size": args.image_size})))
    model.load_state_dict(checkpoint["model"])
    model.eval()
    wrapper = FlatOutputs(model).eval()
    dummy = torch.zeros(1, 3, args.image_size, args.image_size)
    names = [f"p{level}_{kind}" for level in (3, 4, 5) for kind in ("objectness", "box", "embedding")]
    torch.onnx.export(wrapper, dummy, args.out, input_names=["images"], output_names=names,
                      dynamic_axes={"images": {0: "batch"}, **{name: {0: "batch"} for name in names}},
                      opset_version=args.opset, do_constant_folding=True)
    print(f"Exported: {Path(args.out).resolve()}")


if __name__ == "__main__":
    main()
