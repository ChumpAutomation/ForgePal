#include <jni.h>
#include <android/log.h>

#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "whisper.h"

namespace {

constexpr const char* kLogTag = "ForgePalWhisperJNI";

struct WhisperState {
    std::mutex mutex;
    whisper_context* ctx = nullptr;
};

WhisperState g_whisper;

std::string jstringToUtf8(JNIEnv* env, jstring input) {
    if (input == nullptr) return {};
    const char* raw = env->GetStringUTFChars(input, nullptr);
    if (raw == nullptr) return {};
    std::string out(raw);
    env->ReleaseStringUTFChars(input, raw);
    return out;
}

int32_t recommendedThreads() {
    unsigned int hw = std::thread::hardware_concurrency();
    if (hw == 0) return 4;
    return static_cast<int32_t>(hw > 4 ? 4 : hw);
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_core_voice_WhisperJniBridge_nativeLoadWhisperModel(
    JNIEnv* env,
    jobject /* thiz */,
    jstring j_path
) {
    std::lock_guard<std::mutex> lock(g_whisper.mutex);
    const std::string path = jstringToUtf8(env, j_path);
    if (path.empty()) return JNI_FALSE;

    if (g_whisper.ctx != nullptr) {
        whisper_free(g_whisper.ctx);
        g_whisper.ctx = nullptr;
    }

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context* ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to load whisper model: %s", path.c_str());
        return JNI_FALSE;
    }
    g_whisper.ctx = ctx;
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Loaded whisper model: %s", path.c_str());
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_example_core_voice_WhisperJniBridge_nativeTranscribePcm16(
    JNIEnv* env,
    jobject /* thiz */,
    jshortArray j_samples,
    jstring j_language
) {
    std::lock_guard<std::mutex> lock(g_whisper.mutex);
    if (g_whisper.ctx == nullptr || j_samples == nullptr) {
        return env->NewStringUTF("");
    }

    const jsize count = env->GetArrayLength(j_samples);
    if (count <= 0) {
        return env->NewStringUTF("");
    }

    std::vector<jshort> pcm16(static_cast<size_t>(count));
    env->GetShortArrayRegion(j_samples, 0, count, pcm16.data());

    std::vector<float> pcmf32(static_cast<size_t>(count));
    constexpr float kInvScale = 1.0f / 32768.0f;
    for (size_t i = 0; i < pcm16.size(); ++i) {
        pcmf32[i] = static_cast<float>(pcm16[i]) * kInvScale;
    }

    const std::string lang = jstringToUtf8(env, j_language);
    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.n_threads = recommendedThreads();
    wparams.print_progress = false;
    wparams.print_special = false;
    wparams.print_realtime = false;
    wparams.print_timestamps = false;
    wparams.single_segment = true;
    wparams.language = lang.empty() ? "en" : lang.c_str();

    if (whisper_full(g_whisper.ctx, wparams, pcmf32.data(), static_cast<int>(pcmf32.size())) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "whisper_full transcription failed");
        return env->NewStringUTF("");
    }

    std::string transcript;
    const int n_segments = whisper_full_n_segments(g_whisper.ctx);
    for (int i = 0; i < n_segments; ++i) {
        const char* seg = whisper_full_get_segment_text(g_whisper.ctx, i);
        if (seg != nullptr) {
            transcript += seg;
        }
    }
    return env->NewStringUTF(transcript.c_str());
}

JNIEXPORT void JNICALL
Java_com_example_core_voice_WhisperJniBridge_nativeFreeWhisperModel(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    std::lock_guard<std::mutex> lock(g_whisper.mutex);
    if (g_whisper.ctx != nullptr) {
        whisper_free(g_whisper.ctx);
        g_whisper.ctx = nullptr;
    }
}

} // extern "C"
