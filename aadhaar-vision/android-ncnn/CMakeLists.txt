cmake_minimum_required(VERSION 3.22)
project(yoloe_ncnn_android LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NCNN_DIR "" CACHE PATH "Directory containing ncnnConfig.cmake")
if(NOT NCNN_DIR)
  message(FATAL_ERROR "Set NCNN_DIR to the directory containing ncnnConfig.cmake")
endif()
if(NOT EXISTS "${NCNN_DIR}/ncnnConfig.cmake")
  message(FATAL_ERROR "NCNN_DIR does not contain ncnnConfig.cmake: ${NCNN_DIR}")
endif()
find_package(ncnn CONFIG REQUIRED PATHS "${NCNN_DIR}" NO_DEFAULT_PATH)
find_program(ZIG_EXECUTABLE NAMES zig REQUIRED)

# Build the Zig detector/decoder as an Android arm64 static library. Its C ABI
# exports are force-linked into the final shared object so NativeActivity or
# any NDK camera host can call zig_yoloe_* without a Java JNI shim.
set(ZIG_RUNTIME_LIB "${CMAKE_CURRENT_BINARY_DIR}/libyoloe_zig_runtime.a")
add_custom_command(
  OUTPUT "${ZIG_RUNTIME_LIB}"
  COMMAND "${ZIG_EXECUTABLE}" build-lib
    -target aarch64-linux-android
    -O ReleaseFast
    -fPIC
    -static
    --dep vision_pipeline
    --dep camera_yuv
    -Mroot=${CMAKE_CURRENT_SOURCE_DIR}/zig/yoloe_runtime.zig
    -Mvision_pipeline=${CMAKE_CURRENT_SOURCE_DIR}/../zig/vision_pipeline.zig
    -Mcamera_yuv=${CMAKE_CURRENT_SOURCE_DIR}/zig/camera_yuv.zig
    -femit-bin=${ZIG_RUNTIME_LIB}
  DEPENDS
    zig/yoloe_runtime.zig
    zig/camera_yuv.zig
    ../zig/vision_pipeline.zig
  WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/zig"
  VERBATIM
)
add_custom_target(yoloe_zig_runtime_build DEPENDS "${ZIG_RUNTIME_LIB}")

add_library(yoloe_ncnn SHARED native/yoloe_ncnn.cpp)
add_dependencies(yoloe_ncnn yoloe_zig_runtime_build)
target_include_directories(yoloe_ncnn PUBLIC native)
target_link_libraries(yoloe_ncnn PRIVATE
  ncnn
  "-Wl,--whole-archive"
  "${ZIG_RUNTIME_LIB}"
  "-Wl,--no-whole-archive"
)
target_compile_options(yoloe_ncnn PRIVATE -O3 -fvisibility=hidden)
