# OS-YOLO — One-Shot Visual Prompt Detector

This is an experimental, class-agnostic, single-stage detector with a visual embedding head. It separates foundation training from adding a new class:

1. Train the detector and metric embedding on a diverse YOLO-format dataset using support/query episodes.
2. Register a new class by encoding one labelled crop and saving its prototype.
3. Detect candidate boxes with the YOLO-style heads, then name candidates by cosine similarity to saved prototypes.

Adding a class does not update model weights. The model still needs broad pretraining/meta-training; a single support image cannot teach unseen views or appearance variation from nothing.

## Architecture

RGB -> tiny depthwise CNN -> P3/P4/P5 feature pyramid -> class-agnostic objectness + box + embedding heads. Candidate embeddings are matched against an external prototype memory. Low-similarity objects are marked unknown.

## Dataset format

    dataset/images/train/*.jpg
    dataset/labels/train/*.txt

Each label row is: class_id center_x center_y width height. Coordinates are normalized to 0..1. Every train class used by the episodic sampler must appear in at least two different images.

## Install

Install a PyTorch build suitable for the machine, then run:

    pip install -e .

## Train

    python train.py --images dataset/images/train --labels dataset/labels/train --epochs 80 --batch-size 8 --image-size 320 --out runs/os_yolo.pt

For a smoke run, use --epochs 1 --episodes-per-epoch 16 --batch-size 2 --workers 0.

## Register a class

The box uses pixel coordinates in the original support image:

    python register.py --weights runs/os_yolo.pt --image samples/drone.jpg --box 120 80 340 300 --name MyDrone --memory prototypes.json

Repeat with additional views to update the normalized running-mean prototype.

## Detect

    python detect.py --weights runs/os_yolo.pt --memory prototypes.json --image samples/test.jpg --out prediction.jpg

Calibrate objectness and similarity thresholds on a held-out validation set.

## Export

    python export_onnx.py --weights runs/os_yolo.pt --out os_yolo.onnx

The ONNX model exposes objectness, raw box values, and embeddings for P3/P4/P5. Prototype memory and post-processing remain application-side.

## Status and limitations

This is a research baseline, not a trained model. No accuracy, FPS, APK-size, or power claims are made. The current training pipeline uses basic resize augmentation and a simple center assignment/loss. Serious training still needs stronger geometric/colour augmentation, multi-positive assignment, IoU loss, hard-negative mining, validation/calibration, and testing on unseen physical instances. Android/Zig runtime integration is not included in this milestone. The deployment README records the ONNX tensor contract for that next phase.
