# Android / Zig deployment contract — next milestone

This folder records the Python-to-native boundary. This milestone does not include a Zig inference runtime or APK.

Input tensor: images, float32 NCHW, RGB values in [0,1], fixed 320x320 spatial profile.

ONNX outputs, in order:
- p3_objectness, p3_box, p3_embedding
- p4_objectness, p4_box, p4_embedding
- p5_objectness, p5_box, p5_embedding

Box values are dx, dy, log(width * grid_width), log(height * grid_height). Apply sigmoid to objectness and dx/dy. Decode center as ((cell_x + dx)/grid_width, (cell_y + dy)/grid_height); decode width/height as exp(clamp(log_wh,-8,8))/grid_width_or_height. The embedding is read at the same cell and compared with normalized JSON prototypes using cosine similarity.

Recommended Android direction: Zig owns image preprocessing, prototype memory, post-processing and app-facing APIs; use a supported native runtime such as ONNX Runtime Mobile through its C API for graph execution. A pure-Zig ONNX runtime is not supplied here. Verify ONNX Runtime output parity before calling this Java-free or APK-ready.
