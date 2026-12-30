const std = @import("std");
const pipeline = @import("vision_pipeline");
pub const Region = pipeline.Region;
extern "c" fn yoloe_create(dir: [*:0]const u8, vulkan: c_int, threads: c_int) ?*anyopaque;
extern "c" fn yoloe_destroy(handle: ?*anyopaque) void;
extern "c" fn yoloe_infer(handle: ?*anyopaque, rgb: [*]const u8, width: c_int, height: c_int,
 output: [*]f32, output_capacity: usize, output_count: *usize,
 output_dims: [*]c_int, dims_capacity: c_int, dims_count: *c_int) c_int;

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
  const h=yoloe_create(dir,@intFromBool(use_vulkan),threads);
  if(h==null)return error.ModelLoadFailed;
  return .{.handle=h};
 }
 pub fn deinit(self: *Detector) void { yoloe_destroy(self.handle); self.handle=null; }
 pub fn infer(self: *Detector, allocator: std.mem.Allocator, rgb: []const u8, width: usize, height: usize) !Inference {
  if(width==0 or height==0 or width>std.math.maxInt(c_int) or height>std.math.maxInt(c_int) or rgb.len<width*height*3)
   return error.InvalidImage;
  const capacity:usize=200_000;
  const out=try allocator.alloc(f32,capacity); errdefer allocator.free(out);
  var count:usize=0;
  var dims=[_]c_int{0,0,0,0};
  var dims_count:c_int=0;
  const rc=yoloe_infer(self.handle,rgb.ptr,@intCast(width),@intCast(height),out.ptr,capacity,&count,&dims,dims.len,&dims_count);
  if(rc!=0)return error.InferenceFailed;
  if(count>out.len or dims_count<1 or dims_count>dims.len)return error.InvalidModelOutput;
  return .{.values=try allocator.realloc(out,count),.dimensions=dims,.dimensions_count=@intCast(dims_count)};
 }
};

/// Only use after checking manifest class_count and output tensor dimensions.
pub fn decode(raw: []const f32, classes: usize, anchors: usize, iw: usize, ih: usize,
 w: usize, h: usize, conf: f32, iou: f32, regions: []Region) usize {
 return pipeline.decodeYolo(raw,classes,anchors,.channels_first,iw,ih,w,h,conf,iou,regions);
}
test "shared YOLO decoder is visible" {
 try std.testing.expect(@hasDecl(pipeline,"decodeYolo"));
 try std.testing.expect(@sizeOf(Region)>0);
}
