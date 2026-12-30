const std = @import("std");
const pipeline = @import("../../zig/vision_pipeline.zig");
pub const Region = pipeline.Region;
extern "c" fn yoloe_create(dir: [*:0]const u8, vulkan: c_int, threads: c_int) ?*anyopaque;
extern "c" fn yoloe_destroy(handle: ?*anyopaque) void;
extern "c" fn yoloe_infer(handle: ?*anyopaque, rgb: [*]const u8, w: c_int, h: c_int,
 out: [*]f32, cap: usize, count: *usize, dims: [*]c_int, dims_cap: c_int, dims_count: *c_int) c_int;
pub const Detector = struct {
 handle: ?*anyopaque,
 pub fn init(dir: [*:0]const u8, vulkan: bool, threads: u8) !Detector {
  const h=yoloe_create(dir,@intFromBool(vulkan),threads);
  if(h==null)return error.ModelLoadFailed;
  return .{.handle=h};
 }
 pub fn deinit(self: *Detector) void { yoloe_destroy(self.handle); self.handle=null; }
 pub fn infer(self: *Detector, allocator: std.mem.Allocator, rgb: []const u8, w: usize, h: usize) ![]f32 {
  if(w==0 or h==0 or rgb.len<w*h*3)return error.InvalidImage;
  const cap:usize=200_000;
  const out=try allocator.alloc(f32,cap); errdefer allocator.free(out);
  var count:usize=0; var dims=[_]c_int{0,0,0}; var nd:c_int=0;
  const rc=yoloe_infer(self.handle,rgb.ptr,@intCast(w),@intCast(h),out.ptr,cap,&count,&dims,dims.len,&nd);
  if(rc!=0)return error.InferenceFailed;
  return try allocator.realloc(out,count);
 }
};
/// Apply only after the exported tensor layout/shape has been verified.
pub fn decode(raw: []const f32, classes: usize, anchors: usize, iw: usize, ih: usize,
 w: usize, h: usize, conf: f32, iou: f32, regions: []Region) usize {
 return pipeline.decodeYolo(raw,classes,anchors,.channels_first,iw,ih,w,h,conf,iou,regions);
}
test "shares the existing YOLO decoder" { try std.testing.expect(@hasDecl(pipeline,"decodeYolo")); }
