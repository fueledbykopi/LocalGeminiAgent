#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <exception>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "StableDiffusionJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if HAVE_SD_CPP
#include "stable-diffusion.h"
#endif

namespace {
std::mutex g_sd_mutex;
std::string g_last_error;
std::atomic<bool> g_sd_cancel_requested{false};

#if HAVE_SD_CPP
std::once_flag g_sd_log_flag;
sd_ctx_t* g_sd_ctx = nullptr;
std::atomic<sd_ctx_t*> g_sd_ctx_atomic{nullptr};

void androidSdLogCallback(enum sd_log_level_t level, const char* text, void*) {
    if (!text) return;
    switch (level) {
        case SD_LOG_ERROR: LOGE("%s", text); break;
        case SD_LOG_WARN:  LOGW("%s", text); break;
        case SD_LOG_INFO:  LOGI("%s", text); break;
        default: break;
    }
}

struct ProgressBridge {
    JNIEnv* env;
    jobject callback;
    jmethodID onProgressMethod;
};

void androidSdProgressCallback(const sd_generation_progress_t* progress, void* userdata) {
    if (!progress || !userdata) return;
    auto* bridge = static_cast<ProgressBridge*>(userdata);
    if (!bridge->env || !bridge->callback || !bridge->onProgressMethod) return;

    const char* stageStr = progress->stage ? progress->stage : "working";
    jstring jStage = bridge->env->NewStringUTF(stageStr);
    if (jStage) {
        bridge->env->CallVoidMethod(
            bridge->callback,
            bridge->onProgressMethod,
            jStage,
            static_cast<jint>(progress->completed),
            static_cast<jint>(progress->total)
        );
        if (bridge->env->ExceptionCheck()) bridge->env->ExceptionClear();
        bridge->env->DeleteLocalRef(jStage);
    }
}

void setOptBestEffortBool(sd_opt_t* opt, const char* key, bool val) {
    sd_status_t st = sd_opt_set_bool(opt, key, val);
    if (st != SD_STATUS_OK) {
        LOGW("Optional SD bool key '%s' skipped (status=%d)", key, static_cast<int>(st));
    }
}

void setOptBestEffortString(sd_opt_t* opt, const char* key, const char* val) {
    sd_status_t st = sd_opt_set_string(opt, key, val);
    if (st != SD_STATUS_OK) {
        LOGW("Optional SD string key '%s'='%s' skipped (status=%d)", key, val, static_cast<int>(st));
    }
}

void setOptBestEffortInt(sd_opt_t* opt, const char* key, int64_t val) {
    sd_status_t st = sd_opt_set_int(opt, key, val);
    if (st != SD_STATUS_OK) {
        LOGW("Optional SD int key '%s'=%lld skipped (status=%d)", key, static_cast<long long>(val), static_cast<int>(st));
    }
}

void setOptBestEffortFloat(sd_opt_t* opt, const char* key, double val) {
    sd_status_t st = sd_opt_set_float(opt, key, val);
    if (st != SD_STATUS_OK) {
        LOGW("Optional SD float key '%s'=%f skipped (status=%d)", key, val, static_cast<int>(st));
    }
}
#endif
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_isNativeEngineCompiled(JNIEnv*, jobject) {
#if HAVE_SD_CPP
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_getLastError(JNIEnv* env, jobject) {
    std::string err = g_last_error;
    return env->NewStringUTF(err.c_str());
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_cancelGeneration(JNIEnv*, jobject) {
    g_sd_cancel_requested.store(true);
#if HAVE_SD_CPP
    sd_ctx_t* ctx = g_sd_ctx_atomic.load();
    if (ctx) {
        sd_cancel_generation(ctx, SD_CANCEL_ALL);
        LOGI("Requested SD generation cancellation");
    }
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_loadModel(
        JNIEnv* env, jobject, jstring jModelPath, jint nThreads, jint maxRamMb) {
    try {
        std::lock_guard<std::mutex> lock(g_sd_mutex);
        g_last_error.clear();
        g_sd_cancel_requested.store(false);

        if (!jModelPath) {
            g_last_error = "Path model SD kosong.";
            return JNI_FALSE;
        }
        const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
        if (!pathChars) {
            g_last_error = "Gagal membaca path model SD.";
            return JNI_FALSE;
        }
        std::string modelPath(pathChars);
        env->ReleaseStringUTFChars(jModelPath, pathChars);

#if HAVE_SD_CPP
        std::call_once(g_sd_log_flag, []() {
            sd_set_log_callback(androidSdLogCallback, nullptr, false);
        });

        if (g_sd_ctx) {
            g_sd_ctx_atomic.store(nullptr);
            sd_ctx_free(g_sd_ctx);
            g_sd_ctx = nullptr;
        }

        sd_ctx_opt_t* opt = sd_ctx_opt_create();
        if (!opt) {
            g_last_error = "Gagal mengalokasi sd_ctx_opt_t (memori penuh).";
            return JNI_FALSE;
        }

        int safeThreads = std::clamp(static_cast<int>(nThreads > 0 ? nThreads : 4), 1, 4);
        if (sd_opt_set_string(opt, "model_path", modelPath.c_str()) != SD_STATUS_OK) {
            const char* err = sd_get_last_error();
            g_last_error = err ? err : "Gagal set model_path";
            sd_opt_free(opt);
            return JNI_FALSE;
        }
        sd_opt_set_int(opt, "n_threads", safeThreads);

        // CRITICAL OPPO A38 / 4-6GB RAM FIXES (verified against upstream stable-diffusion.cpp c_api.md):
        // 1. run_once=true: releases CLIP before UNet, releases UNet before VAE -> cuts peak RAM ~50%!
        // 2. enable_mmap=true: memory-maps GGUF weights instead of copying 1.8GB into anonymous heap!
        // 3. auto_fit=true + max_ram: constrains tensor allocation strictly within available Android RAM!
        // 4. batched_cfg=false + segmented_compute="on" + disable_prefetch=true: eliminates RAM spikes!
        setOptBestEffortBool(opt, "run_once", true);
        setOptBestEffortBool(opt, "enable_mmap", true);
        setOptBestEffortBool(opt, "auto_fit", true);
        setOptBestEffortBool(opt, "batched_cfg", false);
        setOptBestEffortBool(opt, "disable_prefetch", true);
        setOptBestEffortString(opt, "segmented_compute", "on");
        setOptBestEffortBool(opt, "diffusion_flash_attn", true);
        setOptBestEffortBool(opt, "flash_attn", true);

        if (maxRamMb > 0) {
            int clampedMb = std::clamp(static_cast<int>(maxRamMb), 640, 4096);
            std::string ramStr = std::to_string(clampedMb) + "M";
            setOptBestEffortString(opt, "max_ram", ramStr.c_str());
            LOGI("SD max_ram budget set to %s", ramStr.c_str());
        }

        sd_status_t status = sd_ctx_create(opt, &g_sd_ctx);
        sd_opt_free(opt);

        if (status != SD_STATUS_OK || !g_sd_ctx) {
            const char* err = sd_get_last_error();
            g_last_error = err ? err : "sd_ctx_create gagal";
            LOGE("Failed to load SD model (%s): %s", modelPath.c_str(), g_last_error.c_str());
            return JNI_FALSE;
        }
        g_sd_ctx_atomic.store(g_sd_ctx);
        LOGI("Loaded SD context (run_once+mmap+auto_fit): %s (threads=%d)", modelPath.c_str(), safeThreads);
        return JNI_TRUE;
#else
        LOGI("Stub SD loadModel called for %s", modelPath.c_str());
        return JNI_TRUE;
#endif
    } catch (const std::exception& e) {
        g_last_error = e.what();
        LOGE("Exception in SD loadModel: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        g_last_error = "Native exception saat memuat model Stable Diffusion.";
        LOGE("Unknown exception in SD loadModel");
        return JNI_FALSE;
    }
}

JNIEXPORT void JNICALL
Java_com_localgemini_agent_nativebridge_StableDiffusionBridge_unloadModel(JNIEnv*, jobject) {
    try {
        g_sd_cancel_requested.store(true);
#if HAVE_SD_CPP
        sd_ctx_t* runningCtx = g_sd_ctx_atomic.load();
        if (runningCtx) {
            sd_cancel_generation(runningCtx, SD_CANCEL_ALL);
        }
#endif
        std::lock_guard<std::mutex> lock(g_sd_mutex);
#if HAVE_SD_CPP
        if (g_sd_ctx) {
            g_sd_ctx_atomic.store(nullptr);
            sd_ctx_free(g_sd_ctx);
            g_sd_ctx = nullptr;
        }
#endif
        LOGI("Stable Diffusion unloaded from RAM");
    } catch (...) {
        LOGE("Unknown exception in SD unloadModel");
    }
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
        jlong seed,
        jobject progressCallback) {
    try {
        std::lock_guard<std::mutex> lock(g_sd_mutex);
        g_last_error.clear();
        g_sd_cancel_requested.store(false);

        std::string prompt;
        std::string negPrompt;
        if (jPrompt) {
            const char* pChars = env->GetStringUTFChars(jPrompt, nullptr);
            if (pChars) {
                prompt.assign(pChars);
                env->ReleaseStringUTFChars(jPrompt, pChars);
            }
        }
        if (jNegativePrompt) {
            const char* nChars = env->GetStringUTFChars(jNegativePrompt, nullptr);
            if (nChars) {
                negPrompt.assign(nChars);
                env->ReleaseStringUTFChars(jNegativePrompt, nChars);
            }
        }

        // Align dimensions to multiples of 64 (required by SD 1.5 / SD-Turbo latent grid)
        int safeW = std::clamp(((width > 0 ? static_cast<int>(width) : 320) / 64) * 64, 256, 512);
        int safeH = std::clamp(((height > 0 ? static_cast<int>(height) : 320) / 64) * 64, 256, 512);
        int safeSteps = std::clamp(static_cast<int>(steps > 0 ? steps : 4), 1, 20);
        double safeCfg = cfgScale >= 1.0f ? static_cast<double>(cfgScale) : 1.0;

#if HAVE_SD_CPP
        if (!g_sd_ctx) {
            g_last_error = "Konteks Stable Diffusion belum dimuat.";
            return nullptr;
        }

        sd_cancel_generation(g_sd_ctx, SD_CANCEL_RESET);

        // Optional live progress callback
        ProgressBridge bridge{env, nullptr, nullptr};
        if (progressCallback) {
            jclass cbClass = env->GetObjectClass(progressCallback);
            jmethodID mid = cbClass ? env->GetMethodID(cbClass, "onProgress", "(Ljava/lang/String;II)V") : nullptr;
            if (mid) {
                bridge.callback = progressCallback;
                bridge.onProgressMethod = mid;
                sd_progress_options_t pOpts{};
                pOpts.console_progress = false;
                pOpts.preview.mode = "none";
                pOpts.preview.interval = 0;
                pOpts.preview.denoised = false;
                pOpts.preview.noisy = false;
                sd_ctx_set_progress_callback(g_sd_ctx, androidSdProgressCallback, &bridge, &pOpts);
            }
        }

        sd_img_gen_opt_t* gen = sd_img_gen_opt_create();
        if (!gen) {
            sd_ctx_set_progress_callback(g_sd_ctx, nullptr, nullptr, nullptr);
            g_last_error = "Gagal membuat sd_img_gen_opt_t (memori penuh).";
            return nullptr;
        }

        // Use EXACT official stable-diffusion.cpp C API keys (verified against docs/guides/c_api.md)
        sd_opt_set_string(gen, "prompt", prompt.c_str());
        // Skip negative prompt when CFG <= 1.0 (SD-Turbo) so unconditional pass is never evaluated
        if (safeCfg > 1.01 && !negPrompt.empty()) {
            sd_opt_set_string(gen, "negative_prompt", negPrompt.c_str());
        } else {
            sd_opt_set_string(gen, "negative_prompt", "");
        }
        sd_opt_set_int(gen, "width", safeW);
        sd_opt_set_int(gen, "height", safeH);
        sd_opt_set_int(gen, "seed", static_cast<int64_t>(seed));
        setOptBestEffortInt(gen, "sample.steps", safeSteps);
        setOptBestEffortFloat(gen, "sample.guidance.txt_cfg", safeCfg);
        setOptBestEffortString(gen, "sample.method", "euler_a");

        // Aggressive VAE tiling keeps VAE decode peak RAM tiny on Oppo A38 (4-6GB RAM)
        setOptBestEffortBool(gen, "vae_tiling.enabled", true);
        setOptBestEffortInt(gen, "vae_tiling.tile_size_w", 192);
        setOptBestEffortInt(gen, "vae_tiling.tile_size_h", 192);
        setOptBestEffortFloat(gen, "vae_tiling.target_overlap", 0.25);

        LOGI("Starting SD image gen: %dx%d, steps=%d, cfg=%.2f", safeW, safeH, safeSteps, safeCfg);

        sd_result_t* result = nullptr;
        sd_status_t status = sd_generate_image(g_sd_ctx, gen, &result);
        sd_opt_free(gen);
        sd_ctx_set_progress_callback(g_sd_ctx, nullptr, nullptr, nullptr);

        if (status == SD_STATUS_CANCELLED || g_sd_cancel_requested.load()) {
            g_last_error = "Pembuatan gambar dibatalkan oleh pengguna.";
            if (result) sd_result_free(result);
            return nullptr;
        }

        if (status != SD_STATUS_OK || !result || sd_result_get_image_count(result) == 0) {
            const char* err = sd_get_last_error();
            g_last_error = err ? err : ("sd_generate_image gagal (status=" + std::to_string(static_cast<int>(status)) + ")");
            LOGE("sd_generate_image failed: %s", g_last_error.c_str());
            if (result) sd_result_free(result);
            return nullptr;
        }

        const sd_tensor_t* imgTensor = sd_result_get_image(result, 0);
        if (!imgTensor) {
            g_last_error = "Tensor gambar kosong.";
            sd_result_free(result);
            return nullptr;
        }

        const void* rawData = sd_tensor_data(imgTensor);
        size_t byteLen = sd_tensor_byte_size(imgTensor);
        int64_t ch = sd_tensor_rank(imgTensor) >= 1 ? sd_tensor_dim(imgTensor, 0) : 3;
        int64_t outW = sd_tensor_rank(imgTensor) >= 2 ? sd_tensor_dim(imgTensor, 1) : safeW;
        int64_t outH = sd_tensor_rank(imgTensor) >= 3 ? sd_tensor_dim(imgTensor, 2) : safeH;
        LOGI("SD output tensor: ch=%lld, w=%lld, h=%lld, bytes=%zu",
             static_cast<long long>(ch), static_cast<long long>(outW), static_cast<long long>(outH), byteLen);

        if (!rawData || byteLen == 0) {
            g_last_error = "Data piksel gambar kosong.";
            sd_result_free(result);
            return nullptr;
        }

        // Prefix 8-byte header [width(int32 LE), height(int32 LE)] + raw RGB/RGBA bytes so Kotlin ALWAYS matches exact dimensions
        size_t totalBytes = 8 + byteLen;
        jbyteArray out = env->NewByteArray(static_cast<jsize>(totalBytes));
        if (!out) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            g_last_error = "JVM kehabisan memori saat menyalin piksel gambar.";
            sd_result_free(result);
            return nullptr;
        }
        int32_t header[2] = { static_cast<int32_t>(outW), static_cast<int32_t>(outH) };
        env->SetByteArrayRegion(out, 0, 8, reinterpret_cast<const jbyte*>(header));
        env->SetByteArrayRegion(out, 8, static_cast<jsize>(byteLen), reinterpret_cast<const jbyte*>(rawData));
        sd_result_free(result);
        return out;
#else
        std::vector<uint8_t> rgb(static_cast<size_t>(safeW) * safeH * 3);
        uint32_t hash = 2166136261u;
        for (char c : prompt) hash = (hash ^ static_cast<uint8_t>(c)) * 16777619u;
        for (int y = 0; y < safeH; ++y) {
            for (int x = 0; x < safeW; ++x) {
                int idx = (y * safeW + x) * 3;
                rgb[idx]     = static_cast<uint8_t>((x * 255 / safeW + (hash & 0xFF)) & 0xFF);
                rgb[idx + 1] = static_cast<uint8_t>((y * 255 / safeH + ((hash >> 8) & 0xFF)) & 0xFF);
                rgb[idx + 2] = static_cast<uint8_t>((((x + y) * 127 / (safeW + safeH)) + ((hash >> 16) & 0xFF)) & 0xFF);
            }
        }
        jbyteArray out = env->NewByteArray(static_cast<jsize>(8 + rgb.size()));
        if (!out) return nullptr;
        int32_t header[2] = { safeW, safeH };
        env->SetByteArrayRegion(out, 0, 8, reinterpret_cast<const jbyte*>(header));
        env->SetByteArrayRegion(out, 8, static_cast<jsize>(rgb.size()), reinterpret_cast<const jbyte*>(rgb.data()));
        return out;
#endif
    } catch (const std::exception& e) {
        g_last_error = e.what();
        LOGE("Exception in SD generateRgb: %s", e.what());
        return nullptr;
    } catch (...) {
        g_last_error = "Native exception saat menghasilkan gambar.";
        LOGE("Unknown exception in SD generateRgb");
        return nullptr;
    }
}

} // extern "C"
