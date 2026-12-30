#!/usr/bin/env python3
"""Export a YOLOE prompt profile using Ultralytics' NCNN/PNNX exporter."""
import argparse, json, shutil
from pathlib import Path

PROFILES = {
 "aadhaar": ["Aadhaar card front", "Aadhaar card back", "Aadhaar card"],
 "indian-ids": ["Aadhaar card front", "Aadhaar card back", "PAN card", "voter identity card", "Indian driving licence", "Indian passport"],
 "generic-id": ["identity card", "passport", "driving licence", "membership card"],
}
def main():
 p=argparse.ArgumentParser()
 p.add_argument("--profile",choices=sorted(PROFILES),default="aadhaar")
 p.add_argument("--prompts",help="Comma-separated prompt override")
 p.add_argument("--weights",default="yoloe-26n-seg.pt")
 p.add_argument("--imgsz",type=int,default=640)
 p.add_argument("--output",type=Path,default=Path("build/yoloe-aadhaar-ncnn"))
 a=p.parse_args()
 labels=[v.strip() for v in a.prompts.split(",") if v.strip()] if a.prompts else PROFILES[a.profile]
 if not labels: raise SystemExit("At least one prompt is required")
 try:
  from ultralytics import YOLOE
 except ImportError as exc:
  raise SystemExit("Install a YOLOE-capable Ultralytics version") from exc
 # Load the matching detection-only architecture from the lightweight segmentation checkpoint.
 # Ultralytics documents this conversion path to remove the mask head for detection deployment.
 model=YOLOE("yoloe-26n.yaml").load(a.weights)
 model.set_classes(labels)
 try:
  exported=Path(model.export(format="ncnn",imgsz=a.imgsz))
 except Exception as exc:
  raise SystemExit("This YOLOE checkpoint/exporter combination does not support NCNN yet; inspect the Ultralytics export error and validate an ONNX→PNNX route before deployment.") from exc
 if not exported.is_dir(): raise SystemExit(f"NCNN export directory missing: {exported}")
 param,binary=exported/"model.ncnn.param",exported/"model.ncnn.bin"
 if not param.is_file() or not binary.is_file():
  raise SystemExit("NCNN exporter did not create model.ncnn.param and model.ncnn.bin")
 a.output.mkdir(parents=True,exist_ok=True)
 shutil.copy2(param,a.output/"model.ncnn.param")
 shutil.copy2(binary,a.output/"model.ncnn.bin")
 meta=exported/"metadata.yaml"
 if meta.exists(): shutil.copy2(meta,a.output/"metadata.yaml")
 manifest={"format":2,"architecture":Path(a.weights).name,"task":"detect","input_name":"in0","output_name":"out0",
  "input_width":a.imgsz,"input_height":a.imgsz,"layout":"channels_first","labels":labels,"class_count":len(labels),
  "prompt_mode":"static text prompt embeddings baked into weights","source_exporter":"Ultralytics NCNN/PNNX",
  "validation_required":["verify NCNN blob names","record output dimensions/layout","compare NCNN with source YOLOE checkpoint"]}
 (a.output/"manifest.json").write_text(json.dumps(manifest,indent=2)+"\n")
 print("NCNN bundle created:",a.output,"prompts:",labels)
if __name__=="__main__": main()
