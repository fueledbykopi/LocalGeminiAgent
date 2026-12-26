#include <jni.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "StableDiffusionJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if HAVE_SD_CPP
#include "stable-diffusion.h"
#endif

namespace {
std::mutex g_sd_mutex;
#if HAVE_SD_CPP
sd_ctx_t* g_sd_ctx = nullptr;
#endif
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_isNativeEngineCompiled(JNIEnv*, jobject) {
#if HAVE_SD_CPP
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_loadModel(
        JNIEnv* env, jobject, jstring jModelPath, jint nThreads) {
    std::lock_guard<std::mutex> lock(g_sd_mutex);
    const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
    std::string modelPath(pathChars);
    env->ReleaseStringUTFChars(jModelPath, pathChars);

#if HAVE_SD_CPP
    if (g_sd_ctx) {
        sd_ctx_free(g_sd_ctx);
        g_sd_ctx = nullptr;
    }

    sd_ctx_opt_t* opt = sd_ctx_opt_create();
    if (!opt) return JNI_FALSE;

    sd_opt_set_string(opt, "model_path", modelPath.c_str());
    sd_opt_set_int(opt, "n_threads", nThreads > 0 ? nThreads : 4);
    sd_opt_set_bool(opt, "vae_decode_only", true);
    sd_opt_set_bool(opt, "flash_attn", true);

    sd_status_t status = sd_ctx_create(opt, &g_sd_ctx);
    sd_opt_free(opt);

    if (status != SD_STATUS_OK || !g_sd_ctx) {
        const char* err = sd_get_last_error();
        LOGE("Failed to load SD model (%s): %s", modelPath.c_str(), err ? err : "unknown");
        return JNI_FALSE;
    }
    LOGI("Loaded SD model: %s", modelPath.c_str());
    return JNI_TRUE;
#else
    LOGI("Stub SD loadModel called for %s", modelPath.c_str());
    return JNI_TRUE;
#endif
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_unloadModel(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_sd_mutex);
#if HAVE_SD_CPP
    if (g_sd_ctx) {
        sd_ctx_free(g_sd_ctx);
        g_sd_ctx = nullptr;
    }
#endif
    LOGI("Stable Diffusion unloaded from RAM");
}

JNIEXPORT jbyteArray JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_generateRgb(
        JNIEnv* env,
        jobject,
        jstring jPrompt,
        jstring jNegativePrompt,
        jint width,
        jint height,
        jint steps,
        jfloat cfgScale,
        jlong seed) {
    std::lock_guard<std::mutex> lock(g_sd_mutex);
    const char* pChars = env->GetStringUTFChars(jPrompt, nullptr);
    const char* nChars = env->GetStringUTFChars(jNegativePrompt, nullptr);
    std::string prompt(pChars);
    std::string negPrompt(nChars);
    env->ReleaseStringUTFChars(jPrompt, pChars);
    env->ReleaseStringUTFChars(jNegativePrompt, nChars);

#if HAVE_SD_CPP
    if (!g_sd_ctx) return nullptr;

    sd_img_gen_opt_t* gen = sd_img_gen_opt_create();
    if (!gen) return nullptr;

    sd_opt_set_string(gen, "prompt", prompt.c_str());
    sd_opt_set_string(gen, "negative_prompt", negPrompt.c_str());
    sd_opt_set_int(gen, "width", width > 0 ? width : 512);
    sd_opt_set_int(gen, "height", height > 0 ? height : 512);
    sd_opt_set_int(gen, "sample_steps", steps > 0 ? steps : 4);
    sd_opt_set_float(gen, "cfg_scale", (double)cfgScale);
    sd_opt_set_int(gen, "seed", (int64_t)seed);
    // Enable VAE tiling to dramatically reduce peak RAM on 4-6GB devices (e.g. Oppo A38)
    sd_opt_set_bool(gen, "vae_tiling.enabled", true);

    sd_result_t* result = nullptr;
    sd_status_t status = sd_generate_image(g_sd_ctx, gen, &result);
    sd_opt_free(gen);

    if (status != SD_STATUS_OK || !result || sd_result_get_image_count(result) == 0) {
        const char* err = sd_get_last_error();
        LOGE("sd_generate_image failed: %s", err ? err : "unknown");
        if (result) sd_result_free(result);
        return nullptr;
    }

    const sd_tensor_t* imgTensor = sd_result_get_image(result, 0);
    if (!imgTensor) {
        sd_result_free(result);
        return nullptr;
    }

    const void* rawData = sd_tensor_data(imgTensor);
    size_t byteLen = sd_tensor_byte_size(imgTensor);
    if (!rawData || byteLen == 0) {
        sd_result_free(result);
        return nullptr;
    }

    jbyteArray out = env->NewByteArray((jsize)byteLen);
    env->SetByteArrayRegion(out, 0, (jsize)byteLen, reinterpret_cast<const jbyte*>(rawData));
    sd_result_free(result);
    return out;
#else
    int w = width > 0 ? width : 256;
    int h = height > 0 ? height : 256;
    std::vector<uint8_t> rgb(w * h * 3);
    uint32_t hash = 2166136261u;
    for (char c : prompt) hash = (hash ^ (uint8_t)c) * 16777619u;
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int idx = (y * w + x) * 3;
            rgb[idx]     = (uint8_t)((x * 255 / w + (hash & 0xFF)) & 0xFF);
            rgb[idx + 1] = (uint8_t)((y * 255 / h + ((hash >> 8) & 0xFF)) & 0xFF);
            rgb[idx + 2] = (uint8_t)((((x + y) * 127 / (w + h)) + ((hash >> 16) & 0xFF)) & 0xFF);
        }
    }
    jbyteArray out = env->NewByteArray((jsize)rgb.size());
    env->SetByteArrayRegion(out, 0, (jsize)rgb.size(), reinterpret_cast<const jbyte*>(rgb.data()));
    return out;
#endif
}

} // extern "C"
