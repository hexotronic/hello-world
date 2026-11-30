# Shared settings of the desktop builds of llama.cpp and whisper.cpp (one JNI library each).
# The Android builds (../../llm, ../../whisper) use the same sources and releases.

# The C runtime is linked in, so the DLLs need nothing that Windows might not have.
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

# The "fast" build uses AVX2/FMA/F16C (most PCs since 2013); the app loads it only when the
# CPU has them, otherwise the portable build. The "gpu" build is the fast one plus Vulkan, so the
# graphics card (NVIDIA, AMD, Intel – any with a current driver) does the work.
option(LAUSCHER_FAST "build with AVX2/FMA/F16C" OFF)
option(LAUSCHER_GPU "build with the Vulkan backend (implies LAUSCHER_FAST)" OFF)
if(LAUSCHER_GPU)
    set(LAUSCHER_FAST ON)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
endif()
# Explicitly both ways: when not cross-compiling, ggml switches every instruction set of the
# build machine on by default (GGML_NATIVE=OFF only stops "-march=native").
if(LAUSCHER_FAST)
    set(LAUSCHER_X86 ON)
else()
    set(LAUSCHER_X86 OFF)
endif()
set(GGML_SSE42 ${LAUSCHER_X86} CACHE BOOL "" FORCE)
set(GGML_AVX ${LAUSCHER_X86} CACHE BOOL "" FORCE)
set(GGML_AVX2 ${LAUSCHER_X86} CACHE BOOL "" FORCE)
set(GGML_FMA ${LAUSCHER_X86} CACHE BOOL "" FORCE)
set(GGML_F16C ${LAUSCHER_X86} CACHE BOOL "" FORCE)
# BMI2 is not part of the check in NativeSupport, so it stays off in every build.
set(GGML_BMI2 OFF CACHE BOOL "" FORCE)
set(GGML_AVX_VNNI OFF CACHE BOOL "" FORCE)
set(GGML_AVX512 OFF CACHE BOOL "" FORCE)

# jni.h and jni_md.h of the JDK the app runs on.
set(LAUSCHER_JAVA_HOME "$ENV{JAVA_HOME}")
if(WIN32)
    set(LAUSCHER_JNI_INCLUDE "${LAUSCHER_JAVA_HOME}/include" "${LAUSCHER_JAVA_HOME}/include/win32")
elseif(APPLE)
    set(LAUSCHER_JNI_INCLUDE "${LAUSCHER_JAVA_HOME}/include" "${LAUSCHER_JAVA_HOME}/include/darwin")
else()
    set(LAUSCHER_JNI_INCLUDE "${LAUSCHER_JAVA_HOME}/include" "${LAUSCHER_JAVA_HOME}/include/linux")
endif()

set(LAUSCHER_SOURCES "${CMAKE_CURRENT_LIST_DIR}/../..")

function(lauscher_jni_library name source engine)
    if(LAUSCHER_GPU)
        set(name "${name}_gpu")
    elseif(LAUSCHER_FAST)
        set(name "${name}_fast")
    endif()
    add_library(${name} SHARED ${source})
    set_target_properties(${name} PROPERTIES CXX_STANDARD 17 CXX_VISIBILITY_PRESET hidden PREFIX "")
    if(NOT WIN32)
        set_target_properties(${name} PROPERTIES PREFIX "lib")
    endif()
    target_include_directories(${name} PRIVATE ${LAUSCHER_JNI_INCLUDE})
    target_link_libraries(${name} PRIVATE ${engine})
    if(LAUSCHER_GPU)
        target_compile_definitions(${name} PRIVATE LAUSCHER_GPU_DEFAULT=1)
    endif()
    if(MSVC)
        target_compile_options(${name} PRIVATE /utf-8)
    endif()
endfunction()
