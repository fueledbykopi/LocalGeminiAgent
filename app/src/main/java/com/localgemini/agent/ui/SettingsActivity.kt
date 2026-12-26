package com.localgemini.agent.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        val prefs = LocalGeminiApp.instance.prefs
        if (prefs.inferenceMode == InferenceMode.LOCAL_ON_DEVICE) {
            b.rbLocal.isChecked = true
        } else {
            b.rbHybrid.isChecked = true
        }

        b.cbWebSearch.isChecked = prefs.webSearchEnabled
        b.etCtxSize.setText(prefs.contextSize.toString())
        b.etThreads.setText(prefs.cpuThreads.toString())
        b.etBaseUrl.setText(prefs.remoteBaseUrl)
        b.etApiKey.setText(prefs.remoteApiKey)
        b.etRemoteModel.setText(prefs.remoteModelName)

        b.btnSaveSettings.setOnClickListener {
            prefs.inferenceMode = if (b.rbLocal.isChecked) {
                InferenceMode.LOCAL_ON_DEVICE
            } else {
                InferenceMode.HYBRID_REMOTE_API
            }
            prefs.webSearchEnabled = b.cbWebSearch.isChecked
            prefs.contextSize = b.etCtxSize.text.toString().toIntOrNull() ?: 2048
            prefs.cpuThreads = b.etThreads.text.toString().toIntOrNull() ?: 4
            prefs.remoteBaseUrl = b.etBaseUrl.text.toString().trim()
            prefs.remoteApiKey = b.etApiKey.text.toString().trim()
            prefs.remoteModelName = b.etRemoteModel.text.toString().trim().ifEmpty { "qwen2.5-coder:7b" }

            Toast.makeText(this, "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
