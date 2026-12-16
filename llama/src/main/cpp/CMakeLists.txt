cmake_minimum_required(VERSION 3.22.1)
project(vaani_llama C CXX)

include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Build llama.cpp as a static library inside our own .so
set(BUILD_SHARED_LIBS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON    OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    llama
    URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/b6000.tar.gz
)
FetchContent_MakeAvailable(llama)

add_library(vaani_llama SHARED llama_jni.cpp)
target_link_libraries(vaani_llama PRIVATE llama log android)
# Keep llama.cpp's symbols private so they never clash with whisper.cpp's copy of ggml.
target_link_options(vaani_llama PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,-Bsymbolic")
