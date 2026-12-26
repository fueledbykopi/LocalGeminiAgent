package com.localgemini.agent.ui

import android.app.AlertDialog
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
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ReasoningLevel
import com.localgemini.agent.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
        val hasLocalModel = prefs.activeLlmPath.isNotBlank() && File(prefs.activeLlmPath).exists()
        if (prefs.inferenceMode == InferenceMode.LOCAL_ON_DEVICE && !hasLocalModel) {
            AlertDialog.Builder(this)
                .setTitle("Pilih Model AI (${MemoryGuard.deviceSummary(this)})")
                .setMessage(
                    "Belum ada model AI lokal yang diunduh.\n\n" +
                    "Rekomendasi untuk HP RAM 4-6GB (termasuk Oppo A38): Qwen3 1.7B atau Qwen3 0.6B (mendukung kontrol Reasoning ON/OFF), " +
                    "atau gunakan Mode Hybrid API."
                )
                .setPositiveButton("Buka Model Manager") { _, _ ->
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
        updateReasoningChip()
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

        b.chipReasoning.setOnClickListener { showReasoningPickerDialog() }
        updateReasoningChip()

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

    private fun showReasoningPickerDialog() {
        val prefs = LocalGeminiApp.instance.prefs
        val levels = ReasoningLevel.values()
        val labels = levels.map { level ->
            val budgetInfo = if (level == ReasoningLevel.OFF) "0 token" else "~${level.defaultThinkTokens} tok"
            "${level.displayLabel} ($budgetInfo)"
        }.toTypedArray()
        val currentIdx = levels.indexOf(prefs.reasoningLevel).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Atur Level Reasoning (Thinking)")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                prefs.reasoningLevel = levels[which]
                updateReasoningChip()
                Toast.makeText(this, "Reasoning: ${levels[which].displayLabel}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNeutralButton("Pengaturan Detail") { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun updateReasoningChip() {
        val level = LocalGeminiApp.instance.prefs.reasoningLevel
        b.chipReasoning.text = "🧠 Think: ${level.chipLabel}"
        val colorRes = when (level) {
            ReasoningLevel.OFF -> R.color.text_secondary
            ReasoningLevel.LOW -> R.color.accent_green
            ReasoningLevel.MEDIUM -> R.color.accent_blue
            ReasoningLevel.HIGH -> R.color.accent_purple
        }
        b.chipReasoning.setTextColor(ContextCompat.getColor(this, colorRes))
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

        val activeReasoning = LocalGeminiApp.instance.prefs.reasoningLevel

        activeJob = lifecycleScope.launch(Dispatchers.IO) {
            var latestAnswer = ""
            var latestReasoning = ""
            var latestStepsJson = ""
            var lastUiPush = 0L

            val result = orchestrator.run(
                userPrompt = prompt,
                history = history,
                mode = currentMode,
                reasoningLevel = activeReasoning,
                onStepUpdate = { steps ->
                    latestStepsJson = AgentOrchestrator.serializeSteps(steps)
                    runOnUiThread {
                        adapter.updateLastMessage(
                            content = latestAnswer.ifEmpty { "Menjalankan langkah agent..." },
                            reasoningText = latestReasoning,
                            stepsJson = latestStepsJson,
                            imagePath = "",
                            isThinkingNow = false
                        )
                    }
                },
                onStreamUpdate = { answerText, reasoningText, isThinking ->
                    latestAnswer = answerText
                    latestReasoning = reasoningText
                    val now = System.currentTimeMillis()
                    if (now - lastUiPush > 65) { // Throttle UI updates to ~15fps for low CPU/RAM
                        lastUiPush = now
                        runOnUiThread {
                            adapter.updateLastMessage(
                                content = answerText,
                                reasoningText = reasoningText,
                                stepsJson = latestStepsJson,
                                imagePath = "",
                                isThinkingNow = isThinking
                            )
                            b.rvMessages.scrollToPosition(adapter.itemCount - 1)
                        }
                    }
                }
            )

            val finalSteps = AgentOrchestrator.serializeSteps(result.steps)
            db.updateMessage(aiId, result.finalText, result.reasoningText, finalSteps, result.generatedImagePath)

            withContext(Dispatchers.Main) {
                adapter.updateLastMessage(
                    content = result.finalText,
                    reasoningText = result.reasoningText,
                    stepsJson = finalSteps,
                    imagePath = result.generatedImagePath,
                    isThinkingNow = false
                )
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
