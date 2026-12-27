package com.localgemini.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.R
import com.localgemini.agent.agent.AgentMode
import com.localgemini.agent.agent.AgentOrchestrator
import com.localgemini.agent.ai.MemoryGuard
import com.localgemini.agent.data.ChatMessage
import com.localgemini.agent.data.ChatSession
import com.localgemini.agent.data.InferenceMode
import com.localgemini.agent.data.ModelCatalog
import com.localgemini.agent.data.ModelType
import com.localgemini.agent.data.ReasoningLevel
import com.localgemini.agent.databinding.ActivityMainBinding
import com.localgemini.agent.download.ModelDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var layoutManager: LinearLayoutManager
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
        startLifecycleAwareRamMonitor()
        promptModelSelectionIfNeeded()
    }

    private fun promptModelSelectionIfNeeded() {
        val prefs = LocalGeminiApp.instance.prefs
        val hasLocalModel = prefs.activeLlmPath.isNotBlank() && File(prefs.activeLlmPath).exists()
        if (prefs.inferenceMode == InferenceMode.LOCAL_ON_DEVICE && !hasLocalModel) {
            val downloadedLlms = ModelCatalog.listDownloadedModels(ModelType.LLM_GGUF)
            if (downloadedLlms.isNotEmpty()) {
                // User already has downloaded models — let them pick right away!
                showModelSwitcherDialog()
                return
            }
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
        refreshModelIndicators()
        updateReasoningChip()
        refreshSessionsList()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_MODERATE) {
            adapter.clearBitmapCache()
        }
    }

    private fun setupRecycler() {
        layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        b.rvMessages.layoutManager = layoutManager
        b.rvMessages.adapter = adapter
        b.rvMessages.itemAnimator = null // Zero animation overhead during token streaming
        b.rvMessages.setHasFixedSize(true)
    }

    private fun setupControls() {
        b.btnMenu.setOnClickListener { b.drawerLayout.openDrawer(GravityCompat.START) }
        b.btnWorkspace.setOnClickListener { startActivity(Intent(this, WorkspaceActivity::class.java)) }
        b.btnDeleteChat.setOnClickListener { showChatHistoryOptionsDialog() }

        // Clicking header OR Model Switcher chip opens the Downloaded Model Switcher & Process Guard
        b.layoutModelHeader.setOnClickListener { showModelSwitcherDialog() }
        b.chipModelSwitcher.setOnClickListener { showModelSwitcherDialog() }

        b.chipStopModel.setOnClickListener { confirmAndStopRunningModel() }

        b.btnNewChat.setOnClickListener {
            startFreshSession()
            b.drawerLayout.closeDrawer(GravityCompat.START)
        }

        b.btnSwitchModelDrawer.setOnClickListener {
            b.drawerLayout.closeDrawer(GravityCompat.START)
            showModelSwitcherDialog()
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
            b.drawerLayout.closeDrawer(GravityCompat.START)
            stopAndUnloadModelNow("Proses model dimatikan & RAM dibebaskan")
        }

        b.btnClearAllHistory.setOnClickListener {
            confirmDeleteAllHistory()
        }

        // Toggleable mode chips (Auto Agent button has been replaced by chipModelSwitcher!)
        b.chipModeCoding.setOnClickListener {
            val next = if (currentMode == AgentMode.CODING_AGENT) AgentMode.AUTO_AGENT else AgentMode.CODING_AGENT
            selectMode(next)
        }
        b.chipModeImage.setOnClickListener {
            if (currentMode == AgentMode.IMAGE_GEN) {
                selectMode(AgentMode.AUTO_AGENT)
            } else {
                requestSwitchToImageGenMode()
            }
        }
        selectMode(AgentMode.AUTO_AGENT)

        b.chipReasoning.setOnClickListener { showReasoningPickerDialog() }
        updateReasoningChip()

        b.btnSend.setOnClickListener {
            if (activeJob?.isActive == true) {
                LocalGeminiApp.instance.aiRuntime.stopCurrent()
                activeJob?.cancel()
                b.btnSend.text = "➤"
                refreshModelIndicators()
            } else {
                sendPrompt()
            }
        }
    }

    private fun refreshModelIndicators() {
        val runtime = LocalGeminiApp.instance.aiRuntime
        b.tvModelTitle.text = runtime.currentActiveEngineLabel
        b.chipModelSwitcher.text = runtime.shortSwitcherChipLabel()

        val hasRunning = runtime.hasRunningOrLoadedModel() || activeJob?.isActive == true
        b.chipStopModel.visibility = if (hasRunning) View.VISIBLE else View.GONE
        b.chipModelSwitcher.setTextColor(
            ContextCompat.getColor(
                this,
                if (runtime.isLlmLoaded || runtime.isSdLoaded) R.color.accent_green else R.color.accent_blue
            )
        )
        updateRamLabel()
    }

    /**
     * Model Switcher Dialog: lets user choose & switch between all downloaded LLM & SD models
     * (plus Hybrid API), and offers to kill any running/loaded model process first to save RAM.
     */
    private fun showModelSwitcherDialog() {
        val app = LocalGeminiApp.instance
        val prefs = app.prefs
        val runtime = app.aiRuntime

        val downloadedLlms = ModelCatalog.listDownloadedModels(ModelType.LLM_GGUF)
        val downloadedSds = ModelCatalog.listDownloadedModels(ModelType.IMAGE_SD)

        data class SwitchOption(
            val label: String,
            val targetPath: String?,
            val type: ModelType?, // null = Hybrid API
            val displayName: String,
            val isCurrentlySelected: Boolean
        )

        val options = mutableListOf<SwitchOption>()

        for (m in downloadedLlms) {
            val isSelected = prefs.inferenceMode == InferenceMode.LOCAL_ON_DEVICE &&
                prefs.activeLlmPath == m.file.absolutePath
            val isInRam = runtime.currentLoadedLlmPath == m.file.absolutePath
            val sizeStr = ModelDownloadManager.formatBytes(m.file.length())
            val tags = buildString {
                if (isInRam) append(" [● DI RAM]")
                else if (isSelected) append(" [DIPILIH]")
                if (m.supportsNativeThinking) append(" 🧠")
            }
            options += SwitchOption(
                label = "💬 ${m.shortName} ($sizeStr)$tags",
                targetPath = m.file.absolutePath,
                type = ModelType.LLM_GGUF,
                displayName = m.shortName,
                isCurrentlySelected = isSelected
            )
        }

        for (m in downloadedSds) {
            val isSelected = prefs.activeSdPath == m.file.absolutePath
            val isInRam = runtime.currentLoadedSdPath == m.file.absolutePath
            val sizeStr = ModelDownloadManager.formatBytes(m.file.length())
            val tags = when {
                isInRam -> " [● DI RAM]"
                isSelected -> " [SD AKTIF]"
                else -> ""
            }
            options += SwitchOption(
                label = "▣ ${m.shortName} ($sizeStr)$tags",
                targetPath = m.file.absolutePath,
                type = ModelType.IMAGE_SD,
                displayName = m.shortName,
                isCurrentlySelected = isSelected && currentMode == AgentMode.IMAGE_GEN
            )
        }

        val isHybrid = prefs.inferenceMode == InferenceMode.HYBRID_REMOTE_API
        options += SwitchOption(
            label = "☁ Hybrid Remote API (${prefs.remoteModelName})" + if (isHybrid) " [DIPILIH]" else "",
            targetPath = null,
            type = null,
            displayName = "Hybrid API (${prefs.remoteModelName})",
            isCurrentlySelected = isHybrid
        )

        val labels = options.map { it.label }.toTypedArray()
        val selectedIdx = options.indexOfFirst { it.isCurrentlySelected }
        val loadedInfo = runtime.loadedModelSummary()
        val ramStr = MemoryGuard.readRam(this).formatShort()

        val title = if (loadedInfo != null) {
            "Ganti Model (Aktif: $loadedInfo)"
        } else {
            "Pilih / Ganti Model ($ramStr)"
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels, selectedIdx) { dialog, which ->
                val chosen = options[which]
                dialog.dismiss()
                handleModelSwitchSelection(
                    targetPath = chosen.targetPath,
                    type = chosen.type,
                    displayName = chosen.displayName
                )
            }
            .setPositiveButton("⬇ Kelola / Download") { _, _ ->
                startActivity(Intent(this, ModelManagerActivity::class.java))
            }
            .setNegativeButton("Tutup", null)

        if (runtime.hasRunningOrLoadedModel() || activeJob?.isActive == true) {
            builder.setNeutralButton("⏹ Matikan Proses RAM") { _, _ ->
                stopAndUnloadModelNow("Proses model dimatikan & RAM dibebaskan")
            }
        }

        builder.show()
    }

    /**
     * Checks if another model is currently loaded/running in RAM before switching.
     * Gives user explicit option to kill the running process first so RAM stays safe!
     */
    private fun handleModelSwitchSelection(
        targetPath: String?,
        type: ModelType?,
        displayName: String
    ) {
        val runtime = LocalGeminiApp.instance.aiRuntime
        val isSameAlreadyInRam = when (type) {
            ModelType.LLM_GGUF -> runtime.currentLoadedLlmPath == targetPath && !runtime.isGenerating
            ModelType.IMAGE_SD -> runtime.currentLoadedSdPath == targetPath && !runtime.isGenerating
            null -> !runtime.isLlmLoaded && !runtime.isSdLoaded && !runtime.isGenerating
        }

        val hasOtherRunning = (runtime.hasRunningOrLoadedModel() || activeJob?.isActive == true) && !isSameAlreadyInRam

        if (hasOtherRunning) {
            val runningDesc = runtime.loadedModelSummary() ?: "Proses AI sedang berjalan"
            val ramStr = MemoryGuard.readRam(this).formatShort()
            AlertDialog.Builder(this)
                .setTitle("Matikan Proses Model Sebelumnya?")
                .setMessage(
                    "$runningDesc masih berjalan/dimuat di RAM ($ramStr).\n\n" +
                        "Matikan proses model tersebut dulu sebelum berpindah ke \"$displayName\" agar RAM tetap lega dan tidak lag/force close?"
                )
                .setPositiveButton("Matikan & Pindah") { _, _ ->
                    lifecycleScope.launch {
                        activeJob?.cancel()
                        runtime.stopAndUnloadAll()
                        adapter.clearBitmapCache()
                        applyModelSelection(targetPath, type, displayName)
                    }
                }
                .setNeutralButton("Matikan Saja") { _, _ ->
                    stopAndUnloadModelNow("Proses model lama dimatikan & RAM dibebaskan")
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            applyModelSelection(targetPath, type, displayName)
        }
    }

    private fun applyModelSelection(targetPath: String?, type: ModelType?, displayName: String) {
        val prefs = LocalGeminiApp.instance.prefs
        when (type) {
            ModelType.LLM_GGUF -> {
                if (targetPath != null) {
                    prefs.inferenceMode = InferenceMode.LOCAL_ON_DEVICE
                    prefs.activeLlmPath = targetPath
                    if (currentMode == AgentMode.IMAGE_GEN) {
                        selectMode(AgentMode.AUTO_AGENT)
                    }
                    Toast.makeText(this, "Model LLM aktif: $displayName", Toast.LENGTH_SHORT).show()
                }
            }
            ModelType.IMAGE_SD -> {
                if (targetPath != null) {
                    prefs.activeSdPath = targetPath
                    selectMode(AgentMode.IMAGE_GEN)
                    Toast.makeText(this, "Model Image Gen aktif: $displayName", Toast.LENGTH_SHORT).show()
                }
            }
            null -> {
                prefs.inferenceMode = InferenceMode.HYBRID_REMOTE_API
                if (currentMode == AgentMode.IMAGE_GEN) {
                    selectMode(AgentMode.AUTO_AGENT)
                }
                Toast.makeText(this, "Beralih ke $displayName", Toast.LENGTH_SHORT).show()
            }
        }
        refreshModelIndicators()
    }

    private fun requestSwitchToImageGenMode() {
        val downloadedSds = ModelCatalog.listDownloadedModels(ModelType.IMAGE_SD)
        if (downloadedSds.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Model Image Gen Belum Diunduh")
                .setMessage("Unduh model SD-Turbo (Q4_0 GGUF) terlebih dahulu di Model Manager untuk membuat gambar secara lokal.")
                .setPositiveButton("Buka Model Manager") { _, _ ->
                    startActivity(Intent(this, ModelManagerActivity::class.java))
                }
                .setNegativeButton("Batal", null)
                .show()
            return
        }

        val runtime = LocalGeminiApp.instance.aiRuntime
        val activeSd = downloadedSds.firstOrNull { it.file.absolutePath == LocalGeminiApp.instance.prefs.activeSdPath }
            ?: downloadedSds.first()

        if (runtime.isLlmLoaded || runtime.isGenerating || activeJob?.isActive == true) {
            val runningDesc = runtime.loadedModelSummary() ?: "Model LLM"
            AlertDialog.Builder(this)
                .setTitle("Matikan LLM Sebelum Image Gen?")
                .setMessage(
                    "$runningDesc sedang berada di RAM (${MemoryGuard.readRam(this).formatShort()}).\n\n" +
                        "Untuk mencegah force close di HP RAM 4-6GB (Oppo A38), LLM harus dimatikan dulu sebelum menjalankan Image Gen."
                )
                .setPositiveButton("Matikan LLM & Masuk Image Gen") { _, _ ->
                    lifecycleScope.launch {
                        activeJob?.cancel()
                        runtime.stopAndUnloadAll()
                        adapter.clearBitmapCache()
                        LocalGeminiApp.instance.prefs.activeSdPath = activeSd.file.absolutePath
                        selectMode(AgentMode.IMAGE_GEN)
                        refreshModelIndicators()
                        Toast.makeText(this@MainActivity, "RAM LLM dibebaskan • Mode Image Gen siap", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            LocalGeminiApp.instance.prefs.activeSdPath = activeSd.file.absolutePath
            selectMode(AgentMode.IMAGE_GEN)
            refreshModelIndicators()
        }
    }

    private fun confirmAndStopRunningModel() {
        val runtime = LocalGeminiApp.instance.aiRuntime
        val desc = runtime.loadedModelSummary() ?: "Model aktif"
        AlertDialog.Builder(this)
            .setTitle("Matikan Proses Model?")
            .setMessage("Hentikan \"$desc\" dan keluarkan dari RAM sekarang agar memori HP kembali lega?")
            .setPositiveButton("Matikan & Bebaskan RAM") { _, _ ->
                stopAndUnloadModelNow("Proses model dimatikan & RAM dibebaskan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun stopAndUnloadModelNow(toastMsg: String) {
        lifecycleScope.launch {
            activeJob?.cancel()
            adapter.clearBitmapCache()
            LocalGeminiApp.instance.aiRuntime.stopAndUnloadAll()
            b.btnSend.text = "➤"
            refreshModelIndicators()
            Toast.makeText(this@MainActivity, toastMsg, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Options to close or delete current chat history or wipe all chat history cleanly.
     */
    private fun showChatHistoryOptionsDialog() {
        val items = arrayOf(
            "✕ Tutup & Hapus Chat Ini",
            "🧹 Bersihkan Isi Chat Ini Saja",
            "🗑 Hapus SEMUA Riwayat Chat"
        )
        AlertDialog.Builder(this)
            .setTitle("Kelola & Hapus Riwayat Chat")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> closeAndDeleteSession(currentSessionId)
                    1 -> clearCurrentSessionMessages()
                    2 -> confirmDeleteAllHistory()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun clearCurrentSessionMessages() {
        if (activeJob?.isActive == true) {
            LocalGeminiApp.instance.aiRuntime.stopCurrent()
            activeJob?.cancel()
            b.btnSend.text = "➤"
        }
        LocalGeminiApp.instance.db.clearSessionMessages(currentSessionId, deleteAssociatedImages = true)
        LocalGeminiApp.instance.aiRuntime.clearConversationKvCache()
        adapter.clearBitmapCache()
        loadSessionMessages(currentSessionId)
        refreshSessionsList()
        Toast.makeText(this, "Isi chat dibersihkan", Toast.LENGTH_SHORT).show()
    }

    private fun closeAndDeleteSession(sessionId: Long) {
        if (sessionId == currentSessionId && activeJob?.isActive == true) {
            LocalGeminiApp.instance.aiRuntime.stopCurrent()
            activeJob?.cancel()
            b.btnSend.text = "➤"
        }
        val db = LocalGeminiApp.instance.db
        db.deleteSession(sessionId, deleteAssociatedImages = true)
        LocalGeminiApp.instance.aiRuntime.clearConversationKvCache()
        adapter.clearBitmapCache()

        val remaining = db.listSessions()
        if (sessionId == currentSessionId || remaining.none { it.id == currentSessionId }) {
            currentSessionId = if (remaining.isEmpty()) {
                db.createSession("Chat Baru")
            } else {
                remaining.first().id
            }
            loadSessionMessages(currentSessionId)
        }
        refreshSessionsList()
        Toast.makeText(this, "Chat ditutup & dihapus", Toast.LENGTH_SHORT).show()
    }

    private fun confirmDeleteAllHistory() {
        AlertDialog.Builder(this)
            .setTitle("Hapus Semua Riwayat Chat?")
            .setMessage("Semua sesi chat dan gambar hasil generate di dalam riwayat akan dihapus permanen untuk menghemat memori & penyimpanan.")
            .setPositiveButton("Hapus Semua") { _, _ ->
                if (activeJob?.isActive == true) {
                    LocalGeminiApp.instance.aiRuntime.stopCurrent()
                    activeJob?.cancel()
                    b.btnSend.text = "➤"
                }
                val db = LocalGeminiApp.instance.db
                db.deleteAllSessions(deleteAssociatedImages = true)
                LocalGeminiApp.instance.aiRuntime.clearConversationKvCache()
                adapter.clearBitmapCache()
                currentSessionId = db.createSession("Chat Baru")
                loadSessionMessages(currentSessionId)
                refreshSessionsList()
                b.drawerLayout.closeDrawer(GravityCompat.START)
                Toast.makeText(this, "Semua riwayat chat dihapus", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun startFreshSession() {
        LocalGeminiApp.instance.aiRuntime.clearConversationKvCache()
        currentSessionId = LocalGeminiApp.instance.db.createSession("Chat Baru")
        loadSessionMessages(currentSessionId)
        refreshSessionsList()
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
        b.chipModeCoding.setTextColor(if (mode == AgentMode.CODING_AGENT) activeColor else inactiveColor)
        b.chipModeImage.setTextColor(if (mode == AgentMode.IMAGE_GEN) activeColor else inactiveColor)
        b.etPrompt.hint = when (mode) {
            AgentMode.IMAGE_GEN -> "Tulis prompt gambar (SD-Turbo lokal)..."
            AgentMode.CODING_AGENT -> "Tulis tugas coding / edit file workspace..."
            AgentMode.AUTO_AGENT -> getString(R.string.hint_prompt)
        }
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
        b.lvSessions.adapter = SessionListAdapter(sessions)
    }

    private inner class SessionListAdapter(private val data: List<ChatSession>) : BaseAdapter() {
        override fun getCount(): Int = data.size
        override fun getItem(position: Int): Any = data[position]
        override fun getItemId(position: Int): Long = data[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MainActivity)
                .inflate(R.layout.item_session, parent, false)
            val session = data[position]
            val tvTitle = view.findViewById<TextView>(R.id.tvSessionTitle)
            val btnClose = view.findViewById<TextView>(R.id.btnCloseSession)

            val isCurrent = session.id == currentSessionId
            tvTitle.text = if (isCurrent) "● ${session.title}" else session.title
            tvTitle.setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (isCurrent) R.color.accent_blue else R.color.text_primary
                )
            )
            tvTitle.setOnClickListener {
                if (currentSessionId != session.id) {
                    LocalGeminiApp.instance.aiRuntime.clearConversationKvCache()
                    currentSessionId = session.id
                    loadSessionMessages(currentSessionId)
                    refreshSessionsList()
                }
                b.drawerLayout.closeDrawer(GravityCompat.START)
            }
            btnClose.setOnClickListener {
                closeAndDeleteSession(session.id)
            }
            return view
        }
    }

    private fun loadSessionMessages(sessionId: Long) {
        val msgs = LocalGeminiApp.instance.db.getMessages(sessionId)
        adapter.submitList(msgs)
        if (msgs.isNotEmpty()) b.rvMessages.scrollToPosition(msgs.lastIndex)
    }

    private fun isNearBottom(): Boolean {
        val lastVisible = layoutManager.findLastVisibleItemPosition()
        return lastVisible == -1 || lastVisible >= adapter.itemCount - 2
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
        b.chipStopModel.visibility = View.VISIBLE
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
                            content = latestAnswer.ifEmpty {
                                steps.lastOrNull()?.summary ?: "Menjalankan langkah agent..."
                            },
                            reasoningText = latestReasoning,
                            stepsJson = latestStepsJson,
                            imagePath = "",
                            isThinkingNow = false,
                            isFinal = false
                        )
                    }
                },
                onStreamUpdate = { answerText, reasoningText, isThinking ->
                    latestAnswer = answerText
                    latestReasoning = reasoningText
                    val now = System.currentTimeMillis()
                    if (now - lastUiPush >= 80L) { // ~12.5fps throttled streaming for maximum CPU/battery efficiency
                        lastUiPush = now
                        runOnUiThread {
                            val stickToBottom = isNearBottom()
                            adapter.updateLastMessage(
                                content = answerText,
                                reasoningText = reasoningText,
                                stepsJson = latestStepsJson,
                                imagePath = "",
                                isThinkingNow = isThinking,
                                isFinal = false
                            )
                            if (stickToBottom) {
                                b.rvMessages.scrollToPosition(adapter.itemCount - 1)
                            }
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
                    isThinkingNow = false,
                    isFinal = true
                )
                b.rvMessages.scrollToPosition(adapter.itemCount - 1)
                b.btnSend.text = "➤"
                refreshModelIndicators()
            }
        }
    }

    private fun startLifecycleAwareRamMonitor() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    updateRamLabel()
                    delay(3000)
                }
            }
        }
    }

    private fun updateRamLabel() {
        val snap = MemoryGuard.readRam(this)
        val runtime = LocalGeminiApp.instance.aiRuntime
        val statusSuffix = when {
            runtime.isSdLoaded -> " • SD di RAM"
            runtime.isLlmLoaded -> " • LLM di RAM"
            else -> ""
        }
        b.tvRamBadge.text = "${snap.formatShort()}$statusSuffix"
    }
}
