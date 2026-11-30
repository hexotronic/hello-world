cmake_minimum_required(VERSION 3.22)
project(lauscher_whisper_desktop C CXX)
include(${CMAKE_CURRENT_SOURCE_DIR}/../common.cmake)
include(FetchContent)

set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2 OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)

# Same release as the Android build (whisper/src/main/cpp/CMakeLists.txt).
FetchContent_Declare(
    whisper_cpp
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp.git
    GIT_TAG v1.9.5
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(whisper_cpp)

lauscher_jni_library(lauscher_whisper "${LAUSCHER_SOURCES}/whisper/src/main/cpp/whisper_jni.cpp" whisper)
