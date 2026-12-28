# OS-YOLO Nano 2.0 — N-way One-Shot Detector

OS-YOLO is an experimental class-agnostic, single-stage detector with visual support embeddings. It makes new-class registration cheap: add a labelled crop to class memory without retraining detector weights. It does not learn general visual concepts from literally one image; the backbone must first be trained on diverse, representative data.

## Visual Prompt Studio (no-code)

A local browser window is now available for people who do not want to write commands:

    pip install -e ".[studio]"
    setup_and_run_studio.bat

Or run streamlit run studio.py. Upload one reference photo, draw a box, name the object, and register it. Then upload a new image or use the camera to detect saved objects. Optional ChatGPT image analysis can create a grounded visual description; it requires the user's own OpenAI API key and is only called when the user clicks the analysis button. See STUDIO.md.

The Studio uses YOLOE visual prompts. Registration stores the reference image, bounding box and name; it does not retrain model weights. The saved reference is used to condition future inference.

## 2.0 changes

- **N-way episodic meta-learning:** each episode samples multiple classes, one support crop per class, and a different query image per class. Query detections are matched against all N episode supports with cross-entropy.
- **Multi-scale support descriptors:** registration encodes P3/P4/P5 embeddings. Inference compares each detection to the matching scale.
- **Multi-view prototype memory:** retains up to 12 exemplars per class by default instead of collapsing all views into one mean. Old v1 memories with a single prototype vector remain readable and are upgraded when a new example is registered.
- **Teacher-to-student distillation:** objectness, box regression and embedding maps can be distilled from a wider teacher into a narrower mobile student.
- **Prompt-driven open vocabulary:** an optional YOLO-World v2 bridge can detect text-described objects without custom class training, generate reviewed YOLO pseudo-labels, and fine-tune a specialist detector. See ZERO_SHOT_PROMPTING.md.

## Dataset

Use the common YOLO directory layout:

    dataset/images/train/*.jpg
    dataset/labels/train/*.txt

Each label line is class_id center_x center_y width height with normalized coordinates in [0,1]. For N-way training, each eligible class must occur in at least two different images and the dataset must have at least --n-way eligible classes. Split by physical instance or capture session to avoid leakage.

## Install and test

Install a PyTorch build appropriate to your CUDA/CPU environment:

    pip install -e '.[test]'
    pytest -q

For prompt-based detection and auto-labelling, install the optional open-vocabulary backend:

    pip install -e '.[open-vocab]'

For the visual no-code window:

    pip install -e '.[studio]'
    setup_and_run_studio.bat

## Training recipe

First train a teacher (larger backbone):

    python train.py --images dataset/images/train --labels dataset/labels/train --n-way 3 --width 1.0 --epochs 80 --out runs/os_yolo_teacher.pt

Then distil a compact student:

    python train.py --images dataset/images/train --labels dataset/labels/train --n-way 3 --width 0.5 --teacher-weights runs/os_yolo_teacher.pt --distill-weight 0.5 --epochs 80 --out runs/os_yolo_nano.pt

The teacher and student must use the same image size and embedding dimension. Use a held-out validation set to evaluate generalization. For a quick pipeline smoke test, use a tiny labelled dataset with at least two images per class, --n-way 2 --image-size 64 --epochs 1 --episodes-per-epoch 4 --batch-size 1 --workers 0.

## Register one example (or add views)

The --box values are pixel coordinates in the original support image:

    python register.py --weights runs/os_yolo_nano.pt --image samples/drone_front.jpg --box 120 80 340 300 --name MyDrone --memory prototypes.json

Register further angles/lighting examples with the same class name. Memory stores multiple per-view P3/P4/P5 descriptors (up to 12 by default).

## Detect

    python detect.py --weights runs/os_yolo_nano.pt --memory prototypes.json --image samples/test.jpg --out prediction.jpg

Calibrate objectness and similarity thresholds against held-out known and unknown objects; similarity is not a probability.

## Export

    python export_onnx.py --weights runs/os_yolo_nano.pt --out os_yolo.onnx

The graph outputs objectness, box values and embeddings at P3/P4/P5. Prototype memory, cosine matching and NMS remain host-side. The support descriptor is the spatial mean of each level's normalized embedding map, normalized again per level.

## Limitations / honest status

This is a research implementation, not a validated detector. A passing synthetic smoke test only proves code-path execution. There are no real-dataset accuracy, FPS, latency, battery or APK-size results yet. The box loss remains a simple centre-cell Smooth-L1 objective (not full IoU/OTA assignment). The next validation gate is a real dataset with disjoint instances, measuring mAP50-95, novel-class one-shot AP, known/unknown AUROC, latency and RAM on the target Android device.

For a first-time Windows setup, double-click setup_and_run_studio.bat. It creates a virtual environment and installs the dependencies before launching the app.
