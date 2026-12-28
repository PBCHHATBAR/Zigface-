# Zero-shot prompting and automatic YOLO training

OS-YOLO's original visual prototype embeddings are not text embeddings. Passing a sentence directly to those embeddings would not create reliable zero-shot detection. This milestone therefore adds a pretrained open-vocabulary YOLO-World bridge: its vision-language detector understands text prompts and can generate candidate boxes without class-specific training. The same boxes can be saved as ordinary YOLO labels and reviewed before fine-tuning.

## 1. Install the optional backend

From this directory:

    pip install -e '.[open-vocab]'

The first run downloads the selected pretrained YOLO-World weights. The default is `yolov8s-worldv2.pt`.

## 2. Detect immediately from a prompt (no custom training)

One class:

    python prompt_detect.py --image samples/frame.jpg --prompt "a red fire extinguisher with a black hose and a pressure gauge" --out runs/fire_extinguisher.jpg

Multiple distinct classes:

    python prompt_detect.py --image samples/frame.jpg --prompt "a person wearing a yellow safety helmet" --prompt "a red fire extinguisher" --out runs/safety.jpg

Each `--prompt` is one target class. A descriptive phrase may include visible colour, shape, material, attached parts, and context. Do not enter several synonyms as separate classes for the same object; they can create duplicate labels.

## 3. Create a training dataset from unlabelled images

Put varied images in one folder, then run:

    python prompt_autolabel.py --images ./unlabelled_images --prompt "a red fire extinguisher with a black hose and pressure gauge" --out ./runs/fire_extinguisher --confidence 0.35

For multiple targets, repeat `--prompt` once per class. The script writes:

    runs/fire_extinguisher/dataset/
      images/train/
      images/val/
      labels/train/
      labels/val/
      data.yaml
      prompt_manifest.json

This is **pseudo-labelling**, not guaranteed ground truth. Open the images and correct/remove wrong boxes in the generated labels before training. Include empty/background images and varied distance, lighting, viewpoint, and clutter. Keep validation images from different capture sessions or physical instances where possible; a random split alone can leak near-duplicate frames.

Use `--overwrite` only when you intentionally want to recreate the generated dataset.

## 4. Fine-tune after reviewing the labels

    python prompt_train.py --data ./runs/fire_extinguisher/dataset/data.yaml --model yolov8s-worldv2.pt --epochs 50 --imgsz 640 --batch 8

The best checkpoint is normally written beneath:

    runs/prompt_finetune/prompt_model/weights/best.pt

The exact directory can change if you override `--project` or `--name`. Evaluate the checkpoint on manually labelled images that were not used for pseudo-labelling or training. Pseudo-label fine-tuning can reinforce teacher mistakes, so it is not guaranteed to improve accuracy.

## Optional ChatGPT prompt compiler

You can ask a language model to improve a vague request before using it with the detector:

> Convert my object-search request into one concise, visually grounded detector prompt per distinct object class. Include only observable appearance cues such as shape, colour, material, parts, and distinguishing markings. Do not infer hidden properties or invent details. Do not create duplicate synonym classes. Return the prompts as a numbered list, one prompt per object.

Copy each resulting line into a separate `--prompt` argument. ChatGPT is helping formulate the words; YOLO-World's pretrained vision-language model performs the actual image detection.

## How this fits OS-YOLO

- **Prompt-only detection:** uses the pretrained YOLO-World model and does not train a new model.
- **Automatic labels:** turns its detections into standard YOLO-format boxes.
- **Fine-tuning:** specialises a pretrained YOLO-World checkpoint using reviewed boxes.
- **Existing OS-YOLO episodic trainer:** its current N-way loss still needs at least two eligible classes, with at least two images per class. The new YOLO-World fine-tuning path supports a single target class.

This milestone is a Python research workflow. It does not yet convert the text-conditioned model into the Zig/Android runtime or establish APK size, mobile latency, or real-world accuracy. YOLO-World v2 is the selected export-capable family, but export and on-device inference must be validated separately on the target device.
