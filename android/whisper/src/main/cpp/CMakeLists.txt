cmake_minimum_required(VERSION 3.22.1)
project(protokolant_whisper C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# whisper.cpp jako podmoduł repozytorium (third_party/whisper.cpp), z własną kopią ggml
# zlinkowaną statycznie i ukrytą wewnątrz tej biblioteki (nie gryzie się z ggml z llama.cpp).
set(WHISPER_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/whisper.cpp)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2 OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
if(DEFINED ANDROID_ABI AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm" CACHE STRING "" FORCE)
endif()

add_subdirectory(${WHISPER_SRC} whisper-build EXCLUDE_FROM_ALL)

add_library(protokolant_whisper SHARED whisper_jni.cpp)
target_compile_options(protokolant_whisper PRIVATE -O3 -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_libraries(protokolant_whisper PRIVATE whisper)
if(ANDROID)
    target_link_libraries(protokolant_whisper PRIVATE log android)
    target_link_options(protokolant_whisper PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384)
endif()
