package com.localgemini.agent.data

import com.localgemini.agent.LocalGeminiApp
import java.io.File
import java.io.RandomAccessFile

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
    val downloadUrl: String,
    val fallbackUrls: List<String> = emptyList(),
    val supportsNativeThinking: Boolean = false,
    val expectedMinBytes: Long = 50_000_000L
)

object ModelCatalog {
    /**
     * Curated & HTTP-200 verified quantized open-source models for 4GB - 8GB RAM Android devices
     * (including Oppo A38 Helio G85 4GB/6GB RAM).
     * Nothing is downloaded automatically; user picks the model that fits their device.
     */
    val curatedFor6To8Gb: List<OpenSourceModelSpec> = listOf(
        OpenSourceModelSpec(
            id = "qwen3-1.7b",
            name = "Qwen3 1.7B (Q4_K_M) — Reasoning Toggle",
            fileName = "Qwen3-1.7B-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.06 GB",
            ramNeededLabel = "~1.4 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..8,
            description = "Paling pas buat Oppo A38! Mendukung tombol Reasoning ON/OFF (/think) secara native + Bahasa Indonesia bagus.",
            downloadUrl = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            supportsNativeThinking = true,
            expectedMinBytes = 900_000_000L
        ),
        OpenSourceModelSpec(
            id = "qwen3-0.6b",
            name = "Qwen3 0.6B (Q4_K_M) — Ultra-Ringan Reasoning",
            fileName = "Qwen3-0.6B-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~397 MB",
            ramNeededLabel = "~0.7 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..6,
            description = "Super enteng & cepat untuk HP RAM 4GB (Oppo A38), tetap mendukung kontrol Reasoning ON/OFF.",
            downloadUrl = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            supportsNativeThinking = true,
            expectedMinBytes = 300_000_000L
        ),
        OpenSourceModelSpec(
            id = "deepseek-r1-1.5b",
            name = "DeepSeek-R1 Distill Qwen 1.5B (Q4_K_M)",
            fileName = "DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.06 GB",
            ramNeededLabel = "~1.4 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..8,
            description = "Spesialis Deep Reasoning (<think>) untuk logika & matematika di RAM 4-6GB.",
            downloadUrl = "https://huggingface.co/bartowski/DeepSeek-R1-Distill-Qwen-1.5B-GGUF/resolve/main/DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf",
            fallbackUrls = listOf(
                "https://huggingface.co/unsloth/DeepSeek-R1-Distill-Qwen-1.5B-GGUF/resolve/main/DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf"
            ),
            supportsNativeThinking = true,
            expectedMinBytes = 900_000_000L
        ),
        OpenSourceModelSpec(
            id = "qwen25-coder-1.5b",
            name = "Qwen2.5-Coder 1.5B Instruct (Q4_K_M)",
            fileName = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.06 GB",
            ramNeededLabel = "~1.4 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..6,
            description = "Paling stabil & cepat untuk coding + agent tool-calling di HP RAM 4-6GB.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            expectedMinBytes = 900_000_000L
        ),
        OpenSourceModelSpec(
            id = "llama32-1b",
            name = "Llama 3.2 1B Instruct (Q4_K_M)",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~770 MB",
            ramNeededLabel = "~1.1 GB RAM",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..6,
            description = "Super hemat RAM & respons instan untuk chat harian + web search.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            expectedMinBytes = 650_000_000L
        ),
        OpenSourceModelSpec(
            id = "gemma2-2b",
            name = "Gemma 2 2B Instruct (Q4_K_M)",
            fileName = "gemma-2-2b-it-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.63 GB",
            ramNeededLabel = "~2.0 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 6..8,
            description = "Kualitas bahasa & pemahaman Bahasa Indonesia sangat baik untuk RAM 6-8GB.",
            downloadUrl = "https://huggingface.co/bartowski/gemma-2-2b-it-GGUF/resolve/main/gemma-2-2b-it-Q4_K_M.gguf",
            expectedMinBytes = 1_400_000_000L
        ),
        OpenSourceModelSpec(
            id = "qwen3-4b",
            name = "Qwen3 4B (Q4_K_M) — Reasoning Pro",
            fileName = "Qwen3-4B-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.38 GB",
            ramNeededLabel = "~2.9 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 7..16,
            description = "Reasoning & coding tingkat lanjut (native /think). Disarankan RAM 6GB+ (tutup app lain) atau 8GB+.",
            downloadUrl = "https://huggingface.co/unsloth/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            supportsNativeThinking = true,
            expectedMinBytes = 2_000_000_000L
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
            description = "Pilihan kuat untuk coding & agentic loop di RAM 8GB (bisa di 6GB jika app lain ditutup).",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            expectedMinBytes = 1_800_000_000L
        ),
        OpenSourceModelSpec(
            id = "llama32-3b",
            name = "Llama 3.2 3B Instruct (Q4_K_M)",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~1.9 GB",
            ramNeededLabel = "~2.4 GB RAM",
            minTotalRamGb = 6,
            recommendedForRamGb = 7..12,
            description = "Seimbang untuk obrolan umum, ringkasan web, dan pemanggilan tools di RAM 6-8GB.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            expectedMinBytes = 1_700_000_000L
        ),
        OpenSourceModelSpec(
            id = "phi35-mini-3.8b",
            name = "Phi-3.5 Mini 3.8B Instruct (Q4_K_M)",
            fileName = "Phi-3.5-mini-instruct-Q4_K_M.gguf",
            type = ModelType.LLM_GGUF,
            sizeLabel = "~2.28 GB",
            ramNeededLabel = "~2.9 GB RAM",
            minTotalRamGb = 8,
            recommendedForRamGb = 8..16,
            description = "Reasoning logika & matematika kuat. Disarankan khusus perangkat RAM 8GB+.",
            downloadUrl = "https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf",
            expectedMinBytes = 2_000_000_000L
        ),
        OpenSourceModelSpec(
            id = "sd-turbo-q4",
            name = "SD-Turbo 1.5 (Q4_0 GGUF) — Image Gen",
            fileName = "sd_turbo_q4_0.gguf",
            type = ModelType.IMAGE_SD,
            sizeLabel = "~1.76 GB",
            ramNeededLabel = "~2.0 GB RAM (Swapped + VAE Tile)",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..16,
            description = "Generate gambar cepat (4 step, auto 384px di RAM 4GB / 512px di 6GB+). LLM otomatis di-unload dulu.",
            downloadUrl = "https://huggingface.co/samoudi/sd-turbo-gguf/resolve/main/sd_turbo_q4_0.gguf",
            fallbackUrls = listOf(
                "https://huggingface.co/Green-Sky/SD-Turbo-GGUF/resolve/main/sd_turbo-f16-q8_0.gguf"
            ),
            expectedMinBytes = 1_500_000_000L
        )
    )

    fun findById(id: String): OpenSourceModelSpec? = curatedFor6To8Gb.firstOrNull { it.id == id }

    fun getLocalFile(spec: OpenSourceModelSpec): File =
        File(LocalGeminiApp.instance.modelsDir, spec.fileName)

    fun getPartFile(spec: OpenSourceModelSpec): File =
        File(LocalGeminiApp.instance.modelsDir, "${spec.fileName}.part")

    /**
     * Builds ordered list of URLs to try: primary URL, hf-mirror fallback, then any secondary repo URLs.
     */
    fun buildCandidateUrls(spec: OpenSourceModelSpec): List<String> {
        val result = LinkedHashSet<String>()
        fun addWithMirror(url: String) {
            if (url.isBlank()) return
            result.add(url)
            if (url.startsWith("https://huggingface.co/")) {
                result.add(url.replaceFirst("https://huggingface.co/", "https://hf-mirror.com/"))
            }
        }
        addWithMirror(spec.downloadUrl)
        for (fb in spec.fallbackUrls) {
            addWithMirror(fb)
        }
        return result.toList()
    }

    /**
     * Checks GGUF 4-byte magic header ("GGUF") so corrupted HTML/401 responses are never accepted.
     */
    fun isValidGgufFile(file: File): Boolean {
        if (!file.exists() || file.length() < 64) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(4)
                val read = raf.read(header)
                read == 4 &&
                    header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Detects whether a local model file path corresponds to a Qwen3 or DeepSeek-R1 native thinking model.
     */
    fun isQwen3ModelPath(path: String): Boolean =
        File(path).name.contains("qwen3", ignoreCase = true)

    fun isDeepSeekR1ModelPath(path: String): Boolean {
        val lower = File(path).name.lowercase()
        return lower.contains("deepseek-r1") || lower.contains("r1-distill") || lower.contains("qwq")
    }

    /**
     * Lists user-imported or custom-URL .gguf files inside modelsDir that aren't in the curated catalog.
     */
    fun listCustomLocalModels(): List<File> {
        val knownNames = curatedFor6To8Gb.map { it.fileName }.toSet()
        return LocalGeminiApp.instance.modelsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.name !in knownNames }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    data class DownloadedModel(
        val id: String,
        val displayName: String,
        val shortName: String,
        val file: File,
        val type: ModelType,
        val supportsNativeThinking: Boolean,
        val isCustom: Boolean
    )

    /**
     * Returns all locally downloaded & verified GGUF models (curated + custom imported),
     * filtered by type when requested.
     */
    fun listDownloadedModels(typeFilter: ModelType? = null): List<DownloadedModel> {
        val result = mutableListOf<DownloadedModel>()
        val seenPaths = HashSet<String>()

        for (spec in curatedFor6To8Gb) {
            if (typeFilter != null && spec.type != typeFilter) continue
            val f = getLocalFile(spec)
            if (f.exists() && f.length() > 1_000_000L) {
                seenPaths.add(f.absolutePath)
                result += DownloadedModel(
                    id = spec.id,
                    displayName = spec.name,
                    shortName = compactName(spec.name),
                    file = f,
                    type = spec.type,
                    supportsNativeThinking = spec.supportsNativeThinking,
                    isCustom = false
                )
            }
        }

        for (f in listCustomLocalModels()) {
            if (f.length() <= 1_000_000L || f.absolutePath in seenPaths) continue
            val looksLikeSd = isSdModelPath(f.absolutePath)
            val inferredType = if (looksLikeSd) ModelType.IMAGE_SD else ModelType.LLM_GGUF
            if (typeFilter != null && inferredType != typeFilter) continue
            result += DownloadedModel(
                id = "custom_${f.name}",
                displayName = f.nameWithoutExtension,
                shortName = f.nameWithoutExtension.take(20),
                file = f,
                type = inferredType,
                supportsNativeThinking = isQwen3ModelPath(f.absolutePath) || isDeepSeekR1ModelPath(f.absolutePath),
                isCustom = true
            )
        }
        return result
    }

    fun isSdModelPath(path: String): Boolean {
        val lower = File(path).name.lowercase()
        return lower.contains("sd_turbo") ||
            lower.contains("sd-turbo") ||
            lower.contains("stable-diffusion") ||
            lower.contains("sdxl") ||
            lower.contains("sd15") ||
            lower.contains("sd1.5") ||
            lower.contains("flux")
    }

    fun displayNameForPath(path: String): String {
        if (path.isBlank()) return ""
        val f = File(path)
        val matched = curatedFor6To8Gb.firstOrNull { it.fileName.equals(f.name, ignoreCase = true) }
        return matched?.let { compactName(it.name) } ?: f.nameWithoutExtension.take(22)
    }

    private fun compactName(fullName: String): String {
        return fullName
            .substringBefore("—")
            .replace("(Q4_K_M)", "")
            .replace("(Q4_0 GGUF)", "")
            .replace("Instruct", "")
            .replace("  ", " ")
            .trim()
            .take(22)
    }
}
