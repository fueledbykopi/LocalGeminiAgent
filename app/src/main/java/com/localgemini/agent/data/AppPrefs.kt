package com.localgemini.agent.data

import android.content.Context
import android.content.SharedPreferences

enum class InferenceMode {
    LOCAL_ON_DEVICE,
    HYBRID_REMOTE_API
}

enum class ReasoningLevel(
    val displayLabel: String,
    val chipLabel: String,
    val defaultThinkTokens: Int,
    val apiEffort: String
) {
    OFF("Off (Cepat, tanpa thinking)", "Off", 0, "none"),
    LOW("Low (Reasoning singkat)", "Low", 256, "low"),
    MEDIUM("Medium (Seimbang)", "Med", 512, "medium"),
    HIGH("High (Deep Reasoning)", "High", 1024, "high");

    fun next(): ReasoningLevel {
        val vals = values()
        return vals[(ordinal + 1) % vals.size]
    }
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

    // Oppo A38 (4-6GB RAM) memory optimizations
    var kvCacheQuant8: Boolean
        get() = sp.getBoolean("kv_cache_quant8", true)
        set(value) = sp.edit().putBoolean("kv_cache_quant8", value).apply()

    var sdImageSize: Int
        get() = sp.getInt("sd_image_size", 320)
        set(value) {
            val aligned = ((value.coerceIn(256, 512) / 64) * 64).coerceIn(256, 512)
            sp.edit().putInt("sd_image_size", aligned).apply()
        }

    // Reasoning & Generation controls
    var reasoningLevel: ReasoningLevel
        get() = try {
            ReasoningLevel.valueOf(sp.getString("reasoning_level", ReasoningLevel.MEDIUM.name)!!)
        } catch (_: Exception) {
            ReasoningLevel.MEDIUM
        }
        set(value) = sp.edit().putString("reasoning_level", value.name).apply()

    var showReasoningBox: Boolean
        get() = sp.getBoolean("show_reasoning_box", true)
        set(value) = sp.edit().putBoolean("show_reasoning_box", value).apply()

    // 0 = Auto (follows ReasoningLevel default); otherwise custom 128..2048
    var customThinkBudget: Int
        get() = sp.getInt("custom_think_budget", 0)
        set(value) = sp.edit().putInt("custom_think_budget", if (value <= 0) 0 else value.coerceIn(128, 2048)).apply()

    fun effectiveThinkBudget(): Int {
        if (reasoningLevel == ReasoningLevel.OFF) return 0
        return if (customThinkBudget > 0) customThinkBudget else reasoningLevel.defaultThinkTokens
    }

    var temperature: Float
        get() = sp.getFloat("temperature", 0.6f)
        set(value) = sp.edit().putFloat("temperature", value.coerceIn(0.05f, 1.5f)).apply()

    var maxOutputTokens: Int
        get() = sp.getInt("max_output_tokens", 1024)
        set(value) = sp.edit().putInt("max_output_tokens", value.coerceIn(256, 4096)).apply()

    var sendApiReasoningEffort: Boolean
        get() = sp.getBoolean("send_api_reasoning_effort", true)
        set(value) = sp.edit().putBoolean("send_api_reasoning_effort", value).apply()

    // Optional HuggingFace token for gated models
    var hfToken: String
        get() = sp.getString("hf_token", "") ?: ""
        set(value) = sp.edit().putString("hf_token", value.trim()).apply()

    // Hybrid Remote Open-Source API (Ollama / OpenRouter / Groq / DeepSeek / vLLM)
    var remoteBaseUrl: String
        get() = sp.getString("remote_base_url", "http://192.168.1.10:11434/v1") ?: ""
        set(value) = sp.edit().putString("remote_base_url", value.trimEnd('/')).apply()

    var remoteApiKey: String
        get() = sp.getString("remote_api_key", "") ?: ""
        set(value) = sp.edit().putString("remote_api_key", value).apply()

    var remoteModelName: String
        get() = sp.getString("remote_model_name", "qwen3:8b") ?: "qwen3:8b"
        set(value) = sp.edit().putString("remote_model_name", value).apply()

    var remoteImageEndpoint: String
        get() = sp.getString("remote_image_endpoint", "") ?: ""
        set(value) = sp.edit().putString("remote_image_endpoint", value.trimEnd('/')).apply()

    var webSearchEnabled: Boolean
        get() = sp.getBoolean("web_search_enabled", true)
        set(value) = sp.edit().putBoolean("web_search_enabled", value).apply()

    fun applyOppoA38Preset() {
        contextSize = 2048
        cpuThreads = 4
        kvCacheQuant8 = true
        sdImageSize = 320
        maxOutputTokens = 1024
        temperature = 0.6f
        reasoningLevel = ReasoningLevel.MEDIUM
        customThinkBudget = 0
    }
}
