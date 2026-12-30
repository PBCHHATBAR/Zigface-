#!/usr/bin/env python3
"""Export a prompt-configured YOLOE model to a static NCNN bundle."""
import argparse, json, shutil, subprocess
from pathlib import Path

PROFILES = {
    "aadhaar": ["Aadhaar card front", "Aadhaar card back", "Aadhaar card"],
    "indian-ids": ["Aadhaar card front", "Aadhaar card back", "PAN card", "voter identity card", "Indian driving licence", "Indian passport"],
    "generic-id": ["identity card", "passport", "driving licence", "membership card"],
}

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--profile", choices=sorted(PROFILES), default="aadhaar")
    p.add_argument("--prompts", help="Comma-separated prompt override")
    p.add_argument("--weights", default="yoloe-26n.pt")
    p.add_argument("--imgsz", type=int, default=640)
    p.add_argument("--output", type=Path, default=Path("build/yoloe-aadhaar-ncnn"))
    p.add_argument("--pnnx", default="pnnx")
    a = p.parse_args()
    labels = [x.strip() for x in a.prompts.split(",") if x.strip()] if a.prompts else PROFILES[a.profile]
    if not labels: raise SystemExit("At least one prompt is required")
    try:
        from ultralytics import YOLOE
    except ImportError as e:
        raise SystemExit("Install a YOLOE-capable Ultralytics release") from e
    a.output.mkdir(parents=True, exist_ok=True)
    model = YOLOE(a.weights)
    model.set_classes(labels)
    onnx = Path(model.export(format="onnx", imgsz=a.imgsz, simplify=True, dynamic=False))
    if not onnx.exists(): raise SystemExit(f"Missing ONNX export: {onnx}")
    subprocess.run([a.pnnx, str(onnx), f"inputshape=[1,3,{a.imgsz},{a.imgsz}]"], check=True)
    param, binary = onnx.with_suffix(".ncnn.param"), onnx.with_suffix(".ncnn.bin")
    if not param.exists() or not binary.exists():
        raise SystemExit("pnnx did not create both NCNN files; inspect conversion log")
    shutil.copy2(param, a.output / "model.ncnn.param")
    shutil.copy2(binary, a.output / "model.ncnn.bin")
    manifest = {"format":1,"architecture":"YOLOE-26n","task":"detect","input_name":"in0","output_name":"out0",
      "input_width":a.imgsz,"input_height":a.imgsz,"layout":"channels_first","labels":labels,
      "prompt_mode":"text prompts baked into exported weights",
      "warning":"Verify NCNN blob names, tensor shape, layout and score semantics against source PyTorch."}
    (a.output / "manifest.json").write_text(json.dumps(manifest, indent=2)+"\n")
    print("Bundle written:", a.output, "labels:", labels)
if __name__ == "__main__": main()
