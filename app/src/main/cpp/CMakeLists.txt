cmake_minimum_required(VERSION 3.22.1)
project(forgepal_llama LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(FORGEPAL_ENABLE_VULKAN "Enable optional Vulkan GPU offload backend" ON)
option(FORGEPAL_ENABLE_ARM64_I8MM "Enable ARMv8.2-A dotprod + i8mm SIMD flags on arm64-v8a" ON)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "Missing llama.cpp source at ${LLAMA_CPP_DIR}. "
        "Clone llama.cpp into app/src/main/cpp/third_party/llama.cpp before building native JNI.")
endif()

# Minimal offline Android build flags for llama.cpp
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
    if(FORGEPAL_ENABLE_ARM64_I8MM)
        # Enables dotprod + i8mm matrix-multiply instructions for quantized Q4/Q8 kernels.
        set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=armv8.2-a+dotprod+i8mm")
        set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=armv8.2-a+dotprod+i8mm")
        add_compile_definitions(FORGEPAL_ARM64_SIMD=1)
    else()
        set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=armv8.2-a+dotprod")
        set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=armv8.2-a+dotprod")
    endif()
endif()

if(FORGEPAL_ENABLE_VULKAN)
    find_package(Vulkan QUIET)
    if(Vulkan_FOUND)
        message(STATUS "ForgePal: Vulkan SDK found — enabling GGML_VULKAN backend.")
        set(GGML_VULKAN ON CACHE BOOL "" FORCE)
        add_compile_definitions(FORGEPAL_VULKAN_ENABLED=1)
    else()
        message(WARNING "ForgePal: Vulkan SDK not found — falling back to ARM64 CPU backend.")
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    endif()
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_cpp_build")

add_library(forgepal_llama SHARED
    llama_bridge.cpp
)

target_include_directories(forgepal_llama PRIVATE
    "${LLAMA_CPP_DIR}/include"
    "${LLAMA_CPP_DIR}/ggml/include"
)

find_library(LOG_LIB log REQUIRED)
find_library(ANDROID_LIB android REQUIRED)

target_link_libraries(forgepal_llama PRIVATE
    llama
    ggml
    ${LOG_LIB}
    ${ANDROID_LIB}
)

if(FORGEPAL_ENABLE_VULKAN AND Vulkan_FOUND)
    target_link_libraries(forgepal_llama PRIVATE Vulkan::Vulkan)
endif()

# Optional on-device whisper.cpp STT bridge (auto-enabled when third_party/whisper.cpp exists)
set(WHISPER_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/whisper.cpp")
if(EXISTS "${WHISPER_CPP_DIR}/CMakeLists.txt")
    set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    add_subdirectory("${WHISPER_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/whisper_cpp_build")

    add_library(forgepal_whisper SHARED
        whisper_bridge.cpp
    )
    target_include_directories(forgepal_whisper PRIVATE
        "${WHISPER_CPP_DIR}/include"
    )
    target_link_libraries(forgepal_whisper PRIVATE
        whisper
        ${LOG_LIB}
        ${ANDROID_LIB}
    )
endif()
