const std = @import("std");
pub fn build(b: *std.Build) void {
 const target=b.standardTargetOptions(.{});
 const optimize=b.standardOptimizeOption(.{});
 const pipeline=b.createModule(.{.root_source_file=b.path("../../zig/vision_pipeline.zig"),.target=target,.optimize=optimize});
 const root=b.createModule(.{.root_source_file=b.path("yoloe_runtime.zig"),.target=target,.optimize=optimize});
 root.addImport("vision_pipeline",pipeline);
 const tests=b.addTest(.{.root_module=root});
 const run=b.addRunArtifact(tests);
 b.step("test","Test YOLOE Zig runtime module").dependOn(&run.step);
}
