const std = @import("std");

pub fn build(b: *std.Build) void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});

    const pipeline = b.createModule(.{
        .root_source_file = b.path("../../zig/vision_pipeline.zig"),
        .target = target,
        .optimize = optimize,
    });
    const camera = b.createModule(.{
        .root_source_file = b.path("camera_yuv.zig"),
        .target = target,
        .optimize = optimize,
    });
    const root = b.createModule(.{
        .root_source_file = b.path("yoloe_runtime.zig"),
        .target = target,
        .optimize = optimize,
    });
    root.addImport("vision_pipeline", pipeline);
    root.addImport("camera_yuv", camera);

    const test_step = b.step("test", "Test YOLOE runtime and camera frame integration");

    const runtime_tests = b.addTest(.{ .root_module = root });
    const run_runtime = b.addRunArtifact(runtime_tests);
    test_step.dependOn(&run_runtime.step);

    const camera_tests = b.addTest(.{ .root_module = camera });
    const run_camera = b.addRunArtifact(camera_tests);
    test_step.dependOn(&run_camera.step);
}
