#include <jni.h>
#include <android/log.h>
#include <atomic>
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

#if HAVE_LLAMA_CPP
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
#endif
}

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
        JNIEnv* env, jobject, jstring jModelPath, jint nCtx, jint nThreads) {
    std::lock_guard<std::mutex> lock(g_llama_mutex);
    const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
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

    llama_backend_init();

    llama_model_params mparams = llama_model_default_params();
    mparams.use_mmap = true;
    mparams.use_mlock = false; // Crucial on 6GB RAM Android so OS can page safely

    g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = nCtx > 0 ? nCtx : 2048;
    cparams.n_threads = nThreads > 0 ? nThreads : 4;
    cparams.n_threads_batch = cparams.n_threads;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama_context");
        llama_model_free(g_model);
        g_model = nullptr;
        return JNI_FALSE;
    }

    g_loaded_model_path = modelPath;
    LOGI("Loaded GGUF model successfully: %s (ctx=%d, threads=%d)", modelPath.c_str(), cparams.n_ctx, cparams.n_threads);
    return JNI_TRUE;
#else
    g_loaded_model_path = modelPath;
    LOGI("Stub loadModel called for %s (compile with third_party/llama.cpp for real inference)", modelPath.c_str());
    return JNI_TRUE;
#endif
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_unloadModel(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_llama_mutex);
    g_stop_requested.store(true);
#if HAVE_LLAMA_CPP
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    llama_backend_free();
#endif
    g_loaded_model_path.clear();
    LOGI("LLM unloaded from RAM");
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_stopGeneration(JNIEnv*, jobject) {
    g_stop_requested.store(true);
}

JNIEXPORT jstring JNICALL
Java_com_localgemini_agent_nativebridge_LlamaBridge_generate(
        JNIEnv* env,
        jobject,
        jstring jPrompt,
        jint maxTokens,
        jfloat temperature,
        jobject callback) {
    std::lock_guard<std::mutex> lock(g_llama_mutex);
    g_stop_requested.store(false);

    const char* promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt(promptChars);
    env->ReleaseStringUTFChars(jPrompt, promptChars);

    jclass cbClass = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID onTokenMethod = cbClass ? env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V") : nullptr;

    auto emitToken = [&](const std::string& piece) {
        if (callback && onTokenMethod && !piece.empty()) {
            jstring jPiece = env->NewStringUTF(piece.c_str());
            env->CallVoidMethod(callback, onTokenMethod, jPiece);
            env->DeleteLocalRef(jPiece);
        }
    };

#if HAVE_LLAMA_CPP
    if (!g_model || !g_ctx) {
        std::string err = "[Error] Model GGUF belum dimuat.";
        emitToken(err);
        return env->NewStringUTF(err.c_str());
    }

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    int nPrompt = -llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(), nullptr, 0, true, true);
    if (nPrompt <= 0) {
        return env->NewStringUTF("[Error] Gagal tokenisasi prompt.");
    }

    std::vector<llama_token> tokens(nPrompt);
    llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(), tokens.data(), (int)tokens.size(), true, true);

    llama_memory_clear(llama_get_memory(g_ctx), true);

    llama_batch batch = llama_batch_get_one(tokens.data(), (int)tokens.size());
    if (llama_decode(g_ctx, batch) != 0) {
        return env->NewStringUTF("[Error] llama_decode gagal pada prompt.");
    }

    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string fullOutput;
    int limit = maxTokens > 0 ? maxTokens : 512;

    for (int i = 0; i < limit; ++i) {
        if (g_stop_requested.load()) break;

        llama_token newToken = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, newToken)) break;

        char buf[256];
        int n = llama_token_to_piece(vocab, newToken, buf, sizeof(buf), 0, true);
        if (n > 0) {
            std::string piece(buf, n);
            fullOutput += piece;
            emitToken(piece);
        }

        batch = llama_batch_get_one(&newToken, 1);
        if (llama_decode(g_ctx, batch) != 0) break;
    }

    llama_sampler_free(smpl);
    return env->NewStringUTF(fullOutput.c_str());
#else
    std::string msg = "[Native Stub] Engine llama.cpp belum dikompilasi ke APK ini.\n"
                      "Clone llama.cpp ke app/src/main/cpp/third_party/llama.cpp atau build via GitHub Actions workflow, "
                      "atau aktifkan Mode Hybrid (Ollama/OpenAI-compatible API) di Pengaturan.";
    emitToken(msg);
    return env->NewStringUTF(msg.c_str());
#endif
}

} // extern "C"
