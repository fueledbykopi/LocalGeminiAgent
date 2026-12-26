package com.localgemini.agent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.R
import com.localgemini.agent.agent.AgentOrchestrator
import com.localgemini.agent.data.ChatMessage
import com.localgemini.agent.databinding.ItemMessageBinding
import java.io.File

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.MsgViewHolder>() {

    private val items = mutableListOf<ChatMessage>()
    private val expandedSteps = mutableSetOf<Long>()
    private val expandedReasoning = mutableSetOf<Long>()
    private var lastIsActivelyThinking = false

    // Tiny 8MB bitmap cache so UI never competes with 4-6GB RAM AI models
    private val bmpCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun submitList(newList: List<ChatMessage>) {
        items.clear()
        items.addAll(newList)
        lastIsActivelyThinking = false
        notifyDataSetChanged()
    }

    fun appendMessage(msg: ChatMessage) {
        items.add(msg)
        notifyItemInserted(items.lastIndex)
    }

    fun updateLastMessage(
        content: String,
        reasoningText: String,
        stepsJson: String,
        imagePath: String,
        isThinkingNow: Boolean = false
    ) {
        if (items.isEmpty()) return
        val idx = items.lastIndex
        val old = items[idx]
        lastIsActivelyThinking = isThinkingNow
        items[idx] = old.copy(
            content = content,
            reasoningText = reasoningText,
            agentStepsJson = stepsJson,
            imagePath = imagePath
        )
        notifyItemChanged(idx)
    }

    fun clearBitmapCache() {
        bmpCache.evictAll()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgViewHolder {
        val binding = ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return MsgViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: MsgViewHolder, position: Int) {
        holder.bind(items[position], position == items.lastIndex)
    }

    inner class MsgViewHolder(private val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(msg: ChatMessage, isLast: Boolean) {
            val isUser = msg.role == "user"
            b.rootContainer.gravity = if (isUser) Gravity.END else Gravity.START
            b.bubbleBox.setBackgroundResource(
                if (isUser) R.drawable.bg_bubble_user else R.drawable.bg_bubble_ai
            )
            b.tvRole.text = if (isUser) "Anda" else "✦ LocalGemini"

            // Collapsible Antigravity-style Agent Steps
            val steps = AgentOrchestrator.parseSteps(msg.agentStepsJson)
            if (steps.isNotEmpty()) {
                b.tvAgentSteps.visibility = View.VISIBLE
                val isExpanded = expandedSteps.contains(msg.id)
                b.tvAgentSteps.text = if (isExpanded) {
                    "▼ ${steps.size} langkah agent:\n" + steps.joinToString("\n") {
                        "• ${it.toolName}: ${it.summary}"
                    }
                } else {
                    "▶ ${steps.size} langkah agent (${steps.joinToString(" → ") { it.toolName }})"
                }
                b.tvAgentSteps.setOnClickListener {
                    if (expandedSteps.contains(msg.id)) expandedSteps.remove(msg.id) else expandedSteps.add(msg.id)
                    notifyItemChanged(bindingAdapterPosition)
                }
            } else {
                b.tvAgentSteps.visibility = View.GONE
            }

            // Collapsible Reasoning / Thinking Block
            val showReasoning = LocalGeminiApp.instance.prefs.showReasoningBox
            val isThinkingThis = isLast && lastIsActivelyThinking
            if (!isUser && showReasoning && (msg.reasoningText.isNotBlank() || isThinkingThis)) {
                b.tvReasoning.visibility = View.VISIBLE
                val isExpanded = expandedReasoning.contains(msg.id) || isThinkingThis
                b.tvReasoning.text = when {
                    isThinkingThis && msg.reasoningText.isBlank() ->
                        "💭 Sedang berpikir..."
                    isThinkingThis ->
                        "▼ 💭 Sedang berpikir...\n${msg.reasoningText}"
                    isExpanded ->
                        "▼ 💭 Proses Berpikir (tap untuk tutup):\n${msg.reasoningText}"
                    else -> {
                        val wordCount = msg.reasoningText.split(Regex("\\s+")).count { it.isNotBlank() }
                        "▶ 💭 Proses Berpikir (~$wordCount kata • tap untuk buka)"
                    }
                }
                b.tvReasoning.setOnClickListener {
                    if (expandedReasoning.contains(msg.id)) {
                        expandedReasoning.remove(msg.id)
                    } else {
                        expandedReasoning.add(msg.id)
                    }
                    notifyItemChanged(bindingAdapterPosition)
                }
            } else {
                b.tvReasoning.visibility = View.GONE
            }

            val displayText = if (msg.content.isBlank() && isThinkingThis) {
                "Menyusun jawaban..."
            } else {
                msg.content
            }
            b.tvContent.text = if (isUser) displayText else SimpleMarkdown.render(displayText)

            // Generated image thumbnail (downsampled RGB_565)
            if (msg.imagePath.isNotEmpty() && File(msg.imagePath).exists()) {
                b.ivGenerated.visibility = View.VISIBLE
                val bmp = bmpCache.get(msg.imagePath) ?: decodeSampled(msg.imagePath, 512, 512)?.also {
                    bmpCache.put(msg.imagePath, it)
                }
                b.ivGenerated.setImageBitmap(bmp)
            } else {
                b.ivGenerated.visibility = View.GONE
                b.ivGenerated.setImageDrawable(null)
            }

            b.btnCopyMsg.setOnClickListener {
                val cm = b.root.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("LocalGemini", msg.content))
                Toast.makeText(b.root.context, "Jawaban disalin", Toast.LENGTH_SHORT).show()
            }

            val lp = b.bubbleBox.layoutParams as LinearLayout.LayoutParams
            lp.width = if (isUser) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            b.bubbleBox.layoutParams = lp
        }

        private fun decodeSampled(path: String, reqW: Int, reqH: Int): Bitmap? {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while (opts.outHeight / sample > reqH || opts.outWidth / sample > reqW) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565 // Half the RAM of ARGB_8888
            }
            return BitmapFactory.decodeFile(path, decodeOpts)
        }
    }
}
