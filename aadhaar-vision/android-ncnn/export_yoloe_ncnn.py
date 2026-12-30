#!/usr/bin/env python3
"""Export and structurally validate a static YOLOE text-prompt NCNN profile."""
from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path

PROFILES = {
    "aadhaar": ["Aadhaar card front", "Aadhaar card back", "Aadhaar card"],
    "indian-ids": [
        "Aadhaar card front", "Aadhaar card back", "PAN card",
        "voter identity card", "Indian driving licence", "Indian passport",
    ],
    "generic-id": ["identity card", "passport", "driving licence", "membership card"],
}
EXPECTED_INPUT = "in0"
EXPECTED_OUTPUT = "out0"


def inspect_ncnn_param(path: Path) -> dict:
    """Read NCNN's text graph and identify its input and terminal output blobs."""
    lines = [line.strip() for line in path.read_text(encoding="utf-8").splitlines()]
    lines = [line for line in lines if line and not line.startswith("#")]
    if len(lines) < 2 or lines[0] != "7767517":
        raise ValueError("Not a supported NCNN .param text file (magic 7767517 missing)")
    try:
        layer_count, _blob_count = (int(value) for value in lines[1].split()[:2])
    except (ValueError, IndexError) as exc:
        raise ValueError("Invalid NCNN layer/blob count header") from exc

    input_blobs: list[str] = []
    produced: list[str] = []
    consumed: set[str] = set()
    parsed_layers = 0
    for line in lines[2:]:
        fields = line.split()
        if len(fields) < 4:
            raise ValueError(f"Malformed NCNN layer record: {line!r}")
        layer_type = fields[0]
        try:
            bottom_count, top_count = int(fields[2]), int(fields[3])
        except ValueError as exc:
            raise ValueError(f"Invalid bottom/top counts in layer: {line!r}") from exc
        if bottom_count < 0 or top_count <= 0:
            raise ValueError(f"Invalid bottom/top counts in layer: {line!r}")
        first_top = 4 + bottom_count
        last_top = first_top + top_count
        if len(fields) < last_top:
            raise ValueError(f"Truncated blob names in layer: {line!r}")
        bottoms = fields[4:first_top]
        tops = fields[first_top:last_top]
        consumed.update(bottoms)
        produced.extend(tops)
        if layer_type == "Input":
            input_blobs.extend(tops)
        parsed_layers += 1

    if parsed_layers != layer_count:
        raise ValueError(f"NCNN header says {layer_count} layers, found {parsed_layers}")
    outputs = [blob for blob in produced if blob not in consumed]
    if len(input_blobs) != 1:
        raise ValueError(f"Expected one NCNN input blob, found {input_blobs}")
    if len(outputs) != 1:
        raise ValueError(f"Expected one terminal NCNN output blob, found {outputs}")
    return {"input_name": input_blobs[0], "output_name": outputs[0], "layer_count": parsed_layers}


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", choices=sorted(PROFILES), default="aadhaar")
    parser.add_argument("--prompts", help="Comma-separated prompt override")
    parser.add_argument("--weights", default="yoloe-26n-seg.pt")
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--output", type=Path, default=Path("build/yoloe-aadhaar-ncnn"))
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    if args.imgsz <= 0 or args.imgsz > 2048:
        raise SystemExit("--imgsz must be between 1 and 2048")
    labels = (
        [value.strip() for value in args.prompts.split(",") if value.strip()]
        if args.prompts else PROFILES[args.profile]
    )
    if not labels:
        raise SystemExit("At least one prompt is required")

    try:
        from ultralytics import YOLOE
    except ImportError as exc:
        raise SystemExit("Install a YOLOE-capable Ultralytics version") from exc

    # Load the detection-only architecture matching the nano segmentation checkpoint.
    model = YOLOE("yoloe-26n.yaml").load(args.weights)
    model.set_classes(labels)
    try:
        exported = Path(model.export(format="ncnn", imgsz=args.imgsz))
    except Exception as exc:
        raise SystemExit(
            "YOLOE-to-NCNN export failed for this Ultralytics/checkpoint combination. "
            "Do not ship a partial bundle; inspect the exporter error and validate a "
            "supported conversion path."
        ) from exc
    if not exported.is_dir():
        raise SystemExit(f"NCNN export directory missing: {exported}")

    param = exported / "model.ncnn.param"
    binary = exported / "model.ncnn.bin"
    if not param.is_file() or not binary.is_file() or binary.stat().st_size == 0:
        raise SystemExit("NCNN export did not create a non-empty model.ncnn.param/bin pair")

    try:
        graph = inspect_ncnn_param(param)
    except (OSError, ValueError) as exc:
        raise SystemExit(f"Unable to validate exported NCNN graph: {exc}") from exc
    if graph["input_name"] != EXPECTED_INPUT or graph["output_name"] != EXPECTED_OUTPUT:
        raise SystemExit(
            "The current native bridge expects in0/out0, but the exported graph exposes "
            f"{graph['input_name']}/{graph['output_name']}. Update the bridge before packaging."
        )

    args.output.mkdir(parents=True, exist_ok=True)
    shutil.copy2(param, args.output / "model.ncnn.param")
    shutil.copy2(binary, args.output / "model.ncnn.bin")
    metadata = exported / "metadata.yaml"
    if metadata.exists():
        shutil.copy2(metadata, args.output / "metadata.yaml")

    manifest = {
        "format": 3,
        "architecture": Path(args.weights).name,
        "task": "detect",
        "input_name": graph["input_name"],
        "output_name": graph["output_name"],
        "input_width": args.imgsz,
        "input_height": args.imgsz,
        "layout": "channels_first",
        "labels": labels,
        "class_count": len(labels),
        "prompt_mode": "static text prompt embeddings baked into weights",
        "source_exporter": "Ultralytics NCNN/PNNX",
        "graph_layer_count": graph["layer_count"],
        "output_tensor_layout": "runtime inspection required",
        "validation_required": [
            "record output rank, dimensions and channel semantics from NCNN runtime",
            "compare raw NCNN and source YOLOE tensors on identical inputs",
            "compare decoded boxes and confidence scores before use",
        ],
    }
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"NCNN bundle created: {args.output} ({len(labels)} prompt classes)")


if __name__ == "__main__":
    main()
