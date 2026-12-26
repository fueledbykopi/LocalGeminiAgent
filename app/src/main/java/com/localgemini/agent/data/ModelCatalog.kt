package com.localgemini.agent.data

import com.localgemini.agent.LocalGeminiApp
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class ModelType { LLM_GGUF, IMAGE_SD }

data class OpenSourceModelSpec(
    val id: String,
    val name: String,
    val fileName: String,
    val type: ModelType,
    val sizeLabel: String,
    val ramNeededLabel: String,
    val minTotalRamGb: Int,
    val recommendedForRamGb: IntRange,
    val description: String,
    val downloadUrl: String
)

object ModelCatalog {
    /**
     * Curated quantized open-source models tailored specifically for 6GB - 8GB RAM Android devices.
     * Nothing is downloaded automatically; user picks the model that fits their device.
     */
    val curatedFor6To8Gb: List<OpenSourceModelSpec> = listOf(
        OpenSourceModelSpec(
            id = "qwen25-coder-1.5b",
            name = "Qwen2.5-Coder 1.5B Instruct (Q4_K_M)",
            fileName = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.1 GB",
            ramNeededLabel = "~1.5 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 4..6,
            description = "Paling stabil & cepat untuk coding + agent tool-calling di HP RAM 6GB.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"
        ),
        OpenSourceModelSpec(
            id = "llama32-1b",
            name = "Llama 3.2 1B Instruct (Q4_K_M)",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~0.8 GB",
            ramNeededLabel = "~1.1 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..6,
            description = "Super hemat RAM & respons instan untuk chat harian + web search.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf"
        ),
        OpenSourceModelSpec(
            id = "gemma2-2b",
            name = "Gemma 2 2B Instruct (Q4_K_M)",
            fileName = "gemma-2-2b-it-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.6 GB",
            ramNeededLabel = "~2.0 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 6..8,
            description = "Kualitas bahasa & pemahaman Bahasa Indonesia sangat baik untuk RAM 6-8GB.",
            downloadUrl = "https://huggingface.co/bartowski/gemma-2-2b-it-GGUF/resolve/main/gemma-2-2b-it-Q4_K_M.gguf"
        ),
        OpenSourceModelSpec(
            id = "qwen25-coder-3b",
            name = "Qwen2.5-Coder 3B Instruct (Q4_K_M)",
            fileName = "qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.0 GB",
            ramNeededLabel = "~2.5 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 7..12,
            description = "Pilihan terbaik untuk coding & agentic loop di RAM 8GB (bisa di 6GB jika app lain ditutup).",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf"
        ),
        OpenSourceModelSpec(
            id = "llama32-3b",
            name = "Llama 3.2 3B Instruct (Q4_K_M)",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.0 GB",
            ramNeededLabel = "~2.5 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 7..12,
            description = "Seimbang untuk obrolan umum, ringkasan web, dan pemanggilan tools di RAM 6-8GB.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf"
        ),
        OpenSourceModelSpec(
            id = "phi35-mini-3.8b",
            name = "Phi-3.5 Mini 3.8B Instruct (Q4_K_M)",
            fileName = "Phi-3.5-mini-instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.4 GB",
            ramNeededLabel = "~3.0 GB RAM",
            minTotalRamGb = 8,
            recommendedForRamGb = 8..16,
            description = "Reasoning logika & matematika kuat. Disarankan khusus perangkat RAM 8GB+.",
            downloadUrl = "https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf"
        ),
        OpenSourceModelSpec(
            id = "sd-turbo-q4",
            name = "SD-Turbo 1.5 (Q4_0 GGUF) — Image Gen",
            fileName = "sd-turbo-q4_0.gguf",
            type = ModelType.IMAGE_SD,
            sizeLabel = "~1.4 GB",
            ramNeededLabel = "~2.0 GB RAM (Swapped)",
            minTotalRamGb = 6,
            recommendedForRamGb = 6..16,
            description = "Generate gambar 512x512 cepat (4-6 step). LLM otomatis di-unload agar aman di RAM 6-8GB.",
            downloadUrl = "https://huggingface.co/leejet/sd-turbo-gguf/resolve/main/sd-turbo-q4_0.gguf"
        )
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getLocalFile(spec: OpenSourceModelSpec): File =
        File(LocalGeminiApp.instance.modelsDir, spec.fileName)

    /**
     * Resumable streaming download directly to disk (constant ~64KB RAM buffer).
     */
    fun downloadModel(
        spec: OpenSourceModelSpec,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File {
        val target = getLocalFile(spec)
        val partFile = File(target.parentFile, "${spec.fileName}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder().url(spec.downloadUrl)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IllegalStateException("HTTP ${resp.code} saat mengunduh ${spec.name}")
            }
            val body = resp.body ?: throw IllegalStateException("Body kosong")
            val isResumed = resp.code == 206
            val contentLen = body.contentLength()
            val totalBytes = if (contentLen > 0) {
                if (isResumed) existingBytes + contentLen else contentLen
            } else -1L

            var downloaded = if (isResumed) existingBytes else 0L
            FileOutputStream(partFile, isResumed).use { fos ->
                val buf = ByteArray(64 * 1024)
                val input = body.byteStream()
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    fos.write(buf, 0, n)
                    downloaded += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) {
                        lastReport = now
                        onProgress(downloaded, totalBytes)
                    }
                }
            }
            onProgress(downloaded, totalBytes)
        }

        if (target.exists()) target.delete()
        partFile.renameTo(target)
        return target
    }
}
