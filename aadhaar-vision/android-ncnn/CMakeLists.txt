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
# find_package() uses the package-specific lowercase variable name even though
# this project exposes the cache option as NCNN_DIR for readability.
set(ncnn_DIR "${NCNN_DIR}")
find_package(ncnn CONFIG REQUIRED PATHS "${ncnn_DIR}" NO_DEFAULT_PATH)
find_program(ZIG_EXECUTABLE NAMES zig REQUIRED)

if(DEFINED CMAKE_ANDROID_NDK AND NOT CMAKE_ANDROID_NDK STREQUAL "")
  set(YOLOE_ANDROID_NDK "${CMAKE_ANDROID_NDK}")
elseif(DEFINED ENV{ANDROID_NDK_HOME})
  set(YOLOE_ANDROID_NDK "$ENV{ANDROID_NDK_HOME}")
else()
  message(FATAL_ERROR "Android NDK root not found (CMAKE_ANDROID_NDK / ANDROID_NDK_HOME)")
endif()

if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Linux")
  set(YOLOE_NDK_HOST "linux-x86_64")
elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin")
  set(YOLOE_NDK_HOST "darwin-x86_64")
elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
  set(YOLOE_NDK_HOST "windows-x86_64")
else()
  message(FATAL_ERROR "Unsupported Zig cross-build host: ${CMAKE_HOST_SYSTEM_NAME}")
endif()

set(YOLOE_ANDROID_SYSROOT "${YOLOE_ANDROID_NDK}/toolchains/llvm/prebuilt/${YOLOE_NDK_HOST}/sysroot")
# The Android toolchain may expose CMAKE_SYSTEM_VERSION as a CMake
# compatibility value (for example, 1), not the NDK API level. Prefer the
# explicit android-XX value passed by Gradle/CI.
set(YOLOE_ANDROID_API "24")
if(DEFINED ANDROID_PLATFORM AND NOT ANDROID_PLATFORM STREQUAL "")
  string(REGEX REPLACE "^android-" "" YOLOE_ANDROID_API "${ANDROID_PLATFORM}")
elseif(DEFINED CMAKE_ANDROID_API AND NOT CMAKE_ANDROID_API STREQUAL "")
  set(YOLOE_ANDROID_API "${CMAKE_ANDROID_API}")
endif()
if(NOT YOLOE_ANDROID_API MATCHES "^[0-9]+$")
  message(FATAL_ERROR "Unable to determine numeric Android API level: ${YOLOE_ANDROID_API}")
endif()
set(YOLOE_ZIG_LIBC_CONFIG "${CMAKE_CURRENT_BINARY_DIR}/zig-android-libc.conf")
file(WRITE "${YOLOE_ZIG_LIBC_CONFIG}"
  "include_dir=${YOLOE_ANDROID_SYSROOT}/usr/include\n"
  "sys_include_dir=${YOLOE_ANDROID_SYSROOT}/usr/include/aarch64-linux-android\n"
  "crt_dir=${YOLOE_ANDROID_SYSROOT}/usr/lib/aarch64-linux-android/${YOLOE_ANDROID_API}\n"
  "msvc_lib_dir=\n"
  "kernel32_lib_dir=\n"
  "gcc_dir=\n"
)

# Compile the Zig C ABI as an Android arm64 static library. The final shared
# library force-links all Zig exports alongside the NCNN C++ backend.
set(ZIG_RUNTIME_LIB "${CMAKE_CURRENT_BINARY_DIR}/libyoloe_zig_runtime.a")
add_custom_command(
  OUTPUT "${ZIG_RUNTIME_LIB}"
  COMMAND "${ZIG_EXECUTABLE}" build-lib
    -target aarch64-linux-android
    -O ReleaseFast
    -fPIC
    -static
    --libc "${YOLOE_ZIG_LIBC_CONFIG}"
    -lc
    --dep yoloe_runtime
    --dep camera_yuv
    -Mroot=${CMAKE_CURRENT_SOURCE_DIR}/zig/yoloe_exports.zig
    --dep vision_pipeline
    --dep camera_yuv
    -Myoloe_runtime=${CMAKE_CURRENT_SOURCE_DIR}/zig/yoloe_runtime.zig
    -Mvision_pipeline=${CMAKE_CURRENT_SOURCE_DIR}/../zig/vision_pipeline.zig
    -Mcamera_yuv=${CMAKE_CURRENT_SOURCE_DIR}/zig/camera_yuv.zig
    -femit-bin=${ZIG_RUNTIME_LIB}
  DEPENDS
    zig/yoloe_exports.zig
    zig/yoloe_runtime.zig
    zig/camera_yuv.zig
    ../zig/vision_pipeline.zig
  WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/zig"
  VERBATIM
)
add_custom_target(yoloe_zig_runtime_build DEPENDS "${ZIG_RUNTIME_LIB}")

add_library(yoloe_ncnn SHARED native/yoloe_ncnn.cpp native/yoloe_jni.cpp)
add_dependencies(yoloe_ncnn yoloe_zig_runtime_build)
target_include_directories(yoloe_ncnn PUBLIC native)
target_link_libraries(yoloe_ncnn PRIVATE
  ncnn
  "-Wl,--whole-archive"
  "${ZIG_RUNTIME_LIB}"
  "-Wl,--no-whole-archive"
)
target_compile_options(yoloe_ncnn PRIVATE -O3 -fvisibility=hidden)
