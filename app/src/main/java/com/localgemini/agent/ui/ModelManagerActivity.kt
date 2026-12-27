package com.localgemini.agent.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.R
import com.localgemini.agent.ai.MemoryGuard
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ModelType
import com.localgemini.agent.data.OpenSourceModelSpec
import com.localgemini.agent.databinding.ActivityModelManagerBinding
import com.localgemini.agent.download.DownloadStatus
import com.localgemini.agent.download.DownloadTaskState
import com.localgemini.agent.download.ModelDownloadManager
import com.localgemini.agent.nativebridge.LlamaBridge
import com.localgemini.agent.nativebridge.StableDiffusionBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class ModelManagerActivity : AppCompatActivity() {

    private lateinit var b: ActivityModelManagerBinding
    private var detectedRamGb: Int = 4

    // Live UI references per model ID so StateFlow updates progress smoothly without recreating views
    private data class CardRefs(
        val spec: OpenSourceModelSpec,
        val tvName: TextView,
        val progress: ProgressBar,
        val tvStatus: TextView,
        val btnPrimary: Button,
        val btnSecondary: Button,
        val btnDelete: Button
    )

    private val cardMap = mutableMapOf<String, CardRefs>()
    private val completedHandled = mutableSetOf<String>()
    private var pendingDownloadSpec: OpenSourceModelSpec? = null

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingDownloadSpec?.let {
            ModelDownloadManager.startOrResume(this, it)
            pendingDownloadSpec = null
        }
    }

    private val importGgufLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importLocalGguf(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityModelManagerBinding.inflate(layoutInflater)
        setContentView(b.root)

        val ram = MemoryGuard.readRam(this)
        detectedRamGb = ram.totalGbRounded
        refreshHeaderStatus()

        b.btnAddCustomUrl.setOnClickListener { showCustomUrlDialog() }
        b.btnImportLocalGguf.setOnClickListener {
            importGgufLauncher.launch(arrayOf("*/*"))
        }

        renderModels()
        observeDownloads()
    }

    private fun refreshHeaderStatus() {
        val llamaOk = LlamaBridge.isNativeEngineCompiled()
        val sdOk = StableDiffusionBridge.isNativeEngineCompiled()
        val freeStorage = ModelDownloadManager.formatBytes(ModelDownloadManager.getAvailableStorageBytes())
        b.tvEngineStatus.text =
            "${MemoryGuard.deviceSummary(this)} • Storage bebas: $freeStorage\n" +
            "Unduhan berjalan di Foreground Service (tetap jalan walau layar mati / ganti app, auto-resume + auto-mirror).\n" +
            "Engine — llama.cpp: ${if (llamaOk) "AKTIF" else "Stub"} | SD.cpp: ${if (sdOk) "AKTIF" else "Stub"}"
    }

    private fun observeDownloads() {
        lifecycleScope.launch {
            ModelDownloadManager.states.collect { stateMap ->
                var needsFullRerender = false
                var justCompletedSpec: OpenSourceModelSpec? = null
                for ((id, taskState) in stateMap) {
                    val refs = cardMap[id]
                    if (refs == null) {
                        if (taskState.isActive || (taskState.status == DownloadStatus.COMPLETED && completedHandled.add(id))) {
                            needsFullRerender = true
                            if (taskState.status == DownloadStatus.COMPLETED) {
                                justCompletedSpec = ModelCatalog.findById(id) ?: ModelDownloadManager.getSpec(id)
                            }
                        }
                        continue
                    }
                    bindCardDynamicState(refs, taskState)
                    if (taskState.status == DownloadStatus.COMPLETED && completedHandled.add(id)) {
                        needsFullRerender = true
                        justCompletedSpec = refs.spec
                    } else if (taskState.isActive) {
                        completedHandled.remove(id)
                    }
                }
                if (needsFullRerender) {
                    refreshHeaderStatus()
                    renderModels()
                }
                if (justCompletedSpec != null && !isFinishing) {
                    promptUseDownloadedModel(justCompletedSpec)
                }
            }
        }
    }

    private fun promptUseDownloadedModel(spec: OpenSourceModelSpec) {
        val runtime = LocalGeminiApp.instance.aiRuntime
        val file = ModelCatalog.getLocalFile(spec)
        if (!file.exists()) return

        val runningSummary = runtime.loadedModelSummary()
        val msg = if (runningSummary != null) {
            "Model \"${spec.name}\" selesai diunduh dan lolos verifikasi GGUF.\n\n" +
                "Saat ini $runningSummary masih dimuat di RAM. Mau matikan proses model lama lalu langsung pakai model baru ini?"
        } else {
            "Model \"${spec.name}\" selesai diunduh dan lolos verifikasi GGUF.\n\n" +
                "Mau langsung aktifkan model ini sekarang? (Kamu bisa ganti-ganti model terunduh kapan saja dari tombol ⚡ Model di halaman chat)."
        }

        AlertDialog.Builder(this)
            .setTitle("Download Selesai!")
            .setMessage(msg)
            .setPositiveButton(if (runningSummary != null) "Matikan Lama & Pakai" else "Pakai Sekarang") { _, _ ->
                lifecycleScope.launch {
                    if (runningSummary != null) {
                        runtime.stopAndUnloadAll()
                    }
                    applyModelActivation(file, spec.type, spec.name)
                }
            }
            .setNegativeButton("Nanti Saja", null)
            .show()
    }

    private fun renderModels() {
        b.containerModels.removeAllViews()
        cardMap.clear()

        val prefs = LocalGeminiApp.instance.prefs
        val runtime = LocalGeminiApp.instance.aiRuntime
        val currentStates = ModelDownloadManager.states.value

        // Quick Running Process Banner if a model is currently loaded in RAM
        val runningSummary = runtime.loadedModelSummary()
        if (runningSummary != null) {
            val ramCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_ai)
                setPadding(24, 18, 24, 18)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = 16
                layoutParams = lp
            }
            val tvRun = TextView(this).apply {
                text = "● Sedang Dimuat di RAM: $runningSummary\n${MemoryGuard.readRam(context).formatShort()}"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.accent_green))
                setPadding(0, 0, 0, 8)
            }
            val btnKillRam = Button(this).apply {
                isAllCaps = false
                text = "⏹ Matikan Proses Model & Bebaskan RAM"
                setOnClickListener {
                    lifecycleScope.launch {
                        runtime.stopAndUnloadAll()
                        Toast.makeText(context, "Proses model dimatikan & RAM dibebaskan", Toast.LENGTH_SHORT).show()
                        refreshHeaderStatus()
                        renderModels()
                    }
                }
            }
            ramCard.addView(tvRun)
            ramCard.addView(btnKillRam)
            b.containerModels.addView(ramCard)
        }

        // Sort so downloaded models appear first for instant switching, followed by best-fit & native reasoning
        val sorted = ModelCatalog.curatedFor6To8Gb.sortedWith(
            compareByDescending<OpenSourceModelSpec> {
                val f = ModelCatalog.getLocalFile(it)
                f.exists() && f.length() > 1_000_000L
            }
                .thenByDescending { detectedRamGb in it.recommendedForRamGb }
                .thenByDescending { it.supportsNativeThinking }
        )

        for (spec in sorted) {
            addModelCard(spec, currentStates[spec.id], prefs)
        }

        // Also show any active custom-URL downloads
        for ((id, state) in currentStates) {
            if (ModelCatalog.findById(id) == null && state.isActive) {
                val spec = ModelDownloadManager.getSpec(id) ?: continue
                addModelCard(spec, state, prefs)
            }
        }

        // Show locally imported / custom downloaded .gguf files
        val customFiles = ModelCatalog.listCustomLocalModels()
        if (customFiles.isNotEmpty()) {
            val header = TextView(this).apply {
                text = "Model Kustom / Impor Lokal"
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.accent_purple))
                setPadding(0, 12, 0, 8)
            }
            b.containerModels.addView(header)

            for (f in customFiles) {
                val isActiveLlm = prefs.activeLlmPath == f.absolutePath
                val isActiveSd = prefs.activeSdPath == f.absolutePath
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_bubble_ai)
                    setPadding(24, 20, 24, 20)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.bottomMargin = 16
                    layoutParams = lp
                }
                val tvTitle = TextView(this).apply {
                    val activeTag = when {
                        isActiveLlm -> " [AKTIF LLM]"
                        isActiveSd -> " [AKTIF SD]"
                        else -> ""
                    }
                    text = "${f.name}$activeTag"
                    textSize = 14f
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                }
                val tvInfo = TextView(this).apply {
                    text = "${ModelDownloadManager.formatBytes(f.length())} • File lokal"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, 4, 0, 10)
                }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val btnUseLlm = Button(this).apply {
                    isAllCaps = false
                    text = "Pakai LLM"
                    setOnClickListener {
                        confirmAndActivateModel(f, ModelType.LLM_GGUF, f.nameWithoutExtension)
                    }
                }
                val btnUseSd = Button(this).apply {
                    isAllCaps = false
                    text = "Pakai SD"
                    setOnClickListener {
                        confirmAndActivateModel(f, ModelType.IMAGE_SD, f.nameWithoutExtension)
                    }
                }
                val btnDel = Button(this).apply {
                    isAllCaps = false
                    text = "Hapus"
                    setOnClickListener {
                        f.delete()
                        if (isActiveLlm) prefs.activeLlmPath = ""
                        if (isActiveSd) prefs.activeSdPath = ""
                        LocalGeminiApp.instance.aiRuntime.emergencyReleaseRam()
                        refreshHeaderStatus()
                        renderModels()
                    }
                }
                row.addView(btnUseLlm)
                row.addView(btnUseSd)
                row.addView(btnDel)
                card.addView(tvTitle)
                card.addView(tvInfo)
                card.addView(row)
                b.containerModels.addView(card)
            }
        }

        val btnHybrid = Button(this).apply {
            isAllCaps = false
            text = "Atau Pakai Mode Hybrid API / Ollama (Tanpa Download Model)"
            setOnClickListener {
                startActivity(Intent(this@ModelManagerActivity, SettingsActivity::class.java))
            }
        }
        b.containerModels.addView(btnHybrid)
    }

    private fun addModelCard(
        spec: OpenSourceModelSpec,
        taskState: DownloadTaskState?,
        prefs: com.localgemini.agent.data.AppPrefs
    ) {
        val isBestFit = detectedRamGb in spec.recommendedForRamGb
        val isHeavyForDevice = detectedRamGb < spec.minTotalRamGb

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bubble_ai)
            setPadding(26, 22, 26, 22)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = 18
            layoutParams = lp
        }

        val badgeParts = mutableListOf<String>()
        if (isHeavyForDevice) {
            badgeParts += "⚠ Disarankan RAM ${spec.minTotalRamGb}GB+"
        } else if (isBestFit) {
            badgeParts += "★ PAS UNTUK RAM ${detectedRamGb}GB"
        }
        if (spec.supportsNativeThinking) {
            badgeParts += "🧠 NATIVE REASONING"
        }
        if (badgeParts.isNotEmpty()) {
            val badge = TextView(this).apply {
                text = badgeParts.joinToString("  •  ")
                textSize = 11f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isHeavyForDevice) R.color.accent_purple else R.color.accent_green
                    )
                )
                setPadding(0, 0, 0, 4)
            }
            card.addView(badge)
        }

        val tvName = TextView(this).apply {
            textSize = 15f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        val tvMeta = TextView(this).apply {
            text = "${spec.sizeLabel} • ${spec.ramNeededLabel}\n${spec.description}"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, 6, 0, 10)
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        val tvStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.accent_green))
            setPadding(0, 4, 0, 6)
            visibility = View.GONE
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnPrimary = Button(this).apply {
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSecondary = Button(this).apply {
            isAllCaps = false
            visibility = View.GONE
        }
        val btnDelete = Button(this).apply {
            isAllCaps = false
            text = "Hapus"
            visibility = View.GONE
        }
        btnRow.addView(btnPrimary)
        btnRow.addView(btnSecondary)
        btnRow.addView(btnDelete)

        card.addView(tvName)
        card.addView(tvMeta)
        card.addView(progress)
        card.addView(tvStatus)
        card.addView(btnRow)
        b.containerModels.addView(card)

        val refs = CardRefs(spec, tvName, progress, tvStatus, btnPrimary, btnSecondary, btnDelete)
        cardMap[spec.id] = refs
        bindCardDynamicState(refs, taskState)
    }

    private fun bindCardDynamicState(refs: CardRefs, state: DownloadTaskState?) {
        val spec = refs.spec
        val prefs = LocalGeminiApp.instance.prefs
        val file = ModelCatalog.getLocalFile(spec)
        val isDownloaded = file.exists() && file.length() > 1_000_000L
        val partialBytes = ModelDownloadManager.getPartialBytes(spec)
        val isActive = (spec.type == ModelType.LLM_GGUF && prefs.activeLlmPath == file.absolutePath) ||
            (spec.type == ModelType.IMAGE_SD && prefs.activeSdPath == file.absolutePath)

        refs.tvName.text = spec.name + if (isActive) "  [AKTIF]" else ""

        when {
            state != null && state.isActive -> {
                refs.progress.visibility = View.VISIBLE
                refs.progress.isIndeterminate = state.totalBytes <= 0L || state.status != DownloadStatus.DOWNLOADING
                refs.progress.progress = state.progressPercent

                refs.tvStatus.visibility = View.VISIBLE
                refs.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
                refs.tvStatus.text = when (state.status) {
                    DownloadStatus.QUEUED -> "Antre unduhan..."
                    DownloadStatus.CONNECTING -> "Menghubungkan ke ${state.sourceLabel} (coba #${state.attempt})..."
                    DownloadStatus.VERIFYING -> "Memverifikasi integritas file GGUF..."
                    DownloadStatus.DOWNLOADING -> {
                        val done = ModelDownloadManager.formatBytes(state.downloadedBytes)
                        val tot = if (state.totalBytes > 0L) " / ${ModelDownloadManager.formatBytes(state.totalBytes)}" else ""
                        val spd = ModelDownloadManager.formatSpeed(state.speedBytesPerSec)
                        val eta = ModelDownloadManager.formatEta(state.etaSeconds)
                        buildString {
                            append("$done$tot (${state.progressPercent}%)")
                            if (spd.isNotEmpty()) append(" • $spd")
                            if (eta.isNotEmpty()) append(" • ETA $eta")
                            if (state.sourceLabel.isNotEmpty()) append("\n${state.sourceLabel}")
                        }
                    }
                    else -> ""
                }

                refs.btnPrimary.isEnabled = true
                refs.btnPrimary.text = "Jeda (Pause)"
                refs.btnPrimary.setOnClickListener { ModelDownloadManager.pause(spec.id) }

                refs.btnSecondary.visibility = View.VISIBLE
                refs.btnSecondary.text = "Batal"
                refs.btnSecondary.setOnClickListener { ModelDownloadManager.cancel(spec.id) }

                refs.btnDelete.visibility = View.GONE
            }

            isDownloaded -> {
                refs.progress.visibility = View.GONE
                refs.tvStatus.visibility = View.VISIBLE
                refs.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_blue))
                refs.tvStatus.text = "✓ Tersimpan (${ModelDownloadManager.formatBytes(file.length())})"

                refs.btnPrimary.isEnabled = !isActive
                refs.btnPrimary.text = if (isActive) "Sedang Aktif" else "Pakai Model Ini"
                refs.btnPrimary.setOnClickListener { activateModel(spec) }

                refs.btnSecondary.visibility = View.GONE
                refs.btnDelete.visibility = View.VISIBLE
                refs.btnDelete.setOnClickListener {
                    file.delete()
                    ModelCatalog.getPartFile(spec).delete()
                    if (isActive) {
                        if (spec.type == ModelType.LLM_GGUF) prefs.activeLlmPath = "" else prefs.activeSdPath = ""
                        LocalGeminiApp.instance.aiRuntime.emergencyReleaseRam()
                    }
                    refreshHeaderStatus()
                    renderModels()
                }
            }

            else -> {
                val isFailed = state?.status == DownloadStatus.FAILED
                val isPaused = state?.status == DownloadStatus.PAUSED
                val hasPartial = partialBytes > 0L

                refs.progress.visibility = if (hasPartial && state != null && state.totalBytes > 0L) View.VISIBLE else View.GONE
                if (state != null && state.totalBytes > 0L) {
                    refs.progress.isIndeterminate = false
                    refs.progress.progress = state.progressPercent
                }

                if (isFailed) {
                    refs.tvStatus.visibility = View.VISIBLE
                    refs.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_purple))
                    refs.tvStatus.text = "⚠ ${state?.errorMessage}" +
                        if (hasPartial) "\n(${ModelDownloadManager.formatBytes(partialBytes)} tersimpan, siap dilanjutkan)" else ""
                } else if (isPaused || hasPartial) {
                    refs.tvStatus.visibility = View.VISIBLE
                    refs.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                    refs.tvStatus.text = "⏸ Dijeda • ${ModelDownloadManager.formatBytes(partialBytes)} tersimpan"
                } else {
                    refs.tvStatus.visibility = View.GONE
                }

                refs.btnPrimary.isEnabled = true
                refs.btnPrimary.text = when {
                    hasPartial -> "Lanjutkan (${ModelDownloadManager.formatBytes(partialBytes)})"
                    isFailed -> "Coba Lagi"
                    else -> "Download (${spec.sizeLabel})"
                }
                refs.btnPrimary.setOnClickListener { requestStartDownload(spec) }

                if (hasPartial) {
                    refs.btnSecondary.visibility = View.VISIBLE
                    refs.btnSecondary.text = "Reset"
                    refs.btnSecondary.setOnClickListener {
                        ModelDownloadManager.cancel(spec.id)
                        renderModels()
                    }
                } else {
                    refs.btnSecondary.visibility = View.GONE
                }
                refs.btnDelete.visibility = View.GONE
            }
        }
    }

    private fun requestStartDownload(spec: OpenSourceModelSpec) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadSpec = spec
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        ModelDownloadManager.startOrResume(this, spec)
    }

    private fun activateModel(spec: OpenSourceModelSpec) {
        val file = ModelCatalog.getLocalFile(spec)
        confirmAndActivateModel(file, spec.type, spec.name)
    }

    private fun confirmAndActivateModel(file: File, type: ModelType, displayName: String) {
        val runtime = LocalGeminiApp.instance.aiRuntime
        val isSameLoaded = when (type) {
            ModelType.LLM_GGUF -> runtime.currentLoadedLlmPath == file.absolutePath
            ModelType.IMAGE_SD -> runtime.currentLoadedSdPath == file.absolutePath
        }

        if (runtime.hasRunningOrLoadedModel() && !isSameLoaded) {
            val runningDesc = runtime.loadedModelSummary() ?: "Model lain"
            AlertDialog.Builder(this)
                .setTitle("Matikan Proses Model Sebelumnya?")
                .setMessage(
                    "$runningDesc saat ini masih dimuat/berjalan di RAM (${MemoryGuard.readRam(this).formatShort()}).\n\n" +
                        "Matikan proses model lama terlebih dahulu sebelum mengaktifkan \"$displayName\" agar RAM tetap lega?"
                )
                .setPositiveButton("Matikan & Pakai") { _, _ ->
                    lifecycleScope.launch {
                        runtime.stopAndUnloadAll()
                        applyModelActivation(file, type, displayName)
                    }
                }
                .setNeutralButton("Matikan Saja") { _, _ ->
                    lifecycleScope.launch {
                        runtime.stopAndUnloadAll()
                        Toast.makeText(this@ModelManagerActivity, "RAM model lama dibebaskan", Toast.LENGTH_SHORT).show()
                        refreshHeaderStatus()
                        renderModels()
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            applyModelActivation(file, type, displayName)
        }
    }

    private fun applyModelActivation(file: File, type: ModelType, displayName: String) {
        val prefs = LocalGeminiApp.instance.prefs
        if (type == ModelType.LLM_GGUF) {
            prefs.inferenceMode = InferenceMode.LOCAL_ON_DEVICE
            prefs.activeLlmPath = file.absolutePath
        } else {
            prefs.activeSdPath = file.absolutePath
        }
        Toast.makeText(this, "$displayName diaktifkan", Toast.LENGTH_SHORT).show()
        refreshHeaderStatus()
        renderModels()
    }

    private fun showCustomUrlDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etUrl = EditText(this).apply {
            hint = "https://huggingface.co/.../model.gguf"
        }
        val rg = RadioGroup(this)
        val rbLlm = RadioButton(this).apply {
            text = "Model LLM (Chat & Reasoning)"
            isChecked = true
        }
        val rbSd = RadioButton(this).apply {
            text = "Model Stable Diffusion (Image Gen)"
        }
        rg.addView(rbLlm)
        rg.addView(rbSd)
        box.addView(etUrl)
        box.addView(rg)

        AlertDialog.Builder(this)
            .setTitle("Download Model dari URL GGUF")
            .setMessage("Tempel link langsung .gguf dari HuggingFace (link /blob/ akan otomatis diubah ke /resolve/).")
            .setView(box)
            .setPositiveButton("Download") { _, _ ->
                val url = etUrl.text.toString().trim()
                val type = if (rbSd.isChecked) ModelType.IMAGE_SD else ModelType.LLM_GGUF
                val res = ModelDownloadManager.startCustomUrl(this, url, type)
                if (res.isFailure) {
                    Toast.makeText(this, res.exceptionOrNull()?.message ?: "URL tidak valid", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Unduhan dimulai di latar belakang", Toast.LENGTH_SHORT).show()
                    renderModels()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun importLocalGguf(uri: Uri) {
        val displayName = resolveFileName(uri) ?: "imported_${System.currentTimeMillis()}.gguf"
        val cleanName = if (displayName.endsWith(".gguf", ignoreCase = true)) displayName else "$displayName.gguf"
        val destFile = File(LocalGeminiApp.instance.modelsDir, cleanName)

        Toast.makeText(this, "Mengimpor $cleanName...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("Tidak bisa membaca file yang dipilih")

                if (!ModelCatalog.isValidGgufFile(destFile)) {
                    destFile.delete()
                    throw IllegalStateException("File bukan format GGUF yang valid (header bukan 'GGUF').")
                }

                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ModelManagerActivity, "$cleanName berhasil diimpor!", Toast.LENGTH_LONG).show()
                    refreshHeaderStatus()
                    renderModels()
                }
            } catch (e: Exception) {
                destFile.delete()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ModelManagerActivity, "Gagal impor: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
