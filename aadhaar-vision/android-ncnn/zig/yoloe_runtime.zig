const std = @import("std");
const pipeline = @import("vision_pipeline");
const camera_frame = @import("camera_yuv");
pub const Region = pipeline.Region;

pub const max_image_dimension: usize = 8192;
pub const max_rgb_bytes: usize = 64 * 1024 * 1024;

extern "c" fn yoloe_create(dir: [*:0]const u8, vulkan: c_int, threads: c_int) ?*anyopaque;
extern "c" fn yoloe_destroy(handle: ?*anyopaque) void;
extern "c" fn yoloe_infer(handle: ?*anyopaque, rgb: [*]const u8, rgb_bytes: usize,
    width: c_int, height: c_int, output: [*]f32, output_capacity: usize, output_count: *usize,
    output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int;

/// Returns the required tightly-packed RGB888 buffer length after applying
/// dimension and allocation limits. The helper is testable without NCNN.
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
    pub fn deinit(self: *Inference, allocator: std.mem.Allocator) void {
        allocator.free(self.values);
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
    pub fn infer(self: *Detector, allocator: std.mem.Allocator, rgb: []const u8, width: usize, height: usize) !Inference {
        const required = try rgb888Length(width, height);
        if (rgb.len < required) return error.InvalidImage;
        const capacity: usize = 200_000;
        const out = try allocator.alloc(f32, capacity);
        errdefer allocator.free(out);
        var count: usize = 0;
        var dims = [_]c_int{ 0, 0, 0, 0 };
        var dims_count: c_int = 0;
        const rc = yoloe_infer(self.handle, rgb.ptr, rgb.len, @intCast(width), @intCast(height),
            out.ptr, capacity, &count, &dims, dims.len, &dims_count);
        if (rc != 0) return error.InferenceFailed;
        if (count == 0 or count > out.len or dims_count < 1 or dims_count > dims.len)
            return error.InvalidModelOutput;
        const values = try allocator.realloc(out, count);
        return .{ .values = values, .dimensions = dims, .dimensions_count = @intCast(dims_count) };
    }

    /// Converts Android YUV_420_888 plane data into RGB888, then runs NCNN.
    /// The caller remains responsible for freeing the returned inference.
    pub fn inferYuv420(self: *Detector, allocator: std.mem.Allocator, frame: camera_frame.Yuv420Frame) !Inference {
        const byte_count = try rgb888Length(frame.width, frame.height);
        const rgb = try allocator.alloc(u8, byte_count);
        defer allocator.free(rgb);
        if (!camera_frame.convertToRgb888(frame, rgb)) return error.InvalidCameraFrame;
        return self.infer(allocator, rgb, frame.width, frame.height);
    }
};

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
