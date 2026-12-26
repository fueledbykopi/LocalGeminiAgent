package com.localgemini.agent.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ModelType
import com.localgemini.agent.data.OpenSourceModelSpec
import com.localgemini.agent.ui.ModelManagerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground Service download manager with:
 * - True byte-range Pause/Resume (.part preservation)
 * - Automatic exponential-backoff retry on dropped connections
 * - Automatic mirror fallback (huggingface.co -> hf-mirror.com -> secondary repo)
 * - Optional HuggingFace token header for gated models
 * - Disk space pre-check & GGUF magic header verification
 * - ColorOS / Android 13-14 Foreground Notification survival
 */
class ModelDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<String>()
    private val isProcessing = AtomicBoolean(false)

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ENQUEUE -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                if (!modelId.isNullOrBlank()) {
                    if (!queue.contains(modelId)) {
                        queue.add(modelId)
                    }
                    startForegroundSafe("Menyiapkan unduhan model...", 0, true)
                    triggerWorker()
                }
            }
            ACTION_PAUSE -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                if (!modelId.isNullOrBlank()) {
                    queue.remove(modelId)
                    ModelDownloadManager.pause(modelId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun triggerWorker() {
        if (!isProcessing.compareAndSet(false, true)) return
        serviceScope.launch {
            try {
                while (true) {
                    val modelId = queue.poll() ?: break
                    val spec = ModelDownloadManager.getSpec(modelId) ?: continue
                    if (ModelDownloadManager.cancelRequested[modelId] == true ||
                        ModelDownloadManager.pauseRequested[modelId] == true
                    ) {
                        continue
                    }
                    downloadWithMirrors(spec)
                }
            } finally {
                isProcessing.set(false)
                if (queue.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    triggerWorker()
                }
            }
        }
    }

    private suspend fun downloadWithMirrors(spec: OpenSourceModelSpec) {
        val targetFile = ModelCatalog.getLocalFile(spec)
        val partFile = ModelCatalog.getPartFile(spec)
        val candidateUrls = ModelCatalog.buildCandidateUrls(spec)
        val hfToken = LocalGeminiApp.instance.prefs.hfToken.trim()

        var lastError = "Unduhan gagal"

        // Pre-flight free storage check (require at least expectedMinBytes + 150MB headroom)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val neededRemaining = (spec.expectedMinBytes - existingBytes).coerceAtLeast(0L) + 150_000_000L
        val availBytes = ModelDownloadManager.getAvailableStorageBytes()
        if (availBytes < neededRemaining) {
            val msg = "Penyimpanan tidak cukup. Tersedia ${ModelDownloadManager.formatBytes(availBytes)}, " +
                "butuh minimal ${ModelDownloadManager.formatBytes(neededRemaining)}."
            ModelDownloadManager.updateState(
                spec.id,
                DownloadTaskState(
                    modelId = spec.id,
                    modelName = spec.name,
                    fileName = spec.fileName,
                    status = DownloadStatus.FAILED,
                    downloadedBytes = existingBytes,
                    errorMessage = msg
                )
            )
            postFinalNotification(spec.name, "Gagal: penyimpanan penuh")
            return
        }

        for ((mirrorIdx, url) in candidateUrls.withIndex()) {
            if (isStoppedByUser(spec.id)) return
            val sourceLabel = when {
                url.contains("hf-mirror.com") -> "Mirror #${mirrorIdx + 1} (hf-mirror)"
                url.contains("huggingface.co") -> "Source #${mirrorIdx + 1} (HuggingFace)"
                else -> "Source #${mirrorIdx + 1}"
            }

            val maxRetriesPerMirror = 3
            var switchMirrorImmediately = false

            for (attempt in 1..maxRetriesPerMirror) {
                if (isStoppedByUser(spec.id)) return

                val currentPartSize = if (partFile.exists()) partFile.length() else 0L
                ModelDownloadManager.updateState(
                    spec.id,
                    DownloadTaskState(
                        modelId = spec.id,
                        modelName = spec.name,
                        fileName = spec.fileName,
                        status = DownloadStatus.CONNECTING,
                        downloadedBytes = currentPartSize,
                        sourceLabel = sourceLabel,
                        attempt = attempt
                    )
                )
                updateProgressNotification(
                    title = "Mengunduh ${spec.name}",
                    text = "Menghubungkan ke $sourceLabel (percobaan $attempt)...",
                    pct = 0,
                    indeterminate = true
                )

                val outcome = executeSingleAttempt(spec, url, sourceLabel, attempt, partFile, hfToken)
                when (outcome) {
                    is AttemptOutcome.Success -> {
                        // Validate GGUF magic header & size before finalizing
                        ModelDownloadManager.updateState(
                            spec.id,
                            DownloadTaskState(
                                modelId = spec.id,
                                modelName = spec.name,
                                fileName = spec.fileName,
                                status = DownloadStatus.VERIFYING,
                                downloadedBytes = partFile.length(),
                                totalBytes = partFile.length(),
                                sourceLabel = sourceLabel
                            )
                        )
                        val validSize = partFile.length() >= minOf(spec.expectedMinBytes, 1_000_000L)
                        val validMagic = ModelCatalog.isValidGgufFile(partFile)
                        if (!validSize || !validMagic) {
                            partFile.delete()
                            lastError = "File dari $sourceLabel tidak valid (bukan GGUF / terpotong). Mencoba mirror lain..."
                            switchMirrorImmediately = true
                            break
                        }

                        if (targetFile.exists()) targetFile.delete()
                        if (!partFile.renameTo(targetFile)) {
                            // Cross-filesystem fallback copy
                            partFile.copyTo(targetFile, overwrite = true)
                            partFile.delete()
                        }

                        // Auto-activate if user hasn't set an active model of this type yet
                        val prefs = LocalGeminiApp.instance.prefs
                        if (spec.type == ModelType.LLM_GGUF &&
                            (prefs.activeLlmPath.isBlank() || !File(prefs.activeLlmPath).exists())
                        ) {
                            prefs.activeLlmPath = targetFile.absolutePath
                        } else if (spec.type == ModelType.IMAGE_SD &&
                            (prefs.activeSdPath.isBlank() || !File(prefs.activeSdPath).exists())
                        ) {
                            prefs.activeSdPath = targetFile.absolutePath
                        }

                        ModelDownloadManager.updateState(
                            spec.id,
                            DownloadTaskState(
                                modelId = spec.id,
                                modelName = spec.name,
                                fileName = spec.fileName,
                                status = DownloadStatus.COMPLETED,
                                downloadedBytes = targetFile.length(),
                                totalBytes = targetFile.length(),
                                sourceLabel = sourceLabel
                            )
                        )
                        postFinalNotification(spec.name, "Selesai (${ModelDownloadManager.formatBytes(targetFile.length())})")
                        return
                    }
                    is AttemptOutcome.PausedOrCancelled -> return
                    is AttemptOutcome.SwitchMirror -> {
                        lastError = outcome.reason
                        switchMirrorImmediately = true
                        break
                    }
                    is AttemptOutcome.RetryableError -> {
                        lastError = outcome.reason
                        if (attempt < maxRetriesPerMirror) {
                            val backoffMs = attempt * 2500L
                            updateProgressNotification(
                                title = "Mengunduh ${spec.name}",
                                text = "Koneksi terputus, otomatis lanjut dalam ${backoffMs / 1000}s...",
                                pct = 0,
                                indeterminate = true
                            )
                            delay(backoffMs)
                        }
                    }
                }
            }

            if (switchMirrorImmediately) {
                continue
            }
        }

        // All mirrors & retries exhausted
        val finalPartBytes = if (partFile.exists()) partFile.length() else 0L
        ModelDownloadManager.updateState(
            spec.id,
            DownloadTaskState(
                modelId = spec.id,
                modelName = spec.name,
                fileName = spec.fileName,
                status = DownloadStatus.FAILED,
                downloadedBytes = finalPartBytes,
                errorMessage = lastError
            )
        )
        postFinalNotification(spec.name, "Gagal: $lastError")
    }

    private sealed class AttemptOutcome {
        object Success : AttemptOutcome()
        object PausedOrCancelled : AttemptOutcome()
        data class SwitchMirror(val reason: String) : AttemptOutcome()
        data class RetryableError(val reason: String) : AttemptOutcome()
    }

    private fun executeSingleAttempt(
        spec: OpenSourceModelSpec,
        url: String,
        sourceLabel: String,
        attempt: Int,
        partFile: File,
        hfToken: String
    ): AttemptOutcome {
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "LocalGeminiAgent/2.0 (Android)")
            .header("Accept", "*/*")

        if (hfToken.isNotEmpty() && (url.contains("huggingface.co") || url.contains("hf-mirror.com"))) {
            reqBuilder.header("Authorization", "Bearer $hfToken")
        }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        val call = client.newCall(reqBuilder.build())
        ModelDownloadManager.activeCalls[spec.id] = call

        return try {
            call.execute().use { resp ->
                val code = resp.code
                when {
                    code == 416 -> {
                        // Requested range not satisfiable: either already complete or stale partial file
                        if (ModelCatalog.isValidGgufFile(partFile) && partFile.length() >= spec.expectedMinBytes) {
                            return AttemptOutcome.Success
                        }
                        partFile.delete()
                        return AttemptOutcome.RetryableError("HTTP 416: mengulang range dari awal")
                    }
                    code == 401 || code == 403 || code == 404 || code == 410 -> {
                        return AttemptOutcome.SwitchMirror("HTTP $code dari $sourceLabel")
                    }
                    !resp.isSuccessful && code != 206 -> {
                        return AttemptOutcome.RetryableError("HTTP $code dari $sourceLabel")
                    }
                }

                val body = resp.body ?: return AttemptOutcome.RetryableError("Response body kosong")
                val isResumed = (code == 206 && existingBytes > 0L)
                val contentLen = body.contentLength()
                val totalBytes = when {
                    contentLen > 0L && isResumed -> existingBytes + contentLen
                    contentLen > 0L -> contentLen
                    else -> -1L
                }

                // If server sent full file (200) instead of 206, ensure we overwrite from byte 0
                if (!isResumed && partFile.exists()) {
                    partFile.delete()
                }

                var downloaded = if (isResumed) existingBytes else 0L
                val startTime = System.currentTimeMillis()
                var lastReportTime = startTime
                var lastReportBytes = downloaded
                var smoothedSpeed = 0.0

                FileOutputStream(partFile, isResumed).use { fos ->
                    val buf = ByteArray(128 * 1024) // 128KB buffer for fast eMMC throughput with tiny RAM
                    val input = body.byteStream()
                    while (true) {
                        if (isStoppedByUser(spec.id)) {
                            fos.flush()
                            return AttemptOutcome.PausedOrCancelled
                        }
                        val n = input.read(buf)
                        if (n == -1) break
                        fos.write(buf, 0, n)
                        downloaded += n

                        val now = System.currentTimeMillis()
                        val dt = now - lastReportTime
                        if (dt >= 450L) {
                            val instantSpeed = ((downloaded - lastReportBytes) * 1000.0) / dt.coerceAtLeast(1L)
                            smoothedSpeed = if (smoothedSpeed == 0.0) instantSpeed else (smoothedSpeed * 0.65 + instantSpeed * 0.35)
                            val speedLong = smoothedSpeed.toLong()
                            val etaSec = if (totalBytes > 0L && speedLong > 0L) {
                                ((totalBytes - downloaded).coerceAtLeast(0L)) / speedLong
                            } else -1L

                            val state = DownloadTaskState(
                                modelId = spec.id,
                                modelName = spec.name,
                                fileName = spec.fileName,
                                status = DownloadStatus.DOWNLOADING,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                speedBytesPerSec = speedLong,
                                etaSeconds = etaSec,
                                sourceLabel = sourceLabel,
                                attempt = attempt
                            )
                            ModelDownloadManager.updateState(spec.id, state)

                            val speedStr = ModelDownloadManager.formatSpeed(speedLong)
                            val etaStr = ModelDownloadManager.formatEta(etaSec)
                            val notifText = buildString {
                                append(ModelDownloadManager.formatBytes(downloaded))
                                if (totalBytes > 0L) append(" / ").append(ModelDownloadManager.formatBytes(totalBytes))
                                if (speedStr.isNotEmpty()) append(" • ").append(speedStr)
                                if (etaStr.isNotEmpty()) append(" • ").append(etaStr)
                            }
                            updateProgressNotification(
                                title = "Mengunduh ${spec.name}",
                                text = notifText,
                                pct = state.progressPercent,
                                indeterminate = totalBytes <= 0L
                            )

                            lastReportTime = now
                            lastReportBytes = downloaded
                        }
                    }
                    fos.flush()
                }

                // Verify expected byte length if server reported Content-Length
                if (totalBytes > 0L && downloaded < totalBytes) {
                    return AttemptOutcome.RetryableError("Stream terputus (${ModelDownloadManager.formatBytes(downloaded)} / ${ModelDownloadManager.formatBytes(totalBytes)})")
                }

                AttemptOutcome.Success
            }
        } catch (e: IOException) {
            if (isStoppedByUser(spec.id)) {
                AttemptOutcome.PausedOrCancelled
            } else {
                AttemptOutcome.RetryableError(e.message ?: "Koneksi terputus")
            }
        } catch (e: Exception) {
            if (isStoppedByUser(spec.id)) {
                AttemptOutcome.PausedOrCancelled
            } else {
                AttemptOutcome.RetryableError(e.message ?: "Error tidak dikenal")
            }
        } finally {
            ModelDownloadManager.activeCalls.remove(spec.id)
        }
    }

    private fun isStoppedByUser(modelId: String): Boolean =
        ModelDownloadManager.pauseRequested[modelId] == true ||
            ModelDownloadManager.cancelRequested[modelId] == true

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Unduhan Model AI",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Progress unduhan model GGUF di latar belakang"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun startForegroundSafe(text: String, pct: Int, indeterminate: Boolean) {
        val notif = buildNotification("LocalGemini Download Manager", text, pct, indeterminate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateProgressNotification(title: String, text: String, pct: Int, indeterminate: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(title, text, pct, indeterminate))
    }

    private fun postFinalNotification(modelName: String, summary: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, ModelManagerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 10, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(modelName)
            .setContentText(summary)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_DONE_ID + (modelName.hashCode() and 0xFF), notif)
    }

    private fun buildNotification(title: String, text: String, pct: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, ModelManagerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, pct, indeterminate)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val ACTION_ENQUEUE = "com.localgemini.agent.action.ENQUEUE"
        const val ACTION_PAUSE = "com.localgemini.agent.action.PAUSE"
        const val EXTRA_MODEL_ID = "extra_model_id"
        private const val CHANNEL_ID = "model_downloads"
        private const val NOTIF_ID = 2001
        private const val NOTIF_DONE_ID = 2100
    }
}
