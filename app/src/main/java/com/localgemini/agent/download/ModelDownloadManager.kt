package com.localgemini.agent.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ModelType
import com.localgemini.agent.data.OpenSourceModelSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class DownloadStatus {
    IDLE,
    QUEUED,
    CONNECTING,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadTaskState(
    val modelId: String,
    val modelName: String,
    val fileName: String,
    val status: DownloadStatus = DownloadStatus.IDLE,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val sourceLabel: String = "",
    val errorMessage: String = "",
    val attempt: Int = 1
) {
    val progressPercent: Int
        get() = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0

    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.CONNECTING ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.VERIFYING
}

/**
 * Shared state holder & controller for ModelDownloadService (Foreground Service).
 * Survives Activity rotation, backgrounding, and screen-off on ColorOS / Oppo A38.
 */
object ModelDownloadManager {

    private val _states = MutableStateFlow<Map<String, DownloadTaskState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadTaskState>> = _states.asStateFlow()

    // Stores specs for both curated and custom-URL downloads
    private val activeSpecs = ConcurrentHashMap<String, OpenSourceModelSpec>()

    // Per-model control flags read by the Foreground Service worker
    internal val pauseRequested = ConcurrentHashMap<String, Boolean>()
    internal val cancelRequested = ConcurrentHashMap<String, Boolean>()
    internal val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()

    fun getSpec(modelId: String): OpenSourceModelSpec? =
        activeSpecs[modelId] ?: ModelCatalog.findById(modelId)

    fun startOrResume(context: Context, spec: OpenSourceModelSpec) {
        activeSpecs[spec.id] = spec
        pauseRequested[spec.id] = false
        cancelRequested[spec.id] = false

        val existingPart = ModelCatalog.getPartFile(spec).let { if (it.exists()) it.length() else 0L }
        updateState(
            spec.id,
            DownloadTaskState(
                modelId = spec.id,
                modelName = spec.name,
                fileName = spec.fileName,
                status = DownloadStatus.QUEUED,
                downloadedBytes = existingPart,
                totalBytes = -1L
            )
        )

        val intent = Intent(context, ModelDownloadService::class.java).apply {
            action = ModelDownloadService.ACTION_ENQUEUE
            putExtra(ModelDownloadService.EXTRA_MODEL_ID, spec.id)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun startCustomUrl(context: Context, rawUrl: String, type: ModelType): Result<OpenSourceModelSpec> {
        val cleaned = rawUrl.trim()
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("URL harus diawali https:// atau http://"))
        }
        // Convert HuggingFace /blob/ links automatically to /resolve/ direct download links
        val directUrl = if (cleaned.contains("huggingface.co/") && cleaned.contains("/blob/")) {
            cleaned.replace("/blob/", "/resolve/")
        } else {
            cleaned
        }

        val parsedName = Uri.parse(directUrl).lastPathSegment
            ?.substringBefore('?')
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.ifBlank { null }
            ?: "custom_${System.currentTimeMillis()}.gguf"
        val fileName = if (parsedName.endsWith(".gguf", ignoreCase = true)) parsedName else "$parsedName.gguf"

        val spec = OpenSourceModelSpec(
            id = "custom_${fileName.hashCode()}",
            name = fileName.removeSuffix(".gguf"),
            fileName = fileName,
            type = type,
            sizeLabel = "Custom URL",
            ramNeededLabel = "Custom",
            minTotalRamGb = 4,
            recommendedForRamGb = 4..16,
            description = "Unduhan URL kustom: $directUrl",
            downloadUrl = directUrl,
            expectedMinBytes = 10_000_000L
        )
        startOrResume(context, spec)
        return Result.success(spec)
    }

    fun pause(modelId: String) {
        pauseRequested[modelId] = true
        activeCalls[modelId]?.cancel()
        _states.update { map ->
            val prev = map[modelId] ?: return@update map
            map + (modelId to prev.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L))
        }
    }

    fun cancel(modelId: String) {
        cancelRequested[modelId] = true
        pauseRequested[modelId] = false
        activeCalls[modelId]?.cancel()
        val spec = getSpec(modelId)
        if (spec != null) {
            ModelCatalog.getPartFile(spec).delete()
        }
        _states.update { map ->
            val prev = map[modelId] ?: return@update map
            map + (modelId to prev.copy(
                status = DownloadStatus.CANCELLED,
                downloadedBytes = 0L,
                speedBytesPerSec = 0L,
                etaSeconds = -1L,
                errorMessage = ""
            ))
        }
    }

    internal fun updateState(modelId: String, state: DownloadTaskState) {
        _states.update { it + (modelId to state) }
    }

    fun getPartialBytes(spec: OpenSourceModelSpec): Long {
        val part = ModelCatalog.getPartFile(spec)
        return if (part.exists()) part.length() else 0L
    }

    fun getAvailableStorageBytes(): Long {
        return try {
            val stat = StatFs(LocalGeminiApp.instance.modelsDir.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "--"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val mb = bytesPerSec / (1024.0 * 1024.0)
        return if (mb >= 1.0) "%.1f MB/s".format(mb) else "%d KB/s".format(bytesPerSec / 1024L)
    }

    fun formatEta(sec: Long): String {
        if (sec < 0L) return ""
        val m = sec / 60L
        val s = sec % 60L
        return if (m > 0) "${m}m ${s}s" else "${s}s"
    }
}
