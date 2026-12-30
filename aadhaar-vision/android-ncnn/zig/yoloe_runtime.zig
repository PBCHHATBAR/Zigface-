const std = @import("std");
const pipeline = @import("vision_pipeline");
const camera_frame = @import("camera_yuv");
pub const Region = pipeline.Region;
const allocator = std.heap.page_allocator;

pub const max_image_dimension: usize = 8192;
pub const max_rgb_bytes: usize = 64 * 1024 * 1024;

extern "c" fn yoloe_create(dir: [*:0]const u8, vulkan: c_int, threads: c_int) ?*anyopaque;
extern "c" fn yoloe_destroy(handle: ?*anyopaque) void;
extern "c" fn yoloe_infer(handle: ?*anyopaque, rgb: [*]const u8, rgb_bytes: usize,
    width: c_int, height: c_int, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int;

/// Returns the required tightly-packed RGB888 buffer length after applying
/// dimension and allocation limits.
pub fn rgb888Length(width: usize, height: usize) error{InvalidImage}!usize {
    if (width == 0 or height == 0 or width > max_image_dimension or height > max_image_dimension)
        return error.InvalidImage;
    const pixels = std.math.mul(usize, width, height) catch return error.InvalidImage;
    const bytes = std.math.mul(usize, pixels, 3) catch return error.InvalidImage;
    if (bytes > max_rgb_bytes) return error.InvalidImage;
    return bytes;
}

pub const Inference = struct {
    values: []f32,
    /// [rank, width, height, channels] from ncnn::Mat.
    dimensions: [4]c_int,
    dimensions_count: usize,
    pub fn deinit(self: *Inference, memory: std.mem.Allocator) void {
        memory.free(self.values);
        self.values = &.{};
    }
};

pub const Detector = struct {
    handle: ?*anyopaque,

    pub fn init(dir: [*:0]const u8, use_vulkan: bool, threads: u8) !Detector {
        const h = yoloe_create(dir, @intFromBool(use_vulkan), threads);
        if (h == null) return error.ModelLoadFailed;
        return .{ .handle = h };
    }

    pub fn deinit(self: *Detector) void {
        yoloe_destroy(self.handle);
        self.handle = null;
    }

    pub fn infer(self: *Detector, memory: std.mem.Allocator, rgb: []const u8, width: usize, height: usize) !Inference {
        const required = try rgb888Length(width, height);
        if (rgb.len < required) return error.InvalidImage;
        const capacity: usize = 200_000;
        const out = try memory.alloc(f32, capacity);
        errdefer memory.free(out);
        var count: usize = 0;
        var dims = [_]c_int{ 0, 0, 0, 0 };
        var dims_count: c_int = 0;
        const rc = yoloe_infer(self.handle, rgb.ptr, rgb.len, @intCast(width), @intCast(height),
            out.ptr, capacity, &count, &dims, dims.len, &dims_count);
        if (rc != 0) return error.InferenceFailed;
        if (count == 0 or count > out.len or dims_count < 1 or dims_count > dims.len)
            return error.InvalidModelOutput;
        const values = try memory.realloc(out, count);
        return .{ .values = values, .dimensions = dims, .dimensions_count = @intCast(dims_count) };
    }

    /// Converts Android YUV_420_888 plane data into RGB888, then runs NCNN.
    pub fn inferYuv420(self: *Detector, memory: std.mem.Allocator, frame: camera_frame.Yuv420Frame) !Inference {
        const byte_count = try rgb888Length(frame.width, frame.height);
        const rgb = try memory.alloc(u8, byte_count);
        defer memory.free(rgb);
        if (!camera_frame.convertToRgb888(frame, rgb)) return error.InvalidCameraFrame;
        return self.infer(memory, rgb, frame.width, frame.height);
    }
};

/// Copy an owned inference result into caller-owned C buffers.
/// Returns a negative code when the caller's output buffers are too small.
fn copyInference(result: *Inference, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int {
    if (output_capacity < result.values.len or dims_capacity < 0 or
        @as(usize, @intCast(dims_capacity)) < result.dimensions_count)
        return -1;
    @memcpy(output[0..result.values.len], result.values);
    @memcpy(output_dims[0..result.dimensions_count], result.dimensions[0..result.dimensions_count]);
    output_count.* = result.values.len;
    dims_count.* = @intCast(result.dimensions_count);
    return 0;
}

fn fromHandle(handle: ?*anyopaque) ?*Detector {
    const raw = handle orelse return null;
    return @ptrCast(@alignCast(raw));
}

/// C ABI: create/destroy a long-lived detector. The model directory must contain
/// model.ncnn.param and model.ncnn.bin.
export fn zig_yoloe_create(model_dir: ?[*:0]const u8, use_vulkan: c_int, threads: c_int) ?*anyopaque {
    const path = model_dir orelse return null;
    const bounded_threads: u8 = @intCast(@max(1, @min(threads, 255)));
    const instance = allocator.create(Detector) catch return null;
    instance.* = Detector.init(path, use_vulkan != 0, bounded_threads) catch {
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

/// C ABI inference entry point for tightly packed RGB888 camera frames.
export fn zig_yoloe_infer_rgb(handle: ?*anyopaque, rgb_data: ?[*]const u8, rgb_bytes: usize,
    width: c_int, height: c_int, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int {
    const detector = fromHandle(handle) orelse return -1;
    const pixels = rgb_data orelse return -2;
    if (width <= 0 or height <= 0 or rgb_bytes > max_rgb_bytes) return -3;
    var result = detector.infer(allocator, pixels[0..rgb_bytes], @intCast(width), @intCast(height)) catch return -4;
    defer result.deinit(allocator);
    return copyInference(&result, output, output_capacity, output_count, output_dims, dims_capacity, dims_count);
}

/// C ABI inference entry point for Android YUV_420_888 planes with their native strides.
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

/// Only use after checking manifest class_count and output tensor dimensions.
pub fn decode(raw: []const f32, classes: usize, anchors: usize, iw: usize, ih: usize,
    w: usize, h: usize, conf: f32, iou: f32, regions: []Region) usize {
    return pipeline.decodeYolo(raw, classes, anchors, .channels_first, iw, ih, w, h, conf, iou, regions);
}

test "shared YOLO decoder is visible" {
    try std.testing.expect(@hasDecl(pipeline, "decodeYolo"));
    try std.testing.expect(@sizeOf(Region) > 0);
}

test "RGB888 buffer length is checked and bounded" {
    try std.testing.expectEqual(@as(usize, 1920 * 1080 * 3), try rgb888Length(1920, 1080));
    try std.testing.expectError(error.InvalidImage, rgb888Length(0, 720));
    try std.testing.expectError(error.InvalidImage, rgb888Length(max_image_dimension + 1, 720));
    try std.testing.expectError(error.InvalidImage, rgb888Length(8192, 8192));
}

test "C ABI exports are present" {
    try std.testing.expect(@hasDecl(@This(), "zig_yoloe_create"));
    try std.testing.expect(@hasDecl(@This(), "zig_yoloe_infer_rgb"));
    try std.testing.expect(@hasDecl(@This(), "zig_yoloe_infer_yuv420"));
}
