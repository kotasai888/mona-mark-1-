cmake_minimum_required(VERSION 3.22.1)
project(vaani_whisper C CXX)

include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(BUILD_SHARED_LIBS        OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2             OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL             OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP              OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE              OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.7.5.tar.gz
)
FetchContent_MakeAvailable(whisper)

add_library(vaani_whisper SHARED whisper_jni.cpp)
target_link_libraries(vaani_whisper PRIVATE whisper log android)
target_link_options(vaani_whisper PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,-Bsymbolic")
