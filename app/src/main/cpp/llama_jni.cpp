#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <exception>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if HAVE_LLAMA_CPP
#include "llama.h"
#endif

namespace {
std::mutex g_llama_mutex;
std::atomic<bool> g_stop_requested{false};
std::string g_loaded_model_path;
int g_loaded_n_ctx = 2048;
int g_loaded_n_batch = 256;

#if HAVE_LLAMA_CPP
std::once_flag g_backend_init_flag;
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
std::vector<llama_token> g_cached_tokens;
#endif

size_t completeUtf8PrefixLen(const std::string& s) {
    size_t len = s.size();
    if (len == 0) return 0;
    size_t checkStart = len > 4 ? len - 4 : 0;
    for (size_t i = len; i > checkStart; --i) {
        unsigned char c = static_cast<unsigned char>(s[i - 1]);
        if ((c & 0x80) == 0) return len;
        if ((c & 0xC0) == 0xC0) {
            size_t expected = 1;
            if ((c & 0xE0) == 0xC0) expected = 2;
            else if ((c & 0xF0) == 0xE0) expected = 3;
            else if ((c & 0xF8) == 0xF0) expected = 4;
            size_t actual = len - (i - 1);
            if (actual < expected) return i - 1;
            return len;
        }
    }
    return len;
}

jbyteArray stringToByteArray(JNIEnv* env, const std::string& s) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
    if (!arr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }
    if (!s.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()),
                                reinterpret_cast<const jbyte*>(s.data()));
    }
    return arr;
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_isNativeEngineCompiled(JNIEnv*, jobject) {
#if HAVE_LLAMA_CPP
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_loadModel(
        JNIEnv* env, jobject, jstring jModelPath, jint nCtx, jint nThreads, jboolean kvQuant8) {
    try {
        std::lock_guard<std::mutex> lock(g_llama_mutex);
        if (!jModelPath) return JNI_FALSE;
        const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
        if (!pathChars) return JNI_FALSE;
        std::string modelPath(pathChars);
        env->ReleaseStringUTFChars(jModelPath, pathChars);

#if HAVE_LLAMA_CPP
        if (g_ctx) {
            llama_free(g_ctx);
            g_ctx = nullptr;
        }
        if (g_model) {
            llama_model_free(g_model);
            g_model = nullptr;
        }
        g_cached_tokens.clear();

        // Initialize ggml/llama backend ONCE per process (safe when sharing upstream ggml with SD.cpp)
        std::call_once(g_backend_init_flag, []() {
            llama_backend_init();
        });

        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0;
        mparams.use_mmap = true;
        mparams.use_mlock = false;

        g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
        if (!g_model) {
            LOGE("Failed to load GGUF model: %s", modelPath.c_str());
            return JNI_FALSE;
        }

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = nCtx > 0 ? nCtx : 2048;
        // Balanced batch size: fast prompt prefill while keeping peak RAM tight on 4-6GB devices
        cparams.n_batch = std::min(static_cast<int>(cparams.n_ctx), 256);
        cparams.n_ubatch = std::min(static_cast<int>(cparams.n_batch), 128);
        int decodeThreads = std::clamp(static_cast<int>(nThreads > 0 ? nThreads : 4), 1, 8);
        // Prefill is compute-bound; using up to 6 threads on octa-core SoCs (e.g. Helio G85) speeds up TTFT
        int batchThreads = std::clamp(std::max(decodeThreads, 4), 1, 6);
        cparams.n_threads = decodeThreads;
        cparams.n_threads_batch = batchThreads;
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        if (kvQuant8) {
            cparams.type_k = GGML_TYPE_Q8_0;
            cparams.type_v = GGML_TYPE_Q8_0;
        }

        g_ctx = llama_init_from_model(g_model, cparams);
        if (!g_ctx) {
            LOGE("Failed to create llama_context");
            llama_model_free(g_model);
            g_model = nullptr;
            return JNI_FALSE;
        }

        g_loaded_model_path = modelPath;
        g_loaded_n_ctx = static_cast<int>(cparams.n_ctx);
        g_loaded_n_batch = static_cast<int>(cparams.n_batch);
        LOGI("Loaded GGUF: %s (ctx=%d, batch=%d, ubatch=%d, thr=%d/%d, kvQ8=%d, fa=auto)",
             modelPath.c_str(), g_loaded_n_ctx, g_loaded_n_batch,
             static_cast<int>(cparams.n_ubatch), decodeThreads, batchThreads, kvQuant8 ? 1 : 0);
        return JNI_TRUE;
#else
        g_loaded_model_path = modelPath;
        LOGI("Stub loadModel called for %s", modelPath.c_str());
        return JNI_TRUE;
#endif
    } catch (const std::exception& e) {
        LOGE("Exception in loadModel: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown exception in loadModel");
        return JNI_FALSE;
    }
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_unloadModel(JNIEnv*, jobject) {
    try {
        g_stop_requested.store(true);
        std::lock_guard<std::mutex> lock(g_llama_mutex);
#if HAVE_LLAMA_CPP
        if (g_ctx) {
            llama_free(g_ctx);
            g_ctx = nullptr;
        }
        if (g_model) {
            llama_model_free(g_model);
            g_model = nullptr;
        }
        g_cached_tokens.clear();
        g_cached_tokens.shrink_to_fit();
        // NOTE: Do NOT call llama_backend_free() here because upstream ggml is shared with stable-diffusion.cpp!
#endif
        g_loaded_model_path.clear();
        LOGI("LLM unloaded from RAM");
    } catch (...) {
        LOGE("Unknown exception in unloadModel");
    }
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_clearKvCache(JNIEnv*, jobject) {
    try {
        std::lock_guard<std::mutex> lock(g_llama_mutex);
#if HAVE_LLAMA_CPP
        if (g_ctx) {
            llama_memory_clear(llama_get_memory(g_ctx), true);
        }
        g_cached_tokens.clear();
#endif
        LOGI("LLM KV cache cleared");
    } catch (...) {
        LOGE("Unknown exception in clearKvCache");
    }
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_stopGeneration(JNIEnv*, jobject) {
    g_stop_requested.store(true);
}

JNIEXPORT jbyteArray JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_generateUtf8(
        JNIEnv* env,
        jobject,
        jbyteArray jPromptBytes,
        jint maxTokens,
        jfloat temperature,
        jfloat topP,
        jint topK,
        jfloat repeatPenalty,
        jobject callback) {
    try {
        std::lock_guard<std::mutex> lock(g_llama_mutex);
        g_stop_requested.store(false);

        jsize promptLen = jPromptBytes ? env->GetArrayLength(jPromptBytes) : 0;
        std::string prompt(static_cast<size_t>(promptLen), '\0');
        if (promptLen > 0) {
            env->GetByteArrayRegion(jPromptBytes, 0, promptLen, reinterpret_cast<jbyte*>(&prompt[0]));
        }

        jclass cbClass = callback ? env->GetObjectClass(callback) : nullptr;
        jmethodID onBytesMethod = cbClass ? env->GetMethodID(cbClass, "onTokenBytes", "([B)V") : nullptr;

        auto emitBytes = [&](const std::string& chunk) {
            if (callback && onBytesMethod && !chunk.empty()) {
                jbyteArray arr = stringToByteArray(env, chunk);
                if (arr) {
                    env->CallVoidMethod(callback, onBytesMethod, arr);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                    env->DeleteLocalRef(arr);
                }
            }
        };

#if HAVE_LLAMA_CPP
        if (!g_model || !g_ctx) {
            std::string err = "[Error] Model GGUF belum dimuat.";
            emitBytes(err);
            return stringToByteArray(env, err);
        }

        const llama_vocab* vocab = llama_model_get_vocab(g_model);
        int nPrompt = -llama_tokenize(vocab, prompt.c_str(), static_cast<int>(prompt.size()), nullptr, 0, true, true);
        if (nPrompt <= 0) {
            std::string err = "[Error] Gagal tokenisasi prompt.";
            emitBytes(err);
            return stringToByteArray(env, err);
        }

        std::vector<llama_token> tokens(static_cast<size_t>(nPrompt));
        llama_tokenize(vocab, prompt.c_str(), static_cast<int>(prompt.size()),
                       tokens.data(), static_cast<int>(tokens.size()), true, true);

        int maxPromptTokens = std::max(128, g_loaded_n_ctx - 128);
        if (static_cast<int>(tokens.size()) > maxPromptTokens) {
            int drop = static_cast<int>(tokens.size()) - maxPromptTokens;
            tokens.erase(tokens.begin(), tokens.begin() + drop);
            LOGI("Prompt truncated by %d tokens to fit n_ctx=%d", drop, g_loaded_n_ctx);
        }

        // KV Cache Prefix Reuse: keep matching prefix tokens in KV cache to skip redundant prefill (3x-10x faster TTFT!)
        size_t lcp = 0;
        const size_t maxCompare = std::min(g_cached_tokens.size(), tokens.size());
        while (lcp < maxCompare && g_cached_tokens[lcp] == tokens[lcp]) {
            ++lcp;
        }
        // Ensure at least 1 token is always decoded so logits exist for sampling
        if (lcp == tokens.size() && lcp > 0) {
            --lcp;
        }

        llama_memory_t mem = llama_get_memory(g_ctx);
        if (lcp > 0) {
            if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
                // Fallback for recurrent/hybrid architectures that don't support partial KV removal
                llama_memory_clear(mem, true);
                lcp = 0;
            }
        } else {
            llama_memory_clear(mem, true);
        }

        LOGI("Prompt tokens=%zu, KV reused=%zu, to_eval=%zu", tokens.size(), lcp, tokens.size() - lcp);

        // Decode only the new suffix tokens in safe n_batch chunks
        int chunkSize = std::max(1, g_loaded_n_batch);
        bool decodeFailed = false;
        for (size_t offset = lcp; offset < tokens.size(); offset += static_cast<size_t>(chunkSize)) {
            if (g_stop_requested.load()) break;
            int nChunk = static_cast<int>(std::min(static_cast<size_t>(chunkSize), tokens.size() - offset));
            llama_batch batch = llama_batch_get_one(tokens.data() + offset, nChunk);
            if (llama_decode(g_ctx, batch) != 0) {
                decodeFailed = true;
                break;
            }
        }

        if (decodeFailed) {
            // Safe recovery: clear KV cache completely and retry once from scratch
            llama_memory_clear(mem, true);
            g_cached_tokens.clear();
            for (size_t offset = 0; offset < tokens.size(); offset += static_cast<size_t>(chunkSize)) {
                if (g_stop_requested.load()) break;
                int nChunk = static_cast<int>(std::min(static_cast<size_t>(chunkSize), tokens.size() - offset));
                llama_batch batch = llama_batch_get_one(tokens.data() + offset, nChunk);
                if (llama_decode(g_ctx, batch) != 0) {
                    std::string err = "[Error] llama_decode gagal saat memproses prompt.";
                    emitBytes(err);
                    return stringToByteArray(env, err);
                }
            }
        }

        if (g_stop_requested.load()) {
            llama_memory_clear(mem, true);
            g_cached_tokens.clear();
            return stringToByteArray(env, "");
        }

        // Update cached token sequence with evaluated prompt
        g_cached_tokens = tokens;

        llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(
            smpl,
            llama_sampler_init_penalties(
                llama_vocab_n_tokens(vocab),
                64,
                repeatPenalty > 0.0f ? repeatPenalty : 1.1f,
                0.0f,
                0.0f
            )
        );
        if (topK > 0) {
            llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
        }
        if (topP > 0.0f && topP < 1.0f) {
            llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        }
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature > 0.01f ? temperature : 0.1f));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        int availableCtx = std::max(64, g_loaded_n_ctx - static_cast<int>(tokens.size()) - 4);
        int limit = std::min(maxTokens > 0 ? maxTokens : 768, availableCtx);

        std::string fullOutput;
        fullOutput.reserve(static_cast<size_t>(limit) * 4);
        std::string utf8Pending;
        std::string emitBuffer;
        emitBuffer.reserve(64);
        auto lastFlush = std::chrono::steady_clock::now();

        auto flushEmitBuffer = [&]() {
            if (!emitBuffer.empty()) {
                emitBytes(emitBuffer);
                emitBuffer.clear();
                lastFlush = std::chrono::steady_clock::now();
            }
        };

        for (int i = 0; i < limit; ++i) {
            if (g_stop_requested.load()) break;

            llama_token newToken = llama_sampler_sample(smpl, g_ctx, -1);
            if (llama_vocab_is_eog(vocab, newToken)) break;

            char buf[256];
            int n = llama_token_to_piece(vocab, newToken, buf, sizeof(buf), 0, true);
            if (n > 0) {
                utf8Pending.append(buf, static_cast<size_t>(n));
                size_t validLen = completeUtf8PrefixLen(utf8Pending);
                if (validLen > 0) {
                    std::string piece = utf8Pending.substr(0, validLen);
                    utf8Pending.erase(0, validLen);
                    fullOutput += piece;
                    emitBuffer += piece;

                    // Guard against raw template end tokens leaking through
                    if (fullOutput.size() >= 10 &&
                        (fullOutput.compare(fullOutput.size() - 10, 10, "<|im_end|>") == 0 ||
                         fullOutput.compare(fullOutput.size() - 10, 10, "<|eot_id|>") == 0)) {
                        fullOutput.erase(fullOutput.size() - 10);
                        if (emitBuffer.size() >= 10) emitBuffer.erase(emitBuffer.size() - 10);
                        break;
                    }

                    auto now = std::chrono::steady_clock::now();
                    auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastFlush).count();
                    if (emitBuffer.size() >= 16 || elapsedMs >= 35 || piece.find('\n') != std::string::npos) {
                        flushEmitBuffer();
                    }
                }
            }

            llama_batch batch = llama_batch_get_one(&newToken, 1);
            if (llama_decode(g_ctx, batch) != 0) {
                g_cached_tokens.clear();
                break;
            }
            g_cached_tokens.push_back(newToken);
        }

        if (!utf8Pending.empty()) {
            fullOutput += utf8Pending;
            emitBuffer += utf8Pending;
        }
        flushEmitBuffer();

        llama_sampler_free(smpl);
        return stringToByteArray(env, fullOutput);
#else
        std::string msg = "[Native Stub] Engine llama.cpp belum dikompilasi ke APK ini.\n"
                          "Build via GitHub Actions workflow, atau aktifkan Mode Hybrid (Ollama/OpenAI-compatible API) di Pengaturan.";
        emitBytes(msg);
        return stringToByteArray(env, msg);
#endif
    } catch (const std::exception& e) {
        LOGE("Exception in generateUtf8: %s", e.what());
        std::string err = std::string("[Native Error] ") + e.what();
        return stringToByteArray(env, err);
    } catch (...) {
        LOGE("Unknown exception in generateUtf8");
        return stringToByteArray(env, "[Native Error] Terjadi kesalahan tak terduga saat inferensi.");
    }
}

} // extern "C"
