# ForgePal Native Inference (`libforgepal_llama.so`)

Gradle automatically compiles `CMakeLists.txt` and `llama_bridge.cpp` when:
1. `llama.cpp` is placed at `app/src/main/cpp/third_party/llama.cpp` (e.g. `git submodule add https://github.com/ggml-org/llama.cpp app/src/main/cpp/third_party/llama.cpp`).
2. Android NDK and CMake 3.22.1 are installed under `$ANDROID_SDK_ROOT/ndk` and `$ANDROID_SDK_ROOT/cmake`.

Optional Gradle properties:
- `-PenableNativeLlama=true` — force-enable native CMake build.
- `-PenableVulkanBackend=false` — build ARM64 CPU-only (`dotprod` + `i8mm`).
