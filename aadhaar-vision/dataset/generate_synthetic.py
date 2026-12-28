#!/usr/bin/env python3
"""Generate clearly marked, fictional ID-layout images for detector smoke tests.

These are NOT Aadhaar replicas and must never be used as identity documents.
They contain no government emblems, official QR codes, real identities or
valid Aadhaar numbers. Real-world performance still requires a separate,
lawful, consented validation set.
"""
from __future__ import annotations

import argparse
import random
from pathlib import Path

import yaml
from PIL import Image, ImageDraw, ImageFont, ImageFilter

NAMES = (
    "SAMPLE PERSON", "DEMO CITIZEN", "TEST SUBJECT", "MOCK USER",
    "TRAINING RECORD", "FICTIONAL NAME", "EXAMPLE HOLDER",
)
CITIES = ("TEST CITY", "SAMPLE TOWN", "DEMO NAGAR", "MOCK DISTRICT")
CLASS_NAMES = {
    0: "card_front",
    1: "card_back",
    2: "name",
    3: "date_of_birth",
    4: "gender",
    5: "aadhaar_number",
    6: "address",
    7: "qr_code",
    8: "portrait",
}


def font(size: int, bold: bool = False) -> ImageFont.ImageFont:
    candidates = (
        ["/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
         "/usr/share/fonts/truetype/liberation2/LiberationSans-Bold.ttf"]
        if bold else
        ["/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
         "/usr/share/fonts/truetype/liberation2/LiberationSans-Regular.ttf"]
    )
    for name in candidates:
        if Path(name).is_file():
            return ImageFont.truetype(name, size=size)
    return ImageFont.load_default()


def text_box(draw: ImageDraw.ImageDraw, xy: tuple[int, int], text: str,
             size: int, fill: tuple[int, int, int] = (35, 43, 55),
             bold: bool = False) -> tuple[int, int, int, int]:
    fnt = font(size, bold)
    draw.text(xy, text, font=fnt, fill=fill)
    return draw.textbbox(xy, text, font=fnt)


def normalized_box(box: tuple[int, int, int, int], width: int, height: int) -> tuple[float, ...]:
    left, top, right, bottom = box
    left = max(0, min(width - 1, left))
    top = max(0, min(height - 1, top))
    right = max(left + 1, min(width, right))
    bottom = max(top + 1, min(height, bottom))
    cx = (left + right) / 2.0 / width
    cy = (top + bottom) / 2.0 / height
    bw = (right - left) / width
    bh = (bottom - top) / height
    return cx, cy, bw, bh


def make_sample(rng: random.Random, size: int = 640) -> tuple[Image.Image, list[str]]:
    # Neutral camera-like background with mild texture and a visible card shadow.
    bg = rng.choice([(225, 229, 234), (214, 221, 226), (236, 232, 224), (220, 226, 218)])
    image = Image.new("RGB", (size, size), bg)
    draw_bg = ImageDraw.Draw(image)
    for _ in range(80):
        x, y = rng.randrange(size), rng.randrange(size)
        shade = max(0, min(255, bg[0] + rng.randrange(-10, 11)))
        draw_bg.ellipse((x, y, x + 2, y + 2), fill=(shade, shade, shade))

    card_w = rng.randrange(450, 545)
    card_h = rng.randrange(270, 335)
    x0 = (size - card_w) // 2 + rng.randrange(-24, 25)
    y0 = (size - card_h) // 2 + rng.randrange(-24, 25)
    x1, y1 = x0 + card_w, y0 + card_h
    x0 = max(16, min(size - card_w - 16, x0))
    y0 = max(16, min(size - card_h - 16, y0))
    x1, y1 = x0 + card_w, y0 + card_h

    # Card body deliberately differs from any official design.
    shadow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    shadow_draw = ImageDraw.Draw(shadow)
    shadow_draw.rounded_rectangle((x0 + 6, y0 + 8, x1 + 6, y1 + 8), radius=18,
                                  fill=(0, 0, 0, 55))
    image = Image.alpha_composite(image.convert("RGBA"), shadow).convert("RGB")
    draw = ImageDraw.Draw(image)
    paper = rng.choice([(250, 248, 239), (245, 249, 251), (250, 244, 238)])
    accent = rng.choice([(32, 87, 126), (70, 91, 111), (76, 104, 89)])
    draw.rounded_rectangle((x0, y0, x1, y1), radius=18, fill=paper,
                           outline=(125, 137, 146), width=3)
    draw.rounded_rectangle((x0 + 8, y0 + 8, x1 - 8, y0 + 44), radius=10, fill=accent)
    header = "AADHAAR OCR TRAINING MOCKUP  |  NOT VALID"
    text_box(draw, (x0 + 18, y0 + 17), header, 15, (255, 255, 255), True)

    boxes: list[str] = []
    is_front = rng.random() < 0.58
    card_class = 0 if is_front else 1
    boxes.append(f"{card_class} " + " ".join(f"{v:.6f}" for v in normalized_box((x0, y0, x1, y1), size, size)))

    if is_front:
        left = x0 + 22
        name_y = y0 + 76
        draw.text((left, name_y - 18), "NAME (DEMO FIELD)", font=font(11, True), fill=(95, 102, 110))
        name = rng.choice(NAMES)
        name_box = text_box(draw, (left, name_y), name, rng.randrange(16, 21), (24, 33, 43), True)
        boxes.append("2 " + " ".join(f"{v:.6f}" for v in normalized_box(name_box, size, size)))

        dob_y = name_y + 64
        draw.text((left, dob_y - 17), "DATE OF BIRTH", font=font(11, True), fill=(95, 102, 110))
        year = rng.randrange(1960, 2005)
        dob_box = text_box(draw, (left, dob_y), f"01/01/{year}", 17)
        boxes.append("3 " + " ".join(f"{v:.6f}" for v in normalized_box(dob_box, size, size)))

        gender_y = dob_y + 54
        draw.text((left, gender_y - 17), "GENDER", font=font(11, True), fill=(95, 102, 110))
        gender_box = text_box(draw, (left, gender_y), "X", 17)
        boxes.append("4 " + " ".join(f"{v:.6f}" for v in normalized_box(gender_box, size, size)))

        number_y = y1 - 57
        number_box = text_box(draw, (left, number_y), "XXXX XXXX XXXX", 21, (23, 44, 62), True)
        boxes.append("5 " + " ".join(f"{v:.6f}" for v in normalized_box(number_box, size, size)))

        # Graphic silhouette, not a photograph or portrait of a person.
        portrait = (x1 - 105, y0 + 80, x1 - 28, y0 + 190)
        draw.rounded_rectangle(portrait, radius=8, fill=(207, 216, 220),
                               outline=(130, 145, 151), width=2)
        px = (portrait[0] + portrait[2]) // 2
        draw.ellipse((px - 17, portrait[1] + 14, px + 17, portrait[1] + 48),
                     fill=(130, 145, 151))
        draw.rounded_rectangle((px - 28, portrait[1] + 52, px + 28, portrait[3] - 10),
                               radius=16, fill=(130, 145, 151))
        boxes.append("8 " + " ".join(f"{v:.6f}" for v in normalized_box(portrait, size, size)))
    else:
        left = x0 + 22
        addr_y = y0 + 86
        draw.text((left, addr_y - 20), "ADDRESS (FICTIONAL)", font=font(11, True), fill=(95, 102, 110))
        city = rng.choice(CITIES)
        address_text = f"DEMO STREET, {city}"
        address_box = text_box(draw, (left, addr_y), address_text, 16)
        boxes.append("6 " + " ".join(f"{v:.6f}" for v in normalized_box(address_box, size, size)))
        text_box(draw, (left, addr_y + 38), "TRAINING DATA ONLY - NO REAL ADDRESS", 12,
                 (90, 99, 108))

        qr = (x1 - 145, y0 + 84, x1 - 34, y0 + 195)
        draw.rectangle(qr, fill=(235, 237, 238), outline=(105, 115, 125), width=2)
        # A non-decodable abstract hatch pattern, not a QR payload.
        for gy in range(qr[1] + 8, qr[3] - 8, 9):
            for gx in range(qr[0] + 8, qr[2] - 8, 9):
                if (gx // 9 + gy // 9) % 3 == 0:
                    draw.rectangle((gx, gy, gx + 4, gy + 4), fill=(115, 126, 134))
        text_box(draw, (qr[0] + 12, qr[3] + 8), "NO QR DATA", 10, (90, 99, 108), True)
        boxes.append("7 " + " ".join(f"{v:.6f}" for v in normalized_box(qr, size, size)))

    # Strong diagonal watermark makes synthetic status obvious.
    watermark = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    wm = ImageDraw.Draw(watermark)
    wm.text((size * 0.12, size * 0.48), "SYNTHETIC - NOT VALID",
            font=font(33, True), fill=(190, 35, 35, 65), stroke_width=1)
    watermark = watermark.rotate(rng.randrange(-9, 10), resample=Image.Resampling.BICUBIC)
    image = Image.alpha_composite(image.convert("RGBA"), watermark).convert("RGB")

    # Mild blur/contrast variations emulate camera capture but never modify labels.
    if rng.random() < 0.20:
        image = image.filter(ImageFilter.GaussianBlur(radius=rng.uniform(0.2, 1.0)))
    if rng.random() < 0.35:
        image = Image.blend(image, Image.new("RGB", image.size, rng.choice(
            [(245, 225, 200), (205, 225, 242), (230, 235, 220)]
        )), alpha=rng.uniform(0.03, 0.10))
    return image, boxes


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("datasets/aadhaar_synthetic"))
    parser.add_argument("--train", type=int, default=800)
    parser.add_argument("--val", type=int, default=120)
    parser.add_argument("--test", type=int, default=120)
    parser.add_argument("--seed", type=int, default=20261228)
    args = parser.parse_args()
    if min(args.train, args.val, args.test) < 1:
        raise SystemExit("train, val and test counts must all be at least 1.")

    rng = random.Random(args.seed)
    for split, count in (("train", args.train), ("val", args.val), ("test", args.test)):
        image_dir = args.output / "images" / split
        label_dir = args.output / "labels" / split
        image_dir.mkdir(parents=True, exist_ok=True)
        label_dir.mkdir(parents=True, exist_ok=True)
        for index in range(count):
            image, labels = make_sample(rng)
            stem = f"{split}_{index:06d}"
            image.save(image_dir / f"{stem}.jpg", quality=92, optimize=True)
            (label_dir / f"{stem}.txt").write_text("\n".join(labels) + "\n", encoding="utf-8")

    names = "\n".join(f"  {key}: {value}" for key, value in CLASS_NAMES.items())
    dataset_yaml = (
        f"path: {args.output.resolve().as_posix()}\n"
        "train: images/train\n"
        "val: images/val\n"
        "test: images/test\n"
        f"names:\n{names}\n"
    )
    (args.output / "dataset.yaml").write_text(dataset_yaml, encoding="utf-8")
    print(
        f"Generated synthetic NOT-VALID mockups: "
        f"train={args.train}, val={args.val}, test={args.test}; "
        f"path={args.output.resolve()}"
    )


if __name__ == "__main__":
    main()
