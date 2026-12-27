cmake_minimum_required(VERSION 3.22.1)
project(bloodxr_host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(bloodxr_host SHARED bloodxr_host_jni.cpp)

target_compile_options(bloodxr_host PRIVATE
    -Wall
    -Wextra
    -fvisibility=hidden
    -fexceptions
    -frtti
)

find_library(ANDROID_LIB android)
find_library(LOG_LIB log)
find_library(DL_LIB dl)

target_link_libraries(bloodxr_host PRIVATE
    ${ANDROID_LIB}
    ${LOG_LIB}
    ${DL_LIB}
)

# libblood_aura_xr.so is produced by tools/build-xr.mjs --android and installed into
# src/main/jniLibs/arm64-v8a; if it has not been built yet the host uses its embedded fallback.
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../../jniLibs/arm64-v8a/libblood_aura_xr.so")
    target_compile_definitions(bloodxr_host PRIVATE BLOOD_AURA_XR_LIB_BUNDLED=1)
endif()
