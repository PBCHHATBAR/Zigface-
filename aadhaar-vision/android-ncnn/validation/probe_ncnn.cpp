#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdlib>
#include <iostream>
#include <limits>
#include "net.h"

int main(int argc, char** argv) {
    if (argc != 5) {
        std::cerr << "usage: yoloe_model_probe <model.ncnn.param> <model.ncnn.bin> <input-size> <expected-channels>\n";
        return 2;
    }
    const int input_size = std::atoi(argv[3]);
    const int expected_channels = std::atoi(argv[4]);
    if (input_size <= 0 || input_size > 2048 || expected_channels < 5 || expected_channels > 516) {
        std::cerr << "invalid input size or channel count\n";
        return 2;
    }

    ncnn::Net net;
    net.opt.use_vulkan_compute = false;
    net.opt.use_packing_layout = false;
    net.opt.use_fp16_storage = false;
    net.opt.use_fp16_arithmetic = false;
    net.opt.num_threads = 2;

    if (net.load_param(argv[1]) != 0) {
        std::cerr << "NCNN failed to load model.param\n";
        return 3;
    }
    if (net.load_model(argv[2]) != 0) {
        std::cerr << "NCNN failed to load model.bin\n";
        return 4;
    }

    // Match the app's neutral 114/255 RGB fill after normalization.
    ncnn::Mat input(input_size, input_size, 3);
    if (input.empty()) {
        std::cerr << "failed to allocate model input\n";
        return 5;
    }
    input.fill(114.f / 255.f);

    ncnn::Extractor extractor = net.create_extractor();
    if (extractor.input("in0", input) != 0) {
        std::cerr << "NCNN rejected input blob in0\n";
        return 6;
    }
    ncnn::Mat output;
    if (extractor.extract("out0", output) != 0 || output.empty()) {
        std::cerr << "NCNN failed to extract output blob out0\n";
        return 7;
    }
    if (output.elembits() != 32 || output.elempack != 1) {
        std::cerr << "expected scalar FP32 output; got elembits=" << output.elembits()
                  << " elempack=" << output.elempack << "\n";
        return 8;
    }

    const size_t total = output.total();
    const float* values = static_cast<const float*>(output.data);
    if (!values || total == 0 || total % static_cast<size_t>(expected_channels) != 0) {
        std::cerr << "output size " << total << " is not divisible by expected channels "
                  << expected_channels << "\n";
        return 9;
    }

    float minimum = std::numeric_limits<float>::infinity();
    float maximum = -std::numeric_limits<float>::infinity();
    for (size_t i = 0; i < total; ++i) {
        if (!std::isfinite(values[i])) {
            std::cerr << "non-finite output at index " << i << "\n";
            return 10;
        }
        minimum = std::min(minimum, values[i]);
        maximum = std::max(maximum, values[i]);
    }

    std::cout << "NCNN output: dims=" << output.dims
              << " w=" << output.w
              << " h=" << output.h
              << " c=" << output.c
              << " total=" << total
              << " channels_expected=" << expected_channels
              << " anchors=" << (total / static_cast<size_t>(expected_channels))
              << " min=" << minimum
              << " max=" << maximum << "\n";

    // The current Zig decoder reads [channels, anchors] in contiguous
    // channels-first order. NCNN represents that tensor as dims=2, h=channels.
    if (output.dims != 2 || output.h != expected_channels ||
        output.w != static_cast<int>(total / static_cast<size_t>(expected_channels))) {
        std::cerr << "output layout mismatch: Zig decoder requires dims=2, h=4+class_count, w=anchors\n";
        return 11;
    }
    std::cout << "YOLOE NCNN runtime tensor layout: PASS\n";
    return 0;
}
