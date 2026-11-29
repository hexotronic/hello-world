cmake_minimum_required(VERSION 3.22)
project(lauscher_llm_desktop C CXX)
include(${CMAKE_CURRENT_SOURCE_DIR}/../common.cmake)
include(FetchContent)

set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)

# Same release as the Android build (llm/src/main/cpp/CMakeLists.txt).
FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG v0.8.0
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(llama_cpp)

lauscher_jni_library(lauscher_llm "${LAUSCHER_SOURCES}/llm/src/main/cpp/llm_jni.cpp" llama)
