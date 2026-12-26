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
    val description: String,
    val downloadUrl: String
)

object ModelCatalog {
    /**
     * Curated open-source models specifically safe for 6GB RAM Android devices.
     */
    val recommendedFor6Gb: List<OpenSourceModelSpec> = listOf(
        OpenSourceModelSpec(
            id = "qwen25-coder-1.5b",
            name = "Qwen2.5-Coder 1.5B Instruct (Q4_K_M)",
            fileName = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.1 GB",
            ramNeededLabel = "~1.5 GB RAM",
            description = "Paling ringan & cepat untuk coding + agent tool-calling di RAM 6GB.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"
        ),
        OpenSourceModelSpec(
            id = "qwen25-coder-3b",
            name = "Qwen2.5-Coder 3B Instruct (Q4_K_M)",
            fileName = "qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.0 GB",
            ramNeededLabel = "~2.4 GB RAM",
            description = "Lebih pintar untuk coding & Bahasa Indonesia. Tutup app lain di RAM 6GB.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf"
        ),
        OpenSourceModelSpec(
            id = "llama32-1b",
            name = "Llama 3.2 1B Instruct (Q4_K_M)",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~0.8 GB",
            ramNeededLabel = "~1.1 GB RAM",
            description = "Super hemat RAM & respons sangat cepat untuk chat + web search.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf"
        ),
        OpenSourceModelSpec(
            id = "sd-turbo-q4",
            name = "SD-Turbo 1.5 (Q4_0 GGUF)",
            fileName = "sd-turbo-q4_0.gguf",
            type = ModelType.IMAGE_SD,
            sizeLabel = "~1.4 GB",
            ramNeededLabel = "~2.0 GB RAM (Swapped)",
            description = "Generate gambar 512x512 lokal (4-6 step). LLM otomatis di-unload saat aktif.",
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
