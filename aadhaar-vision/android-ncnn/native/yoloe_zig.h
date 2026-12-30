#pragma once
#include <cstddef>
#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

// Zig-owned native detector. Model directory must contain model.ncnn.param/bin.
void* zig_yoloe_create(const char* model_dir, int use_vulkan, int threads);
void zig_yoloe_destroy(void* detector);

// Output dimensions are [rank, width, height, channels], with dims_count
// indicating the valid prefix length. RGB input must be packed RGB888.
int zig_yoloe_infer_rgb(void* detector, const uint8_t* rgb_data, size_t rgb_bytes,
    int width, int height, float* output, size_t output_capacity, size_t* output_count,
    int* output_dims, int dims_capacity, int* dims_count);

// Decode channels-first raw YOLO output into normalized [x1,y1,x2,y2,confidence,class_id] rows.
// Tensor layout/score semantics must be verified against the exported checkpoint first.
int zig_yoloe_decode(const float* raw_data, size_t raw_count,
    size_t class_count, size_t anchor_count,
    size_t input_width, size_t input_height, size_t image_width, size_t image_height,
    float confidence_threshold, float iou_threshold,
    float* output, size_t output_capacity, size_t* output_count);

// Native Android YUV_420_888 planes; each plane may have independent row/pixel strides.
int zig_yoloe_infer_yuv420(void* detector,
    const uint8_t* y_data, size_t y_len, size_t y_row_stride, size_t y_pixel_stride,
    const uint8_t* u_data, size_t u_len, size_t u_row_stride, size_t u_pixel_stride,
    const uint8_t* v_data, size_t v_len, size_t v_row_stride, size_t v_pixel_stride,
    int width, int height, float* output, size_t output_capacity, size_t* output_count,
    int* output_dims, int dims_capacity, int* dims_count);

#ifdef __cplusplus
}
#endif
