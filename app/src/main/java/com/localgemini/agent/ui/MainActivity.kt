package com.localgemini.agent.ui

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.R
import com.localgemini.agent.agent.AgentMode
import com.localgemini.agent.agent.AgentOrchestrator
import com.localgemini.agent.ai.MemoryGuard
import com.localgemini.agent.data.ChatMessage
import com.localgemini.agent.data.ChatSession
import com.localgemini.agent.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val adapter = ChatAdapter()
    private val orchestrator = AgentOrchestrator()

    private var currentSessionId: Long = -1L
    private var currentMode: AgentMode = AgentMode.AUTO_AGENT
    private var sessions: List<ChatSession> = emptyList()
    private var activeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupRecycler()
        setupControls()
        initSession()
        startRamMonitor()
        promptModelSelectionIfNeeded()
    }

    private fun promptModelSelectionIfNeeded() {
        val prefs = LocalGeminiApp.instance.prefs
        val hasLocalModel = prefs.activeLlmPath.isNotBlank() && java.io.File(prefs.activeLlmPath).exists()
        if (prefs.inferenceMode == com.localgemini.agent.data.InferenceMode.LOCAL_ON_DEVICE && !hasLocalModel) {
            val ram = MemoryGuard.readRam(this)
            val totalGb = kotlin.math.round(ram.totalMb / 1024f).toInt().coerceAtLeast(4)
            android.app.AlertDialog.Builder(this)
                .setTitle("Pilih Model untuk Device Ini (~${totalGb}GB RAM)")
                .setMessage(
                    "Belum ada model AI yang diunduh.\n\n" +
                    "Terdeteksi RAM perangkat sekitar ${totalGb} GB (${ram.formatShort()}). " +
                    "Silakan pilih model terkuantisasi (Q4_K_M) yang paling pas untuk HP kamu di Model Manager, " +
                    "atau gunakan Mode Hybrid API."
                )
                .setPositiveButton("Pilih Model (6-8GB)") { _, _ ->
                    startActivity(Intent(this, ModelManagerActivity::class.java))
                }
                .setNeutralButton("Mode Hybrid API") { _, _ ->
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
                .setNegativeButton("Nanti", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        b.tvModelTitle.text = LocalGeminiApp.instance.aiRuntime.currentActiveEngineLabel
        refreshSessionsList()
    }

    private fun setupRecycler() {
        b.rvMessages.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        b.rvMessages.adapter = adapter
        b.rvMessages.itemAnimator = null // Disable item animations to save CPU/RAM during token streaming
    }

    private fun setupControls() {
        b.btnMenu.setOnClickListener { b.drawerLayout.openDrawer(GravityCompat.START) }
        b.btnWorkspace.setOnClickListener { startActivity(Intent(this, WorkspaceActivity::class.java)) }

        b.btnNewChat.setOnClickListener {
            currentSessionId = LocalGeminiApp.instance.db.createSession("Chat Baru")
            loadSessionMessages(currentSessionId)
            refreshSessionsList()
            b.drawerLayout.closeDrawer(GravityCompat.START)
        }

        b.btnOpenModels.setOnClickListener {
            b.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, ModelManagerActivity::class.java))
        }

        b.btnOpenWorkspaceDrawer.setOnClickListener {
            b.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, WorkspaceActivity::class.java))
        }

        b.btnOpenSettings.setOnClickListener {
            b.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        b.btnFreeRam.setOnClickListener {
            adapter.clearBitmapCache()
            LocalGeminiApp.instance.aiRuntime.emergencyReleaseRam()
            updateRamLabel()
            Toast.makeText(this, "RAM model dibebaskan", Toast.LENGTH_SHORT).show()
            b.drawerLayout.closeDrawer(GravityCompat.START)
        }

        b.chipModeAuto.setOnClickListener { selectMode(AgentMode.AUTO_AGENT) }
        b.chipModeCoding.setOnClickListener { selectMode(AgentMode.CODING_AGENT) }
        b.chipModeImage.setOnClickListener { selectMode(AgentMode.IMAGE_GEN) }
        selectMode(AgentMode.AUTO_AGENT)

        b.btnSend.setOnClickListener {
            if (activeJob?.isActive == true) {
                LocalGeminiApp.instance.aiRuntime.stopCurrent()
                activeJob?.cancel()
                b.btnSend.text = "➤"
            } else {
                sendPrompt()
            }
        }
    }

    private fun selectMode(mode: AgentMode) {
        currentMode = mode
        val activeColor = ContextCompat.getColor(this, R.color.accent_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        b.chipModeAuto.setTextColor(if (mode == AgentMode.AUTO_AGENT) activeColor else inactiveColor)
        b.chipModeCoding.setTextColor(if (mode == AgentMode.CODING_AGENT) activeColor else inactiveColor)
        b.chipModeImage.setTextColor(if (mode == AgentMode.IMAGE_GEN) activeColor else inactiveColor)
    }

    private fun initSession() {
        val db = LocalGeminiApp.instance.db
        sessions = db.listSessions()
        currentSessionId = if (sessions.isEmpty()) {
            db.createSession("Chat Baru")
        } else {
            sessions.first().id
        }
        loadSessionMessages(currentSessionId)
        refreshSessionsList()
    }

    private fun refreshSessionsList() {
        sessions = LocalGeminiApp.instance.db.listSessions()
        val titles = sessions.map { it.title }
        b.lvSessions.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, titles)
        b.lvSessions.setOnItemClickListener { _, _, pos, _ ->
            currentSessionId = sessions[pos].id
            loadSessionMessages(currentSessionId)
            b.drawerLayout.closeDrawer(GravityCompat.START)
        }
    }

    private fun loadSessionMessages(sessionId: Long) {
        val msgs = LocalGeminiApp.instance.db.getMessages(sessionId)
        adapter.submitList(msgs)
        if (msgs.isNotEmpty()) b.rvMessages.scrollToPosition(msgs.lastIndex)
    }

    private fun sendPrompt() {
        val prompt = b.etPrompt.text.toString().trim()
        if (prompt.isEmpty()) return
        b.etPrompt.setText("")

        val db = LocalGeminiApp.instance.db
        val history = db.getMessages(currentSessionId)
        if (history.isEmpty()) {
            db.updateSessionTitle(currentSessionId, prompt.take(40))
            refreshSessionsList()
        }

        val userMsg = ChatMessage(sessionId = currentSessionId, role = "user", content = prompt)
        val userId = db.insertMessage(userMsg)
        adapter.appendMessage(userMsg.copy(id = userId))

        val aiPlaceholder = ChatMessage(sessionId = currentSessionId, role = "assistant", content = "...")
        val aiId = db.insertMessage(aiPlaceholder)
        adapter.appendMessage(aiPlaceholder.copy(id = aiId))
        b.rvMessages.scrollToPosition(adapter.itemCount - 1)

        b.btnSend.text = "■"
        adapter.clearBitmapCache() // Reclaim image cache before inference

        activeJob = lifecycleScope.launch(Dispatchers.IO) {
            val streamBuf = StringBuilder()
            var latestStepsJson = ""
            var lastUiPush = 0L

            val result = orchestrator.run(
                userPrompt = prompt,
                history = history,
                mode = currentMode,
                onStepUpdate = { steps ->
                    latestStepsJson = AgentOrchestrator.serializeSteps(steps)
                    runOnUiThread {
                        adapter.updateLastMessage(
                            content = streamBuf.toString().ifEmpty { "Menjalankan langkah agent..." },
                            stepsJson = latestStepsJson,
                            imagePath = ""
                        )
                    }
                },
                onStreamToken = { token ->
                    streamBuf.append(token)
                    val now = System.currentTimeMillis()
                    if (now - lastUiPush > 60) { // Throttle UI updates to ~16fps for low CPU/RAM
                        lastUiPush = now
                        val snapshot = streamBuf.toString()
                        runOnUiThread {
                            adapter.updateLastMessage(snapshot, latestStepsJson, "")
                            b.rvMessages.scrollToPosition(adapter.itemCount - 1)
                        }
                    }
                }
            )

            val finalSteps = AgentOrchestrator.serializeSteps(result.steps)
            db.updateMessage(aiId, result.finalText, finalSteps, result.generatedImagePath)

            withContext(Dispatchers.Main) {
                adapter.updateLastMessage(result.finalText, finalSteps, result.generatedImagePath)
                b.rvMessages.scrollToPosition(adapter.itemCount - 1)
                b.btnSend.text = "➤"
                updateRamLabel()
            }
        }
    }

    private fun startRamMonitor() {
        lifecycleScope.launch {
            while (isActive) {
                updateRamLabel()
                delay(2500)
            }
        }
    }

    private fun updateRamLabel() {
        val snap = MemoryGuard.readRam(this)
        b.tvRamBadge.text = snap.formatShort()
    }
}
