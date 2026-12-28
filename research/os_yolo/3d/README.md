# OS-YOLO 3D-to-One-Shot data generation

A single 3D asset can replace manual photography for the initial view-generation stage. Blender renders many camera poses and lighting/background variations and computes YOLO boxes by projecting evaluated mesh vertices. Output is an ordinary YOLO dataset for the existing OS-YOLO episodic trainer.

## Requirements
- Blender 3.6+ (Blender 4.x recommended).
- Textured, correctly scaled GLB/GLTF, FBX, OBJ, STL or PLY asset.
- Parent project training dependencies.

## Generate
Run inside Blender:

    blender -b --python blender_render.py -- --asset ./assets/drone.glb --out ./dataset --name drone --class-id 0 --count 1200 --resolution 640

The script randomizes camera azimuth/elevation/distance, focal length, light intensity and world background. It writes images/train and labels/train with normalized YOLO class_id cx cy width height labels.

## Train
    cd research/os_yolo
    pip install -e '.[test]'
    python train.py --images ./dataset/images/train --labels ./dataset/labels/train --n-way 2 --epochs 80 --out runs/os_yolo_3d_teacher.pt

For N-way training, generate at least N distinct object classes, each with at least two rendered images, and combine their image/label directories using globally unique class IDs.

## What it solves
- Exact geometry and inexpensive viewpoint diversity without photographing every angle.
- Automatic labels and controllable lighting/background variation.
- Can synthesize rare viewpoints and scale conditions.

## What it does not solve
Synthetic images do not perfectly reproduce real sensor noise, motion blur, compression, clutter, reflections, materials or backgrounds. One mesh also cannot represent all within-class physical variation. Use a small real-camera calibration and held-out validation set before deployment.

## Recommended validation
Render 500–2,000 views per class as an initial experiment, not a guaranteed optimum. Hold out camera poses and random seeds to prevent near-duplicate leakage. Evaluate real-image mAP50-95, one-shot novel-class AP, recall, false positives and latency separately from synthetic metrics.

## Annotation caveats
Boxes are axis-aligned bounds of projected mesh vertices, clipped to the image. This first renderer does not generate pixel masks or account precisely for transparency and partial occlusion. It is a data-generation milestone, not evidence of improved detector accuracy yet.
