const std = @import("std");

pub const Region = struct {
    class_id: usize,
    score: f32,
    x1: f32,
    y1: f32,
    x2: f32,
    y2: f32,
};

pub const OutputLayout = enum {
    channels_first,
    anchors_first,
};

pub const NormalizedRect = struct {
    x1: f32,
    y1: f32,
    x2: f32,
    y2: f32,
};

fn readYoloValue(
    values: []const f32,
    class_count: usize,
    anchor_count: usize,
    layout: OutputLayout,
    channel: usize,
    anchor: usize,
) f32 {
    return switch (layout) {
        .channels_first => values[channel * anchor_count + anchor],
        .anchors_first => values[anchor * (class_count + 4) + channel],
    };
}

fn intersectionOverUnion(a: Region, b: Region) f32 {
    const left = @max(a.x1, b.x1);
    const top = @max(a.y1, b.y1);
    const right = @min(a.x2, b.x2);
    const bottom = @min(a.y2, b.y2);
    const iw = @max(0.0, right - left);
    const ih = @max(0.0, bottom - top);
    const intersection = iw * ih;
    const area_a = @max(0.0, a.x2 - a.x1) * @max(0.0, a.y2 - a.y1);
    const area_b = @max(0.0, b.x2 - b.x1) * @max(0.0, b.y2 - b.y1);
    const union = area_a + area_b - intersection;
    return if (union <= 0.0) 0.0 else intersection / union;
}

fn insertByScore(
    candidates: *[512]Region,
    count: *usize,
    region: Region,
) void {
    var at = count.*;
    if (at == candidates.len) {
        if (region.score <= candidates[at - 1].score) return;
        at -= 1;
    } else {
        count.* += 1;
    }

    while (at > 0 and candidates[at - 1].score < region.score) : (at -= 1) {
        candidates[at] = candidates[at - 1];
    }
    candidates[at] = region;
}

/// Decodes raw YOLO output with [cx,cy,w,h,class scores...].
/// Coordinates are interpreted in model-input pixels and inverse-letterboxed.
/// Results are normalized to the original image and class-aware NMS is applied.
/// Quantized model output must be dequantized before this function is called.
pub fn decodeYolo(
    values: []const f32,
    class_count: usize,
    anchor_count: usize,
    layout: OutputLayout,
    input_width: usize,
    input_height: usize,
    image_width: usize,
    image_height: usize,
    confidence_threshold: f32,
    iou_threshold: f32,
    output: []Region,
) usize {
    if (class_count == 0 or anchor_count == 0 or input_width == 0 or input_height == 0 or
        image_width == 0 or image_height == 0 or output.len == 0)
        return 0;
    if (values.len < anchor_count * (class_count + 4)) return 0;

    const scale_x = @as(f32, @floatFromInt(input_width)) / @as(f32, @floatFromInt(image_width));
    const scale_y = @as(f32, @floatFromInt(input_height)) / @as(f32, @floatFromInt(image_height));
    const scale = @min(scale_x, scale_y);
    const resized_width = @as(f32, @floatFromInt(image_width)) * scale;
    const resized_height = @as(f32, @floatFromInt(image_height)) * scale;
    const pad_x = (@as(f32, @floatFromInt(input_width)) - resized_width) * 0.5;
    const pad_y = (@as(f32, @floatFromInt(input_height)) - resized_height) * 0.5;

    var candidates: [512]Region = undefined;
    var candidate_count: usize = 0;

    for (0..anchor_count) |anchor| {
        const cx = readYoloValue(values, class_count, anchor_count, layout, 0, anchor);
        const cy = readYoloValue(values, class_count, anchor_count, layout, 1, anchor);
        const width = readYoloValue(values, class_count, anchor_count, layout, 2, anchor);
        const height = readYoloValue(values, class_count, anchor_count, layout, 3, anchor);

        var best_class: usize = 0;
        var best_score: f32 = 0.0;
        for (0..class_count) |class_index| {
            const score = readYoloValue(
                values,
                class_count,
                anchor_count,
                layout,
                class_index + 4,
                anchor,
            );
            if (score > best_score) {
                best_score = score;
                best_class = class_index;
            }
        }
        if (!std.math.isFinite(best_score) or best_score < confidence_threshold) continue;
        if (!std.math.isFinite(cx) or !std.math.isFinite(cy) or
            !std.math.isFinite(width) or !std.math.isFinite(height) or
            width <= 0.0 or height <= 0.0)
            continue;

        const x1 = std.math.clamp((cx - width * 0.5 - pad_x) / scale, 0.0, @as(f32, @floatFromInt(image_width)));
        const y1 = std.math.clamp((cy - height * 0.5 - pad_y) / scale, 0.0, @as(f32, @floatFromInt(image_height)));
        const x2 = std.math.clamp((cx + width * 0.5 - pad_x) / scale, 0.0, @as(f32, @floatFromInt(image_width)));
        const y2 = std.math.clamp((cy + height * 0.5 - pad_y) / scale, 0.0, @as(f32, @floatFromInt(image_height)));
        if (x2 <= x1 or y2 <= y1) continue;

        insertByScore(&candidates, &candidate_count, .{
            .class_id = best_class,
            .score = best_score,
            .x1 = x1 / @as(f32, @floatFromInt(image_width)),
            .y1 = y1 / @as(f32, @floatFromInt(image_height)),
            .x2 = x2 / @as(f32, @floatFromInt(image_width)),
            .y2 = y2 / @as(f32, @floatFromInt(image_height)),
        });
    }

    var kept: usize = 0;
    for (candidates[0..candidate_count]) |candidate| {
        var suppressed = false;
        for (output[0..kept]) |prior| {
            if (prior.class_id == candidate.class_id and
                intersectionOverUnion(prior, candidate) > iou_threshold)
            {
                suppressed = true;
                break;
            }
        }
        if (!suppressed) {
            output[kept] = candidate;
            kept += 1;
            if (kept == output.len) break;
        }
    }
    return kept;
}

/// Converts a grayscale crop to the recognizer's centered 160x32 INT8 input.
/// input_scale and input_zero_point must come from TFLite input tensor metadata.
pub fn preprocessGrayLine(
    source: []const u8,
    source_width: usize,
    source_height: usize,
    rect: NormalizedRect,
    input_scale: f32,
    input_zero_point: i32,
    destination: []i8,
) bool {
    const out_width: usize = 160;
    const out_height: usize = 32;
    if (source_width == 0 or source_height == 0 or
        source.len < source_width * source_height or
        destination.len < out_width * out_height or
        !std.math.isFinite(input_scale) or input_scale <= 0.0)
        return false;

    const left_n = std.math.clamp(rect.x1, 0.0, 1.0);
    const top_n = std.math.clamp(rect.y1, 0.0, 1.0);
    const right_n = std.math.clamp(rect.x2, 0.0, 1.0);
    const bottom_n = std.math.clamp(rect.y2, 0.0, 1.0);
    if (right_n <= left_n or bottom_n <= top_n) return false;

    const left: usize = @intFromFloat(@floor(left_n * @as(f32, @floatFromInt(source_width))));
    const top: usize = @intFromFloat(@floor(top_n * @as(f32, @floatFromInt(source_height))));
    const right: usize = @min(source_width, @as(usize, @intFromFloat(@ceil(right_n * @as(f32, @floatFromInt(source_width))))));
    const bottom: usize = @min(source_height, @as(usize, @intFromFloat(@ceil(bottom_n * @as(f32, @floatFromInt(source_height))))));
    if (right <= left or bottom <= top) return false;

    const crop_width = right - left;
    const crop_height = bottom - top;
    const scale = @min(
        @as(f32, @floatFromInt(out_width)) / @as(f32, @floatFromInt(crop_width)),
        @as(f32, @floatFromInt(out_height)) / @as(f32, @floatFromInt(crop_height)),
    );
    const resized_width = @max(@as(usize, 1), @min(out_width, @as(usize, @intFromFloat(@round(@as(f32, @floatFromInt(crop_width)) * scale)))));
    const resized_height = @max(@as(usize, 1), @min(out_height, @as(usize, @intFromFloat(@round(@as(f32, @floatFromInt(crop_height)) * scale)))));
    const pad_left = (out_width - resized_width) / 2;
    const pad_top = (out_height - resized_height) / 2;

    for (0..out_height) |oy| {
        for (0..out_width) |ox| {
            var gray: f32 = 255.0; // white padding
            if (ox >= pad_left and ox < pad_left + resized_width and
                oy >= pad_top and oy < pad_top + resized_height)
            {
                const fx_unclamped =
                    (@as(f32, @floatFromInt(ox - pad_left)) + 0.5) *
                    @as(f32, @floatFromInt(crop_width)) /
                    @as(f32, @floatFromInt(resized_width)) - 0.5;
                const fy_unclamped =
                    (@as(f32, @floatFromInt(oy - pad_top)) + 0.5) *
                    @as(f32, @floatFromInt(crop_height)) /
                    @as(f32, @floatFromInt(resized_height)) - 0.5;
                const fx = std.math.clamp(fx_unclamped, 0.0, @as(f32, @floatFromInt(crop_width - 1)));
                const fy = std.math.clamp(fy_unclamped, 0.0, @as(f32, @floatFromInt(crop_height - 1)));
                const x0: usize = @intFromFloat(@floor(fx));
                const y0: usize = @intFromFloat(@floor(fy));
                const x1 = @min(crop_width - 1, x0 + 1);
                const y1 = @min(crop_height - 1, y0 + 1);
                const tx = fx - @as(f32, @floatFromInt(x0));
                const ty = fy - @as(f32, @floatFromInt(y0));

                const p00 = @as(f32, @floatFromInt(source[(top + y0) * source_width + left + x0]));
                const p10 = @as(f32, @floatFromInt(source[(top + y0) * source_width + left + x1]));
                const p01 = @as(f32, @floatFromInt(source[(top + y1) * source_width + left + x0]));
                const p11 = @as(f32, @floatFromInt(source[(top + y1) * source_width + left + x1]));
                const top_value = p00 + (p10 - p00) * tx;
                const bottom_value = p01 + (p11 - p01) * tx;
                gray = top_value + (bottom_value - top_value) * ty;
            }

            const normalized = gray / 127.5 - 1.0;
            const quantized = @round(normalized / input_scale + @as(f32, @floatFromInt(input_zero_point)));
            const bounded = std.math.clamp(quantized, -128.0, 127.0);
            destination[oy * out_width + ox] = @intFromFloat(bounded);
        }
    }
    return true;
}

/// Greedy CTC decoding for a per-tensor INT8 output tensor. Logit scale/zero
/// point do not affect argmax, so no dequantization is needed for this decoder.
pub fn greedyCtcDecode(
    logits: []const i8,
    time_steps: usize,
    class_count: usize,
    blank_index: usize,
    charset: []const u8,
    output: []u8,
) usize {
    if (time_steps == 0 or class_count == 0 or blank_index >= class_count or
        class_count != charset.len + 1 or logits.len < time_steps * class_count)
        return 0;

    var written: usize = 0;
    var previous: ?usize = null;
    for (0..time_steps) |time_index| {
        const row = logits[time_index * class_count ..][0..class_count];
        var best_index: usize = 0;
        var best_value = row[0];
        for (1..class_count) |class_index| {
            if (row[class_index] > best_value) {
                best_value = row[class_index];
                best_index = class_index;
            }
        }
        if (best_index != blank_index and previous != best_index) {
            if (written < output.len) {
                output[written] = charset[best_index - 1];
                written += 1;
            } else {
                return written;
            }
        }
        previous = best_index;
    }
    return written;
}

test "decodes a channel-first YOLO region to normalized coordinates" {
    var values = [_]f32{0} ** 13;
    values[0] = 320;
    values[1] = 320;
    values[2] = 320;
    values[3] = 320;
    values[4 + 2] = 0.91;
    var output: [8]Region = undefined;
    const count = decodeYolo(
        &values,
        9,
        1,
        .channels_first,
        640,
        640,
        640,
        640,
        0.5,
        0.45,
        &output,
    );
    try std.testing.expectEqual(@as(usize, 1), count);
    try std.testing.expectEqual(@as(usize, 2), output[0].class_id);
    try std.testing.expectApproxEqAbs(@as(f32, 0.25), output[0].x1, 0.001);
    try std.testing.expectApproxEqAbs(@as(f32, 0.75), output[0].x2, 0.001);
}

test "suppresses overlapping duplicates but preserves different classes" {
    var values = [_]f32{0} ** (13 * 2);
    for (0..2) |anchor| {
        values[anchor] = 320;
        values[2 + anchor] = 320;
        values[4 + anchor] = 200;
        values[6 + anchor] = 180;
    }
    values[8 + 0] = 0.9;
    values[8 + 1] = 0.85;
    values[9 + 0] = 0.1;
    values[9 + 1] = 0.1;

    var output: [8]Region = undefined;
    const count = decodeYolo(
        &values,
        9,
        2,
        .anchors_first,
        640,
        640,
        640,
        640,
        0.5,
        0.45,
        &output,
    );
    try std.testing.expectEqual(@as(usize, 1), count);
}

test "greedy CTC collapses repeats and blanks" {
    const classes = 4; // blank, '0', '1', '2'
    var logits = [_]i8{-20} ** (4 * classes);
    logits[0 * classes + 1] = 20;
    logits[1 * classes + 1] = 18;
    logits[2 * classes + 0] = 22;
    logits[3 * classes + 1] = 21;
    var output: [8]u8 = undefined;
    const count = greedyCtcDecode(&logits, 4, classes, 0, "012", &output);
    try std.testing.expectEqual(@as(usize, 2), count);
    try std.testing.expectEqualStrings("00", output[0..count]);
}

test "preprocesses a grayscale line into 160 by 32 int8 tensor" {
    const source = [_]u8{
        0, 0, 0, 0,
        0, 255, 255, 0,
        0, 255, 255, 0,
        0, 0, 0, 0,
    };
    var destination: [160 * 32]i8 = undefined;
    const ok = preprocessGrayLine(
        &source,
        4,
        4,
        .{ .x1 = 0.0, .y1 = 0.0, .x2 = 1.0, .y2 = 1.0 },
        1.0 / 127.0,
        0,
        &destination,
    );
    try std.testing.expect(ok);
    try std.testing.expectEqual(@as(i8, 127), destination[0]);
    try std.testing.expect(destination[16 * 160 + 80] < 0);
}

test "rejects invalid image bounds and invalid quantization scale" {
    var destination: [160 * 32]i8 = undefined;
    try std.testing.expect(!preprocessGrayLine(
        &[_]u8{ 0, 0, 0, 0 },
        4,
        4,
        .{ .x1 = 0.8, .y1 = 0.8, .x2 = 0.2, .y2 = 0.2 },
        0.1,
        0,
        &destination,
    ));
    try std.testing.expect(!preprocessGrayLine(
        &[_]u8{ 0, 0, 0, 0 },
        4,
        4,
        .{ .x1 = 0, .y1 = 0, .x2 = 1, .y2 = 1 },
        0,
        0,
        &destination,
    ));
}
