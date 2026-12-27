package com.localgemini.agent.ai

import android.content.Context
import android.graphics.Bitmap
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ReasoningLevel
import com.localgemini.agent.nativebridge.LlamaBridge
import com.localgemini.agent.nativebridge.SdProgressCallback
import com.localgemini.agent.nativebridge.StableDiffusionBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates Dynamic RAM Swapping & Model Process Lifecycle on 4-8GB Android devices (incl. Oppo A38):
 * - Never keeps LLM and Stable Diffusion loaded simultaneously
 * - Exposes live process state (which model is loaded in RAM / actively generating)
 * - Supports explicit user-triggered stop & unload before switching models
 * - Uses Q8_0 KV Cache + KV prefix reuse + run_once/mmap SD budgeting
 */
class AiRuntimeManager(private val context: Context) {

    private val mutex = Mutex()
    private val hybridClient = HybridApiClient()
    private val generatingFlag = AtomicBoolean(false)

    @Volatile
    private var loadedLlmPath: String? = null
    @Volatile
    private var loadedLlmConfigKey: String? = null
    @Volatile
    private var loadedSdPath: String? = null

    val isLlmLoaded: Boolean get() = loadedLlmPath != null
    val isSdLoaded: Boolean get() = loadedSdPath != null
    val isGenerating: Boolean get() = generatingFlag.get()
    val currentLoadedLlmPath: String? get() = loadedLlmPath
    val currentLoadedSdPath: String? get() = loadedSdPath

    fun hasRunningOrLoadedModel(): Boolean =
        isLlmLoaded || isSdLoaded || isGenerating

    fun loadedModelSummary(): String? = when {
        loadedSdPath != null -> "Image Gen: ${ModelCatalog.displayNameForPath(loadedSdPath!!)}"
        loadedLlmPath != null -> "LLM: ${ModelCatalog.displayNameForPath(loadedLlmPath!!)}"
        isGenerating -> "Hybrid API (sedang berjalan)"
        else -> null
    }

    val currentActiveEngineLabel: String
        get() {
            val prefs = LocalGeminiApp.instance.prefs
            return if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
                "Hybrid: ${prefs.remoteModelName}"
            } else {
                val f = File(prefs.activeLlmPath)
                if (f.exists()) {
                    val liveDot = if (loadedLlmPath == f.absolutePath) "● " else ""
                    "${liveDot}${ModelCatalog.displayNameForPath(f.absolutePath)}"
                } else {
                    "Belum pilih model"
                }
            }
        }

    fun shortSwitcherChipLabel(): String {
        val prefs = LocalGeminiApp.instance.prefs
        return if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
            "⚡ ${prefs.remoteModelName.take(16)} ▾"
        } else {
            val path = prefs.activeLlmPath
            if (path.isNotBlank() && File(path).exists()) {
                val dot = if (loadedLlmPath == path) "● " else ""
                "⚡ $dot${ModelCatalog.displayNameForPath(path).take(16)} ▾"
            } else {
                "⚡ Pilih Model ▾"
            }
        }
    }

    fun stopCurrent() {
        LlamaBridge.stopGeneration()
        StableDiffusionBridge.cancelGeneration()
        hybridClient.cancel()
    }

    fun clearConversationKvCache() {
        if (loadedLlmPath != null) {
            LlamaBridge.clearKvCache()
        }
    }

    /**
     * Immediately signals stop on any active generation and unloads all native models from RAM.
     */
    fun emergencyReleaseRam() {
        stopCurrent()
        LlamaBridge.unloadModel()
        StableDiffusionBridge.unloadModel()
        loadedLlmPath = null
        loadedLlmConfigKey = null
        loadedSdPath = null
        generatingFlag.set(false)
        System.gc()
    }

    /**
     * Clean coroutine-safe stop & unload that waits for any ongoing native call to finish aborting
     * before releasing memory, avoiding mutex contention on model switches.
     */
    suspend fun stopAndUnloadAll(): Unit = withContext(Dispatchers.IO) {
        stopCurrent()
        mutex.withLock {
            LlamaBridge.unloadModel()
            StableDiffusionBridge.unloadModel()
            loadedLlmPath = null
            loadedLlmConfigKey = null
            loadedSdPath = null
            generatingFlag.set(false)
            System.gc()
        }
    }

    suspend fun generateText(
        messages: List<Pair<String, String>>,
        reasoningLevel: ReasoningLevel = LocalGeminiApp.instance.prefs.reasoningLevel,
        onToken: (String) -> Unit
    ): String = mutex.withLock {
        generatingFlag.set(true)
        try {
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
                    "Tap tombol ⚡ Pilih Model di bawah atau buka Model Manager untuk memilih/unduh model."
                onToken(msg)
                return@withLock msg
            }

            val safeCtx = minOf(prefs.contextSize, MemoryGuard.recommendedContextSize(context))
            val kvQ8 = prefs.kvCacheQuant8
            val configKey = "$modelPath|$safeCtx|${prefs.cpuThreads}|$kvQ8"

            if (loadedLlmPath != modelPath || loadedLlmConfigKey != configKey) {
                val ok = LlamaBridge.loadModel(modelPath, safeCtx, prefs.cpuThreads, kvQ8)
                if (!ok) {
                    loadedLlmPath = null
                    loadedLlmConfigKey = null
                    val err = "[RAM Guard] Gagal memuat model GGUF. Matikan model lain atau pilih model lebih kecil (Qwen3 0.6B / 1.7B Q4_K_M)."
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

            if (prefilledPrefix == "<think>\n") {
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
        } finally {
            generatingFlag.set(false)
        }
    }

    suspend fun generateImageToFile(
        prompt: String,
        negativePrompt: String = "",
        width: Int = LocalGeminiApp.instance.prefs.sdImageSize,
        height: Int = LocalGeminiApp.instance.prefs.sdImageSize,
        steps: Int = 4,
        onProgress: ((stage: String, completed: Int, total: Int) -> Unit)? = null
    ): Result<File> = mutex.withLock {
        generatingFlag.set(true)
        try {
            // Dynamic RAM Swap: MUST unload LLM first on 4-6GB RAM Android (Oppo A38)
            if (loadedLlmPath != null) {
                LlamaBridge.unloadModel()
                loadedLlmPath = null
                loadedLlmConfigKey = null
                System.gc()
            }

            val prefs = LocalGeminiApp.instance.prefs
            var sdPath = prefs.activeSdPath
            if (sdPath.isBlank() || !File(sdPath).exists()) {
                // Auto-detect any downloaded SD model if activeSdPath wasn't set yet
                val downloadedSd = ModelCatalog.listDownloadedModels(com.localgemini.agent.data.ModelType.IMAGE_SD).firstOrNull()
                if (downloadedSd != null) {
                    sdPath = downloadedSd.file.absolutePath
                    prefs.activeSdPath = sdPath
                }
            }

            if (StableDiffusionBridge.isNativeEngineCompiled()) {
                val sdFile = File(sdPath)
                if (sdPath.isBlank() || !sdFile.exists()) {
                    return@withLock Result.failure(
                        IllegalStateException("Model Stable Diffusion (SD-Turbo Q4_0 GGUF) belum diunduh di Model Manager.")
                    )
                }
                if (!ModelCatalog.isValidGgufFile(sdFile)) {
                    return@withLock Result.failure(
                        IllegalStateException("File model gambar rusak / bukan GGUF valid. Silakan hapus & download ulang di Model Manager.")
                    )
                }
            }

            // Clamp dimensions to safe multiple-of-64 values for live available RAM on Oppo A38
            val maxSafeDim = MemoryGuard.recommendedSdSize(context)
            val requestedW = minOf(width, maxOf(maxSafeDim, 320))
            val requestedH = minOf(height, maxOf(maxSafeDim, 320))
            val safeW = ((requestedW / 64) * 64).coerceIn(256, 512)
            val safeH = ((requestedH / 64) * 64).coerceIn(256, 512)
            val maxRamMb = MemoryGuard.recommendedSdMaxRamMb(context)
            val sdThreads = prefs.cpuThreads.coerceIn(2, 4)

            if (loadedSdPath != sdPath) {
                val ok = StableDiffusionBridge.loadModel(sdPath, sdThreads, maxRamMb)
                if (!ok) {
                    val nativeErr = StableDiffusionBridge.getLastError()
                    loadedSdPath = null
                    return@withLock Result.failure(
                        IllegalStateException(
                            "Gagal memuat model gambar ke RAM (budget ${maxRamMb}MB): " +
                                nativeErr.ifBlank { "Memori tidak cukup, tutup aplikasi lain." }
                        )
                    )
                }
                loadedSdPath = sdPath
            }

            // SD-Turbo works best at CFG 1.0 (skips unconditional pass -> 2x faster & ~50% less UNet RAM!)
            val isTurbo = File(sdPath).name.contains("turbo", ignoreCase = true)
            val cfgScale = if (isTurbo) 1.0f else 5.0f
            val effectiveSteps = if (isTurbo) steps.coerceIn(1, 6) else steps.coerceIn(4, 20)

            val cb = if (onProgress != null) {
                object : SdProgressCallback {
                    override fun onProgress(stage: String, completed: Int, total: Int) {
                        onProgress(stage, completed, total)
                    }
                }
            } else {
                null
            }

            val payload = StableDiffusionBridge.generateRgb(
                prompt = prompt,
                negativePrompt = if (isTurbo) "" else negativePrompt,
                width = safeW,
                height = safeH,
                steps = effectiveSteps,
                cfgScale = cfgScale,
                seed = (System.currentTimeMillis() and 0x7FFFFFFFL),
                progressCallback = cb
            ) ?: run {
                val nativeErr = StableDiffusionBridge.getLastError()
                // Always free SD after failure so RAM isn't leaked
                StableDiffusionBridge.unloadModel()
                loadedSdPath = null
                System.gc()
                return@withLock Result.failure(
                    IllegalStateException(
                        nativeErr.ifBlank { "Engine gambar gagal menghasilkan output (cek RAM bebas)." }
                    )
                )
            }

            if (payload.size < 12) {
                StableDiffusionBridge.unloadModel()
                loadedSdPath = null
                return@withLock Result.failure(IllegalStateException("Output piksel gambar tidak valid."))
            }

            // Read exact dimensions header [outW:int32LE, outH:int32LE] emitted by sd_jni.cpp
            val headerBuf = ByteBuffer.wrap(payload, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
            val outW = headerBuf.int.coerceIn(64, 2048)
            val outH = headerBuf.int.coerceIn(64, 2048)

            val outFile = File(
                LocalGeminiApp.instance.generatedImagesDir,
                "img_${System.currentTimeMillis()}.png"
            )
            saveRgbAsPng(payload, offset = 8, width = outW, height = outH, outFile = outFile)

            // Immediately unload SD to free RAM back for LLM chat
            StableDiffusionBridge.unloadModel()
            loadedSdPath = null
            System.gc()

            return@withLock Result.success(outFile)
        } finally {
            generatingFlag.set(false)
        }
    }

    private fun saveRgbAsPng(rgb: ByteArray, offset: Int, width: Int, height: Int, outFile: File) {
        val dataBytes = rgb.size - offset
        val pixelCount = width * height
        val channels = if (pixelCount > 0) (dataBytes / pixelCount).coerceIn(3, 4) else 3
        val pixels = IntArray(pixelCount)
        var j = offset
        for (i in 0 until pixelCount) {
            if (j + 2 >= rgb.size) break
            val r = rgb[j].toInt() and 0xFF
            val g = rgb[j + 1].toInt() and 0xFF
            val b = rgb[j + 2].toInt() and 0xFF
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            j += channels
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
        val sb = StringBuilder(messages.size * 128)
        val lastUserIdx = messages.indexOfLast { it.first == "user" }

        for ((index, pair) in messages.withIndex()) {
            val role = pair.first
            var content = pair.second
            if (isQwen3 && index == lastUserIdx) {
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
