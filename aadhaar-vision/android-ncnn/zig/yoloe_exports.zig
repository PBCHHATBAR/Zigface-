const std = @import("std");
const runtime = @import("yoloe_runtime");
const camera_frame = @import("camera_yuv");
const allocator = std.heap.page_allocator;

fn fromHandle(handle: ?*anyopaque) ?*runtime.Detector {
    const raw = handle orelse return null;
    return @ptrCast(@alignCast(raw));
}

fn copyInference(result: *runtime.Inference, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int {
    if (dims_capacity < 0 or output_capacity < result.values.len or
        @as(usize, @intCast(dims_capacity)) < result.dimensions_count)
        return -1;
    @memcpy(output[0..result.values.len], result.values);
    @memcpy(output_dims[0..result.dimensions_count], result.dimensions[0..result.dimensions_count]);
    output_count.* = result.values.len;
    dims_count.* = @intCast(result.dimensions_count);
    return 0;
}

/// C ABI: create/destroy a long-lived detector. The model directory must contain
/// model.ncnn.param and model.ncnn.bin.
export fn zig_yoloe_create(model_dir: ?[*:0]const u8, use_vulkan: c_int, threads: c_int) ?*anyopaque {
    const path = model_dir orelse return null;
    const bounded_threads: u8 = @intCast(@max(1, @min(threads, 255)));
    const instance = allocator.create(runtime.Detector) catch return null;
    instance.* = runtime.Detector.init(path, use_vulkan != 0, bounded_threads) catch {
        allocator.destroy(instance);
        return null;
    };
    return instance;
}

export fn zig_yoloe_destroy(handle: ?*anyopaque) void {
    const detector = fromHandle(handle) orelse return;
    detector.deinit();
    allocator.destroy(detector);
}

/// C ABI inference entry point for tightly packed RGB888 frames.

/// Decode a raw channels-first YOLO tensor into flattened normalized boxes.
/// Each output row is [x1, y1, x2, y2, confidence, class_id].
export fn zig_yoloe_decode(raw_data: ?[*]const f32, raw_count: usize,
    class_count: usize, anchor_count: usize,
    input_width: usize, input_height: usize, image_width: usize, image_height: usize,
    confidence_threshold: f32, iou_threshold: f32,
    output: ?[*]f32, output_capacity: usize, output_count: ?*usize) c_int {
    const raw = raw_data orelse return -1;
    const destination = output orelse return -1;
    const count_ptr = output_count orelse return -1;
    if (class_count == 0 or class_count > 512 or anchor_count == 0 or anchor_count > 100_000)
        return -2;
    if (input_width == 0 or input_height == 0 or image_width == 0 or image_height == 0 or
        input_width > runtime.max_image_dimension or input_height > runtime.max_image_dimension or
        image_width > runtime.max_image_dimension or image_height > runtime.max_image_dimension)
        return -2;
    if (!std.math.isFinite(confidence_threshold) or !std.math.isFinite(iou_threshold) or
        confidence_threshold < 0 or confidence_threshold > 1 or iou_threshold < 0 or iou_threshold > 1)
        return -2;
    const channels = std.math.add(usize, class_count, 4) catch return -2;
    const needed = std.math.mul(usize, anchor_count, channels) catch return -2;
    if (raw_count < needed) return -2;

    var regions: [512]runtime.Region = undefined;
    const found = runtime.decode(raw[0..raw_count], class_count, anchor_count,
        input_width, input_height, image_width, image_height,
        confidence_threshold, iou_threshold, &regions);
    const required = std.math.mul(usize, found, 6) catch return -2;
    if (output_capacity < required) return -3;
    for (regions[0..found], 0..) |region, index| {
        const base = index * 6;
        destination[base + 0] = region.x1;
        destination[base + 1] = region.y1;
        destination[base + 2] = region.x2;
        destination[base + 3] = region.y2;
        destination[base + 4] = region.score;
        destination[base + 5] = @floatFromInt(region.class_id);
    }
    count_ptr.* = found;
    return 0;
}

export fn zig_yoloe_infer_rgb(handle: ?*anyopaque, rgb_data: ?[*]const u8, rgb_bytes: usize,
    width: c_int, height: c_int, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int {
    const detector = fromHandle(handle) orelse return -1;
    const pixels = rgb_data orelse return -2;
    if (width <= 0 or height <= 0 or rgb_bytes > runtime.max_rgb_bytes) return -3;
    var result = detector.infer(allocator, pixels[0..rgb_bytes], @intCast(width), @intCast(height)) catch return -4;
    defer result.deinit(allocator);
    return copyInference(&result, output, output_capacity, output_count, output_dims, dims_capacity, dims_count);
}

/// C ABI inference entry point for Android YUV_420_888 planes with native strides.
export fn zig_yoloe_infer_yuv420(handle: ?*anyopaque,
    y_data: ?[*]const u8, y_len: usize, y_row_stride: usize, y_pixel_stride: usize,
    u_data: ?[*]const u8, u_len: usize, u_row_stride: usize, u_pixel_stride: usize,
    v_data: ?[*]const u8, v_len: usize, v_row_stride: usize, v_pixel_stride: usize,
    width: c_int, height: c_int, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int {
    const detector = fromHandle(handle) orelse return -1;
    const y_ptr = y_data orelse return -2;
    const u_ptr = u_data orelse return -2;
    const v_ptr = v_data orelse return -2;
    if (width <= 0 or height <= 0) return -3;

    const frame = camera_frame.Yuv420Frame{
        .width = @intCast(width),
        .height = @intCast(height),
        .y = .{ .data = y_ptr[0..y_len], .row_stride = y_row_stride, .pixel_stride = y_pixel_stride },
        .u = .{ .data = u_ptr[0..u_len], .row_stride = u_row_stride, .pixel_stride = u_pixel_stride },
        .v = .{ .data = v_ptr[0..v_len], .row_stride = v_row_stride, .pixel_stride = v_pixel_stride },
    };
    var result = detector.inferYuv420(allocator, frame) catch return -4;
    defer result.deinit(allocator);
    return copyInference(&result, output, output_capacity, output_count, output_dims, dims_capacity, dims_count);
}
