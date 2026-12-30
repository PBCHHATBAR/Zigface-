#include "yoloe_ncnn.h"
#include <algorithm>
#include <cstring>
#include <limits>
#include <memory>
#include <string>
#include "net.h"
namespace {
constexpr int SIDE=640;
constexpr int MAX_IMAGE_DIM=8192;
constexpr size_t MAX_RGB_BYTES=64u*1024u*1024u;
struct Detector { ncnn::Net net; };
}
extern "C" yoloe_handle yoloe_create(const char* dir,int vulkan,int threads) {
 if(!dir) return nullptr;
 auto d=std::make_unique<Detector>();
 d->net.opt.use_vulkan_compute=vulkan!=0;
 d->net.opt.num_threads=std::max(1,threads);
 // Keep raw prediction tensors scalar and FP32 for the Zig channels-first decoder.
 // Enable packed/FP16 execution only after comparing NCNN tensors with PyTorch.
 d->net.opt.use_packing_layout=false;
 d->net.opt.use_fp16_storage=false;
 d->net.opt.use_fp16_arithmetic=false;
 std::string base(dir);
 if(d->net.load_param((base+"/model.ncnn.param").c_str())!=0) return nullptr;
 if(d->net.load_model((base+"/model.ncnn.bin").c_str())!=0) return nullptr;
 return d.release();
}
extern "C" void yoloe_destroy(yoloe_handle h) { delete static_cast<Detector*>(h); }
extern "C" int yoloe_infer(yoloe_handle h,const uint8_t* rgb,size_t rgb_bytes,int w,int ht,float* out,
 size_t cap,size_t* count,int* dims,int dims_cap,int* dims_count) {
 auto* d=static_cast<Detector*>(h);
 if(!d||!rgb||w<=0||ht<=0||w>MAX_IMAGE_DIM||ht>MAX_IMAGE_DIM||!out||!count||!dims||!dims_count) return -1;
 const size_t sw=static_cast<size_t>(w), sh=static_cast<size_t>(ht);
 if(sw>std::numeric_limits<size_t>::max()/sh/3u) return -2;
 const size_t required=sw*sh*3u;
 if(required>MAX_RGB_BYTES||rgb_bytes<required) return -2;
 float scale=std::min(float(SIDE)/w,float(SIDE)/ht);
 int rw=std::max(1,int(w*scale)), rh=std::max(1,int(ht*scale));
 ncnn::Mat resized=ncnn::Mat::from_pixels_resize(rgb,ncnn::Mat::PIXEL_RGB,w,ht,rw,rh);
 if(resized.empty()) return -3;
 int l=(SIDE-rw)/2, r=SIDE-rw-l, t=(SIDE-rh)/2, b=SIDE-rh-t;
 ncnn::Mat input;
 ncnn::copy_make_border(resized,input,t,b,l,r,ncnn::BORDER_CONSTANT,114.f);
 const float norm[3]={1.f/255.f,1.f/255.f,1.f/255.f};
 input.substract_mean_normalize(nullptr,norm);
 auto ex=d->net.create_extractor();
 if(ex.input("in0",input)!=0) return -4;
 ncnn::Mat result;
 if(ex.extract("out0",result)!=0||result.empty()) return -5;
 if(result.elembits()!=32) return -6;
 size_t n=result.total()*size_t(result.elempack);
 if(n>cap) return -7;
 int nd=std::min(4,result.dims);
 if(nd>dims_cap) return -8;
 const float* src=static_cast<const float*>(result.data);
 std::memcpy(out,src,n*sizeof(float));
 dims[0]=result.dims; if(nd>1)dims[1]=result.w; if(nd>2)dims[2]=result.h; if(nd>3)dims[3]=result.c;
 *count=n; *dims_count=nd; return 0;
}
