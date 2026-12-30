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
