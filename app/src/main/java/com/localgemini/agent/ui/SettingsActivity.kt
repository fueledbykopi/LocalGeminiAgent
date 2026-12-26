package com.localgemini.agent.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ReasoningLevel
import com.localgemini.agent.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        loadPrefsToUi()

        b.btnOppoA38Preset.setOnClickListener {
            LocalGeminiApp.instance.prefs.applyOppoA38Preset()
            loadPrefsToUi()
            Toast.makeText(
                this,
                "Preset Oppo A38 diterapkan (Ctx 2048, 4 Thread, KV Q8_0, SD 384px, Reasoning Med)",
                Toast.LENGTH_LONG
            ).show()
        }

        b.btnSaveSettings.setOnClickListener {
            val prefs = LocalGeminiApp.instance.prefs
            prefs.inferenceMode = if (b.rbLocal.isChecked) {
                InferenceMode.LOCAL_ON_DEVICE
            } else {
                InferenceMode.HYBRID_REMOTE_API
            }
            prefs.webSearchEnabled = b.cbWebSearch.isChecked

            prefs.reasoningLevel = when {
                b.rbReasonOff.isChecked -> ReasoningLevel.OFF
                b.rbReasonLow.isChecked -> ReasoningLevel.LOW
                b.rbReasonHigh.isChecked -> ReasoningLevel.HIGH
                else -> ReasoningLevel.MEDIUM
            }
            prefs.showReasoningBox = b.cbShowReasoningBox.isChecked
            prefs.sendApiReasoningEffort = b.cbSendApiReasoning.isChecked
            prefs.customThinkBudget = b.etThinkBudget.text.toString().toIntOrNull() ?: 0
            prefs.temperature = b.etTemperature.text.toString().toFloatOrNull() ?: 0.6f
            prefs.maxOutputTokens = b.etMaxTokens.text.toString().toIntOrNull() ?: 1024

            prefs.kvCacheQuant8 = b.cbKvQuant8.isChecked
            prefs.contextSize = b.etCtxSize.text.toString().toIntOrNull() ?: 2048
            prefs.cpuThreads = b.etThreads.text.toString().toIntOrNull() ?: 4
            prefs.sdImageSize = b.etSdSize.text.toString().toIntOrNull() ?: 384
            prefs.hfToken = b.etHfToken.text.toString().trim()

            prefs.remoteBaseUrl = b.etBaseUrl.text.toString().trim()
            prefs.remoteApiKey = b.etApiKey.text.toString().trim()
            prefs.remoteModelName = b.etRemoteModel.text.toString().trim().ifEmpty { "qwen3:8b" }

            Toast.makeText(this, "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun loadPrefsToUi() {
        val prefs = LocalGeminiApp.instance.prefs
        if (prefs.inferenceMode == InferenceMode.LOCAL_ON_DEVICE) {
            b.rbLocal.isChecked = true
        } else {
            b.rbHybrid.isChecked = true
        }

        b.cbWebSearch.isChecked = prefs.webSearchEnabled

        when (prefs.reasoningLevel) {
            ReasoningLevel.OFF -> b.rbReasonOff.isChecked = true
            ReasoningLevel.LOW -> b.rbReasonLow.isChecked = true
            ReasoningLevel.MEDIUM -> b.rbReasonMed.isChecked = true
            ReasoningLevel.HIGH -> b.rbReasonHigh.isChecked = true
        }
        b.cbShowReasoningBox.isChecked = prefs.showReasoningBox
        b.cbSendApiReasoning.isChecked = prefs.sendApiReasoningEffort
        b.etThinkBudget.setText(prefs.customThinkBudget.toString())
        b.etTemperature.setText(prefs.temperature.toString())
        b.etMaxTokens.setText(prefs.maxOutputTokens.toString())

        b.cbKvQuant8.isChecked = prefs.kvCacheQuant8
        b.etCtxSize.setText(prefs.contextSize.toString())
        b.etThreads.setText(prefs.cpuThreads.toString())
        b.etSdSize.setText(prefs.sdImageSize.toString())
        b.etHfToken.setText(prefs.hfToken)

        b.etBaseUrl.setText(prefs.remoteBaseUrl)
        b.etApiKey.setText(prefs.remoteApiKey)
        b.etRemoteModel.setText(prefs.remoteModelName)
    }
}
