#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "llama.h"

namespace {

constexpr const char* kLogTag = "ForgePalLlamaJNI";
constexpr int32_t kDefaultMaxGenTokens = 1024;
constexpr float kDefaultTemperature = 0.6f;
constexpr float kDefaultTopP = 0.92f;
constexpr int32_t kDefaultTopK = 40;
constexpr int32_t kSuccess = 0;
constexpr int32_t kErrNotLoaded = -1;
constexpr int32_t kErrTokenize = -2;
constexpr int32_t kErrDecode = -3;
constexpr int32_t kErrAborted = -4;
constexpr int32_t kErrGrammar = -5;

struct BridgeState {
    std::mutex mutex;
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    int32_t n_ctx = 4096;
    bool backend_initialized = false;
    std::atomic<bool> abort_flag{false};
};

BridgeState g_state;

void releaseLocked() {
    if (g_state.ctx != nullptr) {
        llama_free(g_state.ctx);
        g_state.ctx = nullptr;
    }
    if (g_state.model != nullptr) {
        llama_model_free(g_state.model);
        g_state.model = nullptr;
    }
}

std::string jstringToUtf8(JNIEnv* env, jstring input) {
    if (input == nullptr) return {};
    const char* raw = env->GetStringUTFChars(input, nullptr);
    if (raw == nullptr) return {};
    std::string out(raw);
    env->ReleaseStringUTFChars(input, raw);
    return out;
}

std::string buildFormattedPrompt(const std::string& system_prompt, const std::string& user_prompt) {
    std::string combined;
    if (!system_prompt.empty()) {
        combined.reserve(system_prompt.size() + user_prompt.size() + 64);
        combined += "<|im_start|>system\n";
        combined += system_prompt;
        combined += "<|im_end|>\n";
    }
    combined += "<|im_start|>user\n";
    combined += user_prompt;
    combined += "<|im_end|>\n<|im_start|>assistant\n";
    return combined;
}

// Counts complete UTF-8 prefix bytes so partial multibyte sequences remain buffered.
size_t completeUtf8PrefixLength(const std::string& bytes) {
    const size_t len = bytes.size();
    if (len == 0) return 0;

    size_t i = len;
    size_t continuation = 0;
    while (i > 0 && continuation < 4) {
        unsigned char c = static_cast<unsigned char>(bytes[i - 1]);
        if ((c & 0xC0) == 0x80) {
            continuation++;
            i--;
        } else {
            size_t expected = 1;
            if ((c & 0xE0) == 0xC0) expected = 2;
            else if ((c & 0xF0) == 0xE0) expected = 3;
            else if ((c & 0xF8) == 0xF0) expected = 4;

            if (continuation + 1 < expected) {
                return i - 1;
            }
            return len;
        }
    }
    return len;
}

void emitError(JNIEnv* env, jobject callback, jmethodID on_error, const char* message) {
    if (callback == nullptr || on_error == nullptr || message == nullptr) return;
    jstring jmsg = env->NewStringUTF(message);
    if (jmsg != nullptr) {
        env->CallVoidMethod(callback, on_error, jmsg);
        env->DeleteLocalRef(jmsg);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
}

void emitToken(JNIEnv* env, jobject callback, jmethodID on_token, const std::string& utf8) {
    if (utf8.empty() || callback == nullptr || on_token == nullptr) return;
    jstring jtok = env->NewStringUTF(utf8.c_str());
    if (jtok != nullptr) {
        env->CallVoidMethod(callback, on_token, jtok);
        env->DeleteLocalRef(jtok);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
}

void emitMetrics(
    JNIEnv* env,
    jobject callback,
    jmethodID on_metrics,
    jint prompt_tokens,
    jint generated_tokens,
    jlong elapsed_ms
) {
    if (callback == nullptr || on_metrics == nullptr) return;
    env->CallVoidMethod(callback, on_metrics, prompt_tokens, generated_tokens, elapsed_ms);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

int32_t recommendedThreadCount() {
    unsigned int hw = std::thread::hardware_concurrency();
    if (hw == 0) return 4;
    if (hw <= 4) return static_cast<int32_t>(hw);
    return static_cast<int32_t>(hw > 6 ? 6 : hw - 1);
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_core_inference_LlamaJniBridge_nativeLoadModel(
    JNIEnv* env,
    jobject /* thiz */,
    jstring model_path,
    jint n_ctx,
    jint n_gpu_layers
) {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    const std::string path = jstringToUtf8(env, model_path);
    if (path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "loadModel called with empty path");
        return JNI_FALSE;
    }

    if (!g_state.backend_initialized) {
        llama_backend_init();
        g_state.backend_initialized = true;
    }

    releaseLocked();
    g_state.abort_flag.store(false);

    llama_model_params model_params = llama_model_default_params();
#ifdef FORGEPAL_VULKAN_ENABLED
    model_params.n_gpu_layers = n_gpu_layers > 0 ? n_gpu_layers : 0;
#else
    (void)n_gpu_layers;
    model_params.n_gpu_layers = 0;
#endif
    model_params.use_mmap = true;
    model_params.use_mlock = false;

    llama_model* model = llama_model_load_from_file(path.c_str(), model_params);
    if (model == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to load GGUF model: %s", path.c_str());
        return JNI_FALSE;
    }

    const int32_t safe_ctx = n_ctx >= 512 ? n_ctx : 2048;
    const int32_t threads = recommendedThreadCount();

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(safe_ctx);
    ctx_params.n_batch = 512;
    ctx_params.n_threads = threads;
    ctx_params.n_threads_batch = threads;

    llama_context* ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to allocate llama_context (n_ctx=%d)", safe_ctx);
        llama_model_free(model);
        return JNI_FALSE;
    }

    g_state.model = model;
    g_state.ctx = ctx;
    g_state.n_ctx = safe_ctx;

    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Loaded model=%s n_ctx=%d threads=%d gpu_layers=%d",
        path.c_str(),
        safe_ctx,
        threads,
        model_params.n_gpu_layers
    );
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_example_core_inference_LlamaJniBridge_nativeUnloadModel(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    g_state.abort_flag.store(true);
    std::lock_guard<std::mutex> lock(g_state.mutex);
    releaseLocked();
    g_state.abort_flag.store(false);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Unloaded llama model and freed context.");
}

JNIEXPORT void JNICALL
Java_com_example_core_inference_LlamaJniBridge_nativeAbortGeneration(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    g_state.abort_flag.store(true);
}

JNIEXPORT jint JNICALL
Java_com_example_core_inference_LlamaJniBridge_nativeGenerateStream(
    JNIEnv* env,
    jobject /* thiz */,
    jstring j_prompt,
    jstring j_system_prompt,
    jstring j_grammar_gbnf,
    jobject callback
) {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    if (g_state.model == nullptr || g_state.ctx == nullptr) {
        return kErrNotLoaded;
    }
    if (callback == nullptr) {
        return kErrDecode;
    }

    jclass cb_class = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)V");
    jmethodID on_metrics = env->GetMethodID(cb_class, "onMetrics", "(IIJ)V");
    jmethodID on_error = env->GetMethodID(cb_class, "onError", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cb_class);

    if (on_token == nullptr || on_metrics == nullptr || on_error == nullptr) {
        return kErrDecode;
    }

    g_state.abort_flag.store(false);
    const auto start_tp = std::chrono::steady_clock::now();

    const std::string prompt = jstringToUtf8(env, j_prompt);
    const std::string system_prompt = jstringToUtf8(env, j_system_prompt);
    const std::string grammar_gbnf = jstringToUtf8(env, j_grammar_gbnf);
    const std::string formatted = buildFormattedPrompt(system_prompt, prompt);

    const llama_vocab* vocab = llama_model_get_vocab(g_state.model);
    const int32_t max_prompt_tokens = g_state.n_ctx > 256 ? g_state.n_ctx - 256 : g_state.n_ctx;

    std::vector<llama_token> prompt_tokens(max_prompt_tokens);
    int32_t n_prompt = llama_tokenize(
        vocab,
        formatted.c_str(),
        static_cast<int32_t>(formatted.size()),
        prompt_tokens.data(),
        static_cast<int32_t>(prompt_tokens.size()),
        true,
        true
    );
    if (n_prompt < 0) {
        prompt_tokens.resize(static_cast<size_t>(-n_prompt));
        n_prompt = llama_tokenize(
            vocab,
            formatted.c_str(),
            static_cast<int32_t>(formatted.size()),
            prompt_tokens.data(),
            static_cast<int32_t>(prompt_tokens.size()),
            true,
            true
        );
    }
    if (n_prompt <= 0) {
        emitError(env, callback, on_error, "Failed to tokenize prompt.");
        return kErrTokenize;
    }
    prompt_tokens.resize(static_cast<size_t>(n_prompt));

    llama_memory_clear(llama_get_memory(g_state.ctx), true);

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);

    if (!grammar_gbnf.empty()) {
        llama_sampler* grammar_sampler = llama_sampler_init_grammar(vocab, grammar_gbnf.c_str(), "root");
        if (grammar_sampler == nullptr) {
            llama_sampler_free(smpl);
            emitError(env, callback, on_error, "Invalid GBNF grammar specification.");
            return kErrGrammar;
        }
        llama_sampler_chain_add(smpl, grammar_sampler);
    }

    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(kDefaultTopK));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(kDefaultTopP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(kDefaultTemperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    // Evaluate prompt batch
    llama_batch prompt_batch = llama_batch_get_one(prompt_tokens.data(), n_prompt);
    if (llama_decode(g_state.ctx, prompt_batch) != 0) {
        llama_sampler_free(smpl);
        emitError(env, callback, on_error, "Prompt decode failed.");
        return kErrDecode;
    }

    int32_t n_generated = 0;
    int32_t status = kSuccess;
    std::string pending_utf8;
    std::vector<char> piece_buf(256);

    while (n_generated < kDefaultMaxGenTokens && (n_prompt + n_generated) < g_state.n_ctx) {
        if (g_state.abort_flag.load()) {
            status = kErrAborted;
            break;
        }

        const llama_token next_token = llama_sampler_sample(smpl, g_state.ctx, -1);
        llama_sampler_accept(smpl, next_token);

        if (llama_vocab_is_eog(vocab, next_token)) {
            break;
        }

        int32_t n_chars = llama_token_to_piece(
            vocab,
            next_token,
            piece_buf.data(),
            static_cast<int32_t>(piece_buf.size()),
            0,
            true
        );
        if (n_chars < 0) {
            piece_buf.resize(static_cast<size_t>(-n_chars));
            n_chars = llama_token_to_piece(
                vocab,
                next_token,
                piece_buf.data(),
                static_cast<int32_t>(piece_buf.size()),
                0,
                true
            );
        }

        if (n_chars > 0) {
            pending_utf8.append(piece_buf.data(), static_cast<size_t>(n_chars));
            const size_t valid_len = completeUtf8PrefixLength(pending_utf8);
            if (valid_len > 0) {
                emitToken(env, callback, on_token, pending_utf8.substr(0, valid_len));
                pending_utf8.erase(0, valid_len);
            }
        }

        n_generated++;
        llama_token token_copy = next_token;
        llama_batch next_batch = llama_batch_get_one(&token_copy, 1);
        if (llama_decode(g_state.ctx, next_batch) != 0) {
            emitError(env, callback, on_error, "Token decode failed.");
            status = kErrDecode;
            break;
        }
    }

    if (!pending_utf8.empty()) {
        emitToken(env, callback, on_token, pending_utf8);
    }

    llama_sampler_free(smpl);

    const auto elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - start_tp
    ).count();
    emitMetrics(env, callback, on_metrics, n_prompt, n_generated, static_cast<jlong>(elapsed_ms));

    return status;
}

} // extern "C"
