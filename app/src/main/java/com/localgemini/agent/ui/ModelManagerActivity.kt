package com.localgemini.agent.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.R
import com.localgemini.agent.ai.MemoryGuard
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ModelType
import com.localgemini.agent.data.OpenSourceModelSpec
import com.localgemini.agent.databinding.ActivityModelManagerBinding
import com.localgemini.agent.nativebridge.LlamaBridge
import com.localgemini.agent.nativebridge.StableDiffusionBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class ModelManagerActivity : AppCompatActivity() {

    private lateinit var b: ActivityModelManagerBinding
    private var detectedRamGb: Int = 6

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityModelManagerBinding.inflate(layoutInflater)
        setContentView(b.root)

        val ram = MemoryGuard.readRam(this)
        detectedRamGb = (ram.totalMb / 1024f).roundToInt().coerceAtLeast(4)

        val llamaOk = LlamaBridge.isNativeEngineCompiled()
        val sdOk = StableDiffusionBridge.isNativeEngineCompiled()
        b.tvEngineStatus.text =
            "Device RAM: ~${detectedRamGb} GB (${ram.formatShort()})\n" +
            "Pilih model terkuantisasi yang paling pas untuk HP kamu (tidak ada download otomatis).\n" +
            "Engine — llama.cpp: ${if (llamaOk) "AKTIF" else "Stub"} | SD.cpp: ${if (sdOk) "AKTIF" else "Stub"}"

        renderModels()
    }

    private fun renderModels() {
        b.containerModels.removeAllViews()
        val prefs = LocalGeminiApp.instance.prefs

        // Sort so best-fit models for this device's RAM appear at the top
        val sorted = ModelCatalog.curatedFor6To8Gb.sortedByDescending {
            detectedRamGb in it.recommendedForRamGb
        }

        for (spec in sorted) {
            val file = ModelCatalog.getLocalFile(spec)
            val isDownloaded = file.exists()
            val isActive = (spec.type == ModelType.LLM_GGUF && prefs.activeLlmPath == file.absolutePath) ||
                (spec.type == ModelType.IMAGE_SD && prefs.activeSdPath == file.absolutePath)
            val isBestFit = detectedRamGb in spec.recommendedForRamGb
            val isHeavyForDevice = detectedRamGb < spec.minTotalRamGb

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_ai)
                setPadding(28, 24, 28, 24)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = 20
                layoutParams = lp
            }

            if (isBestFit || isHeavyForDevice) {
                val badge = TextView(this).apply {
                    text = if (isHeavyForDevice) {
                        "⚠ Disarankan RAM ${spec.minTotalRamGb}GB+"
                    } else {
                        "★ PALING PAS UNTUK RAM ${detectedRamGb}GB"
                    }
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
                text = spec.name + if (isActive) "  [AKTIF]" else ""
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }
            val tvMeta = TextView(this).apply {
                text = "${spec.sizeLabel} • ${spec.ramNeededLabel}\n${spec.description}"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 6, 0, 12)
            }
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                visibility = android.view.View.GONE
            }
            val tvProgLabel = TextView(this).apply {
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_green))
                visibility = android.view.View.GONE
            }

            val btnAction = Button(this).apply {
                isAllCaps = false
                text = when {
                    isActive -> "Sedang Aktif"
                    isDownloaded -> "Pakai Model Ini"
                    else -> "Pilih & Download (${spec.sizeLabel})"
                }
                setOnClickListener {
                    if (isDownloaded) {
                        activateModel(spec)
                    } else {
                        startDownload(spec, this, progress, tvProgLabel)
                    }
                }
            }

            card.addView(tvName)
            card.addView(tvMeta)
            card.addView(progress)
            card.addView(tvProgLabel)
            card.addView(btnAction)

            if (isDownloaded) {
                val btnDel = Button(this).apply {
                    isAllCaps = false
                    text = "Hapus File"
                    setOnClickListener {
                        file.delete()
                        if (isActive) {
                            if (spec.type == ModelType.LLM_GGUF) prefs.activeLlmPath = "" else prefs.activeSdPath = ""
                            LocalGeminiApp.instance.aiRuntime.emergencyReleaseRam()
                        }
                        renderModels()
                    }
                }
                card.addView(btnDel)
            }

            b.containerModels.addView(card)
        }

        // Shortcut to Hybrid API without downloading any model
        val btnHybrid = Button(this).apply {
            isAllCaps = false
            text = "Atau Pakai Mode Hybrid API / Ollama (Tanpa Download Model)"
            setOnClickListener {
                startActivity(Intent(this@ModelManagerActivity, SettingsActivity::class.java))
            }
        }
        b.containerModels.addView(btnHybrid)
    }

    private fun activateModel(spec: OpenSourceModelSpec) {
        val file = ModelCatalog.getLocalFile(spec)
        val prefs = LocalGeminiApp.instance.prefs
        if (spec.type == ModelType.LLM_GGUF) {
            prefs.activeLlmPath = file.absolutePath
        } else {
            prefs.activeSdPath = file.absolutePath
        }
        Toast.makeText(this, "${spec.name} diaktifkan", Toast.LENGTH_SHORT).show()
        renderModels()
    }

    private fun startDownload(
        spec: OpenSourceModelSpec,
        btn: Button,
        progress: ProgressBar,
        tvLabel: TextView
    ) {
        btn.isEnabled = false
        btn.text = "Mengunduh..."
        progress.visibility = android.view.View.VISIBLE
        tvLabel.visibility = android.view.View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                ModelCatalog.downloadModel(spec) { downloaded, total ->
                    val pct = if (total > 0) ((downloaded * 100) / total).toInt() else 0
                    val mbDone = downloaded / (1024f * 1024f)
                    val mbTot = if (total > 0) total / (1024f * 1024f) else 0f
                    runOnUiThread {
                        progress.progress = pct
                        tvLabel.text = "%.1f / %.1f MB (%d%%)".format(mbDone, mbTot, pct)
                    }
                }
                withContext(Dispatchers.Main) {
                    activateModel(spec)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    btn.isEnabled = true
                    btn.text = "Coba Lagi (Resume)"
                    tvLabel.text = "Error: ${e.message}"
                }
            }
        }
    }
}
