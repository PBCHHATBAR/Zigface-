# Aadhaar Vision Trainer (Android-friendly)

This is a static, browser-based annotation and training-preparation interface intended for use from an Android phone.

## Open the trainer

The page is self-contained and has no external JavaScript dependencies. It supports JPG, JPEG, PNG, WEBP and BMP images.

For a hosted link, merge the feature branch into the repository's default branch, set **Settings → Pages → Build and deployment → Source: GitHub Actions** (where Pages is available for the repository), then run **Actions → Publish Aadhaar Trainer (GitHub Pages)**. The deployment job prints the live site URL. Until then, the HTML file can be downloaded and opened locally in a browser.

Open `index.html` in a modern browser. The page has no server-side upload endpoint and uses only browser APIs. It can be run from a static host or saved and opened locally. If opening a local HTML file is blocked by the browser/file manager, serve this directory from a trusted static host; the page does not need a backend.

## Workflow

1. Choose multiple image files from the phone.
2. Select a field class and draw a box around each region. The class IDs exactly match `../detector/dataset.yaml`.
3. Assign each image to Training, Validation or Test. Keep different source cards in different splits; do not place near-duplicate photographs of the same card across splits.
4. Export `aadhaar-yolo-dataset.zip`. ZIP creation happens locally in the browser. It contains images, YOLO TXT labels and a dataset YAML.
5. Download the generated Colab notebook and upload both files to a Colab runtime. The notebook fine-tunes a pretrained nano detector, evaluates on Test when present (otherwise Validation), exports ONNX, and optionally attempts INT8 LiteRT/TFLite. The model package intentionally excludes the training images.
6. Optional: download the YOLOE visual-prompt notebook. It uses the training annotations as visual examples and writes suggested boxes plus preview overlays for Validation/Test images. This is prompt-based inference, not training. Review all proposed labels before using them.

## Privacy warning

The browser interface keeps images in the current tab until the user explicitly exports the dataset ZIP. Exporting creates a local download. Uploading that ZIP into Colab transfers its contents to a Google-hosted runtime. Use fictional, masked or properly authorized data only; do not upload unmasked Aadhaar numbers or identity details unless the data handling has been approved under the applicable law and policy. Never commit identity images, annotations, OCR text, QR payloads or trained weights to a public repository or public CI artifact.

The browser UI is an annotation/export tool. Model training runs in Colab's remote runtime, not on the Android handset. A generated notebook does not guarantee Colab GPU availability; it falls back to CPU when CUDA is unavailable. YOLOE suggestions are not verified ground truth.

## Model settings

The generated trainer defaults to the branch's current YOLO11n baseline, with selectable YOLO26n, a small batch, frozen early layers and early stopping. These settings are starting points, not accuracy guarantees. Validate with a source-disjoint holdout set and inspect class-wise metrics before deployment.

## Licensing

Review the Ultralytics license terms that apply to the selected model, code and distribution before using or redistributing the resulting application/model.
