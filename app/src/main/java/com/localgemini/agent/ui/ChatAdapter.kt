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
import com.localgemini.agent.R
import com.localgemini.agent.agent.AgentOrchestrator
import com.localgemini.agent.data.ChatMessage
import com.localgemini.agent.databinding.ItemMessageBinding
import java.io.File

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.MsgViewHolder>() {

    private val items = mutableListOf<ChatMessage>()
    private val expandedSteps = mutableSetOf<Long>()

    // Tiny 8MB bitmap cache so UI never competes with 6GB RAM AI models
    private val bmpCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun submitList(newList: List<ChatMessage>) {
        items.clear()
        items.addAll(newList)
        notifyDataSetChanged()
    }

    fun appendMessage(msg: ChatMessage) {
        items.add(msg)
        notifyItemInserted(items.lastIndex)
    }

    fun updateLastMessage(content: String, stepsJson: String, imagePath: String) {
        if (items.isEmpty()) return
        val idx = items.lastIndex
        val old = items[idx]
        items[idx] = old.copy(content = content, agentStepsJson = stepsJson, imagePath = imagePath)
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
        holder.bind(items[position])
    }

    inner class MsgViewHolder(private val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(msg: ChatMessage) {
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

            b.tvContent.text = if (isUser) msg.content else SimpleMarkdown.render(msg.content)

            // Generated image thumbnail (downsampled)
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
                Toast.makeText(b.root.context, "Disalin", Toast.LENGTH_SHORT).show()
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
