const std = @import("std");

pub const Plane = struct {
    data: []const u8,
    row_stride: usize,
    pixel_stride: usize,
};

pub const Yuv420Frame = struct {
    width: usize,
    height: usize,
    y: Plane,
    u: Plane,
    v: Plane,
};

pub const max_rgb_bytes: usize = 64 * 1024 * 1024;

fn checkedBytes(width: usize, height: usize, channels: usize) ?usize {
    const samples = std.math.mul(usize, width, height) catch return null;
    return std.math.mul(usize, samples, channels) catch return null;
}

fn validPlane(plane: Plane, width: usize, height: usize) bool {
    if (width == 0 or height == 0 or plane.row_stride == 0 or plane.pixel_stride == 0)
        return false;

    const last_col = std.math.mul(usize, width - 1, plane.pixel_stride) catch return false;
    if (plane.row_stride <= last_col) return false;

    const last_row = std.math.mul(usize, height - 1, plane.row_stride) catch return false;
    const last_sample = std.math.add(usize, last_row, last_col) catch return false;
    const required = std.math.add(usize, last_sample, 1) catch return false;
    return plane.data.len >= required;
}

fn sample(plane: Plane, x: usize, y: usize) u8 {
    return plane.data[y * plane.row_stride + x * plane.pixel_stride];
}

fn clampByte(value: i32) u8 {
    return @intCast(@max(0, @min(255, value)));
}

/// Convert Android-style YUV_420_888 planes to tightly-packed RGB888.
/// Handles independent row/pixel strides, including interleaved chroma planes.
/// Uses the conventional BT.601 limited-range YUV-to-RGB conversion.
pub fn convertToRgb888(frame: Yuv420Frame, destination: []u8) bool {
    if (frame.width == 0 or frame.height == 0 or frame.width > 8192 or frame.height > 8192)
        return false;

    const chroma_width = frame.width / 2 + frame.width % 2;
    const chroma_height = frame.height / 2 + frame.height % 2;
    const expected = checkedBytes(frame.width, frame.height, 3) orelse return false;
    if (expected > max_rgb_bytes or destination.len < expected) return false;

    if (!validPlane(frame.y, frame.width, frame.height) or
        !validPlane(frame.u, chroma_width, chroma_height) or
        !validPlane(frame.v, chroma_width, chroma_height))
        return false;

    for (0..frame.height) |row| {
        for (0..frame.width) |col| {
            const y_value: i32 = @intCast(sample(frame.y, col, row));
            const u_value: i32 = @intCast(sample(frame.u, col / 2, row / 2));
            const v_value: i32 = @intCast(sample(frame.v, col / 2, row / 2));

            const c = @max(0, y_value - 16);
            const d = u_value - 128;
            const e = v_value - 128;
            const red = @divFloor(298 * c + 409 * e + 128, 256);
            const green = @divFloor(298 * c - 100 * d - 208 * e + 128, 256);
            const blue = @divFloor(298 * c + 516 * d + 128, 256);

            const out = (row * frame.width + col) * 3;
            destination[out] = clampByte(red);
            destination[out + 1] = clampByte(green);
            destination[out + 2] = clampByte(blue);
        }
    }
    return true;
}

test "limited range YUV converts black and white correctly" {
    const y = [_]u8{ 16, 235, 16, 235 };
    const u = [_]u8{128};
    const v = [_]u8{128};
    const frame = Yuv420Frame{
        .width = 2,
        .height = 2,
        .y = .{ .data = &y, .row_stride = 2, .pixel_stride = 1 },
        .u = .{ .data = &u, .row_stride = 1, .pixel_stride = 1 },
        .v = .{ .data = &v, .row_stride = 1, .pixel_stride = 1 },
    };
    var rgb: [12]u8 = undefined;
    try std.testing.expect(convertToRgb888(frame, &rgb));
    try std.testing.expectEqualSlices(u8, &[_]u8{ 0, 0, 0, 255, 255, 255 }, rgb[0..6]);
}

test "honors chroma row and pixel strides" {
    const y = [_]u8{ 81, 81, 81, 81 };
    const uv = [_]u8{ 90, 240 };
    const frame = Yuv420Frame{
        .width = 2,
        .height = 2,
        .y = .{ .data = &y, .row_stride = 2, .pixel_stride = 1 },
        .u = .{ .data = uv[0..1], .row_stride = 1, .pixel_stride = 1 },
        .v = .{ .data = uv[1..2], .row_stride = 1, .pixel_stride = 1 },
    };
    var rgb: [12]u8 = undefined;
    try std.testing.expect(convertToRgb888(frame, &rgb));
    try std.testing.expect(rgb[0] > 240);
    try std.testing.expect(rgb[1] < 10);
    try std.testing.expect(rgb[2] < 10);
}

test "rejects truncated planes, invalid strides and small output buffers" {
    const y = [_]u8{ 16, 16, 16 };
    const u = [_]u8{128};
    const v = [_]u8{128};
    const frame = Yuv420Frame{
        .width = 2,
        .height = 2,
        .y = .{ .data = &y, .row_stride = 2, .pixel_stride = 1 },
        .u = .{ .data = &u, .row_stride = 1, .pixel_stride = 1 },
        .v = .{ .data = &v, .row_stride = 1, .pixel_stride = 1 },
    };
    var rgb: [12]u8 = undefined;
    try std.testing.expect(!convertToRgb888(frame, &rgb));
    try std.testing.expect(!convertToRgb888(frame, rgb[0..6]));

    var bad = frame;
    bad.y.row_stride = 0;
    try std.testing.expect(!convertToRgb888(bad, &rgb));
}
