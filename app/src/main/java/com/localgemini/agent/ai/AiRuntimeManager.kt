package com.localgemini.agent.ai

import android.content.Context
import android.graphics.Bitmap
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.nativebridge.LlamaBridge
import com.localgemini.agent.nativebridge.StableDiffusionBridge
import com.localgemini.agent.nativebridge.TokenCallback
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream

/**
 * Coordinates Dynamic RAM Swapping on 6GB Android devices:
 * Never keeps LLM and Stable Diffusion loaded simultaneously.
 */
class AiRuntimeManager(private val context: Context) {

    private val mutex = Mutex()
    private val hybridClient = HybridApiClient()

    @Volatile
    private var loadedLlmPath: String? = null

    @Volatile
    private var loadedSdPath: String? = null

    val currentActiveEngineLabel: String
        get() {
            val prefs = LocalGeminiApp.instance.prefs
            return if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
                "Hybrid: ${prefs.remoteModelName}"
            } else {
                val f = File(prefs.activeLlmPath)
                if (f.exists()) "Local: ${f.nameWithoutExtension.take(22)}" else "Local (Belum pilih model)"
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
        loadedSdPath = null
        System.gc()
    }

    suspend fun generateText(
        messages: List<Pair<String, String>>,
        onToken: (String) -> Unit
    ): String = mutex.withLock {
        val prefs = LocalGeminiApp.instance.prefs
        if (prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API) {
            return@withLock hybridClient.streamChat(
                baseUrl = prefs.remoteBaseUrl,
                apiKey = prefs.remoteApiKey,
                model = prefs.remoteModelName,
                messages = messages,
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
                "Buka Menu → Model Manager untuk mengunduh Qwen2.5-Coder-1.5B (cocok untuk RAM 6GB), " +
                "atau aktifkan Mode Hybrid di Pengaturan."
            onToken(msg)
            return@withLock msg
        }

        if (loadedLlmPath != modelPath) {
            val safeCtx = minOf(prefs.contextSize, MemoryGuard.recommendedContextSize(context))
            val ok = LlamaBridge.loadModel(modelPath, safeCtx, prefs.cpuThreads)
            if (!ok) {
                val err = "[RAM Guard] Gagal memuat model GGUF. Tutup aplikasi lain atau pilih model lebih kecil (1.5B Q4)."
                onToken(err)
                return@withLock err
            }
            loadedLlmPath = modelPath
        }

        val prompt = formatChatMLPrompt(messages)
        return@withLock LlamaBridge.generate(
            prompt = prompt,
            maxTokens = 768,
            temperature = 0.4f,
            callback = object : TokenCallback {
                override fun onToken(token: String) = onToken(token)
            }
        )
    }

    suspend fun generateImageToFile(
        prompt: String,
        negativePrompt: String = "blurry, low quality, deformed",
        width: Int = 512,
        height: Int = 512,
        steps: Int = 6
    ): Result<File> = mutex.withLock {
        // Dynamic RAM Swap: MUST unload LLM first on 6GB RAM Android!
        if (loadedLlmPath != null) {
            LlamaBridge.unloadModel()
            loadedLlmPath = null
            System.gc()
        }

        val prefs = LocalGeminiApp.instance.prefs
        val sdPath = prefs.activeSdPath
        if (StableDiffusionBridge.isNativeEngineCompiled() && (sdPath.isBlank() || !File(sdPath).exists())) {
            return@withLock Result.failure(
                IllegalStateException("Model Stable Diffusion (SD-Turbo/SD1.5 GGUF) belum diunduh di Model Manager.")
            )
        }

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
            width = width,
            height = height,
            steps = steps,
            cfgScale = 2.0f,
            seed = System.currentTimeMillis()
        ) ?: return@withLock Result.failure(IllegalStateException("Engine gambar gagal menghasilkan output."))

        val outFile = File(
            LocalGeminiApp.instance.generatedImagesDir,
            "img_${System.currentTimeMillis()}.png"
        )
        saveRgbAsPng(rgb, width, height, outFile)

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

    private fun formatChatMLPrompt(messages: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        for ((role, content) in messages) {
            sb.append("<|im_start|>").append(role).append("\n")
            sb.append(content).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }
}
