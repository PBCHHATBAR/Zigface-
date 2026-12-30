#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <limits>
#include <new>
#include <vector>
#include "yoloe_zig.h"

namespace {
constexpr size_t kRawCapacity = 200000;
constexpr size_t kMaxDecodedBoxes = 512;
constexpr size_t kBoxStride = 6;

const uint8_t* directBytes(JNIEnv* env, jobject buffer, size_t* length) {
    if (!buffer || !length) return nullptr;
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (capacity <= 0 || static_cast<unsigned long long>(capacity) >
            static_cast<unsigned long long>(std::numeric_limits<size_t>::max())) {
        return nullptr;
    }
    auto* address = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!address) return nullptr;
    *length = static_cast<size_t>(capacity);
    return address;
}

jfloatArray emptyResult(JNIEnv* env) {
    return env->NewFloatArray(0);
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_zigface_YoloeNcnn_nativeCreate(
    JNIEnv* env, jobject /*thiz*/, jstring model_directory,
    jboolean use_vulkan, jint threads) {
    if (!model_directory) return 0;
    const char* path = env->GetStringUTFChars(model_directory, nullptr);
    if (!path) return 0;
    void* detector = zig_yoloe_create(path, use_vulkan == JNI_TRUE ? 1 : 0,
                                      std::max(1, std::min(threads, 8)));
    env->ReleaseStringUTFChars(model_directory, path);
    return reinterpret_cast<jlong>(detector);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_zigface_YoloeNcnn_nativeDestroy(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    if (handle != 0) zig_yoloe_destroy(reinterpret_cast<void*>(handle));
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_zigface_YoloeNcnn_nativeDetectYuv420(
    JNIEnv* env, jobject /*thiz*/, jlong handle,
    jobject y_buffer, jint y_row_stride, jint y_pixel_stride,
    jobject u_buffer, jint u_row_stride, jint u_pixel_stride,
    jobject v_buffer, jint v_row_stride, jint v_pixel_stride,
    jint width, jint height, jint class_count, jint input_size,
    jfloat confidence_threshold, jfloat iou_threshold) {
    if (handle == 0 || width <= 0 || height <= 0 || class_count <= 0 ||
        class_count > 512 || input_size <= 0 || input_size > 2048 ||
        y_row_stride <= 0 || y_pixel_stride <= 0 ||
        u_row_stride <= 0 || u_pixel_stride <= 0 ||
        v_row_stride <= 0 || v_pixel_stride <= 0) {
        return emptyResult(env);
    }

    size_t y_length = 0, u_length = 0, v_length = 0;
    const uint8_t* y = directBytes(env, y_buffer, &y_length);
    const uint8_t* u = directBytes(env, u_buffer, &u_length);
    const uint8_t* v = directBytes(env, v_buffer, &v_length);
    if (!y || !u || !v) return emptyResult(env);

    try {
        std::vector<float> raw(kRawCapacity);
        int dimensions[4] = {0, 0, 0, 0};
        int dimensions_count = 0;
        size_t raw_count = 0;
        const int infer_status = zig_yoloe_infer_yuv420(
            reinterpret_cast<void*>(handle),
            y, y_length, static_cast<size_t>(y_row_stride), static_cast<size_t>(y_pixel_stride),
            u, u_length, static_cast<size_t>(u_row_stride), static_cast<size_t>(u_pixel_stride),
            v, v_length, static_cast<size_t>(v_row_stride), static_cast<size_t>(v_pixel_stride),
            width, height, raw.data(), raw.size(), &raw_count,
            dimensions, 4, &dimensions_count);
        if (infer_status != 0 || raw_count == 0 || raw_count > raw.size() ||
            dimensions_count < 1 || dimensions_count > 4) {
            return emptyResult(env);
        }

        const size_t channels = static_cast<size_t>(class_count) + 4u;
        if (raw_count % channels != 0) return emptyResult(env);
        const size_t anchors = raw_count / channels;
        if (anchors == 0 || anchors > 100000) return emptyResult(env);

        std::vector<float> decoded(kMaxDecodedBoxes * kBoxStride);
        size_t box_count = 0;
        const int decode_status = zig_yoloe_decode(
            raw.data(), raw_count, static_cast<size_t>(class_count), anchors,
            static_cast<size_t>(input_size), static_cast<size_t>(input_size),
            static_cast<size_t>(width), static_cast<size_t>(height),
            confidence_threshold, iou_threshold,
            decoded.data(), decoded.size(), &box_count);
        if (decode_status != 0 || box_count > kMaxDecodedBoxes) return emptyResult(env);

        const size_t value_count = box_count * kBoxStride;
        if (value_count > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
            return emptyResult(env);
        }
        jfloatArray result = env->NewFloatArray(static_cast<jsize>(value_count));
        if (!result || value_count == 0) return result;
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(value_count), decoded.data());
        if (env->ExceptionCheck()) return nullptr;
        return result;
    } catch (const std::bad_alloc&) {
        return emptyResult(env);
    } catch (...) {
        return emptyResult(env);
    }
}
