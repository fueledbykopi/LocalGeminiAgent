package com.localgemini.agent.data

import android.content.Context
import android.content.SharedPreferences

enum class InferenceMode {
    LOCAL_ON_DEVICE,
    HYBRID_REMOTE_API
}

class AppPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("local_gemini_prefs", Context.MODE_PRIVATE)

    var inferenceMode: InferenceMode
        get() = try {
            InferenceMode.valueOf(sp.getString("inference_mode", InferenceMode.LOCAL_ON_DEVICE.name)!!)
        } catch (_: Exception) {
            InferenceMode.LOCAL_ON_DEVICE
        }
        set(value) = sp.edit().putString("inference_mode", value.name).apply()

    var activeLlmPath: String
        get() = sp.getString("active_llm_path", "") ?: ""
        set(value) = sp.edit().putString("active_llm_path", value).apply()

    var activeSdPath: String
        get() = sp.getString("active_sd_path", "") ?: ""
        set(value) = sp.edit().putString("active_sd_path", value).apply()

    var contextSize: Int
        get() = sp.getInt("context_size", 2048)
        set(value) = sp.edit().putInt("context_size", value.coerceIn(512, 4096)).apply()

    var cpuThreads: Int
        get() = sp.getInt("cpu_threads", 4)
        set(value) = sp.edit().putInt("cpu_threads", value.coerceIn(1, 8)).apply()

    // Hybrid Remote Open-Source API (Ollama / OpenRouter / Groq / vLLM)
    var remoteBaseUrl: String
        get() = sp.getString("remote_base_url", "http://192.168.1.10:11434/v1") ?: ""
        set(value) = sp.edit().putString("remote_base_url", value.trimEnd('/')).apply()

    var remoteApiKey: String
        get() = sp.getString("remote_api_key", "") ?: ""
        set(value) = sp.edit().putString("remote_api_key", value).apply()

    var remoteModelName: String
        get() = sp.getString("remote_model_name", "qwen2.5-coder:7b") ?: "qwen2.5-coder:7b"
        set(value) = sp.edit().putString("remote_model_name", value).apply()

    var remoteImageEndpoint: String
        get() = sp.getString("remote_image_endpoint", "") ?: ""
        set(value) = sp.edit().putString("remote_image_endpoint", value.trimEnd('/')).apply()

    var webSearchEnabled: Boolean
        get() = sp.getBoolean("web_search_enabled", true)
        set(value) = sp.edit().putBoolean("web_search_enabled", value).apply()
}
