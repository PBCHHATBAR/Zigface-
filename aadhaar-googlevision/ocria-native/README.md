# OCRia-nano-1 Android bridge

This JNI crate runs the OCRia-nano-1 model stack on Android CPU through OAR OCR and ONNX Runtime.

- OAR OCR runtime: Apache-2.0, pinned to `e3089d05edf0161237f8d6d70e41f622b11e8488`.
- Model weights: LlamaIndex OCRia-nano-1, pinned to Hugging Face revision `53d45fe6803a568deedb081550c2fdb97cc99f97`.
- ONNX Runtime: loaded dynamically from the Android ONNX Runtime AAR; no cloud OCR endpoint is used.
- Only the OCR model files are packaged. The optional 17 MB LayoutNet model is not needed for the Aadhaar card fields.

The app passes the YOLO-isolated card RGB pixels to this library. The OCR text is then passed unchanged into the existing Zig `parseOcrText` JNI validator.
