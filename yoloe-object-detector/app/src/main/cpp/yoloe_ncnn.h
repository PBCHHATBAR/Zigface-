#pragma once
#include <cstddef>
#include <cstdint>
#ifdef __cplusplus
extern "C" {
#endif
typedef void* yoloe_handle;
yoloe_handle yoloe_create(const char* model_dir, int use_vulkan, int threads);
void yoloe_destroy(yoloe_handle handle);
// rgb must point to tightly packed RGB888 bytes; rgb_bytes is the readable buffer size.
int yoloe_infer(yoloe_handle handle, const uint8_t* rgb, size_t rgb_bytes,
 int width, int height, float* output, size_t output_capacity, size_t* output_count,
 int* output_dims, int dims_capacity, int* dims_count);
#ifdef __cplusplus
}
#endif
