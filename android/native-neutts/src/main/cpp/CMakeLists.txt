cmake_minimum_required(VERSION 3.22.1)
project(bloodaura_neutts CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# NeuTTS Mini 1 Prefab AAR (built from github.com/neuphonic/neutts via
# runtime/scripts/build_android.sh and dropped in android/native-neutts/libs/neutts.aar).
# Prefab exposes the imported target `neutts::neutts` (libneutts.so) and its public header neutts.h.
find_package(neutts CONFIG QUIET)

add_library(bloodaura_neutts SHARED neutts_jni.cpp)
target_link_options(bloodaura_neutts PRIVATE "-Wl,-z,max-page-size=16384")

target_compile_options(bloodaura_neutts PRIVATE -Wall -Wextra -Wno-unused-parameter)

if(neutts_FOUND AND TARGET neutts::neutts)
    message(STATUS "Blood Aura NeuTTS: linking real libneutts.so from prefab AAR (NEUTTS_HAS_NATIVE=1)")
    target_link_libraries(bloodaura_neutts PRIVATE neutts::neutts log)
    target_compile_definitions(bloodaura_neutts PRIVATE NEUTTS_HAS_NATIVE=1)
else()
    message(STATUS "Blood Aura NeuTTS: prefab `neutts` package not found; compiling fallback PCM synthesizer (NEUTTS_HAS_NATIVE=0)")
    target_include_directories(bloodaura_neutts PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/fallback_include")
    target_sources(bloodaura_neutts PRIVATE neutts_fallback.cpp)
    target_link_libraries(bloodaura_neutts PRIVATE log)
    target_compile_definitions(bloodaura_neutts PRIVATE NEUTTS_HAS_NATIVE=0)
endif()
