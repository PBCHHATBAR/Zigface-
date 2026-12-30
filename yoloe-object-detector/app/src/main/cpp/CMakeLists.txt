cmake_minimum_required(VERSION 3.22)
project(yoloe_object_detector LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NCNN_DIR "" CACHE PATH "Directory containing ncnnConfig.cmake")
if(NOT NCNN_DIR OR NOT EXISTS "${NCNN_DIR}/ncnnConfig.cmake")
  message(FATAL_ERROR "NCNN_DIR must point to the installed NCNN CMake package")
endif()
set(ncnn_DIR "${NCNN_DIR}")
find_package(ncnn CONFIG REQUIRED PATHS "${ncnn_DIR}" NO_DEFAULT_PATH)
find_program(ZIG_EXECUTABLE NAMES zig REQUIRED)

if(DEFINED CMAKE_ANDROID_NDK AND NOT CMAKE_ANDROID_NDK STREQUAL "")
  set(YOLOE_NDK "${CMAKE_ANDROID_NDK}")
else()
  message(FATAL_ERROR "Android NDK was not provided by the Android toolchain")
endif()
if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Linux")
  set(YOLOE_NDK_HOST "linux-x86_64")
elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin")
  set(YOLOE_NDK_HOST "darwin-x86_64")
elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
  set(YOLOE_NDK_HOST "windows-x86_64")
else()
  message(FATAL_ERROR "Unsupported build host")
endif()
set(YOLOE_SYSROOT "${YOLOE_NDK}/toolchains/llvm/prebuilt/${YOLOE_NDK_HOST}/sysroot")
set(YOLOE_API "24")
if(DEFINED ANDROID_PLATFORM)
  string(REGEX REPLACE "^android-" "" YOLOE_API "${ANDROID_PLATFORM}")
elseif(DEFINED CMAKE_ANDROID_API)
  set(YOLOE_API "${CMAKE_ANDROID_API}")
endif()
set(YOLOE_LIBC "${CMAKE_CURRENT_BINARY_DIR}/zig-android-libc.conf")
file(WRITE "${YOLOE_LIBC}"
  "include_dir=${YOLOE_SYSROOT}/usr/include\n"
  "sys_include_dir=${YOLOE_SYSROOT}/usr/include/aarch64-linux-android\n"
  "crt_dir=${YOLOE_SYSROOT}/usr/lib/aarch64-linux-android/${YOLOE_API}\n"
  "msvc_lib_dir=\n"
  "kernel32_lib_dir=\n"
  "gcc_dir=\n"
)

set(ZIG_LIB "${CMAKE_CURRENT_BINARY_DIR}/libyoloe_zig_runtime.a")
add_custom_command(
  OUTPUT "${ZIG_LIB}"
  COMMAND "${ZIG_EXECUTABLE}" build-lib
    -target aarch64-linux-android -O ReleaseFast -fPIC -static
    --libc "${YOLOE_LIBC}" -lc
    --dep yoloe_runtime --dep camera_yuv
    -Mroot=${CMAKE_CURRENT_SOURCE_DIR}/../zig/yoloe_exports.zig
    --dep vision_pipeline --dep camera_yuv
    -Myoloe_runtime=${CMAKE_CURRENT_SOURCE_DIR}/../zig/yoloe_runtime.zig
    -Mvision_pipeline=${CMAKE_CURRENT_SOURCE_DIR}/../zig/vision_pipeline.zig
    -Mcamera_yuv=${CMAKE_CURRENT_SOURCE_DIR}/../zig/camera_yuv.zig
    -femit-bin=${ZIG_LIB}
  DEPENDS
    ../zig/yoloe_exports.zig
    ../zig/yoloe_runtime.zig
    ../zig/camera_yuv.zig
    ../zig/vision_pipeline.zig
  VERBATIM
)
add_custom_target(yoloe_zig_runtime DEPENDS "${ZIG_LIB}")

add_library(yoloe_ncnn SHARED yoloe_ncnn.cpp yoloe_jni.cpp)
add_dependencies(yoloe_ncnn yoloe_zig_runtime)
target_include_directories(yoloe_ncnn PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
target_link_libraries(yoloe_ncnn PRIVATE ncnn "-Wl,--whole-archive" "${ZIG_LIB}" "-Wl,--no-whole-archive")
target_compile_options(yoloe_ncnn PRIVATE -O3 -fvisibility=hidden)
