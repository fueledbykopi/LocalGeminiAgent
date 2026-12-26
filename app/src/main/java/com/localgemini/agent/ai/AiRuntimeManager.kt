package com.localgemini.agent.ai

import android.content.Context
import android.graphics.Bitmap
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ReasoningLevel
import com.localgemini.agent.nativebridge.LlamaBridge
import com.localgemini.agent.nativebridge.StableDiffusionBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream

/**
 * Coordinates Dynamic RAM Swapping on 4-8GB Android devices (incl. Oppo A38):
 * - Never keeps LLM and Stable Diffusion loaded simultaneously
 * - Supports Q8_0 KV Cache quantization to cut context RAM ~45%
 * - Controls local & remote reasoning (Qwen3 /think & /no_think, DeepSeek-R1 <think>, API reasoning_effort)
 */
class AiRuntimeManager(private val context: Context) {

    private val mutex = Mutex()
    private val hybridClient = HybridApiClient()

    @Volatile
    private var loadedLlmPath: String? = null
    @Volatile
    private var loadedLlmConfigKey: String? = null
    @Volatile
    private var loadedSdPath: String? = null

    val currentActiveEngineLabel: String
        get() {
            val prefs = LocalGeminiApp.instance.prefs
            return if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
                "Hybrid: ${prefs.remoteModelName}"
            } else {
                val f = File(prefs.activeLlmPath)
                if (f.exists()) "Local: ${f.nameWithoutExtension.take(24)}" else "Local (Belum pilih model)"
            }
        }

    fun stopCurrent() {
        LlamaBridge.stopGeneration()
        hybridClient.cancel()
    }

    fun emergencyReleaseRam() {
        LlamaBridge.unloadModel()
        StableDiffusionBridge.unloadModel()
        loadedLlmPath = null
        loadedLlmConfigKey = null
        loadedSdPath = null
        System.gc()
    }

    suspend fun generateText(
        messages: List<Pair<String, String>>,
        reasoningLevel: ReasoningLevel = LocalGeminiApp.instance.prefs.reasoningLevel,
        onToken: (String) -> Unit
    ): String = mutex.withLock {
        val prefs = LocalGeminiApp.instance.prefs
        val thinkBudget = if (reasoningLevel == ReasoningLevel.OFF) 0 else prefs.effectiveThinkBudget()
        val totalMaxTokens = (prefs.maxOutputTokens + thinkBudget).coerceIn(256, 4096)

        if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
            return@withLock hybridClient.streamChat(
                baseUrl = prefs.remoteBaseUrl,
                apiKey = prefs.remoteApiKey,
                model = prefs.remoteModelName,
                messages = messages,
                reasoningLevel = reasoningLevel,
                temperature = prefs.temperature,
                maxTokens = totalMaxTokens,
                sendReasoningEffort = prefs.sendApiReasoningEffort,
                onToken = onToken
            )
        }

        // Dynamic RAM Swap: ensure Stable Diffusion is unloaded before loading LLM
        if (loadedSdPath != null) {
            StableDiffusionBridge.unloadModel()
            loadedSdPath = null
            System.gc()
        }

        val modelPath = prefs.activeLlmPath
        if (modelPath.isBlank() || !File(modelPath).exists()) {
            val msg = "Model GGUF lokal belum dipilih atau belum diunduh.\n" +
                "Buka Menu → Model Manager untuk mengunduh Qwen3 1.7B atau Qwen2.5-Coder 1.5B (cocok untuk Oppo A38), " +
                "atau aktifkan Mode Hybrid di Pengaturan."
            onToken(msg)
            return@withLock msg
        }

        val safeCtx = minOf(prefs.contextSize, MemoryGuard.recommendedContextSize(context))
        val kvQ8 = prefs.kvCacheQuant8
        val configKey = "$modelPath|$safeCtx|${prefs.cpuThreads}|$kvQ8"

        if (loadedLlmPath != modelPath || loadedLlmConfigKey != configKey) {
            val ok = LlamaBridge.loadModel(modelPath, safeCtx, prefs.cpuThreads, kvQ8)
            if (!ok) {
                val err = "[RAM Guard] Gagal memuat model GGUF. Tutup aplikasi lain atau pilih model lebih kecil (Qwen3 0.6B / 1.7B Q4_K_M)."
                onToken(err)
                return@withLock err
            }
            loadedLlmPath = modelPath
            loadedLlmConfigKey = configKey
        }

        val isQwen3 = ModelCatalog.isQwen3ModelPath(modelPath)
        val isDeepSeekR1 = ModelCatalog.isDeepSeekR1ModelPath(modelPath)
        val (prompt, prefilledPrefix) = formatLocalPrompt(messages, reasoningLevel, isQwen3, isDeepSeekR1)

        val effectiveTemp = if (reasoningLevel == ReasoningLevel.OFF) {
            prefs.temperature.coerceAtMost(0.7f)
        } else {
            prefs.temperature.coerceAtLeast(0.45f)
        }

        if (prefilledPrefix.isNotEmpty() && prefilledPrefix == "<think>\n") {
            onToken(prefilledPrefix)
        }

        val generated = LlamaBridge.generate(
            prompt = prompt,
            maxTokens = totalMaxTokens,
            temperature = effectiveTemp,
            topP = 0.92f,
            topK = 40,
            repeatPenalty = 1.1f,
            onToken = onToken
        )

        return@withLock if (prefilledPrefix == "<think>\n") {
            prefilledPrefix + generated
        } else {
            generated
        }
    }

    suspend fun generateImageToFile(
        prompt: String,
        negativePrompt: String = "blurry, low quality, deformed",
        width: Int = LocalGeminiApp.instance.prefs.sdImageSize,
        height: Int = LocalGeminiApp.instance.prefs.sdImageSize,
        steps: Int = 4
    ): Result<File> = mutex.withLock {
        // Dynamic RAM Swap: MUST unload LLM first on 4-6GB RAM Android!
        if (loadedLlmPath != null) {
            LlamaBridge.unloadModel()
            loadedLlmPath = null
            loadedLlmConfigKey = null
            System.gc()
        }

        val prefs = LocalGeminiApp.instance.prefs
        val sdPath = prefs.activeSdPath
        if (StableDiffusionBridge.isNativeEngineCompiled() && (sdPath.isBlank() || !File(sdPath).exists())) {
            return@withLock Result.failure(
                IllegalStateException("Model Stable Diffusion (SD-Turbo Q4_0 GGUF) belum diunduh di Model Manager.")
            )
        }

        val safeW = width.coerceIn(256, 512)
        val safeH = height.coerceIn(256, 512)

        if (loadedSdPath != sdPath) {
            val ok = StableDiffusionBridge.loadModel(sdPath, prefs.cpuThreads)
            if (!ok) {
                return@withLock Result.failure(IllegalStateException("Gagal memuat model gambar ke RAM."))
            }
            loadedSdPath = sdPath
        }

        val rgb = StableDiffusionBridge.generateRgb(
            prompt = prompt,
            negativePrompt = negativePrompt,
            width = safeW,
            height = safeH,
            steps = steps,
            cfgScale = 1.5f,
            seed = System.currentTimeMillis()
        ) ?: return@withLock Result.failure(IllegalStateException("Engine gambar gagal menghasilkan output."))

        val outFile = File(
            LocalGeminiApp.instance.generatedImagesDir,
            "img_${System.currentTimeMillis()}.png"
        )
        saveRgbAsPng(rgb, safeW, safeH, outFile)

        // Immediately unload SD to free ~2GB RAM back for LLM chat
        StableDiffusionBridge.unloadModel()
        loadedSdPath = null
        System.gc()

        return@withLock Result.success(outFile)
    }

    private fun saveRgbAsPng(rgb: ByteArray, width: Int, height: Int, outFile: File) {
        val pixels = IntArray(width * height)
        var j = 0
        for (i in pixels.indices) {
            if (j + 2 >= rgb.size) break
            val r = rgb[j].toInt() and 0xFF
            val g = rgb[j + 1].toInt() and 0xFF
            val b = rgb[j + 2].toInt() and 0xFF
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            j += 3
        }
        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        FileOutputStream(outFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 92, fos)
        }
        bmp.recycle()
    }

    /**
     * Formats ChatML prompt with native Qwen3 / DeepSeek-R1 thinking control.
     * Returns Pair(fullPrompt, prefilledAssistantPrefix).
     */
    private fun formatLocalPrompt(
        messages: List<Pair<String, String>>,
        reasoningLevel: ReasoningLevel,
        isQwen3: Boolean,
        isDeepSeekR1: Boolean
    ): Pair<String, String> {
        val sb = StringBuilder()
        val lastUserIdx = messages.indexOfLast { it.first == "user" }

        for ((index, pair) in messages.withIndex()) {
            val role = pair.first
            var content = pair.second
            if (isQwen3 && index == lastUserIdx) {
                // Qwen3 officially supports /think and /no_think soft switches in user turns
                val directive = if (reasoningLevel == ReasoningLevel.OFF) " /no_think" else " /think"
                if (!content.endsWith(directive)) {
                    content += directive
                }
            }
            sb.append("<|im_start|>").append(role).append("\n")
            sb.append(content).append("<|im_end|>\n")
        }

        sb.append("<|im_start|>assistant\n")
        val prefill = when {
            (isQwen3 || isDeepSeekR1) && reasoningLevel == ReasoningLevel.OFF -> "<think>\n\n</think>\n"
            isDeepSeekR1 && reasoningLevel != ReasoningLevel.OFF -> "<think>\n"
            else -> ""
        }
        sb.append(prefill)
        return sb.toString() to prefill
    }
}
