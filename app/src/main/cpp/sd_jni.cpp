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
        free_sd_ctx(g_sd_ctx);
        g_sd_ctx = nullptr;
    }
    g_sd_ctx = new_sd_ctx(
            modelPath.c_str(),
            "", "", "", "", "", "",
            true,  // vae_decode_only (saves significant RAM on 6GB devices)
            false, // vae_tiling
            true,  // free_params_immediately
            nThreads > 0 ? nThreads : 4,
            SD_TYPE_Q4_0,
            STD_DEFAULT_RNG,
            DEFAULT,
            false, false, false
    );
    if (!g_sd_ctx) {
        LOGE("Failed to load SD model: %s", modelPath.c_str());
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
        free_sd_ctx(g_sd_ctx);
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
    sd_image_t* imgs = txt2img(
            g_sd_ctx,
            prompt.c_str(),
            negPrompt.c_str(),
            -1,
            cfgScale,
            width,
            height,
            EULER_A,
            steps,
            seed,
            1,
            nullptr, 0.9f, 1.0f, false, ""
    );
    if (!imgs || !imgs[0].data) return nullptr;

    jsize byteLen = (jsize)(imgs[0].width * imgs[0].height * imgs[0].channel);
    jbyteArray out = env->NewByteArray(byteLen);
    env->SetByteArrayRegion(out, 0, byteLen, reinterpret_cast<const jbyte*>(imgs[0].data));
    free(imgs[0].data);
    free(imgs);
    return out;
#else
    // Lightweight procedural gradient preview fallback when SD C++ submodule is not compiled in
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
