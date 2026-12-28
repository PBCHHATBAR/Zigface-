# Android / Zig deployment contract — OS-YOLO Nano 2.0

This milestone improves Python training and host-side matching. It does not include Zig inference bindings or an APK.

## Detector graph

Input: RGB float32 NCHW tensor normalized to [0,1], fixed image_size (default 320).

ONNX output tensors, in order:
- p3_objectness, p3_box, p3_embedding
- p4_objectness, p4_box, p4_embedding
- p5_objectness, p5_box, p5_embedding

Box channels: dx, dy, log(width * grid_width), log(height * grid_height). Apply sigmoid to objectness and dx/dy. Decode normalized center as ((cell_x + dx)/grid_width, (cell_y + dy)/grid_height) and normalized size as exp(clamp(log_wh,-8,8))/grid_width_or_height.

## Memory v2

prototypes.json has format os-yolo-memory-v2; classes maps each class name to {count, exemplars}. Each exemplar is a 3-by-D array: first row P3, second P4, third P5. Rows are L2-normalized. At inference select the corresponding level row, compute cosine similarity against all saved exemplars of each class, take the maximum per class, then choose the best class. If the maximum is below the calibrated threshold, emit unknown.

Legacy v1 entries containing one prototype vector of shape [D] are accepted by Python and replicated across three scales during loading. New registration writes v2.

## Zig integration direction

Zig owns image conversion/preprocessing, memory JSON parsing, vector similarity, thresholding, NMS and app-facing APIs. Graph execution can initially use ONNX Runtime Mobile through its C API. That is a native C ABI option, not a pure-Zig ONNX runtime; the Java-free Android build must be confirmed in the actual project toolchain. Keep a golden-image parity test comparing Python and native output boxes, scores, labels and embedding similarities before enabling camera inference.
