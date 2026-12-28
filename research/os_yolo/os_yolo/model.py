from __future__ import annotations

from dataclasses import dataclass
from typing import List, Tuple

import torch
from torch import Tensor, nn
import torch.nn.functional as F


@dataclass
class OSYoloConfig:
    image_size: int = 320
    embedding_dim: int = 64
    width: float = 1.0


class ConvBNAct(nn.Sequential):
    def __init__(self, c1: int, c2: int, kernel: int = 3, stride: int = 1, groups: int = 1):
        super().__init__(
            nn.Conv2d(c1, c2, kernel, stride, kernel // 2, groups=groups, bias=False),
            nn.BatchNorm2d(c2),
            nn.SiLU(inplace=True),
        )


class DWBlock(nn.Module):
    """Small inverted bottleneck with depthwise spatial mixing."""
    def __init__(self, c1: int, c2: int, stride: int):
        super().__init__()
        hidden = max(c1, c2)
        self.block = nn.Sequential(
            ConvBNAct(c1, hidden, 1),
            ConvBNAct(hidden, hidden, 3, stride, groups=hidden),
            nn.Conv2d(hidden, c2, 1, bias=False),
            nn.BatchNorm2d(c2),
        )
        self.skip = stride == 1 and c1 == c2
        self.act = nn.SiLU(inplace=True)

    def forward(self, x: Tensor) -> Tensor:
        y = self.block(x)
        return self.act(y + x if self.skip else y)


class TinyBackbone(nn.Module):
    """Returns stride-8/16/32 feature maps."""
    def __init__(self, width: float = 1.0):
        super().__init__()
        if width <= 0:
            raise ValueError("width must be positive")
        c = lambda n: max(16, int(round(n * width)))
        self.stem = ConvBNAct(3, c(24), 3, 2)
        self.s2 = DWBlock(c(24), c(32), 2)
        self.s3 = nn.Sequential(DWBlock(c(32), c(64), 2), DWBlock(c(64), c(64), 1))
        self.s4 = nn.Sequential(DWBlock(c(64), c(128), 2), DWBlock(c(128), c(128), 1))
        self.s5 = nn.Sequential(DWBlock(c(128), c(192), 2), DWBlock(c(192), c(192), 1))
        self.channels = (c(64), c(128), c(192))

    def forward(self, x: Tensor) -> Tuple[Tensor, Tensor, Tensor]:
        x = self.s2(self.stem(x))
        p3 = self.s3(x)
        p4 = self.s4(p3)
        p5 = self.s5(p4)
        return p3, p4, p5


class DetectionHead(nn.Module):
    def __init__(self, channels: int, embedding_dim: int):
        super().__init__()
        self.tower = nn.Sequential(ConvBNAct(channels, channels), ConvBNAct(channels, channels))
        self.objectness = nn.Conv2d(channels, 1, 1)
        self.box = nn.Conv2d(channels, 4, 1)
        self.embedding = nn.Conv2d(channels, embedding_dim, 1)
        nn.init.constant_(self.objectness.bias, -4.0)

    def forward(self, x: Tensor):
        x = self.tower(x)
        return self.objectness(x), self.box(x), F.normalize(self.embedding(x), dim=1, eps=1e-6)


class OSYolo(nn.Module):
    """Class-agnostic detector with P3/P4/P5 visual embeddings."""
    strides = (8, 16, 32)

    def __init__(self, config: OSYoloConfig | None = None):
        super().__init__()
        self.config = config or OSYoloConfig()
        self.backbone = TinyBackbone(self.config.width)
        c3, c4, c5 = self.backbone.channels
        neck = 96
        self.lat3, self.lat4, self.lat5 = ConvBNAct(c3, neck, 1), ConvBNAct(c4, neck, 1), ConvBNAct(c5, neck, 1)
        self.fuse4, self.fuse3 = ConvBNAct(neck, neck), ConvBNAct(neck, neck)
        self.down4, self.fuse5 = ConvBNAct(neck, neck, 3, 2), ConvBNAct(neck, neck)
        self.heads = nn.ModuleList([DetectionHead(neck, self.config.embedding_dim) for _ in range(3)])

    def forward(self, x: Tensor) -> List[Tuple[Tensor, Tensor, Tensor]]:
        p3, p4, p5 = self.backbone(x)
        n5 = self.lat5(p5)
        n4 = self.fuse4(self.lat4(p4) + F.interpolate(n5, size=p4.shape[-2:], mode="nearest"))
        n3 = self.fuse3(self.lat3(p3) + F.interpolate(n4, size=p3.shape[-2:], mode="nearest"))
        n5 = self.fuse5(n5 + self.down4(n4))
        return [self.heads[0](n3), self.heads[1](n4), self.heads[2](n5)]

    @torch.no_grad()
    def encode_support(self, crop: Tensor) -> Tensor:
        """Return normalized [batch, 3 scales, embedding_dim] support descriptors."""
        was_training = self.training
        self.eval()
        outputs = self.forward(crop)
        vectors = [F.normalize(level[2].mean(dim=(2, 3)), dim=1, eps=1e-6) for level in outputs]
        result = torch.stack(vectors, dim=1)
        if was_training:
            self.train()
        return F.normalize(result, dim=-1, eps=1e-6)


def choose_level(box_wh: Tensor) -> int:
    side = float(box_wh.max().detach().cpu())
    if side < 0.15:
        return 0
    if side < 0.40:
        return 1
    return 2


def object_embedding(outputs, batch_index: int, box_xywh: Tensor) -> Tensor:
    level = choose_level(box_xywh[2:4])
    _, _, emb = outputs[level]
    h, w = emb.shape[-2:]
    ix = min(max(int(float(box_xywh[0]) * w), 0), w - 1)
    iy = min(max(int(float(box_xywh[1]) * h), 0), h - 1)
    return F.normalize(emb[batch_index, :, iy, ix], dim=0, eps=1e-6)
